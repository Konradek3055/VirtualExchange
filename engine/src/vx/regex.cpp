// Regular expressions for the VX `re` module.
//
// Patterns are compiled to a small instruction program and executed by a backtracking VM with an explicit stack
// (no C++ recursion → no stack overflow on long inputs). Every step is charged to the VM budget, so catastrophic
// patterns hit the instruction limit instead of freezing the engine. Works on Unicode code points, so positions
// match Python's str indices.
//
// Supported: literals, ., [...] / [^...] with ranges and \d \w \s, \d \D \w \W \s \S \b \B \A \Z, ^ $, groups
// (capturing, (?:...), (?P<name>...)), backreferences \1 and (?P=name), alternation |, * + ? {m} {m,} {m,n} and the
// lazy forms, lookahead (?=...) (?!...), flags IGNORECASE / MULTILINE / DOTALL (also inline (?i) (?m) (?s)).
#include <algorithm>
#include <map>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

#include "unicode.h"
#include "vx.h"

namespace vx {

namespace {

enum Op : uint8_t { CHAR, ANY, ANYNL, CLASS, SPLIT, JMP, SAVE, MATCH, BOL, EOL, BOS, EOS, WORDB, NWORDB, SETPOS, PROGRESS, BACKREF, LOOK, LOOKEND };

struct Range { uint32_t lo, hi; };
struct CharClass {
    std::vector<Range> ranges;
    bool negate = false;
    bool digit = false, word = false, space = false, ndigit = false, nword = false, nspace = false;
};

struct Inst {
    Op op;
    uint32_t a = 0;     // char / class index / target / slot
    uint32_t b = 0;     // second target (SPLIT) / lookahead: negate flag
    uint32_t c = 0;     // LOOK: end of the sub-program
};

constexpr int IGNORECASE = 2, MULTILINE = 8, DOTALL = 16;

struct Program {
    std::vector<Inst> code;
    std::vector<CharClass> classes;
    int groups = 0;                         // capturing groups (without group 0)
    int registers = 0;                      // loop position registers
    std::map<std::string, int> names;
    int flags = 0;
};

bool isWord(uint32_t c) { return c == '_' || uni::isDigit(c) || uni::isAlpha(c); }

// ---------------------------------------------------------------- compiler
struct Compiler {
    VM& vm;
    const std::vector<uint32_t>& p;
    size_t i = 0;
    Program& prog;
    int depth = 0;

    [[noreturn]] void bad(const std::string& m) { vm.fail("ValueError", "re: " + m + " at position " + std::to_string(i)); }
    bool more() const { return i < p.size(); }
    uint32_t peek() const { return p[i]; }

    // a fragment is a piece of code; we build code directly into vectors and splice
    using Code = std::vector<Inst>;

    void shift(Code& c, uint32_t by) {
        for (auto& in : c) {
            if (in.op == SPLIT) { in.a += by; in.b += by; }
            else if (in.op == JMP) in.a += by;
            else if (in.op == LOOK) in.c += by;
            else if (in.op == PROGRESS) in.b += by;
        }
    }
    void append(Code& dst, Code src) {
        shift(src, (uint32_t)dst.size());
        dst.insert(dst.end(), src.begin(), src.end());
        if (dst.size() > 50000) bad("pattern too large");
    }

    Code alternation() {
        Code left = sequence();
        if (!more() || peek() != '|') return left;
        i++;
        Code right = alternation();
        // SPLIT L1, L2 ; L1: left ; JMP end ; L2: right
        Code out;
        out.push_back({SPLIT, 1, (uint32_t)(left.size() + 2)});
        append(out, left);
        out.push_back({JMP, (uint32_t)(1 + left.size() + 1 + right.size())});
        append(out, right);
        return out;
    }

    Code sequence() {
        Code out;
        while (more() && peek() != '|' && peek() != ')') {
            Code atom;
            bool canBeEmpty = false;
            if (!parseAtom(atom, canBeEmpty)) continue;
            quantifier(atom, canBeEmpty);
            append(out, atom);
        }
        return out;
    }

    uint32_t parseInt() {
        uint32_t v = 0; bool any = false;
        while (more() && peek() >= '0' && peek() <= '9') { v = v * 10 + (peek() - '0'); i++; any = true; if (v > 10000) bad("repeat count too large"); }
        if (!any) bad("expected a number");
        return v;
    }

    void quantifier(Code& atom, bool canBeEmpty) {
        if (!more()) return;
        uint32_t c = peek();
        uint32_t mn, mx;      // mx = UINT32_MAX → unbounded
        if (c == '*') { mn = 0; mx = UINT32_MAX; i++; }
        else if (c == '+') { mn = 1; mx = UINT32_MAX; i++; }
        else if (c == '?') { mn = 0; mx = 1; i++; }
        else if (c == '{') {
            size_t save = i;
            i++;
            if (!more() || !(peek() >= '0' && peek() <= '9')) { i = save; return; }   // literal {
            mn = parseInt();
            mx = mn;
            if (more() && peek() == ',') { i++; mx = (more() && peek() >= '0' && peek() <= '9') ? parseInt() : UINT32_MAX; }
            if (!more() || peek() != '}') bad("unterminated {m,n}");
            i++;
            if (mx < mn) bad("min repeat greater than max repeat");
        } else return;
        bool lazy = false;
        if (more() && peek() == '?') { lazy = true; i++; }
        if (more() && (peek() == '*' || peek() == '+' || peek() == '?')) bad("multiple repeat");
        Code out;
        for (uint32_t k = 0; k < mn; k++) append(out, atom);
        if (mx == UINT32_MAX) {
            // L: SPLIT body, end ; body: SETPOS r ; atom ; PROGRESS r ; JMP L ; end
            uint32_t reg = (uint32_t)prog.registers++;
            Code loop;
            Code body;
            body.push_back({SETPOS, reg});
            append(body, atom);
            uint32_t total = (uint32_t)(1 + body.size() + (canBeEmpty ? 1 : 0) + 1);
            if (canBeEmpty) body.push_back({PROGRESS, reg, total - 1});     // b: loop exit, shifted by +1 on append
            loop.push_back(lazy ? Inst{SPLIT, total, 1} : Inst{SPLIT, 1, total});
            append(loop, body);
            loop.push_back({JMP, 0});
            append(out, loop);
        } else {
            for (uint32_t k = mn; k < mx; k++) {
                // SPLIT atom, end (nested optional copies)
                Code opt;
                uint32_t total = (uint32_t)(1 + atom.size());
                opt.push_back(lazy ? Inst{SPLIT, total, 1} : Inst{SPLIT, 1, total});
                append(opt, atom);
                append(out, opt);
            }
        }
        atom = std::move(out);
    }

    void classEscape(CharClass& cc, uint32_t e) {
        switch (e) {
            case 'd': cc.digit = true; break; case 'D': cc.ndigit = true; break;
            case 'w': cc.word = true; break; case 'W': cc.nword = true; break;
            case 's': cc.space = true; break; case 'S': cc.nspace = true; break;
            default: { uint32_t ch = escapeChar(e); cc.ranges.push_back({ch, ch}); }
        }
    }

    uint32_t escapeChar(uint32_t e) {
        switch (e) {
            case 'n': return '\n'; case 't': return '\t'; case 'r': return '\r'; case 'f': return '\f'; case 'v': return '\v'; case '0': return 0;
            case 'x': case 'u': {
                int len = e == 'x' ? 2 : 4;
                uint32_t v = 0;
                for (int k = 0; k < len; k++) {
                    if (!more()) bad("bad escape");
                    uint32_t h = p[i++];
                    int d = h >= '0' && h <= '9' ? h - '0' : h >= 'a' && h <= 'f' ? h - 'a' + 10 : h >= 'A' && h <= 'F' ? h - 'A' + 10 : -1;
                    if (d < 0) bad("bad escape");
                    v = v * 16 + d;
                }
                return v;
            }
            default:
                if ((e >= 'a' && e <= 'z') || (e >= 'A' && e <= 'Z')) bad(std::string("bad escape \\") + (char)e);
                return e;
        }
    }

    void parseClass(Code& out) {
        CharClass cc;
        if (more() && peek() == '^') { cc.negate = true; i++; }
        bool first = true;
        while (true) {
            if (!more()) bad("unterminated character set");
            uint32_t c = p[i++];
            if (c == ']' && !first) break;
            first = false;
            uint32_t lo;
            if (c == '\\') {
                if (!more()) bad("bad escape");
                uint32_t e = p[i++];
                if (e == 'd' || e == 'D' || e == 'w' || e == 'W' || e == 's' || e == 'S') { classEscape(cc, e); continue; }
                lo = escapeChar(e);
            } else lo = c;
            uint32_t hi = lo;
            if (more() && peek() == '-' && i + 1 < p.size() && p[i + 1] != ']') {
                i++;
                uint32_t c2 = p[i++];
                if (c2 == '\\') { if (!more()) bad("bad escape"); c2 = escapeChar(p[i++]); }
                hi = c2;
                if (hi < lo) bad("bad character range");
            }
            cc.ranges.push_back({lo, hi});
        }
        if (prog.classes.size() > 10000) bad("pattern too large");
        prog.classes.push_back(cc);
        out.push_back({CLASS, (uint32_t)prog.classes.size() - 1});
    }

    bool parseAtom(Code& out, bool& canBeEmpty) {
        uint32_t c = p[i++];
        canBeEmpty = false;
        switch (c) {
            case '.': out.push_back({(prog.flags & DOTALL) ? ANY : ANYNL}); return true;
            case '^': out.push_back({BOL}); canBeEmpty = true; return true;
            case '$': out.push_back({EOL}); canBeEmpty = true; return true;
            case '[': parseClass(out); return true;
            case '*': case '+': case '?': bad("nothing to repeat");
            case '(': {
                if (++depth > 100) bad("too deeply nested");
                int capture = -1;
                bool look = false, lookNeg = false;
                if (more() && peek() == '?') {
                    i++;
                    if (!more()) bad("bad group");
                    uint32_t k = p[i++];
                    if (k == ':') {}
                    else if (k == '=' || k == '!') { look = true; lookNeg = k == '!'; }
                    else if (k == 'P' && more() && peek() == '<') {
                        i++;
                        std::string nm;
                        while (more() && peek() != '>') { uni::encode(nm, p[i++]); }
                        if (!more()) bad("unterminated group name");
                        i++;
                        capture = ++prog.groups;
                        prog.names[nm] = capture;
                    } else if (k == 'P' && more() && peek() == '=') {
                        i++;
                        std::string nm;
                        while (more() && peek() != ')') { uni::encode(nm, p[i++]); }
                        if (!more()) bad("unterminated group reference");
                        i++;
                        auto it = prog.names.find(nm);
                        if (it == prog.names.end()) bad("unknown group name '" + nm + "'");
                        out.push_back({BACKREF, (uint32_t)it->second});
                        depth--;
                        canBeEmpty = true;
                        return true;
                    } else if (k == 'i' || k == 'm' || k == 's') {     // inline flags (?ims)
                        i--;
                        while (more() && peek() != ')') {
                            uint32_t f = p[i++];
                            if (f == 'i') prog.flags |= IGNORECASE; else if (f == 'm') prog.flags |= MULTILINE; else if (f == 's') prog.flags |= DOTALL;
                            else bad("unknown flag");
                        }
                        if (!more()) bad("missing )");
                        i++;
                        depth--;
                        return false;
                    } else bad("unknown extension");
                } else capture = ++prog.groups;
                Code inner = alternation();
                if (!more() || peek() != ')') bad("missing ), unterminated subpattern");
                i++;
                depth--;
                if (look) {
                    // LOOK (negate, end) ; inner ; LOOKEND
                    Code l;
                    l.push_back({LOOK, 0, (uint32_t)lookNeg, (uint32_t)(1 + inner.size() + 1)});
                    append(l, inner);
                    l.push_back({LOOKEND});
                    out = std::move(l);
                    canBeEmpty = true;
                    return true;
                }
                if (capture >= 0) {
                    out.push_back({SAVE, (uint32_t)capture * 2});
                    append(out, inner);
                    out.push_back({SAVE, (uint32_t)capture * 2 + 1});
                } else out = std::move(inner);
                canBeEmpty = true;      // conservative: a group may match empty
                return true;
            }
            case '\\': {
                if (!more()) bad("bad escape (end of pattern)");
                uint32_t e = p[i++];
                if (e >= '1' && e <= '9') {
                    uint32_t n = e - '0';
                    while (more() && peek() >= '0' && peek() <= '9' && n < 10) n = n * 10 + (p[i++] - '0');
                    if ((int)n > prog.groups) bad("invalid group reference " + std::to_string(n));
                    out.push_back({BACKREF, n});
                    canBeEmpty = true;
                    return true;
                }
                switch (e) {
                    case 'b': out.push_back({WORDB}); canBeEmpty = true; return true;
                    case 'B': out.push_back({NWORDB}); canBeEmpty = true; return true;
                    case 'A': out.push_back({BOS}); canBeEmpty = true; return true;
                    case 'Z': out.push_back({EOS}); canBeEmpty = true; return true;
                    case 'd': case 'D': case 'w': case 'W': case 's': case 'S': {
                        CharClass cc; classEscape(cc, e);
                        prog.classes.push_back(cc);
                        out.push_back({CLASS, (uint32_t)prog.classes.size() - 1});
                        return true;
                    }
                    default: out.push_back({CHAR, escapeChar(e)}); return true;
                }
            }
            default: out.push_back({CHAR, c}); return true;
        }
    }
};

std::shared_ptr<Program> compileRegex(VM& vm, const std::string& pattern, int flags) {
    auto prog = std::make_shared<Program>();
    prog->flags = flags;
    auto cps = uni::decode(pattern);
    Compiler c{vm, cps, 0, *prog};
    Compiler::Code code = c.alternation();
    if (c.more()) c.bad(c.peek() == ')' ? "unbalanced parenthesis" : "unexpected character");
    // group 0 wraps the whole pattern
    prog->code.push_back({SAVE, 0});
    c.append(prog->code, code);
    prog->code.push_back({SAVE, 1});
    prog->code.push_back({MATCH});
    return prog;
}

// ---------------------------------------------------------------- matcher
bool classMatch(const CharClass& cc, uint32_t ch, bool icase) {
    auto test = [&](uint32_t c) {
        for (auto& r : cc.ranges) if (c >= r.lo && c <= r.hi) return true;
        if (cc.digit && uni::isDigit(c)) return true;
        if (cc.ndigit && !uni::isDigit(c)) return true;
        if (cc.word && isWord(c)) return true;
        if (cc.nword && !isWord(c)) return true;
        if (cc.space && uni::isSpace(c)) return true;
        if (cc.nspace && !uni::isSpace(c)) return true;
        return false;
    };
    bool m = test(ch) || (icase && (test(uni::toLower(ch)) || test(uni::toUpper(ch))));
    return m != cc.negate;
}

struct Matcher {
    VM& vm;
    const Program& prog;
    const std::vector<uint32_t>& s;
    size_t endpos;
    std::vector<int64_t> caps, regs;
    bool requireEnd = false;        // fullmatch: MATCH only at endpos (otherwise backtrack)
    int64_t steps = 0;

    // Backtracking with an explicit stack. Entry kinds: 0 = branch (pc, sp), 1 = restore capture, 2 = restore register,
    // 3 = lookahead barrier.
    struct Entry { uint8_t kind; uint32_t pc; int64_t sp; uint32_t slot; int64_t old; };

    bool run(size_t start, uint32_t pc0, size_t& matchEnd, size_t lookDepth = 0) {
        std::vector<Entry> stack;
        uint32_t pc = pc0;
        int64_t sp = (int64_t)start;
        bool icase = prog.flags & IGNORECASE;
        auto fail = [&]() -> bool {     // pop until a branch; false = no more alternatives
            while (!stack.empty()) {
                Entry e = stack.back();
                stack.pop_back();
                if (e.kind == 1) caps[e.slot] = e.old;
                else if (e.kind == 2) regs[e.slot] = e.old;
                else if (e.kind == 0) { pc = e.pc; sp = e.sp; return true; }
            }
            return false;
        };
        while (true) {
            if ((++steps & 1023) == 0) vm.budget(256);
            if (stack.size() > 4000000) vm.fail("RuntimeError", "re: backtracking stack too large");
            const Inst& in = prog.code[pc];
            bool ok = true;
            switch (in.op) {
                case CHAR:
                    if ((size_t)sp < endpos && (s[sp] == in.a || (icase && uni::toLower(s[sp]) == uni::toLower(in.a)))) { sp++; pc++; } else ok = false;
                    break;
                case ANY: if ((size_t)sp < endpos) { sp++; pc++; } else ok = false; break;
                case ANYNL: if ((size_t)sp < endpos && s[sp] != '\n') { sp++; pc++; } else ok = false; break;
                case CLASS: if ((size_t)sp < endpos && classMatch(prog.classes[in.a], s[sp], icase)) { sp++; pc++; } else ok = false; break;
                case SPLIT: stack.push_back({0, in.b, sp, 0, 0}); pc = in.a; break;
                case JMP: pc = in.a; break;
                case SAVE: stack.push_back({1, 0, 0, in.a, caps[in.a]}); caps[in.a] = sp; pc++; break;
                case SETPOS: stack.push_back({2, 0, 0, in.a, regs[in.a]}); regs[in.a] = sp; pc++; break;
                case PROGRESS: pc = regs[in.a] != sp ? pc + 1 : in.b; break;     // empty iteration: leave the loop (like CPython's sre)
                case BOL: if (sp == 0 || ((prog.flags & MULTILINE) && s[sp - 1] == '\n')) pc++; else ok = false; break;
                case EOL:
                    if ((size_t)sp == s.size() || ((size_t)sp == s.size() - 1 && s[sp] == '\n') || ((prog.flags & MULTILINE) && s[sp] == '\n')) pc++;
                    else ok = false;
                    break;
                case BOS: if (sp == 0) pc++; else ok = false; break;
                case EOS: if ((size_t)sp == s.size()) pc++; else ok = false; break;
                case WORDB: case NWORDB: {
                    bool a = sp > 0 && isWord(s[sp - 1]), b = (size_t)sp < s.size() && isWord(s[sp]);
                    if ((a != b) == (in.op == WORDB)) pc++; else ok = false;
                    break;
                }
                case BACKREF: {
                    int64_t gs = caps[in.a * 2], ge = caps[in.a * 2 + 1];
                    if (gs < 0 || ge < 0) { ok = false; break; }
                    int64_t len = ge - gs;
                    if ((size_t)(sp + len) > endpos) { ok = false; break; }
                    for (int64_t k = 0; k < len && ok; k++) {
                        uint32_t x = s[gs + k], y = s[sp + k];
                        if (!(x == y || (icase && uni::toLower(x) == uni::toLower(y)))) ok = false;
                    }
                    if (ok) { sp += len; pc++; }
                    break;
                }
                case LOOK: {
                    if (lookDepth > 20) vm.fail("RuntimeError", "re: lookaheads nested too deeply");
                    auto savedCaps = caps;
                    size_t e = 0;
                    bool found = run((size_t)sp, pc + 1, e, lookDepth + 1);
                    if (in.b) caps = savedCaps;       // negative lookahead does not keep captures
                    if (found != (bool)in.b) pc = in.c; else ok = false;
                    break;
                }
                case LOOKEND: matchEnd = (size_t)sp; return true;
                case MATCH:
                    if (requireEnd && (size_t)sp != endpos) { ok = false; break; }
                    matchEnd = (size_t)sp;
                    return true;
            }
            if (!ok && !fail()) return false;
        }
    }
};

std::shared_ptr<Program> getProgram(VM& vm, const std::string& pattern, int flags) {
    auto& cache = vm.reCache;          // per VM (no global state shared between threads)
    std::string key = std::to_string(flags) + ":" + pattern;
    auto it = cache.find(key);
    if (it != cache.end()) return std::static_pointer_cast<Program>(it->second);
    if (cache.size() > 256) cache.clear();
    auto prog = compileRegex(vm, pattern, flags);
    cache[key] = prog;
    return prog;
}

}  // namespace

void VM::installRegexNatives() {
    // __re_exec(pattern, flags, string, pos, endpos, mode) → [start0, end0, start1, end1, …] or None
    // mode: 0 = match at pos, 1 = search from pos, 2 = fullmatch
    defineNative("__re_exec", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 6) vm.fail("TypeError", "__re_exec: 6 arguments");
        auto prog = getProgram(vm, ((ObjStr*)a[0].o)->s, (int)vm.intArg(a[1], "re"));
        if (!a[2].isObj() || a[2].o->type != OT::Str) vm.fail("TypeError", "re: expected a string");
        auto s = uni::decode(((ObjStr*)a[2].o)->s);
        int64_t pos = std::max<int64_t>(0, std::min<int64_t>(vm.intArg(a[3], "re"), (int64_t)s.size()));
        int64_t endpos = a[4].isNil() ? (int64_t)s.size() : std::max<int64_t>(pos, std::min<int64_t>(vm.intArg(a[4], "re"), (int64_t)s.size()));
        int mode = (int)vm.intArg(a[5], "re");
        Matcher m{vm, *prog, s, (size_t)endpos, {}, {}};
        m.requireEnd = mode == 2;
        for (int64_t st = pos; st <= endpos; st++) {
            m.caps.assign((size_t)(prog->groups + 1) * 2, -1);
            m.regs.assign((size_t)prog->registers, -1);
            size_t end = 0;
            if (m.run((size_t)st, 0, end)) {
                ObjList* out = vm.list();
                vm.roots.push_back(Value::obj(out));
                for (auto c : m.caps) out->v.push_back(Value::num((double)c));
                vm.roots.pop_back();
                return Value::obj(out);
            }
            if (mode != 1) break;
        }
        return Value::nil();
    });
    // __re_info(pattern, flags) → (groups, {name: index})
    defineNative("__re_info", [](VM& vm, int argc, Value* a, const KwArgs*) {
        auto prog = getProgram(vm, ((ObjStr*)a[0].o)->s, (int)vm.intArg(a[1], "re"));
        ObjDict* names = vm.dict();
        vm.roots.push_back(Value::obj(names));
        std::vector<std::pair<int, std::string>> order;      // definition order, like Python
        for (auto& [k, v] : prog->names) order.push_back({v, k});
        std::sort(order.begin(), order.end());
        for (auto& [v, k] : order) names->set(vm.strv(k), Value::num(v));
        ObjList* t = vm.list(); t->tuple = true;
        t->v = {Value::num(prog->groups), Value::obj(names)};
        vm.roots.pop_back();
        return Value::obj(t);
    });
}

}  // namespace vx
