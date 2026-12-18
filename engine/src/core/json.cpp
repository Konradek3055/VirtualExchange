#include "json.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>

namespace vxe {

static void escape(std::string& out, const std::string& s) {
    out += '"';
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); out += b; }
                else out += (char)c;
        }
    }
    out += '"';
}

void Json::dumpTo(std::string& out, int indent, int depth) const {
    auto nl = [&](int d) { if (indent >= 0) { out += '\n'; out.append((size_t)(indent * d), ' '); } };
    switch (t) {
        case Null: out += "null"; break;
        case Bool: out += b_ ? "true" : "false"; break;
        case Num: {
            if (!std::isfinite(n_)) { out += "0"; break; }
            char b[40];
            if (n_ == std::floor(n_) && std::fabs(n_) < 1e15) snprintf(b, sizeof b, "%lld", (long long)n_);
            else {
                snprintf(b, sizeof b, "%.6g", n_);
                if (std::strtod(b, nullptr) != n_) snprintf(b, sizeof b, "%.17g", n_);
            }
            out += b;
            break;
        }
        case Str: escape(out, s_); break;
        case Arr: {
            out += '[';
            // krótkie tablice liczb w jednej linii (pozycje, kolory)
            bool flat = a_.size() <= 4;
            for (auto& x : a_) if (x.t == Arr || x.t == Obj) flat = false;
            for (size_t i = 0; i < a_.size(); i++) {
                if (i) out += flat || indent < 0 ? (indent < 0 ? "," : ", ") : ",";
                if (!flat) nl(depth + 1);
                a_[i].dumpTo(out, indent, depth + 1);
            }
            if (!flat && !a_.empty()) nl(depth);
            out += ']';
            break;
        }
        case Obj: {
            out += '{';
            for (size_t i = 0; i < o_.size(); i++) {
                if (i) out += ',';
                nl(depth + 1);
                escape(out, o_[i].first);
                out += indent >= 0 ? ": " : ":";
                o_[i].second.dumpTo(out, indent, depth + 1);
            }
            if (!o_.empty()) nl(depth);
            out += '}';
            break;
        }
    }
}

std::string Json::dump(int indent) const {
    std::string out;
    dumpTo(out, indent, 0);
    return out;
}

namespace {

struct P {
    const std::string& s;
    size_t i = 0;
    int depth = 0;
    [[noreturn]] void fail(const char* m) {
        int line = 1;
        for (size_t k = 0; k < i && k < s.size(); k++) if (s[k] == '\n') line++;
        throw std::runtime_error(std::string("JSON: ") + m + " (linia " + std::to_string(line) + ")");
    }
    void ws() { while (i < s.size() && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++; }
    Json value() {
        ws();
        if (i >= s.size()) fail("nieoczekiwany koniec");
        if (++depth > 200) fail("za głęboko zagnieżdżone");
        Json r;
        char c = s[i];
        if (c == '{') {
            i++;
            r = Json::object();
            ws();
            if (i < s.size() && s[i] == '}') { i++; depth--; return r; }
            while (true) {
                ws();
                if (i >= s.size() || s[i] != '"') fail("oczekiwano klucza");
                std::string k = string();
                ws();
                if (i >= s.size() || s[i] != ':') fail("oczekiwano ':'");
                i++;
                r.set(k, value());
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == '}') { i++; break; }
                fail("oczekiwano ',' albo '}'");
            }
        } else if (c == '[') {
            i++;
            r = Json::array();
            ws();
            if (i < s.size() && s[i] == ']') { i++; depth--; return r; }
            while (true) {
                r.push(value());
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == ']') { i++; break; }
                fail("oczekiwano ',' albo ']'");
            }
        } else if (c == '"') r = Json(string());
        else if (s.compare(i, 4, "true") == 0) { i += 4; r = Json(true); }
        else if (s.compare(i, 5, "false") == 0) { i += 5; r = Json(false); }
        else if (s.compare(i, 4, "null") == 0) { i += 4; }
        else if (c == '-' || (c >= '0' && c <= '9')) {
            const char* st = s.c_str() + i;
            char* end;
            double d = std::strtod(st, &end);
            if (end == st) fail("zła liczba");
            i += end - st;
            r = Json(d);
        } else fail("nieoczekiwany znak");
        depth--;
        return r;
    }
    std::string string() {
        i++;
        std::string out;
        while (true) {
            if (i >= s.size()) fail("niezamknięty napis");
            char c = s[i++];
            if (c == '"') break;
            if (c != '\\') { out += c; continue; }
            if (i >= s.size()) fail("zły znak ucieczki");
            char e = s[i++];
            switch (e) {
                case 'n': out += '\n'; break;
                case 't': out += '\t'; break;
                case 'r': out += '\r'; break;
                case 'b': out += '\b'; break;
                case 'f': out += '\f'; break;
                case 'u': {
                    if (i + 4 > s.size()) fail("zły \\u");
                    unsigned cp = (unsigned)std::strtoul(s.substr(i, 4).c_str(), nullptr, 16);
                    i += 4;
                    if (cp >= 0xD800 && cp <= 0xDBFF && i + 6 <= s.size() && s[i] == '\\' && s[i + 1] == 'u') {
                        unsigned lo = (unsigned)std::strtoul(s.substr(i + 2, 4).c_str(), nullptr, 16);
                        i += 6;
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                    }
                    if (cp < 0x80) out += (char)cp;
                    else if (cp < 0x800) { out += (char)(0xC0 | (cp >> 6)); out += (char)(0x80 | (cp & 0x3F)); }
                    else if (cp < 0x10000) { out += (char)(0xE0 | (cp >> 12)); out += (char)(0x80 | ((cp >> 6) & 0x3F)); out += (char)(0x80 | (cp & 0x3F)); }
                    else { out += (char)(0xF0 | (cp >> 18)); out += (char)(0x80 | ((cp >> 12) & 0x3F)); out += (char)(0x80 | ((cp >> 6) & 0x3F)); out += (char)(0x80 | (cp & 0x3F)); }
                    break;
                }
                default: out += e;
            }
        }
        return out;
    }
};

}  // namespace

Json Json::parse(const std::string& text) {
    P p{text};
    Json r = p.value();
    p.ws();
    if (p.i != text.size()) p.fail("nadmiarowe znaki po końcu");
    return r;
}

}  // namespace vxe
