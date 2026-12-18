// Funkcje wbudowane VX (jak w Pythonie), metody napisów/list/słowników i moduły math, random, time.
#include <algorithm>
#include <cmath>
#include <cstring>
#include <random>

#include "ops.h"
#include "unicode.h"
#include "vx.h"

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif
#ifndef M_E
#define M_E 2.71828182845904523536
#endif

namespace vx {

std::string formatSpec(VM& vm, Value v, const std::string& spec);

// Klasy błędów (except ValueError as e: e.message) i zdarzenia gry (on / send / off).
static const char* LANG_PRELUDE = R"VX(
class BaseException:
    def __init__(self, message=None, *args):
        self.message = "" if message is None else str(message)
        self.args = () if message is None and not args else (message,) + args
    def __str__(self):
        return self.message

class Error(BaseException): pass

class _NotImplementedType:
    def __repr__(self):
        return "NotImplemented"
    def __str__(self):
        return "NotImplemented"
NotImplemented = _NotImplementedType()
class GeneratorExit(BaseException): pass

class ValueError(Error): pass
class TypeError(Error): pass
class KeyError(Error):
    def __str__(self):
        return repr(self.args[0]) if len(self.args) == 1 else str(self.args) if self.args else ""
class IndexError(Error): pass
class RuntimeError(Error): pass
class ZeroDivisionError(Error): pass
class StopIteration(Error): pass
class AttributeError(Error): pass
class NotImplementedError(Error): pass
class AssertionError(Error): pass
class ImportError(Error): pass
class OSError(Error): pass
class FileNotFoundError(OSError): pass
class OverflowError(Error): pass
class NameError(Error): pass
Exception = Error

__events = {}

def on(name, fn=None):
    if fn is None:
        def deco(f):
            on(name, f)
            return f
        return deco
    __events.setdefault(name, []).append(fn)
    return fn

def off(name, fn=None):
    if fn is None:
        __events.pop(name, None)
    elif name in __events and fn in __events[name]:
        __events[name].remove(fn)

def send(name, *args, **kw):
    n = 0
    for f in list(__events.get(name, [])):
        f(*args, **kw)
        n += 1
    return n
)VX";

namespace {

ObjStr* asStr(VM& vm, Value v, const char* what) {
    if (!v.isObj() || v.o->type != OT::Str) vm.error(std::string(what) + ": expected a str, got " + vm.typeName(v));
    return (ObjStr*)v.o;
}
ObjList* asList(VM& vm, Value v, const char* what) {
    if (!v.isObj() || v.o->type != OT::List) vm.error(std::string(what) + ": expected a list, got " + vm.typeName(v));
    return (ObjList*)v.o;
}
void needArgs(VM& vm, const char* name, int argc, int lo, int hi) {
    if (argc < lo || argc > hi) {
        vm.error(std::string(name) + "() takes " + (lo == hi ? std::to_string(lo) : std::to_string(lo) + "–" + std::to_string(hi)) +
                 " arguments, got " + std::to_string(argc));
    }
}
Value kwarg(const KwArgs* kw, const char* name) {
    if (kw) for (auto& [k, v] : *kw) if (k->s == name) return v;
    return Value::nil();
}

ValVec toVec(VM& vm, Value v) {
    if (v.isObj() && v.o->type == OT::List) return ((ObjList*)v.o)->v;
    ValVec out;
    Value it = vm.iterate(v);
    vm.roots.push_back(it);
    Value x;
    while (vm.iterNext((ObjIter*)it.o, x)) {
        out.push_back(x);
        if (out.size() > vm.limits.maxCollection) vm.error("Too many items");
        if ((out.size() & 63) == 0) vm.budget(16);      // praca funkcji wbudowanej też liczy się do limitu
    }
    vm.roots.pop_back();
    return out;
}

Value newList(VM& vm, ValVec v, bool tuple = false) {
    ObjList* l = vm.list();
    l->v = std::move(v);
    l->tuple = tuple;
    return Value::obj(l);
}


void sortValues(VM& vm, ValVec& v, Value key, bool reverse) {
    vm.budget((int64_t)v.size() * 2 + 1);
    if (!key.isNil()) {
        std::vector<std::pair<Value, Value>> kv;
        ObjList* keep = vm.list();
        vm.roots.push_back(Value::obj(keep));
        for (auto& x : v) { Value k = vm.callValue(key, 1, &x); keep->v.push_back(k); kv.push_back({k, x}); }
        std::stable_sort(kv.begin(), kv.end(), [&](auto& a, auto& b) { return reverse ? vm.compare(b.first, a.first) < 0 : vm.compare(a.first, b.first) < 0; });
        vm.roots.pop_back();
        for (size_t i = 0; i < v.size(); i++) v[i] = kv[i].second;
        return;
    }
    std::stable_sort(v.begin(), v.end(), [&](const Value& a, const Value& b) { return reverse ? vm.compare(b, a) < 0 : vm.compare(a, b) < 0; });
}

std::string strip(const std::string& s, const std::string& chars, bool l, bool r) {
    size_t a = 0, b = s.size();
    auto in = [&](char c) { return chars.empty() ? std::isspace((unsigned char)c) != 0 : chars.find(c) != std::string::npos; };
    if (l) while (a < b && in(s[a])) a++;
    if (r) while (b > a && in(s[b - 1])) b--;
    return s.substr(a, b - a);
}

void setAdd(VM& vm, ObjDict* d, Value x) {
    if (x.isObj() && x.o->type == OT::List && !((ObjList*)x.o)->tuple) vm.fail("TypeError", "A list cannot be a set element (use a tuple)");
    if (d->keys.size() >= vm.limits.maxCollection) vm.error("Set is too large");
    d->set(x, Value::nil());
}

}  // namespace

// generator methods; kept out of invokeBuiltinMethod so its hot list/str paths stay compact
// method-name test: length first, then bytes; always inlined (std::string == const char* stopped inlining
// once invokeBuiltinMethod grew, costing ~2% on list-heavy code)
template <size_t N>
[[gnu::always_inline]] inline bool meq(const std::string& m, const char (&lit)[N]) {
    return m.size() == N - 1 && std::memcmp(m.data(), lit, N - 1) == 0;
}

[[gnu::noinline]] bool VM::genMethod(ObjGen* g, const std::string& m, int argc, Value* a, Value& result) {
        Value x;
        if (m == "send" || m == "__next__") {
            if (m == "send" && argc != 1) fail("TypeError", "send() takes exactly one argument");
            if (!resumeGen(g, x, m == "send" ? a[0] : Value::nil())) fail("StopIteration", "");
            result = x;
            return true;
        }
        if (m == "throw") {
            if (argc < 1) fail("TypeError", "throw expected at least 1 argument");
            Value exc = a[0];
            if (exc.isObj() && exc.o->type == OT::Class) {
                exc = argc > 1 ? callValue(exc, 1, &a[1]) : callValue(exc, 0, nullptr);
            }
            roots.push_back(exc);
            bool has;
            try { has = resumeGen(g, x, Value::nil(), &exc); } catch (...) { roots.pop_back(); throw; }
            roots.pop_back();
            if (!has) fail("StopIteration", "");
            result = x;
            return true;
        }
        if (m == "close") {
            if (g->done) { result = Value::nil(); return true; }
            if (g->ip == 0) { g->done = true; g->saved.clear(); { result = Value::nil(); return true; } }
            Value exc = makeError("GeneratorExit", "");
            roots.push_back(exc);
            bool has;
            size_t fr = frames.size(), st = sp, hd = handlers.size();
            try {
                has = resumeGen(g, x, Value::nil(), &exc);
            } catch (VxError& e) {
                roots.pop_back();
                if (!e.fatal && (e.kind == "GeneratorExit" || e.kind == "StopIteration")) {
                    closeUpvals(st);                     // swallowed: VM state back to before the call
                    frames.resize(fr); sp = st; handlers.resize(hd);
                    { result = Value::nil(); return true; }
                }
                throw;
            }
            roots.pop_back();
            if (has) fail("RuntimeError", "generator ignored GeneratorExit");
            { result = Value::nil(); return true; }
        }
    return false;
}

Value VM::invokeBuiltinMethod(Value recv, ObjStr* name, int argc, Value* a, const KwArgs* kw, bool& found) {
    found = true;
    const std::string& m = name->s;
    if (recv.isObj() && recv.o->type == OT::Str) {
        const std::string& s = ((ObjStr*)recv.o)->s;
        if (meq(m, "upper") || meq(m, "lower") || meq(m, "swapcase") || meq(m, "casefold")) {
            std::string t;
            t.reserve(s.size());
            for (uint32_t c : uni::decode(s)) {
                if (meq(m, "upper")) { if (c == 0xDF) { t += "SS"; continue; } c = uni::toUpper(c); }
                else if (meq(m, "swapcase")) { if (c == 0xDF) { t += "SS"; continue; } c = uni::isUpper(c) ? uni::toLower(c) : uni::toUpper(c); }
                else { if (meq(m, "casefold") && c == 0xDF) { t += "ss"; continue; } c = uni::toLower(c); }
                uni::encode(t, c);
            }
            return strv(t);
        }
        if (meq(m, "strip") || meq(m, "lstrip") || meq(m, "rstrip")) {
            std::string chars = argc > 0 && !a[0].isNil() ? asStr(*this, a[0], m.c_str())->s : "";
            return strv(strip(s, chars, m != "rstrip", m != "lstrip"));
        }
        if (meq(m, "split")) {
            ValVec out;
            if (argc == 0 || a[0].isNil()) {
                size_t i = 0;
                while (i < s.size()) {
                    while (i < s.size() && std::isspace((unsigned char)s[i])) i++;
                    size_t st = i;
                    while (i < s.size() && !std::isspace((unsigned char)s[i])) i++;
                    if (i > st) out.push_back(strv(s.substr(st, i - st)));
                }
            } else {
                const std::string& sep = asStr(*this, a[0], "split")->s;
                if (sep.empty()) error("split(): empty separator");
                size_t st = 0, k;
                while ((k = s.find(sep, st)) != std::string::npos) { out.push_back(strv(s.substr(st, k - st))); st = k + sep.size(); }
                out.push_back(strv(s.substr(st)));
            }
            return newList(*this, std::move(out));
        }
        if (meq(m, "splitlines")) {
            ValVec out; size_t st = 0, k;
            while ((k = s.find('\n', st)) != std::string::npos) { out.push_back(strv(s.substr(st, k - st))); st = k + 1; }
            if (st < s.size()) out.push_back(strv(s.substr(st)));
            return newList(*this, std::move(out));
        }
        if (meq(m, "join")) {
            needArgs(*this, "join", argc, 1, 1);
            std::string out;
            auto items = toVec(*this, a[0]);
            for (size_t i = 0; i < items.size(); i++) { if (i) out += s; out += toStr(items[i]); if (out.size() > limits.maxString) error("String would be too long"); }
            return strv(out);
        }
        if (meq(m, "replace")) {
            needArgs(*this, "replace", argc, 2, 3);
            const std::string& from = asStr(*this, a[0], "replace")->s; const std::string& to = asStr(*this, a[1], "replace")->s;
            if (from.empty()) return recv;
            std::string out; size_t st = 0, k; int64_t limit = argc > 2 ? intArg(a[2], "replace") : -1;
            while ((k = s.find(from, st)) != std::string::npos && limit != 0) { out += s.substr(st, k - st) + to; st = k + from.size(); limit--; if (out.size() > limits.maxString) error("String would be too long"); }
            return strv(out + s.substr(st));
        }
        if (meq(m, "startswith")) return Value::boolean(s.rfind(asStr(*this, a[0], m.c_str())->s, 0) == 0);
        if (meq(m, "endswith")) { auto& t = asStr(*this, a[0], m.c_str())->s; return Value::boolean(s.size() >= t.size() && s.compare(s.size() - t.size(), t.size(), t) == 0); }
        if (meq(m, "find") || meq(m, "index")) {
            size_t k = s.find(asStr(*this, a[0], m.c_str())->s);
            if (k == std::string::npos) { if (meq(m, "index")) error("Substring not found"); return Value::num(-1); }
            return Value::num((double)k);
        }
        if (meq(m, "count")) {
            auto& t = asStr(*this, a[0], "count")->s; if (t.empty()) return Value::num(0);
            int64_t n = 0; size_t st = 0, k; while ((k = s.find(t, st)) != std::string::npos) { n++; st = k + t.size(); }
            return Value::num((double)n);
        }
        if (meq(m, "isdigit") || meq(m, "isnumeric") || meq(m, "isdecimal") || meq(m, "isalpha") || meq(m, "isspace") || meq(m, "isalnum")) {
            auto cps = uni::decode(s);
            bool ok = !cps.empty();
            for (uint32_t c : cps) {
                bool r = meq(m, "isalpha") ? uni::isAlpha(c) : meq(m, "isspace") ? uni::isSpace(c) : meq(m, "isalnum") ? (uni::isAlpha(c) || uni::isDigit(c)) : uni::isDigit(c);
                if (!r) { ok = false; break; }
            }
            return Value::boolean(ok);
        }
        if (meq(m, "isupper") || meq(m, "islower")) {
            bool cased = false, ok = true;
            for (uint32_t c : uni::decode(s)) {
                bool up = uni::isUpper(c), lo = uni::isLower(c);
                if (up || lo) cased = true;
                if (meq(m, "isupper") ? lo : up) { ok = false; break; }
            }
            return Value::boolean(ok && cased);
        }
        if (meq(m, "capitalize") || meq(m, "title")) {
            std::string t;
            bool start = true;
            for (uint32_t c : uni::decode(s)) {
                bool letter = uni::isAlpha(c);
                if (meq(m, "capitalize")) { c = start ? uni::toUpper(c) : uni::toLower(c); start = false; }
                else { c = letter ? (start ? uni::toUpper(c) : uni::toLower(c)) : c; start = !letter; }
                uni::encode(t, c);
            }
            return strv(t);
        }
        if (meq(m, "zfill") || meq(m, "ljust") || meq(m, "rjust") || meq(m, "center")) {
            int64_t w = intArg(a[0], m.c_str());
            char fill = meq(m, "zfill") ? '0' : (argc > 1 ? asStr(*this, a[1], m.c_str())->s[0] : ' ');
            int64_t n = length(recv);
            if (w <= n) return recv;
            if (w > (int64_t)limits.maxString) error("String too long");
            std::string pad((size_t)(w - n), fill);
            if (meq(m, "ljust")) return strv(s + pad);
            if (meq(m, "center")) return strv(pad.substr(0, pad.size() / 2) + s + pad.substr(pad.size() / 2));
            return strv(pad + s);
        }
        if (meq(m, "format")) {
            std::string out; int k = 0;
            for (size_t i = 0; i < s.size(); i++) {
                if (s[i] == '{' && i + 1 < s.size() && s[i + 1] == '{') { out += '{'; i++; continue; }
                if (s[i] == '}' && i + 1 < s.size() && s[i + 1] == '}') { out += '}'; i++; continue; }
                if (s[i] == '{') {
                    size_t j = s.find('}', i);
                    if (j == std::string::npos) error("format(): missing }");
                    std::string inner = s.substr(i + 1, j - i - 1);
                    size_t colon = inner.find(':');
                    std::string field = inner.substr(0, colon);
                    std::string spec = colon == std::string::npos ? "" : inner.substr(colon + 1);
                    bool asRepr = false;
                    if (field.size() >= 2 && field[field.size() - 2] == '!') { asRepr = field.back() == 'r'; field.resize(field.size() - 2); }
                    Value v;
                    if (field.empty()) { if (k >= argc) error("format(): not enough arguments"); v = a[k++]; }
                    else if (std::isdigit((unsigned char)field[0])) {
                        int64_t idx = 0;
                        for (char c : field) { if (!std::isdigit((unsigned char)c) || idx > 100000) error("format(): bad index"); idx = idx * 10 + (c - '0'); }
                        if (idx >= argc) error("format(): bad index");
                        v = a[idx];
                    } else { v = kwarg(kw, field.c_str()); }
                    if (asRepr) out += toStr(v, true);
                    else if (!spec.empty()) out += formatSpec(*this, v, spec);
                    else out += toStr(v);
                    if (out.size() > limits.maxString) error("String is too long");
                    i = j;
                    continue;
                }
                out += s[i];
            }
            return strv(out);
        }
        if (meq(m, "encode")) {
            // str.encode(encoding="utf-8", errors="strict") → bytes
            std::string enc = argc > 0 ? asStr(*this, a[0], "encode")->s : "utf-8";
            if (Value e = kwarg(kw, "encoding"); !e.isNil()) enc = asStr(*this, e, "encode")->s;
            for (auto& ch : enc) ch = (char)std::tolower((unsigned char)ch);
            if (enc == "utf-8" || enc == "utf8") return bytes(s);
            if (enc == "ascii" || enc == "latin-1" || enc == "latin1" || enc == "iso-8859-1") {
                unsigned limit = enc == "ascii" ? 0x80 : 0x100;
                std::string out;
                for (uint32_t c : uni::decode(s)) {
                    if (c >= limit) fail("ValueError", "'" + enc + "' codec can't encode character U+" + [&] { char b[12]; snprintf(b, sizeof b, "%04X", c); return std::string(b); }());
                    out += (char)c;
                }
                return bytes(out);
            }
            fail("ValueError", "unknown encoding: " + enc);
        }
    }
    if (recv.isObj() && recv.o->type == OT::List) {
        auto* l = (ObjList*)recv.o;
        auto& v = l->v;
        bool mut = !l->tuple;
        if (meq(m, "count")) { int64_t n = 0; for (auto& x : v) if (equal(x, a[0])) n++; return Value::num((double)n); }
        if (meq(m, "index")) { for (size_t i = 0; i < v.size(); i++) if (equal(v[i], a[0])) return Value::num((double)i); error("Item not in list"); }
        if (mut) {
            if (meq(m, "append")) { needArgs(*this, "append", argc, 1, 1); if (v.size() >= limits.maxCollection) error("List is too large"); v.push_back(a[0]); return Value::nil(); }
            if (meq(m, "extend")) { auto items = toVec(*this, a[0]); if (v.size() + items.size() > limits.maxCollection) error("List is too large"); v.insert(v.end(), items.begin(), items.end()); return Value::nil(); }
            if (meq(m, "insert")) {
                needArgs(*this, "insert", argc, 2, 2);
                int64_t i = intArg(a[0], "insert"), n = (int64_t)v.size();
                if (i < 0) i += n;
                i = std::max<int64_t>(0, std::min<int64_t>(n, i));
                v.insert(v.begin() + i, a[1]);
                return Value::nil();
            }
            if (meq(m, "pop")) {
                if (v.empty()) error("pop() from an empty list");
                int64_t i = argc > 0 ? intArg(a[0], "pop") : (int64_t)v.size() - 1, n = (int64_t)v.size();
                if (i < 0) i += n;
                if (i < 0 || i >= n) error("pop(): index out of range");
                Value r = v[i];
                v.erase(v.begin() + i);
                return r;
            }
            if (meq(m, "remove")) {
                for (size_t i = 0; i < v.size(); i++) if (equal(v[i], a[0])) { v.erase(v.begin() + i); return Value::nil(); }
                error("remove(): item not in list");
            }
            if (meq(m, "clear")) { v.clear(); return Value::nil(); }
            if (meq(m, "reverse")) { std::reverse(v.begin(), v.end()); return Value::nil(); }
            if (meq(m, "sort")) {
                ValVec tmp = v;
                sortValues(*this, tmp, kwarg(kw, "key"), truthy(kwarg(kw, "reverse")));
                l->v = tmp;
                return Value::nil();
            }
        }
        if (meq(m, "copy")) return newList(*this, v, l->tuple);
    }
    if (recv.isObj() && recv.o->type == OT::Gen) {
        if (Value r; genMethod((ObjGen*)recv.o, m, argc, a, r)) return r;
    }
    if (recv.isObj() && recv.o->type == OT::Bytes) {
        const std::string& d = ((ObjBytes*)recv.o)->data;
        if (meq(m, "decode")) {
            std::string enc = argc > 0 ? asStr(*this, a[0], "decode")->s : "utf-8";
            std::string errors = argc > 1 ? asStr(*this, a[1], "decode")->s : "strict";
            if (Value e = kwarg(kw, "encoding"); !e.isNil()) enc = asStr(*this, e, "decode")->s;
            if (Value e = kwarg(kw, "errors"); !e.isNil()) errors = asStr(*this, e, "decode")->s;
            for (auto& ch : enc) ch = (char)std::tolower((unsigned char)ch);
            std::string out;
            if (enc == "latin-1" || enc == "latin1" || enc == "iso-8859-1") { for (unsigned char c : d) uni::encode(out, c); return strv(out); }
            if (enc == "ascii") {
                for (unsigned char c : d) { if (c >= 0x80) { if (errors == "strict") fail("ValueError", "'ascii' codec can't decode byte"); if (errors == "replace") uni::encode(out, 0xFFFD); continue; } out += (char)c; }
                return strv(out);
            }
            if (enc != "utf-8" && enc != "utf8") fail("ValueError", "unknown encoding: " + enc);
            // validate UTF-8 (overlong forms, surrogates and out-of-range code points are invalid)
            for (size_t i = 0; i < d.size();) {
                unsigned char c = d[i];
                size_t len = c < 0x80 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 0;
                bool ok = len > 0 && i + len <= d.size();
                uint32_t cp = 0;
                if (ok && len > 1) {
                    cp = c & (0x7F >> len);
                    for (size_t k = 1; k < len; k++) { unsigned char cc = d[i + k]; if ((cc & 0xC0) != 0x80) { ok = false; break; } cp = (cp << 6) | (cc & 0x3F); }
                    if (ok && ((len == 2 && cp < 0x80) || (len == 3 && cp < 0x800) || (len == 4 && cp < 0x10000) || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF))) ok = false;
                }
                if (!ok) {
                    if (errors == "strict") fail("ValueError", "'utf-8' codec can't decode byte at position " + std::to_string(i));
                    if (errors == "replace") uni::encode(out, 0xFFFD);
                    i++;
                    continue;
                }
                out.append(d, i, len);
                i += len;
            }
            return strv(out);
        }
        if (meq(m, "hex")) { std::string r; char b[4]; for (unsigned char c : d) { snprintf(b, sizeof b, "%02x", c); r += b; } return strv(r); }
        auto other = [&](int i) -> const std::string& {
            if (i >= argc || !a[i].isObj() || a[i].o->type != OT::Bytes) fail("TypeError", "bytes." + m + "(): expected bytes");
            return ((ObjBytes*)a[i].o)->data;
        };
        if (meq(m, "startswith")) { auto& o = other(0); return Value::boolean(d.compare(0, o.size(), o) == 0 && d.size() >= o.size()); }
        if (meq(m, "endswith")) { auto& o = other(0); return Value::boolean(d.size() >= o.size() && d.compare(d.size() - o.size(), o.size(), o) == 0); }
        if (meq(m, "find")) { size_t p = d.find(other(0)); return Value::num(p == std::string::npos ? -1.0 : (double)p); }
        if (meq(m, "count")) { auto& o = other(0); if (o.empty()) return Value::num((double)d.size() + 1); int64_t n = 0; size_t st = 0, k; while ((k = d.find(o, st)) != std::string::npos) { n++; st = k + o.size(); } return Value::num((double)n); }
        if (meq(m, "split")) {
            auto& sep = other(0);
            if (sep.empty()) fail("ValueError", "empty separator");
            ObjList* l = list(); roots.push_back(Value::obj(l));
            size_t st = 0, k;
            while ((k = d.find(sep, st)) != std::string::npos) { l->v.push_back(bytes(d.substr(st, k - st))); st = k + sep.size(); }
            l->v.push_back(bytes(d.substr(st)));
            roots.pop_back();
            return Value::obj(l);
        }
        if (meq(m, "join")) {
            std::string out;
            for (auto& x : toVec(*this, a[0])) {
                if (!x.isObj() || x.o->type != OT::Bytes) fail("TypeError", "bytes.join(): expected bytes items");
                out += ((ObjBytes*)x.o)->data;
                out += d;
                if (out.size() > limits.maxString) error("bytes object too large");
            }
            if (!out.empty()) out.resize(out.size() - d.size());
            return bytes(out);
        }
        found = false;
        return Value::nil();
    }
    if (recv.isObj() && recv.o->type == OT::Vec) {
        auto* w = (ObjVec*)recv.o;
        auto other = [&](int i) -> ObjVec* {
            if (i >= argc || !a[i].isObj() || a[i].o->type != OT::Vec) fail("TypeError", "Vec3." + m + "(): expected Vec3");
            return (ObjVec*)a[i].o;
        };
        auto len = [](double x, double y, double z) { return std::sqrt(x * x + y * y + z * z); };
        if (meq(m, "length")) return Value::num(len(w->x, w->y, w->z));
        if (meq(m, "length_sq")) return Value::num(w->x * w->x + w->y * w->y + w->z * w->z);
        if (meq(m, "normalized")) { double l = len(w->x, w->y, w->z); return l > 0 ? vec(w->x / l, w->y / l, w->z / l) : vec(0, 0, 0); }
        if (meq(m, "dot")) { auto* o = other(0); return Value::num(w->x * o->x + w->y * o->y + w->z * o->z); }
        if (meq(m, "cross")) { auto* o = other(0); return vec(w->y * o->z - w->z * o->y, w->z * o->x - w->x * o->z, w->x * o->y - w->y * o->x); }
        if (meq(m, "distance")) { auto* o = other(0); return Value::num(len(w->x - o->x, w->y - o->y, w->z - o->z)); }
        if (meq(m, "lerp")) { auto* o = other(0); double t = numArg(argc > 1 ? a[1] : Value::nil(), "lerp"); return vec(w->x + (o->x - w->x) * t, w->y + (o->y - w->y) * t, w->z + (o->z - w->z) * t); }
        if (meq(m, "copy")) return vec(w->x, w->y, w->z);
        if (meq(m, "tuple")) { ObjList* l = list(); l->tuple = true; l->v = {Value::num(w->x), Value::num(w->y), Value::num(w->z)}; return Value::obj(l); }
        found = false;
        return Value::nil();
    }
    if (recv.isObj() && recv.o->type == OT::Dict && ((ObjDict*)recv.o)->isSet) {
        auto* d = (ObjDict*)recv.o;
        auto other = [&](int i) {
            if (i >= argc) error(m + "(): missing argument");
            ObjDict* o = dict(); o->isSet = true;
            roots.push_back(Value::obj(o));
            for (auto& x : toVec(*this, a[i])) o->set(x, Value::nil());
            roots.pop_back();
            return o;
        };
        auto result = [&](auto keep) {
            ObjDict* r = dict(); r->isSet = true;
            for (auto& k : d->keys) if (keep(k)) r->set(k, Value::nil());
            return r;
        };
        if (meq(m, "add")) { setAdd(*this, d, a[0]); return Value::nil(); }
        if (meq(m, "remove")) { if (!d->erase(a[0])) failKey(a[0], "Item not found: " + toStr(a[0], true) + " in set"); return Value::nil(); }
        if (meq(m, "discard")) { d->erase(a[0]); return Value::nil(); }
        if (meq(m, "has")) return Value::boolean(d->find(a[0]) != nullptr);
        if (meq(m, "pop")) { if (d->keys.empty()) fail("KeyError", "pop from an empty set"); Value k = d->keys.back(); d->erase(k); return k; }
        if (meq(m, "clear")) { d->clear(); return Value::nil(); }
        if (meq(m, "copy")) { ObjDict* c = dict(); c->isSet = true; c->keys = d->keys; c->vals = d->vals; c->index = d->index; return Value::obj(c); }
        if (meq(m, "update")) { for (int i = 0; i < argc; i++) for (auto& x : toVec(*this, a[i])) setAdd(*this, d, x); return Value::nil(); }
        if (meq(m, "union")) { ObjDict* o = other(0); roots.push_back(Value::obj(o)); ObjDict* r = result([](Value) { return true; }); for (auto& k : o->keys) r->set(k, Value::nil()); roots.pop_back(); return Value::obj(r); }
        if (meq(m, "intersection")) { ObjDict* o = other(0); roots.push_back(Value::obj(o)); ObjDict* r = result([&](Value k) { return o->find(k) != nullptr; }); roots.pop_back(); return Value::obj(r); }
        if (meq(m, "difference")) { ObjDict* o = other(0); roots.push_back(Value::obj(o)); ObjDict* r = result([&](Value k) { return o->find(k) == nullptr; }); roots.pop_back(); return Value::obj(r); }
        if (meq(m, "issubset")) { ObjDict* o = other(0); for (auto& k : d->keys) if (!o->find(k)) return Value::boolean(false); return Value::boolean(true); }
        if (meq(m, "issuperset")) { ObjDict* o = other(0); for (auto& k : o->keys) if (!d->find(k)) return Value::boolean(false); return Value::boolean(true); }
        if (meq(m, "isdisjoint")) { ObjDict* o = other(0); for (auto& k : o->keys) if (d->find(k)) return Value::boolean(false); return Value::boolean(true); }
        found = false;
        return Value::nil();
    }
    if (recv.isObj() && recv.o->type == OT::Dict) {
        auto* d = (ObjDict*)recv.o;
        if (meq(m, "get")) { Value* v = d->find(a[0]); return v ? *v : (argc > 1 ? a[1] : Value::nil()); }
        if (meq(m, "keys")) return newList(*this, d->keys);
        if (meq(m, "values")) return newList(*this, d->vals);
        if (meq(m, "items")) {
            ValVec out;
            ObjList* keep = list();
            roots.push_back(Value::obj(keep));
            for (size_t i = 0; i < d->keys.size(); i++) { Value t = newList(*this, {d->keys[i], d->vals[i]}, true); keep->v.push_back(t); out.push_back(t); }
            roots.pop_back();
            return newList(*this, std::move(out));
        }
        if (meq(m, "pop")) {
            Value* v = d->find(a[0]);
            if (!v) { if (argc > 1) return a[1]; error("Key not found: " + toStr(a[0], true)); }
            Value r = *v; d->erase(a[0]); return r;
        }
        if (meq(m, "setdefault")) { Value* v = d->find(a[0]); if (v) return *v; Value def = argc > 1 ? a[1] : Value::nil(); d->set(a[0], def); return def; }
        if (meq(m, "update")) {
            if (argc > 0) { if (!a[0].isObj() || a[0].o->type != OT::Dict) error("update(): expected a dict"); auto* o = (ObjDict*)a[0].o; for (size_t i = 0; i < o->keys.size(); i++) d->set(o->keys[i], o->vals[i]); }
            if (kw) for (auto& [k, v] : *kw) d->set(Value::obj(k), v);
            return Value::nil();
        }
        if (meq(m, "clear")) { d->clear(); return Value::nil(); }
        if (meq(m, "copy")) { ObjDict* c = dict(); c->keys = d->keys; c->vals = d->vals; c->index = d->index; return Value::obj(c); }
    }
    found = false;
    return Value::nil();
}

void VM::builtins() {
    auto def = [this](const char* n, NativeFn f) { defineNative(n, std::move(f)); };

    def("print", [](VM& vm, int argc, Value* a, const KwArgs* kw) {
        std::string out;
        Value sep = kwarg(kw, "sep");
        std::string s = sep.isNil() ? " " : vm.toStr(sep);
        for (int i = 0; i < argc; i++) { if (i) out += s; out += vm.toStr(a[i]); }
        Value end = kwarg(kw, "end");
        if (end.isNil()) {
            if (vm.printPending.empty()) vm.print(out);
            else { vm.print(vm.printPending + out); vm.printPending.clear(); }
            return Value::nil();
        }
        // end=: the host receives whole lines; a partial line waits for its newline (or flush=True)
        std::string text = vm.printPending + out + vm.toStr(end);
        vm.printPending.clear();
        size_t st = 0;
        for (size_t nl; (nl = text.find('\n', st)) != std::string::npos; st = nl + 1) vm.print(text.substr(st, nl - st));
        vm.printPending = text.substr(st);
        if (vm.printPending.size() > vm.limits.maxString) vm.printPending.clear();
        if (vm.truthy(kwarg(kw, "flush")) && !vm.printPending.empty()) { vm.print(vm.printPending); vm.printPending.clear(); }
        return Value::nil();
    });
    def("len", [](VM& vm, int argc, Value* a, const KwArgs*) { needArgs(vm, "len", argc, 1, 1); return Value::num((double)vm.length(a[0])); });
    def("range", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "range", argc, 1, 3);
        double st = 0, en, step = 1;
        if (argc == 1) en = (double)vm.intArg(a[0], "range");
        else { st = (double)vm.intArg(a[0], "range"); en = (double)vm.intArg(a[1], "range"); if (argc == 3) step = (double)vm.intArg(a[2], "range"); }
        if (step == 0) vm.error("range(): step must not be zero");
        return Value::obj(vm.alloc<ObjRange>(st, en, step));
    });
    def("int", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc == 0) return Value::num(0);
        if (a[0].isObj() && a[0].o->type == OT::Str) {
            // int("123"), int(" -42 "), int("1_000"), exact for any size; "3.5" or "12abc" are errors (like Python)
            Value r;
            if (argc > 1) {
                int64_t base = vm.intArg(a[1], "int");
                if (base < 2 || base > 36) vm.fail("ValueError", "int() base must be >= 2 and <= 36");
                std::string s = ((ObjStr*)a[0].o)->s;
                size_t i = 0; while (i < s.size() && std::isspace((unsigned char)s[i])) i++;
                bool neg = false; if (i < s.size() && (s[i] == '-' || s[i] == '+')) neg = s[i++] == '-';
                if (base == 16 && s.compare(i, 2, "0x") == 0) i += 2; else if (base == 2 && s.compare(i, 2, "0b") == 0) i += 2; else if (base == 8 && s.compare(i, 2, "0o") == 0) i += 2;
                Value acc = Value::num(0); size_t nd = 0;
                for (; i < s.size() && !std::isspace((unsigned char)s[i]); i++) {
                    if (s[i] == '_') continue;
                    int d = std::isdigit((unsigned char)s[i]) ? s[i] - '0' : std::isalpha((unsigned char)s[i]) ? std::tolower((unsigned char)s[i]) - 'a' + 10 : 99;
                    if (d >= base) vm.fail("ValueError", "invalid literal for int() with base " + std::to_string(base) + ": " + vm.toStr(a[0], true));
                    acc = vm.binary(B_ADD, vm.binary(B_MUL, acc, Value::num((double)base)), Value::num(d)); nd++;
                }
                if (nd == 0) vm.fail("ValueError", "invalid literal for int() with base " + std::to_string(base) + ": " + vm.toStr(a[0], true));
                return neg ? vm.binary(B_SUB, Value::num(0), acc) : acc;
            }
            if (parseBigInt(vm, ((ObjStr*)a[0].o)->s, r)) return r;
            vm.fail("ValueError", "invalid literal for int(): " + vm.toStr(a[0], true));
        }
        if (a[0].isObj() && a[0].o->type == OT::BigInt) return a[0];
        double d = vm.numArg(a[0], "int");
        if (!std::isfinite(d)) vm.fail("OverflowError", "cannot convert float infinity or NaN to integer");
        d = std::trunc(d);
        if (std::fabs(d) >= 9007199254740992.0) { Value r; if (parseBigInt(vm, [&] { char b[64]; snprintf(b, sizeof b, "%.0f", d); return std::string(b); }(), r)) return r; }
        return Value::num(d);
    });
    def("float", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc == 0) return Value::num(0);
        if (a[0].isObj() && a[0].o->type == OT::Str) {
            auto& s = ((ObjStr*)a[0].o)->s;
            if (s == "inf") return Value::num(INFINITY);
            try { return Value::num(std::stod(s)); } catch (...) { vm.fail("ValueError", "could not convert string to float: " + vm.toStr(a[0], true)); }
        }
        return Value::fnum(vm.numArg(a[0], "float"));
    });
    def("str", [](VM& vm, int argc, Value* a, const KwArgs*) { return argc == 0 ? vm.strv("") : vm.strv(vm.toStr(a[0])); });
    def("format", [](VM& vm, int argc, Value* a, const KwArgs*) {
        std::string spec = argc > 1 ? asStr(vm, a[1], "format")->s : "";
        if (spec.empty() && !(a[0].isObj() && a[0].o->type == OT::Inst)) return vm.strv(vm.toStr(a[0]));
        return vm.strv(formatSpec(vm, a[0], spec));
    });
    def("repr", [](VM& vm, int, Value* a, const KwArgs*) { return vm.strv(vm.toStr(a[0], true)); });
    def("bool", [](VM& vm, int argc, Value* a, const KwArgs*) { return Value::boolean(argc > 0 && vm.truthy(a[0])); });
    def("abs", [](VM& vm, int, Value* a, const KwArgs*) {
        if (a[0].isObj() && a[0].o->type == OT::Inst) { bool done = false; Value r = vm.instanceOp(a[0], "__abs__", Value::nil(), done); if (done) return r; }
        if (a[0].isObj() && a[0].o->type == OT::BigInt) return ((ObjBigInt*)a[0].o)->neg ? vm.binary(B_SUB, Value::num(0), a[0]) : a[0];
        return Value::numf(std::fabs(vm.numArg(a[0], "abs")), a[0].fl);
    });
    auto minmax = [](bool isMax) {
        return [isMax](VM& vm, int argc, Value* a, const KwArgs* kw) {
            ValVec v = argc == 1 ? toVec(vm, a[0]) : ValVec(a, a + argc);
            if (v.empty()) { Value d = kwarg(kw, "default"); if (kw && !d.isNil()) return d; vm.error(isMax ? "max() of an empty list" : "min() of an empty list"); }
            Value key = kwarg(kw, "key");
            Value best = v[0];
            Value bk = key.isNil() ? best : vm.callValue(key, 1, &best);
            for (size_t i = 1; i < v.size(); i++) {
                Value k = key.isNil() ? v[i] : vm.callValue(key, 1, &v[i]);
                int c = vm.compare(k, bk);
                if (isMax ? c > 0 : c < 0) { best = v[i]; bk = k; }
            }
            return best;
        };
    };
    def("min", minmax(false));
    def("max", minmax(true));
    def("sum", [](VM& vm, int argc, Value* a, const KwArgs*) {
        Value acc = argc > 1 ? a[1] : Value::num(0);
        for (auto& x : toVec(vm, a[0])) acc = vm.binary(0, acc, x);
        return acc;
    });
    def("round", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (a[0].isObj() && a[0].o->type == OT::BigInt && (argc < 2 || a[1].isNil() || vm.intArg(a[1], "round") >= 0)) return a[0];   // exact int stays exact
        if (a[0].isObj() && a[0].o->type == OT::Inst) { bool done = false; Value r = vm.instanceOp(a[0], "__round__", argc > 1 ? a[1] : Value::nil(), done); if (done) return r; }
        double x = vm.numArg(a[0], "round");
        if (argc > 1 && !a[1].isNil()) { double p = std::pow(10.0, (double)vm.intArg(a[1], "round")); return Value::numf(std::nearbyint(x * p) / p, a[0].fl); }
        return Value::num(std::nearbyint(x));
    });
    def("sorted", [](VM& vm, int, Value* a, const KwArgs* kw) {
        auto v = toVec(vm, a[0]);
        ObjList* l = vm.list();
        vm.roots.push_back(Value::obj(l));
        sortValues(vm, v, kwarg(kw, "key"), vm.truthy(kwarg(kw, "reverse")));
        l->v = std::move(v);
        vm.roots.pop_back();
        return Value::obj(l);
    });
    def("reversed", [](VM& vm, int, Value* a, const KwArgs*) { auto v = toVec(vm, a[0]); std::reverse(v.begin(), v.end()); return newList(vm, std::move(v)); });
    def("list", [](VM& vm, int argc, Value* a, const KwArgs*) { return argc == 0 ? newList(vm, {}) : newList(vm, toVec(vm, a[0])); });
    def("tuple", [](VM& vm, int argc, Value* a, const KwArgs*) { return argc == 0 ? newList(vm, {}, true) : newList(vm, toVec(vm, a[0]), true); });
    def("set", [](VM& vm, int argc, Value* a, const KwArgs*) {
        // Prawdziwy zbiór (tablica mieszająca, zachowuje kolejność dodawania)
        ObjDict* d = vm.dict(); d->isSet = true;
        vm.roots.push_back(Value::obj(d));
        if (argc > 0) for (auto& x : toVec(vm, a[0])) setAdd(vm, d, x);
        vm.roots.pop_back();
        return Value::obj(d);
    });
    def("dict", [](VM& vm, int argc, Value* a, const KwArgs* kw) {
        ObjDict* d = vm.dict();
        vm.roots.push_back(Value::obj(d));
        if (argc > 0) {
            if (a[0].isObj() && a[0].o->type == OT::Dict) { auto* o = (ObjDict*)a[0].o; for (size_t i = 0; i < o->keys.size(); i++) d->set(o->keys[i], o->vals[i]); }
            else for (auto& p : toVec(vm, a[0])) { auto pv = toVec(vm, p); if (pv.size() != 2) vm.error("dict(): expected pairs"); d->set(pv[0], pv[1]); }
        }
        if (kw) for (auto& [k, v] : *kw) d->set(Value::obj(k), v);
        vm.roots.pop_back();
        return Value::obj(d);
    });
    // map / filter / zip / enumerate are lazy iterators (like Python 3); list(...) materialises them
    auto lazy = [](VM& vm, ObjLazy::Kind k, Value fn, Value* its, int n) {
        auto* z = vm.alloc<ObjLazy>(k);
        Value zv = Value::obj(z);
        vm.roots.push_back(zv);
        z->fn = fn;
        for (int i = 0; i < n; i++) z->its.push_back(vm.iterate(its[i]));
        vm.roots.pop_back();
        return zv;
    };
    def("enumerate", [lazy](VM& vm, int argc, Value* a, const KwArgs* kw) {
        if (argc < 1 || argc > 2) vm.fail("TypeError", "enumerate() takes 1 or 2 arguments");
        Value z = lazy(vm, ObjLazy::Enumerate, Value::nil(), a, 1);
        double st = argc > 1 ? vm.numArg(a[1], "enumerate") : 0;
        if (kw) for (auto& [k, v] : *kw) { if (k->s == "start") st = vm.numArg(v, "enumerate"); else vm.fail("TypeError", "enumerate() got an unexpected keyword argument '" + k->s + "'"); }
        ((ObjLazy*)z.o)->counter = st;
        return z;
    });
    def("zip", [lazy](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc > 16) vm.fail("TypeError", "zip() takes at most 16 iterables");
        return lazy(vm, ObjLazy::Zip, Value::nil(), a, argc);
    });
    def("map", [lazy](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc < 2 || argc > 17) vm.fail("TypeError", "map() takes a function and 1–16 iterables");
        return lazy(vm, ObjLazy::Map, a[0], a + 1, argc - 1);
    });
    def("filter", [lazy](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 2) vm.fail("TypeError", "filter() takes 2 arguments");
        return lazy(vm, ObjLazy::Filter, a[0], a + 1, 1);
    });
    // any / all stop at the first decisive item (work with infinite generators)
    def("any", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 1) vm.fail("TypeError", "any() takes 1 argument");
        Value it = vm.iterate(a[0]); vm.roots.push_back(it); Value x; bool r = false;
        while (vm.iterNext((ObjIter*)it.o, x)) if (vm.truthy(x)) { r = true; break; }
        vm.roots.pop_back(); return Value::boolean(r);
    });
    def("all", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 1) vm.fail("TypeError", "all() takes 1 argument");
        Value it = vm.iterate(a[0]); vm.roots.push_back(it); Value x; bool r = true;
        while (vm.iterNext((ObjIter*)it.o, x)) if (!vm.truthy(x)) { r = false; break; }
        vm.roots.pop_back(); return Value::boolean(r);
    });
    def("isinstance", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "isinstance", argc, 2, 2);
        Value v = a[0], c = a[1];
        ValVec classes = (c.isObj() && c.o->type == OT::List) ? ((ObjList*)c.o)->v : ValVec{c};
        for (auto& k : classes) {
            if (k.isObj() && k.o->type == OT::Class && v.isObj() && v.o->type == OT::Inst)
                if (((ObjInst*)v.o)->cls->isSubclassOf((ObjClass*)k.o)) return Value::boolean(true);
            if (k.isObj() && k.o->type == OT::Native) {
                auto& n = ((ObjNative*)k.o)->name;
                if (n == "int" && v.isObj() && v.o->type == OT::BigInt) return Value::boolean(true);
                if ((n == "int" || n == "float") && v.isNum()) return Value::boolean(n == "float" ? (v.fl || v.n != std::floor(v.n)) : (!v.fl && v.n == std::floor(v.n)));
                if (n == "str" && v.isObj() && v.o->type == OT::Str) return Value::boolean(true);
                if (n == "list" && v.isObj() && v.o->type == OT::List && !((ObjList*)v.o)->tuple) return Value::boolean(true);
                if (n == "tuple" && v.isObj() && v.o->type == OT::List && ((ObjList*)v.o)->tuple) return Value::boolean(true);
                if (n == "dict" && v.isObj() && v.o->type == OT::Dict && !((ObjDict*)v.o)->isSet) return Value::boolean(true);
                if (n == "Vec3" && v.isObj() && v.o->type == OT::Vec) return Value::boolean(true);
                if (n == "bytes" && v.isObj() && v.o->type == OT::Bytes) return Value::boolean(true);
                if (n == "set" && v.isObj() && v.o->type == OT::Dict && ((ObjDict*)v.o)->isSet) return Value::boolean(true);
                if (n == "bool" && v.isBool()) return Value::boolean(true);
            }
        }
        return Value::boolean(false);
    });
    def("type", [](VM& vm, int, Value* a, const KwArgs*) {
        if (a[0].isObj() && a[0].o->type == OT::Inst) return Value::obj(((ObjInst*)a[0].o)->cls);
        return vm.strv(vm.typeName(a[0]));
    });
    def("hasattr", [](VM& vm, int, Value* a, const KwArgs*) {
        ObjStr* n = asStr(vm, a[1], "hasattr");
        if (a[0].isObj() && a[0].o->type == OT::Inst) { auto* in = (ObjInst*)a[0].o; return Value::boolean(in->fields.count(n) || in->cls->lookup(n)); }
        if (a[0].isObj() && a[0].o->type == OT::Dict) return Value::boolean(((ObjDict*)a[0].o)->find(a[1]) != nullptr);
        return Value::boolean(false);
    });
    def("getattr", [](VM& vm, int argc, Value* a, const KwArgs*) {
        try { return vm.getAttr(a[0], asStr(vm, a[1], "getattr")); }
        catch (VxError&) { if (argc > 2) return a[2]; throw; }
    });
    def("setattr", [](VM& vm, int, Value* a, const KwArgs*) { vm.setAttr(a[0], asStr(vm, a[1], "setattr"), a[2]); return Value::nil(); });
    def("chr", [](VM& vm, int, Value* a, const KwArgs*) {
        int64_t c = vm.intArg(a[0], "chr");
        if (c < 0 || c > 0x10FFFF) vm.fail("ValueError", "chr() arg not in range(0x110000)");
        std::string s;
        if (c < 0x80) s += (char)c;
        else if (c < 0x800) { s += (char)(0xC0 | (c >> 6)); s += (char)(0x80 | (c & 0x3F)); }
        else if (c < 0x10000) { s += (char)(0xE0 | (c >> 12)); s += (char)(0x80 | ((c >> 6) & 0x3F)); s += (char)(0x80 | (c & 0x3F)); }
        else { s += (char)(0xF0 | (c >> 18)); s += (char)(0x80 | ((c >> 12) & 0x3F)); s += (char)(0x80 | ((c >> 6) & 0x3F)); s += (char)(0x80 | (c & 0x3F)); }
        return vm.strv(s);
    });
    def("ord", [](VM& vm, int, Value* a, const KwArgs*) {
        auto& s = asStr(vm, a[0], "ord")->s;
        if (s.empty()) vm.error("ord(): empty string");
        auto b = [&](size_t i) { return (uint32_t)(unsigned char)s[i]; };
        uint32_t c = b(0);
        size_t len = c < 0x80 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 0;
        if (len == 0 || s.size() < len) vm.fail("ValueError", "ord(): invalid UTF-8");
        // ord() takes exactly one character
        size_t chars = 0;
        for (unsigned char ch : s) if ((ch & 0xC0) != 0x80) chars++;
        if (chars != 1) vm.fail("TypeError", "ord() expected a character, but string of length " + std::to_string(chars) + " found");
        if (len == 1) return Value::num(c);
        if (len == 2) return Value::num(((c & 0x1F) << 6) | (b(1) & 0x3F));
        if (len == 3) return Value::num(((c & 0x0F) << 12) | ((b(1) & 0x3F) << 6) | (b(2) & 0x3F));
        return Value::num(((c & 0x07) << 18) | ((b(1) & 0x3F) << 12) | ((b(2) & 0x3F) << 6) | (b(3) & 0x3F));
    });
    def("divmod", [](VM& vm, int, Value* a, const KwArgs*) { return newList(vm, {vm.binary(4, a[0], a[1]), vm.binary(5, a[0], a[1])}, true); });
    def("pow", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc < 2 || argc > 3) vm.fail("TypeError", "pow() takes 2 or 3 arguments");
        if (argc == 3) {     // modular power, exact for integers
            if (!isIntLike(a[0]) || !isIntLike(a[1]) || !isIntLike(a[2])) vm.fail("TypeError", "pow() 3-argument form requires integers");
            Value base = vm.binary(B_MOD, a[0], a[2]), e = a[1], r = Value::num(1);
            if (vm.compare(e, Value::num(0)) < 0) vm.fail("ValueError", "pow() negative exponent with modulus is not supported");
            while (vm.compare(e, Value::num(0)) > 0) {
                if (vm.truthy(vm.binary(B_MOD, e, Value::num(2)))) r = vm.binary(B_MOD, vm.binary(B_MUL, r, base), a[2]);
                base = vm.binary(B_MOD, vm.binary(B_MUL, base, base), a[2]);
                e = vm.binary(B_IDIV, e, Value::num(2));
            }
            return r;
        }
        return vm.binary(B_POW, a[0], a[1]);
    });
    // hash: 53 bits (exact in a VX number); equal values hash equally (1 == 1.0, same strings)
    def("hash", [](VM& vm, int, Value* a, const KwArgs*) {
        if (a[0].isObj() && a[0].o->type == OT::Inst) {
            bool done = false;
            Value r = vm.instanceOp(a[0], "__hash__", Value::nil(), done);
            if (done) { if (!r.isNum() || r.fl) vm.fail("TypeError", "__hash__ method should return an integer"); return r; }
        }
        return Value::num((double)(int64_t)(ValueHash()(a[0]) & ((1ULL << 53) - 1))); });
    // id: unique while the object lives (address; 48-bit on all supported 64-bit platforms)
    def("id", [](VM& vm, int, Value* a, const KwArgs*) { (void)vm; return Value::num(a[0].isObj() ? (double)((uintptr_t)a[0].o & ((1ULL << 53) - 1)) : (double)(int64_t)(ValueHash()(a[0]) & ((1ULL << 53) - 1))); });
    def("callable", [](VM& vm, int, Value* a, const KwArgs*) {
        if (a[0].isObj() && a[0].o->type == OT::Inst) return Value::boolean(((ObjInst*)a[0].o)->cls->lookup(vm.str("__call__")) != nullptr);
        return Value::boolean(a[0].isObj() && (a[0].o->type == OT::Closure || a[0].o->type == OT::Native || a[0].o->type == OT::Bound || a[0].o->type == OT::Class));
    });
    def("clamp", [](VM& vm, int, Value* a, const KwArgs*) {
        double x = vm.numArg(a[0], "clamp"), lo = vm.numArg(a[1], "clamp"), hi = vm.numArg(a[2], "clamp");
        return Value::num(std::max(lo, std::min(hi, x)));
    });
    def("lerp", [](VM& vm, int, Value* a, const KwArgs*) {
        if (a[0].isObj() && a[0].o->type == OT::Vec && a[1].isObj() && a[1].o->type == OT::Vec) {
            auto *p = (ObjVec*)a[0].o, *q = (ObjVec*)a[1].o; double t = vm.numArg(a[2], "lerp");
            return vm.vec(p->x + (q->x - p->x) * t, p->y + (q->y - p->y) * t, p->z + (q->z - p->z) * t);
        }
        double x = vm.numArg(a[0], "lerp"), y = vm.numArg(a[1], "lerp"), t = vm.numArg(a[2], "lerp");
        return Value::num(x + (y - x) * t);
    });
    setGlobal("object", Value::nil());

    // ---- moduł math
    ObjDict* math = module("math");
    auto mf = [this, math](const char* n, double (*f)(double)) {
        math->set(strv(n), Value::obj(alloc<ObjNative>(n, [f, n](VM& vm, int argc, Value* a, const KwArgs*) {
            needArgs(vm, n, argc, 1, 1);
            double r = f(vm.numArg(a[0], n));
            bool toInt = std::strcmp(n, "floor") == 0 || std::strcmp(n, "ceil") == 0 || std::strcmp(n, "trunc") == 0;
            return Value::numf(r, !toInt);       // math.floor/ceil/trunc → int, the rest → float
        })));
    };
    mf("sqrt", [](double x) { return x < 0 ? NAN : std::sqrt(x); });
    mf("sin", [](double x) { return std::sin(x); }); mf("cos", [](double x) { return std::cos(x); }); mf("tan", [](double x) { return std::tan(x); });
    mf("asin", [](double x) { return std::asin(x); }); mf("acos", [](double x) { return std::acos(x); }); mf("atan", [](double x) { return std::atan(x); });
    mf("floor", [](double x) { return std::floor(x); }); mf("ceil", [](double x) { return std::ceil(x); }); mf("trunc", [](double x) { return std::trunc(x); });
    mf("exp", [](double x) { return std::exp(x); }); mf("fabs", [](double x) { return std::fabs(x); });
    mf("log10", [](double x) { return std::log10(x); }); mf("log2", [](double x) { return std::log2(x); });
    mf("degrees", [](double x) { return x * 180.0 / M_PI; }); mf("radians", [](double x) { return x * M_PI / 180.0; });
    mf("sinh", [](double x) { return std::sinh(x); }); mf("cosh", [](double x) { return std::cosh(x); }); mf("tanh", [](double x) { return std::tanh(x); });
    math->set(strv("log"), Value::obj(alloc<ObjNative>("log", [](VM& vm, int argc, Value* a, const KwArgs*) {
        double x = vm.numArg(a[0], "log");
        return Value::fnum(argc > 1 ? std::log(x) / std::log(vm.numArg(a[1], "log")) : std::log(x));
    })));
    math->set(strv("atan2"), Value::obj(alloc<ObjNative>("atan2", [](VM& vm, int, Value* a, const KwArgs*) { return Value::fnum(std::atan2(vm.numArg(a[0], "atan2"), vm.numArg(a[1], "atan2"))); })));
    math->set(strv("hypot"), Value::obj(alloc<ObjNative>("hypot", [](VM& vm, int argc, Value* a, const KwArgs*) {
        double s = 0; for (int i = 0; i < argc; i++) { double x = vm.numArg(a[i], "hypot"); s += x * x; } return Value::fnum(std::sqrt(s));
    })));
    math->set(strv("copysign"), Value::obj(alloc<ObjNative>("copysign", [](VM& vm, int, Value* a, const KwArgs*) { return Value::fnum(std::copysign(vm.numArg(a[0], "copysign"), vm.numArg(a[1], "copysign"))); })));
    // isclose(a, b, rel_tol=1e-09, abs_tol=0.0) – same rule as Python
    math->set(strv("isclose"), Value::obj(alloc<ObjNative>("isclose", [](VM& vm, int argc, Value* a, const KwArgs* kw) {
        if (argc != 2) vm.fail("TypeError", "isclose() takes 2 positional arguments");
        double x = vm.numArg(a[0], "isclose"), y = vm.numArg(a[1], "isclose"), rel = 1e-9, abs = 0.0;
        if (kw) for (auto& [k, v] : *kw) {
            if (k->s == "rel_tol") rel = vm.numArg(v, "isclose"); else if (k->s == "abs_tol") abs = vm.numArg(v, "isclose");
            else vm.fail("TypeError", "isclose() got an unexpected keyword argument '" + k->s + "'");
        }
        if (rel < 0 || abs < 0) vm.fail("ValueError", "tolerances must be non-negative");
        if (x == y) return Value::boolean(true);
        if (std::isinf(x) || std::isinf(y)) return Value::boolean(false);
        double d = std::fabs(x - y);
        return Value::boolean(d <= std::fabs(rel * y) || d <= std::fabs(rel * x) || d <= abs);
    })));
    math->set(strv("pi"), Value::fnum(M_PI));
    math->set(strv("tau"), Value::fnum(2 * M_PI));
    math->set(strv("e"), Value::fnum(M_E));
    math->set(strv("inf"), Value::fnum(INFINITY));
    for (const char* n : {"sqrt", "sin", "cos", "tan", "atan2", "floor", "ceil", "pi", "hypot"}) setGlobal(n, *math->find(strv(n)));

    // ---- moduł random
    ObjDict* rnd = module("random");
    auto rf = [this, rnd](const char* n, NativeFn f) { rnd->set(strv(n), Value::obj(alloc<ObjNative>(n, std::move(f)))); };
    rf("random", [](VM& vm, int, Value*, const KwArgs*) { return Value::fnum(std::uniform_real_distribution<double>(0, 1)(vm.rng)); });
    rf("uniform", [](VM& vm, int, Value* a, const KwArgs*) { double x = vm.numArg(a[0], "uniform"), y = vm.numArg(a[1], "uniform"); return Value::fnum(x + (y - x) * std::uniform_real_distribution<double>(0, 1)(vm.rng)); });
    rf("randint", [](VM& vm, int, Value* a, const KwArgs*) {
        int64_t x = vm.intArg(a[0], "randint"), y = vm.intArg(a[1], "randint");
        if (y < x) vm.error("randint(a, b): b < a");
        return Value::num((double)std::uniform_int_distribution<int64_t>(x, y)(vm.rng));
    });
    rf("randrange", [](VM& vm, int argc, Value* a, const KwArgs*) {
        int64_t x = argc > 1 ? vm.intArg(a[0], "randrange") : 0, y = vm.intArg(a[argc > 1 ? 1 : 0], "randrange");
        if (y <= x) vm.error("randrange(): empty range");
        return Value::num((double)std::uniform_int_distribution<int64_t>(x, y - 1)(vm.rng));
    });
    rf("choice", [](VM& vm, int, Value* a, const KwArgs*) {
        auto v = toVec(vm, a[0]);
        if (v.empty()) vm.error("choice() from an empty list");
        return v[std::uniform_int_distribution<size_t>(0, v.size() - 1)(vm.rng)];
    });
    rf("shuffle", [](VM& vm, int, Value* a, const KwArgs*) { auto* l = asList(vm, a[0], "shuffle"); std::shuffle(l->v.begin(), l->v.end(), vm.rng); return Value::nil(); });
    rf("seed", [](VM& vm, int argc, Value* a, const KwArgs*) { vm.rng.seed(argc > 0 ? (uint64_t)vm.intArg(a[0], "seed") : 12345); return Value::nil(); });
    rf("gauss", [](VM& vm, int, Value* a, const KwArgs*) { return Value::fnum(std::normal_distribution<double>(vm.numArg(a[0], "gauss"), vm.numArg(a[1], "gauss"))(vm.rng)); });
    for (const char* n : {"random", "randint", "uniform", "choice"}) setGlobal(n, *rnd->find(strv(n)));

    // ---- moduł time (czas gry ustawia silnik przez globalną __time)
    ObjDict* tm = module("time");
    tm->set(strv("time"), Value::obj(alloc<ObjNative>("time", [](VM& vm, int, Value*, const KwArgs*) { Value v = vm.global("__time"); return Value::fnum(v.isNum() ? v.n : 0.0); })));
    tm->set(strv("perf_counter"), *tm->find(strv("time")));

    // ---- descriptors: staticmethod, classmethod, property (with .setter)
    def("staticmethod", [](VM& vm, int argc, Value* a, const KwArgs*) { if (argc != 1) vm.fail("TypeError", "staticmethod() takes 1 argument"); return Value::obj(vm.alloc<ObjDesc>(ObjDesc::Static, a[0])); });
    def("classmethod", [](VM& vm, int argc, Value* a, const KwArgs*) { if (argc != 1) vm.fail("TypeError", "classmethod() takes 1 argument"); return Value::obj(vm.alloc<ObjDesc>(ObjDesc::ClassMethod, a[0])); });
    def("property", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc < 1 || argc > 2) vm.fail("TypeError", "property() takes 1 or 2 arguments");
        auto* d = vm.alloc<ObjDesc>(ObjDesc::Property, a[0]);
        if (argc > 1) d->setter = a[1];
        return Value::obj(d);
    });
    def("issubclass", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 2 || !a[0].isObj() || a[0].o->type != OT::Class) vm.fail("TypeError", "issubclass() arg 1 must be a class");
        auto test = [&](Value k) { return k.isObj() && k.o->type == OT::Class && ((ObjClass*)a[0].o)->isSubclassOf((ObjClass*)k.o); };
        if (a[1].isObj() && a[1].o->type == OT::List) { for (auto& k : ((ObjList*)a[1].o)->v) if (test(k)) return Value::boolean(true); return Value::boolean(false); }
        return Value::boolean(test(a[1]));
    });

    // ---- bytes(): bytes(), bytes(n), bytes(str, encoding), bytes([ints]), bytes(bytes)
    def("bytes", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc == 0) return vm.bytes("");
        if (a[0].isObj() && a[0].o->type == OT::Bytes) return a[0];
        if (a[0].isObj() && a[0].o->type == OT::Str) {
            if (argc < 2) vm.fail("TypeError", "string argument without an encoding");
            bool found = false;
            Value r = vm.invokeBuiltinMethod(a[0], vm.str("encode"), 1, a + 1, nullptr, found);
            return r;
        }
        if (a[0].isNum()) {
            int64_t n = vm.intArg(a[0], "bytes");
            if (n < 0) vm.fail("ValueError", "negative count");
            if ((uint64_t)n > vm.limits.maxString) vm.error("bytes object too large");
            return vm.bytes(std::string((size_t)n, '\0'));
        }
        std::string out;
        for (auto& x : toVec(vm, a[0])) {
            int64_t b = vm.intArg(x, "bytes");
            if (b < 0 || b > 255) vm.fail("ValueError", "bytes must be in range(0, 256)");
            out += (char)b;
        }
        return vm.bytes(out);
    });

    // ---- helpers used by `match` patterns (generated code; names start with __)
    def("__match_seq", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (!a[0].isObj() || a[0].o->type != OT::List) return Value::boolean(false);     // list/tuple only (not str/bytes)
        int64_t n = (int64_t)((ObjList*)a[0].o)->v.size(), want = vm.intArg(a[1], "match");
        return Value::boolean(vm.truthy(a[2]) ? n >= want : n == want);
    });
    def("__match_map", [](VM& vm, int, Value* a, const KwArgs*) { return Value::boolean(a[0].isObj() && a[0].o->type == OT::Dict && !((ObjDict*)a[0].o)->isSet); });
    def("__match_is", [](VM& vm, int, Value* a, const KwArgs*) { return Value::boolean(a[0].t == a[1].t && (a[0].isNil() || (a[0].isBool() && a[0].b == a[1].b))); });
    def("__match_arg", [](VM& vm, int, Value* a, const KwArgs*) {
        if (!a[0].isObj() || a[0].o->type != OT::Class) vm.fail("TypeError", "match: class pattern needs a class");
        Value* ma = ((ObjClass*)a[0].o)->lookup(vm.str("__match_args__"));
        int64_t i = vm.intArg(a[1], "match");
        if (!ma || !ma->isObj() || ma->o->type != OT::List || i >= (int64_t)((ObjList*)ma->o)->v.size())
            vm.fail("TypeError", ((ObjClass*)a[0].o)->name->s + "() accepts " + std::to_string(ma && ma->isObj() && ma->o->type == OT::List ? ((ObjList*)ma->o)->v.size() : 0) + " positional sub-patterns (set __match_args__)");
        return ((ObjList*)ma->o)->v[(size_t)i];
    });

    // ---- iterators: iter(x), next(it[, default])
    def("iter", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 1) vm.fail("TypeError", "iter() takes 1 argument");
        if (a[0].isObj() && a[0].o->type == OT::Iter) return a[0];
        return vm.iterate(a[0]);
    });
    def("next", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc < 1 || argc > 2) vm.fail("TypeError", "next() takes 1 or 2 arguments");
        Value x;
        bool has;
        if (a[0].isObj() && a[0].o->type == OT::Gen) has = vm.resumeGen((ObjGen*)a[0].o, x);
        else if (a[0].isObj() && a[0].o->type == OT::Iter) has = vm.iterNext((ObjIter*)a[0].o, x);
        else if (a[0].isObj() && a[0].o->type == OT::Lazy) { ObjIter tmp(a[0]); has = vm.iterNext(&tmp, x); }
        else if (a[0].isObj() && a[0].o->type == OT::Inst) { bool done = false; x = vm.instanceOp(a[0], "__next__", Value::nil(), done); if (!done) vm.fail("TypeError", "object is not an iterator"); return x; }
        else vm.fail("TypeError", std::string("'") + vm.typeName(a[0]) + "' object is not an iterator");
        if (has) return x;
        if (argc > 1) return a[1];
        vm.fail("StopIteration", "");
    });

    // ---- Vec3: natywny wektor (Vec3(), Vec3(x, y, z), Vec3((x, y, z)), Vec3(inny))
    def("Vec3", [](VM& vm, int argc, Value* a, const KwArgs* kw) {
        double c[3] = {0, 0, 0};
        if (argc == 1 && a[0].isObj() && a[0].o->type == OT::Vec) { auto* w = (ObjVec*)a[0].o; return vm.vec(w->x, w->y, w->z); }
        if (argc == 1 && a[0].isObj() && a[0].o->type == OT::List) {
            auto& l = ((ObjList*)a[0].o)->v;
            if (l.size() != 3) vm.fail("ValueError", "Vec3((x, y, z)): exactly 3 numbers required");
            for (int i = 0; i < 3; i++) c[i] = vm.numArg(l[i], "Vec3");
        } else {
            if (argc > 3) vm.fail("TypeError", "Vec3(x, y, z): too many arguments");
            for (int i = 0; i < argc; i++) c[i] = vm.numArg(a[i], "Vec3");
        }
        if (kw) for (auto& [k, v] : *kw) {
            if (k->s == "x") c[0] = vm.numArg(v, "Vec3"); else if (k->s == "y") c[1] = vm.numArg(v, "Vec3"); else if (k->s == "z") c[2] = vm.numArg(v, "Vec3");
            else vm.fail("TypeError", "Vec3() got an unexpected keyword argument '" + k->s + "'");
        }
        return vm.vec(c[0], c[1], c[2]);
    });

    installJson();

    // ---- część języka napisana w VX: klasy błędów i zdarzenia
    run(LANG_PRELUDE, "vx");
    for (const char* n : {"Error", "ValueError", "TypeError", "KeyError", "IndexError", "RuntimeError", "ZeroDivisionError",
                          "StopIteration", "AttributeError", "NotImplementedError", "AssertionError", "ImportError", "NameError", "OSError", "FileNotFoundError", "OverflowError", "GeneratorExit"}) {
        Value c = global(n);
        if (c.isObj() && c.o->type == OT::Class) errClasses[n] = (ObjClass*)c.o;
    }
    notImplemented = global("NotImplemented");
}

}  // namespace vx
