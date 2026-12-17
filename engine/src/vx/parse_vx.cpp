// Lekser i parser składni VX (Python).
#include <cctype>
#include <set>

#include "ast.h"
#include "vx.h"

namespace vx {

enum class TT { Num, Str, FStr, Bytes, Name, Op, Newline, Indent, Dedent, Eof };

struct Tok { TT t; std::string s; int line; double num = 0; bool isFloat = false; };

static bool isIdStart(unsigned char c) { return std::isalpha(c) || c == '_' || c >= 0x80; }
static bool isId(unsigned char c) { return std::isalnum(c) || c == '_' || c >= 0x80; }

class Lexer {
public:
    explicit Lexer(const std::string& s) : src(s) {}

    std::vector<Tok> lex() {
        bool lineStart = true;
        while (i < src.size()) {
            if (lineStart) {
                lineStart = false;
                int col = 0;
                while (i < src.size() && (src[i] == ' ' || src[i] == '\t')) { col += src[i] == '\t' ? 4 : 1; i++; }
                if (i >= src.size()) break;
                if (src[i] == '\n' || src[i] == '#' || src[i] == '\r') {
                    while (i < src.size() && src[i] != '\n') i++;
                    if (i < src.size()) { i++; line++; }
                    lineStart = true;
                    continue;
                }
                if (depth == 0) {
                    if (col > indents.back()) { indents.push_back(col); out.push_back({TT::Indent, "", line}); }
                    while (col < indents.back()) {
                        indents.pop_back();
                        out.push_back({TT::Dedent, "", line});
                        if (col > indents.back()) throw VxError("Inconsistent indentation", line);
                    }
                }
            }
            char c = src[i];
            if (c == '\n') {
                if (depth == 0 && !out.empty() && out.back().t != TT::Newline) out.push_back({TT::Newline, "", line});
                line++; i++;
                if (depth == 0) lineStart = true;
            } else if (c == ' ' || c == '\t' || c == '\r') {
                i++;
            } else if (c == '#') {
                while (i < src.size() && src[i] != '\n') i++;
            } else if (c == '\\' && i + 1 < src.size() && src[i + 1] == '\n') {
                i += 2; line++;
            } else if (std::isdigit((unsigned char)c) || (c == '.' && i + 1 < src.size() && std::isdigit((unsigned char)src[i + 1]))) {
                number();
            } else if (isIdStart((unsigned char)c)) {
                size_t st = i;
                while (i < src.size() && isId((unsigned char)src[i])) i++;
                std::string w = src.substr(st, i - st);
                if ((w == "f" || w == "F") && i < src.size() && (src[i] == '"' || src[i] == '\'')) str(true);
                else if ((w == "b" || w == "B") && i < src.size() && (src[i] == '"' || src[i] == '\'')) str(false, true);
                else out.push_back({TT::Name, w, line});
            } else if (c == '"' || c == '\'') {
                str(false);
            } else {
                op();
            }
        }
        if (!out.empty() && out.back().t != TT::Newline) out.push_back({TT::Newline, "", line});
        while (indents.size() > 1) { indents.pop_back(); out.push_back({TT::Dedent, "", line}); }
        out.push_back({TT::Eof, "", line});
        return out;
    }

private:
    const std::string& src;
    size_t i = 0;
    int line = 1;
    int depth = 0;
    std::vector<int> indents{0};
    std::vector<Tok> out;

    void number() {
        size_t st = i;
        if (src.compare(i, 2, "0x") == 0 || src.compare(i, 2, "0X") == 0) {
            i += 2;
            while (i < src.size() && std::isxdigit((unsigned char)src[i])) i++;
            std::string hex = src.substr(st + 2, i - st - 2);
            if (hex.empty() || hex.size() > 13) throw VxError("Invalid hex literal (1–13 hex digits)", line);
            out.push_back({TT::Num, src.substr(st, i - st), line, (double)std::stoll(hex, nullptr, 16)});
            return;
        }
        if (src[i] == '0' && i + 1 < src.size() && (src[i + 1] == 'b' || src[i + 1] == 'B')) {     // 0b1010 – flagi bitowe
            i += 2;
            std::string bits;
            while (i < src.size() && (src[i] == '0' || src[i] == '1' || src[i] == '_')) { if (src[i] != '_') bits += src[i]; i++; }
            if (bits.empty() || bits.size() > 62) throw VxError("Invalid binary literal", line);
            out.push_back({TT::Num, src.substr(st, i - st), line, (double)std::stoll(bits, nullptr, 2)});
            return;
        }
        while (i < src.size() && (std::isdigit((unsigned char)src[i]) || src[i] == '.' || src[i] == '_')) i++;
        if (i < src.size() && (src[i] == 'e' || src[i] == 'E')) {
            i++;
            if (i < src.size() && (src[i] == '+' || src[i] == '-')) i++;
            while (i < src.size() && std::isdigit((unsigned char)src[i])) i++;
        }
        std::string t;
        for (size_t k = st; k < i; k++) if (src[k] != '_') t += src[k];
        try { out.push_back({TT::Num, t, line, std::stod(t), t.find_first_of(".eE") != std::string::npos}); } catch (...) { throw VxError("Invalid number: " + t, line); }
    }

    void str(bool f, bool isBytes = false) {
        char q = src[i];
        bool triple = src.compare(i, 3, std::string(3, q)) == 0;
        i += triple ? 3 : 1;
        std::string sb;
        int startLine = line;
        while (true) {
            if (i >= src.size()) throw VxError("Unterminated string", startLine);
            char c = src[i];
            if (triple && src.compare(i, 3, std::string(3, q)) == 0) { i += 3; break; }
            if (!triple && c == q) { i++; break; }
            if (!triple && c == '\n') throw VxError("Unterminated string", startLine);
            if (c == '\n') line++;
            if (c == '\\' && i + 1 < src.size()) {
                char n = src[i + 1];
                switch (n) {
                    case 'n': sb += '\n'; break;
                    case 't': sb += '\t'; break;
                    case 'r': sb += '\r'; break;
                    case '0': sb += '\0'; break;
                    case 'x': case 'u': case 'U': {    // \xHH, \uXXXX, \UXXXXXXXX → UTF-8 (in bytes: \xHH is one raw byte)
                        if (isBytes && n != 'x') { sb += '\\'; sb += n; i += 2; continue; }
                        if (isBytes) {
                            int v = 0;
                            for (int k = 0; k < 2; k++) {
                                char h = i + 2 + k < src.size() ? src[i + 2 + k] : 0;
                                int d = h >= '0' && h <= '9' ? h - '0' : h >= 'a' && h <= 'f' ? h - 'a' + 10 : h >= 'A' && h <= 'F' ? h - 'A' + 10 : -1;
                                if (d < 0) throw VxError("Invalid \\x escape", line);
                                v = v * 16 + d;
                            }
                            sb += (char)v;
                            i += 4;
                            continue;
                        }
                        int len = n == 'x' ? 2 : n == 'u' ? 4 : 8;
                        uint32_t cp = 0;
                        for (int k = 0; k < len; k++) {
                            char h = i + 2 + k < src.size() ? src[i + 2 + k] : 0;
                            int d = h >= '0' && h <= '9' ? h - '0' : h >= 'a' && h <= 'f' ? h - 'a' + 10 : h >= 'A' && h <= 'F' ? h - 'A' + 10 : -1;
                            if (d < 0) throw VxError(std::string("Invalid \\") + n + " escape", line);
                            cp = cp * 16 + (uint32_t)d;
                        }
                        if (cp > 0x10FFFF) throw VxError("Invalid Unicode code point", line);
                        if (cp < 0x80) sb += (char)cp;
                        else if (cp < 0x800) { sb += (char)(0xC0 | (cp >> 6)); sb += (char)(0x80 | (cp & 63)); }
                        else if (cp < 0x10000) { sb += (char)(0xE0 | (cp >> 12)); sb += (char)(0x80 | ((cp >> 6) & 63)); sb += (char)(0x80 | (cp & 63)); }
                        else { sb += (char)(0xF0 | (cp >> 18)); sb += (char)(0x80 | ((cp >> 12) & 63)); sb += (char)(0x80 | ((cp >> 6) & 63)); sb += (char)(0x80 | (cp & 63)); }
                        i += 2 + len;
                        continue;
                    }
                    case '\\': sb += '\\'; break;
                    case '\'': sb += '\''; break;
                    case '"': sb += '"'; break;
                    case '\n': line++; break;
                    default: sb += '\\'; sb += n;
                }
                i += 2;
                continue;
            }
            if (isBytes && (unsigned char)c >= 0x80) throw VxError("bytes can only contain ASCII characters (use \\xHH)", line);
            sb += c; i++;
        }
        if (isBytes) {
            out.push_back({TT::Bytes, sb, startLine});
            return;
        }
        out.push_back({f ? TT::FStr : TT::Str, sb, startLine});
    }

    void op() {
        static const char* ops3[] = {"**=", "//=", "...", "<<=", ">>="};
        static const char* ops2[] = {"==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "**", "//", "->", ":=", "<<", ">>", "&=", "|=", "^="};
        for (auto o : ops3) if (src.compare(i, 3, o) == 0) { out.push_back({TT::Op, o, line}); i += 3; return; }
        for (auto o : ops2) if (src.compare(i, 2, o) == 0) { out.push_back({TT::Op, o, line}); i += 2; return; }
        char c = src[i];
        if (std::string("+-*/%<>=()[]{},:.;@&|^~").find(c) == std::string::npos)
            throw VxError(std::string("Unexpected character '") + c + "'", line);
        if (c == '(' || c == '[' || c == '{') depth++;
        if (c == ')' || c == ']' || c == '}') depth = depth > 0 ? depth - 1 : 0;
        out.push_back({TT::Op, std::string(1, c), line});
        i++;
    }
};

static const std::set<std::string> KEYWORDS = {
    "def", "class", "if", "elif", "else", "while", "for", "in", "return", "break", "continue", "pass", "and", "or", "not",
    "is", "None", "True", "False", "assert", "yield", "with", "global", "nonlocal", "import", "from", "as", "lambda", "del", "try", "except",
    "finally", "raise"};

class Parser {
public:
    explicit Parser(std::vector<Tok> t) : toks(std::move(t)) {}

    Block program() {
        Block out;
        while (peek().t != TT::Eof) {
            if (peek().t == TT::Newline) { p++; continue; }
            statements(out);
        }
        return out;
    }

    // Ograniczenie zagnieżdżenia: parser i kompilator są rekurencyjne – bez limitu bardzo głęboki kod przepełniłby stos C++
    int nest = 0;
    struct Nest {
        Parser& p;
        Nest(Parser& pp, int line) : p(pp) { if (++p.nest > 150) throw VxError("Code nested too deeply (limit 150 levels)", line); }
        ~Nest() { p.nest--; }
    };

    EP expr() {
        Nest guard(*this, peek().line);
        if (at("yield")) {           // yield [value] / yield from iterable
            int l = next().line;
            if (accept("from")) { auto e = std::make_unique<Expr>(EK::YieldFrom, l); e->a = expr(); return e; }
            auto e = std::make_unique<Expr>(EK::Yield, l);
            if (!(peek().t == TT::Newline || at(")") || at("]") || at("}") || at(",") || at("=") || peek().t == TT::Eof)) e->a = exprList();
            return e;
        }
        if (at("lambda")) {
            int l = next().line;
            auto e = std::make_unique<Expr>(EK::Lambda, l);
            e->params = params(":");
            expect(":");
            e->a = expr();
            return e;
        }
        return ternary();
    }

private:
    std::vector<Tok> toks;
    size_t p = 0;

    const Tok& peek(int o = 0) { return toks[std::min(p + o, toks.size() - 1)]; }
    const Tok& next() { return toks[p++]; }
    bool at(const char* s) { const Tok& t = peek(); return (t.t == TT::Op || t.t == TT::Name) && t.s == s; }
    bool accept(const char* s) { if (at(s)) { p++; return true; } return false; }
    void expect(const char* s) {
        if (!at(s)) throw VxError(std::string("Expected '") + s + "', got '" + describe(peek()) + "'", peek().line);
        p++;
    }
    static std::string describe(const Tok& t) {
        switch (t.t) {
            case TT::Newline: return "end of line";
            case TT::Indent: return "indent";
            case TT::Dedent: return "end of block";
            case TT::Eof: return "end of file";
            default: return t.s;
        }
    }
    std::string name() {
        const Tok& t = next();
        if (t.t != TT::Name || KEYWORDS.count(t.s)) throw VxError("Expected a name, got '" + describe(t) + "'", t.line);
        return t.s;
    }

    Block block() {
        Nest guard(*this, peek().line);
        expect(":");
        Block out;
        if (peek().t != TT::Newline) {
            out.push_back(simple()); flushPending(out);
            while (accept(";")) { if (peek().t == TT::Newline) break; out.push_back(simple()); flushPending(out); }
            if (peek().t == TT::Newline) p++;
            return out;
        }
        p++;
        if (peek().t != TT::Indent) throw VxError("Expected an indented block", peek().line);
        p++;
        while (peek().t != TT::Dedent && peek().t != TT::Eof) {
            if (peek().t == TT::Newline) { p++; continue; }
            statements(out);
        }
        if (peek().t == TT::Dedent) p++;
        return out;
    }

    void statements(Block& out) {
        const Tok& t = peek();
        if (t.t == TT::Name && (t.s == "def" || t.s == "class" || t.s == "if" || t.s == "while" || t.s == "for" || t.s == "try")) {
            out.push_back(compound());
            return;
        }
        if (t.t == TT::Name && t.s == "with") { withStmt(out); return; }
        if (t.t == TT::Op && t.s == "@") {      // dekoratory: @nazwa / @wyrażenie(...) przed def albo class
            std::vector<EP> decos;
            while (accept("@")) {
                decos.push_back(expr());
                if (peek().t != TT::Newline) throw VxError("Expected a new line after the decorator", peek().line);
                p++;
            }
            if (!(at("def") || at("class"))) throw VxError("A decorator must be followed by def or class", peek().line);
            SP s = compound();
            s->decos = std::move(decos);
            out.push_back(std::move(s));
            return;
        }
        out.push_back(simple()); flushPending(out);
        while (accept(";")) { if (peek().t == TT::Newline) break; out.push_back(simple()); flushPending(out); }
        if (peek().t == TT::Newline) p++;
        else if (peek().t != TT::Eof && peek().t != TT::Dedent) throw VxError("Unexpected '" + describe(peek()) + "'", peek().line);
    }

    // ---- with A as x, B as y: body  →  nested blocks of:
    //   $m = A; $ok = True; x = $m.__enter__()
    //   try: body
    //   except Error as $e: $ok = False; if not $m.__exit__(type($e), $e, None): raise
    //   finally: if $ok: $m.__exit__(None, None, None)
    int withCounter = 0;
    EP nameE(const std::string& n, int l) { auto e = std::make_unique<Expr>(EK::Name, l); e->s = n; return e; }
    EP callMethod(const std::string& obj, const char* m, std::vector<EP> args, int l) {
        auto at = std::make_unique<Expr>(EK::Attr, l); at->a = nameE(obj, l); at->s = m;
        auto c = std::make_unique<Expr>(EK::Call, l); c->a = std::move(at); c->items = std::move(args);
        return c;
    }
    SP assign(EP target, EP value, int l) {
        auto s = std::make_unique<Stmt>(SK::Assign, l);
        s->targets.push_back(std::move(target)); s->v = std::move(value);
        return s;
    }
    void withStmt(Block& out) {
        int l = next().line;     // with
        struct Item { EP mgr; EP target; };
        std::vector<Item> items;
        do {
            Item it; it.mgr = expr();
            if (accept("as")) { it.target = expr(); checkTarget(it.target.get()); }
            items.push_back(std::move(it));
        } while (accept(","));
        Block body = block();
        for (size_t k = items.size(); k-- > 0;) {        // innermost manager wraps the body first
            std::string id = std::to_string(withCounter++);
            std::string m = "__with_m" + id, ok = "__with_ok" + id, ex = "__with_e" + id;
            Block wrapped;
            wrapped.push_back(assign(nameE(m, l), std::move(items[k].mgr), l));
            wrapped.push_back(assign(nameE(ok, l), std::make_unique<Expr>(EK::True, l), l));
            EP enter = callMethod(m, "__enter__", {}, l);
            if (items[k].target) wrapped.push_back(assign(std::move(items[k].target), std::move(enter), l));
            else { auto s = std::make_unique<Stmt>(SK::Expr, l); s->e = std::move(enter); wrapped.push_back(std::move(s)); }
            auto tr = std::make_unique<Stmt>(SK::Try, l);
            tr->body = std::move(body);
            Block handler;
            handler.push_back(assign(nameE(ok, l), std::make_unique<Expr>(EK::False, l), l));
            std::vector<EP> exArgs;
            { auto tc = std::make_unique<Expr>(EK::Call, l); tc->a = nameE("type", l); tc->items.push_back(nameE(ex, l)); exArgs.push_back(std::move(tc)); }
            exArgs.push_back(nameE(ex, l));
            exArgs.push_back(std::make_unique<Expr>(EK::Nil, l));
            auto notExit = std::make_unique<Expr>(EK::Unary, l); notExit->s = "not"; notExit->a = callMethod(m, "__exit__", std::move(exArgs), l);
            auto ifs = std::make_unique<Stmt>(SK::If, l);
            Block re; re.push_back(std::make_unique<Stmt>(SK::Raise, l));
            ifs->conds.emplace_back(std::move(notExit), std::move(re));
            handler.push_back(std::move(ifs));
            tr->conds.emplace_back(nameE("Error", l), std::move(handler));
            tr->names.push_back(ex);
            std::vector<EP> none3;
            for (int z = 0; z < 3; z++) none3.push_back(std::make_unique<Expr>(EK::Nil, l));
            auto fin = std::make_unique<Stmt>(SK::If, l);
            Block exitNormal;
            { auto s = std::make_unique<Stmt>(SK::Expr, l); s->e = callMethod(m, "__exit__", std::move(none3), l); exitNormal.push_back(std::move(s)); }
            fin->conds.emplace_back(nameE(ok, l), std::move(exitNormal));
            tr->fin.push_back(std::move(fin));
            wrapped.push_back(std::move(tr));
            body = std::move(wrapped);
        }
        for (auto& s : body) out.push_back(std::move(s));
    }

    SP compound() {
        const Tok t = next();
        if (t.s == "def") {
            auto s = std::make_unique<Stmt>(SK::Def, t.line);
            s->name = name();
            expect("(");
            s->params = params(")");
            expect(")");
            if (accept("->")) expr();
            s->body = block();
            return s;
        }
        if (t.s == "class") {
            auto s = std::make_unique<Stmt>(SK::Class, t.line);
            s->name = name();
            if (accept("(")) {          // bases (several allowed); keyword arguments such as metaclass= are not supported
                while (!at(")")) {
                    if (peek().t == TT::Name && peek(1).t == TT::Op && peek(1).s == "=") throw VxError("Class keyword arguments (metaclass=…) are not supported", t.line);
                    s->targets.push_back(expr());
                    if (!accept(",")) break;
                }
                expect(")");
            }
            s->body = block();
            return s;
        }
        if (t.s == "if") {
            auto s = std::make_unique<Stmt>(SK::If, t.line);
            EP c = expr();
            s->conds.emplace_back(std::move(c), block());
            while (true) {
                if (accept("elif")) { EP c2 = expr(); s->conds.emplace_back(std::move(c2), block()); continue; }
                if (accept("else")) s->orelse = block();
                break;
            }
            return s;
        }
        if (t.s == "while") {
            auto s = std::make_unique<Stmt>(SK::While, t.line);
            s->e = expr();
            s->body = block();
            if (accept("else")) s->orelse = block();
            return s;
        }
        if (t.s == "for") {
            auto s = std::make_unique<Stmt>(SK::For, t.line);
            s->e = targetList();
            expect("in");
            s->v = exprList();
            s->body = block();
            if (accept("else")) s->orelse = block();
            return s;
        }
        // try
        auto s = std::make_unique<Stmt>(SK::Try, t.line);
        s->body = block();
        while (accept("except")) {
            EP type;
            std::string nm;
            if (!at(":")) { type = expr(); if (accept("as")) nm = name(); }
            Block h = block();
            s->conds.emplace_back(std::move(type), std::move(h));
            s->names.push_back(nm);
        }
        if (accept("else")) {
            if (s->conds.empty()) throw VxError("'else' in try requires at least one except", t.line);
            s->orelse = block();
        }
        if (accept("finally")) s->fin = block();
        if (s->conds.empty() && s->fin.empty()) throw VxError("try requires except or finally", t.line);
        return s;
    }

    std::vector<SP> pending;     // extra statements produced by one line (import a, b)
    void flushPending(Block& out) { for (auto& x : pending) out.push_back(std::move(x)); pending.clear(); }

    SP simple() {
        const Tok t = peek();
        if (t.t == TT::Name) {
            if (t.s == "return") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Return, t.line);
                if (peek().t != TT::Newline && !at(";") && peek().t != TT::Dedent && peek().t != TT::Eof) s->e = exprList();
                return s;
            }
            if (t.s == "break") { p++; return std::make_unique<Stmt>(SK::Break, t.line); }
            if (t.s == "continue") { p++; return std::make_unique<Stmt>(SK::Continue, t.line); }
            if (t.s == "pass") { p++; return std::make_unique<Stmt>(SK::Pass, t.line); }
            if (t.s == "global" || t.s == "nonlocal") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Global, t.line);
                s->op = t.s;
                s->names.push_back(name());
                while (accept(",")) s->names.push_back(name());
                return s;
            }
            if (t.s == "del") { p++; auto s = std::make_unique<Stmt>(SK::Del, t.line); s->e = expr(); return s; }
            if (t.s == "assert") {     // assert cond[, message] → AssertionError
                p++;
                auto s = std::make_unique<Stmt>(SK::Assert, t.line);
                s->e = expr();
                if (accept(",")) s->v = expr();
                return s;
            }
            if (t.s == "raise") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Raise, t.line);
                if (peek().t != TT::Newline) s->e = expr();
                return s;
            }
            if (t.s == "import") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Import, t.line);
                s->name = dotted();
                if (accept("as")) s->alias = name();
                while (accept(",")) {      // import a, b as c → separate import statements
                    auto more = std::make_unique<Stmt>(SK::Import, t.line);
                    more->name = dotted();
                    if (accept("as")) more->alias = name();
                    pending.push_back(std::move(more));
                }
                return s;
            }
            if (t.s == "from") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Import, t.line);
                s->name = dotted();
                expect("import");
                if (accept("*")) s->names.push_back("*");
                else {
                    bool paren = accept("(");
                    // "x as y" is stored as "x\x01y"
                    auto one = [&] { std::string n = name(); if (accept("as")) n += "\x01" + name(); s->names.push_back(n); };
                    one();
                    while (accept(",")) { if (at(")")) break; one(); }
                    if (paren) expect(")");
                }
                return s;
            }
        }
        EP e = exprList();
        if (at("=")) {
            auto s = std::make_unique<Stmt>(SK::Assign, t.line);
            checkTarget(e.get());
            s->targets.push_back(std::move(e));
            while (accept("=")) {
                EP v = exprList();
                if (at("=")) { checkTarget(v.get()); s->targets.push_back(std::move(v)); }
                else s->v = std::move(v);
            }
            return s;
        }
        if (peek().t == TT::Op) {
            static const std::set<std::string> aug = {"+=", "-=", "*=", "/=", "%=", "//=", "**=", "&=", "|=", "^=", "<<=", ">>="};
            if (aug.count(peek().s)) {
                auto s = std::make_unique<Stmt>(SK::Aug, t.line);
                std::string o = next().s;
                s->op = o.substr(0, o.size() - 1);
                checkTarget(e.get());
                s->e = std::move(e);
                s->v = exprList();
                return s;
            }
            if (peek().s == ":") {   // adnotacja typu: x: int = 5
                p++; expr();
                if (accept("=")) {
                    auto s = std::make_unique<Stmt>(SK::Assign, t.line);
                    s->targets.push_back(std::move(e));
                    s->v = exprList();
                    return s;
                }
                return std::make_unique<Stmt>(SK::Pass, t.line);
            }
        }
        auto s = std::make_unique<Stmt>(SK::Expr, t.line);
        s->e = std::move(e);
        return s;
    }

    std::string dotted() { std::string s = name(); while (accept(".")) s += "." + name(); return s; }

    void checkTarget(Expr* e) {
        switch (e->k) {
            case EK::Name: case EK::Index: case EK::Attr: case EK::Slice: return;
            case EK::List: case EK::Tuple: for (auto& x : e->items) checkTarget(x.get()); return;
            default: throw VxError("Cannot assign to this expression", e->line);
        }
    }

    EP targetList() {
        int l = peek().line;
        EP first = postfix();
        if (!at(",")) return first;
        auto t = std::make_unique<Expr>(EK::Tuple, l);
        t->items.push_back(std::move(first));
        while (accept(",")) { if (at("in")) break; t->items.push_back(postfix()); }
        return t;
    }

    std::vector<Param> params(const char* close) {
        std::vector<Param> ps;
        while (!at(close)) {
            int star = accept("**") ? 2 : accept("*") ? 1 : 0;
            if (star == 1 && at(",")) { p++; continue; }     // samo * (dalej tylko nazwane)
            Param pr;
            pr.star = star;
            pr.name = name();
            if (std::string(close) != ":" && accept(":")) ternary();
            if (accept("=")) pr.def = expr();
            ps.push_back(std::move(pr));
            if (!accept(",")) break;
        }
        return ps;
    }

    EP exprList() {
        int l = peek().line;
        EP first = expr();
        if (!at(",")) return first;
        auto t = std::make_unique<Expr>(EK::Tuple, l);
        t->items.push_back(std::move(first));
        while (accept(",")) {
            if (peek().t == TT::Newline || at("=") || at(")") || at(":") || at(";")) break;
            t->items.push_back(expr());
        }
        return t;
    }

    EP ternary() {
        EP a = orE();
        if (at("if")) {
            int l = next().line;
            auto e = std::make_unique<Expr>(EK::Cond, l);
            e->c = orE();
            expect("else");
            e->a = std::move(a);
            e->b = expr();
            return e;
        }
        return a;
    }

    EP orE() {
        EP a = andE();
        while (at("or")) { int l = next().line; auto e = std::make_unique<Expr>(EK::Or, l); e->a = std::move(a); e->b = andE(); a = std::move(e); }
        return a;
    }
    EP andE() {
        EP a = notE();
        while (at("and")) { int l = next().line; auto e = std::make_unique<Expr>(EK::And, l); e->a = std::move(a); e->b = notE(); a = std::move(e); }
        return a;
    }
    EP notE() {
        if (at("not")) { int l = next().line; auto e = std::make_unique<Expr>(EK::Unary, l); e->s = "not"; e->a = notE(); return e; }
        return compare();
    }

    EP compare() {
        int l = peek().line;
        EP first = bitOr();
        std::vector<std::string> ops;
        std::vector<EP> items;
        items.push_back(std::move(first));
        while (true) {
            std::string op;
            const Tok& t = peek();
            if (t.t == TT::Op && (t.s == "<" || t.s == ">" || t.s == "<=" || t.s == ">=" || t.s == "==" || t.s == "!=")) { op = t.s; p++; }
            else if (at("in")) { p++; op = "in"; }
            else if (at("not") && peek(1).s == "in") { p += 2; op = "not in"; }
            else if (at("is")) { p++; op = accept("not") ? "!=" : "=="; }
            else break;
            ops.push_back(op);
            items.push_back(bitOr());
        }
        if (ops.empty()) return std::move(items[0]);
        auto e = std::make_unique<Expr>(EK::Compare, l);
        e->ops = ops;
        e->items = std::move(items);
        return e;
    }

    EP bin(const char* op, EP a, EP b, int l) {
        auto e = std::make_unique<Expr>(EK::Bin, l);
        e->s = op; e->a = std::move(a); e->b = std::move(b);
        return e;
    }

    EP bitOr() {
        EP a = bitXor();
        while (peek().t == TT::Op && peek().s == "|") { Tok t = next(); a = bin("|", std::move(a), bitXor(), t.line); }
        return a;
    }
    EP bitXor() {
        EP a = bitAnd();
        while (peek().t == TT::Op && peek().s == "^") { Tok t = next(); a = bin("^", std::move(a), bitAnd(), t.line); }
        return a;
    }
    EP bitAnd() {
        EP a = shift();
        while (peek().t == TT::Op && peek().s == "&") { Tok t = next(); a = bin("&", std::move(a), shift(), t.line); }
        return a;
    }
    EP shift() {
        EP a = arith();
        while (peek().t == TT::Op && (peek().s == "<<" || peek().s == ">>")) { Tok t = next(); a = bin(t.s.c_str(), std::move(a), arith(), t.line); }
        return a;
    }

    EP arith() {
        EP a = term();
        while (peek().t == TT::Op && (peek().s == "+" || peek().s == "-")) { Tok t = next(); a = bin(t.s.c_str(), std::move(a), term(), t.line); }
        return a;
    }
    EP term() {
        EP a = unary();
        while (peek().t == TT::Op && (peek().s == "*" || peek().s == "/" || peek().s == "//" || peek().s == "%" || peek().s == "@")) {
            Tok t = next();
            a = bin(t.s.c_str(), std::move(a), unary(), t.line);
        }
        return a;
    }
    EP unary() {
        Nest guard(*this, peek().line);
        if (peek().t == TT::Op && (peek().s == "-" || peek().s == "+" || peek().s == "~")) {
            Tok t = next();
            auto e = std::make_unique<Expr>(EK::Unary, t.line);
            e->s = t.s; e->a = unary();
            return e;
        }
        return power();
    }
    EP power() {
        EP a = postfix();
        if (peek().t == TT::Op && peek().s == "**") { Tok t = next(); return bin("**", std::move(a), unary(), t.line); }
        return a;
    }

    EP postfix() {
        EP e = atom();
        while (peek().t == TT::Op) {
            Tok t = peek();
            if (t.s == "(") {
                p++;
                auto c = std::make_unique<Expr>(EK::Call, t.line);
                c->a = std::move(e);
                while (!at(")")) {
                    if (accept("**")) { if (c->starKw) throw VxError("Only one **dict is allowed in a call", t.line); c->starKw = expr(); }
                    else if (accept("*")) { if (c->starArgs) throw VxError("Only one *list is allowed in a call", t.line); c->starArgs = expr(); }
                    else if (peek().t == TT::Name && peek(1).t == TT::Op && peek(1).s == "=") {
                        c->ops.push_back(next().s); p++;
                        c->items2.push_back(expr());
                    } else {
                        if (c->starArgs || c->starKw) throw VxError("Positional argument cannot follow *list / **dict", t.line);
                        EP a = expr();
                        if (at("for")) a = comprehension(std::move(a), t.line, nullptr);
                        c->items.push_back(std::move(a));
                    }
                    if (!accept(",")) break;
                }
                expect(")");
                e = std::move(c);
            } else if (t.s == "[") {
                p++;
                EP lo, hi;
                bool slice = false;
                if (!at(":")) lo = exprList();
                EP step;
                if (accept(":")) { slice = true; if (!at("]") && !at(":")) hi = expr(); if (accept(":") && !at("]")) step = expr(); }
                expect("]");
                auto ix = std::make_unique<Expr>(slice ? EK::Slice : EK::Index, t.line);
                ix->a = std::move(e); ix->b = std::move(lo); ix->c = std::move(hi); ix->starArgs = std::move(step);
                e = std::move(ix);
            } else if (t.s == ".") {
                p++;
                auto at = std::make_unique<Expr>(EK::Attr, t.line);
                at->a = std::move(e);
                at->s = name();
                e = std::move(at);
            } else break;
        }
        return e;
    }

    EP comprehension(EP e, int l, EP key) {
        expect("for");
        auto c = std::make_unique<Expr>(key ? EK::DictComp : EK::ListComp, l);
        c->items.push_back(targetList());   // cel
        expect("in");
        c->b = orE();                        // źródło
        if (accept("if")) c->c = orE();
        c->a = std::move(e);
        if (key) c->items2.push_back(std::move(key));
        return c;
    }

    EP atom() {
        Tok t = next();
        switch (t.t) {
            case TT::Num: { auto e = std::make_unique<Expr>(EK::Num, t.line); e->num = t.num; e->isFloat = t.isFloat; if (t.s.rfind("0x", 0) != 0 && t.s.rfind("0b", 0) != 0) e->s = t.s; return e; }
            case TT::Str: {
                auto e = std::make_unique<Expr>(EK::Str, t.line);
                e->s = t.s;
                while (peek().t == TT::Str) e->s += next().s;
                return e;
            }
            case TT::FStr: return fstring(t.s, t.line);
            case TT::Bytes: {
                auto e = std::make_unique<Expr>(EK::Bytes, t.line);
                e->s = t.s;
                while (peek().t == TT::Bytes) e->s += next().s;
                return e;
            }
            case TT::Name:
                if (t.s == "None") return std::make_unique<Expr>(EK::Nil, t.line);
                if (t.s == "True") return std::make_unique<Expr>(EK::True, t.line);
                if (t.s == "False") return std::make_unique<Expr>(EK::False, t.line);
                if (KEYWORDS.count(t.s)) throw VxError("Unexpected keyword '" + t.s + "'", t.line);
                { auto e = std::make_unique<Expr>(EK::Name, t.line); e->s = t.s; return e; }
            case TT::Op:
                if (t.s == "(") {
                    if (accept(")")) return std::make_unique<Expr>(EK::Tuple, t.line);
                    EP e = expr();
                    if (at("for")) { EP c = comprehension(std::move(e), t.line, nullptr); expect(")"); return c; }
                    if (at(",")) {
                        auto tu = std::make_unique<Expr>(EK::Tuple, t.line);
                        tu->items.push_back(std::move(e));
                        while (accept(",")) { if (at(")")) break; tu->items.push_back(expr()); }
                        expect(")");
                        return tu;
                    }
                    expect(")");
                    return e;
                }
                if (t.s == "[") {
                    auto l = std::make_unique<Expr>(EK::List, t.line);
                    if (accept("]")) return l;
                    EP first = expr();
                    if (at("for")) { EP c = comprehension(std::move(first), t.line, nullptr); expect("]"); return c; }
                    l->items.push_back(std::move(first));
                    while (accept(",")) { if (at("]")) break; l->items.push_back(expr()); }
                    expect("]");
                    return l;
                }
                if (t.s == "{") {
                    auto d = std::make_unique<Expr>(EK::Dict, t.line);
                    if (accept("}")) return d;
                    EP k = expr();
                    if (!at(":")) {     // zbiór {a, b, c} albo {x for x in …}
                        if (at("for")) {
                            EP lc = comprehension(std::move(k), t.line, nullptr);
                            expect("}");
                            auto call = std::make_unique<Expr>(EK::Call, t.line);
                            call->a = std::make_unique<Expr>(EK::Name, t.line); call->a->s = "set";
                            call->items.push_back(std::move(lc));
                            return call;
                        }
                        auto st = std::make_unique<Expr>(EK::Set, t.line);
                        st->items.push_back(std::move(k));
                        while (accept(",")) { if (at("}")) break; st->items.push_back(expr()); }
                        expect("}");
                        return st;
                    }
                    expect(":");
                    EP v = expr();
                    if (at("for")) { EP c = comprehension(std::move(v), t.line, std::move(k)); expect("}"); return c; }
                    d->items2.push_back(std::move(k)); d->items.push_back(std::move(v));
                    while (accept(",")) {
                        if (at("}")) break;
                        d->items2.push_back(expr()); expect(":"); d->items.push_back(expr());
                    }
                    expect("}");
                    return d;
                }
                break;
            default: break;
        }
        throw VxError("Unexpected '" + describe(t) + "'", t.line);
    }

    EP fstring(const std::string& s, int line) {
        auto e = std::make_unique<Expr>(EK::FStr, line);
        std::string sb;
        size_t i = 0;
        while (i < s.size()) {
            char c = s[i];
            if (c == '{' && i + 1 < s.size() && s[i + 1] == '{') { sb += '{'; i += 2; continue; }
            if (c == '}' && i + 1 < s.size() && s[i + 1] == '}') { sb += '}'; i += 2; continue; }
            if (c == '{') {
                int depth = 1;
                size_t j = i + 1;
                while (j < s.size() && depth > 0) { if (s[j] == '{') depth++; if (s[j] == '}') depth--; if (depth > 0) j++; }
                if (j >= s.size()) throw VxError("Unclosed { in f-string", line);
                std::string inner = s.substr(i + 1, j - i - 1), code = inner, fmt;
                int d = 0;
                for (size_t k = 0; k < inner.size(); k++) {
                    char ch = inner[k];
                    if (ch == '(' || ch == '[' || ch == '{') d++;
                    if (ch == ')' || ch == ']' || ch == '}') d--;
                    if (ch == '!' && d == 0 && k + 1 < inner.size() && inner[k + 1] != '=') { code = inner.substr(0, k); break; }
                    if (ch == ':' && d == 0) { code = inner.substr(0, k); fmt = inner.substr(k + 1); break; }
                }
                if (!code.empty() && code.back() == '=') code.pop_back();
                Lexer lx(code);
                auto toks2 = lx.lex();
                for (auto& t2 : toks2) t2.line = line;
                Parser sub(toks2);
                e->texts.push_back(sb); sb.clear();
                e->items.push_back(sub.expr());
                e->fmts.push_back(fmt);
                i = j + 1;
                continue;
            }
            sb += c; i++;
        }
        e->texts.push_back(sb);    // tekst końcowy (texts ma o 1 element więcej niż items)
        return e;
    }
};

Block parseVx(const std::string& src) {
    Lexer lx(src);
    Parser p(lx.lex());
    return p.program();
}

}  // namespace vx
