// Lekser i parser składni VX (Python).
#include <cctype>
#include <set>

#include "ast.h"
#include "vx.h"

namespace vx {

enum class TT { Num, Str, FStr, Name, Op, Newline, Indent, Dedent, Eof };

struct Tok { TT t; std::string s; int line; double num = 0; };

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
                        if (col > indents.back()) throw VxError("Niespójne wcięcie", line);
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
            out.push_back({TT::Num, src.substr(st, i - st), line, (double)std::stoll(src.substr(st + 2, i - st - 2), nullptr, 16)});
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
        try { out.push_back({TT::Num, t, line, std::stod(t)}); } catch (...) { throw VxError("Zła liczba: " + t, line); }
    }

    void str(bool f) {
        char q = src[i];
        bool triple = src.compare(i, 3, std::string(3, q)) == 0;
        i += triple ? 3 : 1;
        std::string sb;
        int startLine = line;
        while (true) {
            if (i >= src.size()) throw VxError("Niezamknięty napis", startLine);
            char c = src[i];
            if (triple && src.compare(i, 3, std::string(3, q)) == 0) { i += 3; break; }
            if (!triple && c == q) { i++; break; }
            if (!triple && c == '\n') throw VxError("Niezamknięty napis", startLine);
            if (c == '\n') line++;
            if (c == '\\' && i + 1 < src.size()) {
                char n = src[i + 1];
                switch (n) {
                    case 'n': sb += '\n'; break;
                    case 't': sb += '\t'; break;
                    case '\\': sb += '\\'; break;
                    case '\'': sb += '\''; break;
                    case '"': sb += '"'; break;
                    case '\n': line++; break;
                    default: sb += '\\'; sb += n;
                }
                i += 2;
                continue;
            }
            sb += c; i++;
        }
        out.push_back({f ? TT::FStr : TT::Str, sb, startLine});
    }

    void op() {
        static const char* ops3[] = {"**=", "//=", "..."};
        static const char* ops2[] = {"==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "**", "//", "->", ":="};
        for (auto o : ops3) if (src.compare(i, 3, o) == 0) { out.push_back({TT::Op, o, line}); i += 3; return; }
        for (auto o : ops2) if (src.compare(i, 2, o) == 0) { out.push_back({TT::Op, o, line}); i += 2; return; }
        char c = src[i];
        if (std::string("+-*/%<>=()[]{},:.;@").find(c) == std::string::npos)
            throw VxError(std::string("Nieznany znak '") + c + "'", line);
        if (c == '(' || c == '[' || c == '{') depth++;
        if (c == ')' || c == ']' || c == '}') depth = depth > 0 ? depth - 1 : 0;
        out.push_back({TT::Op, std::string(1, c), line});
        i++;
    }
};

static const std::set<std::string> KEYWORDS = {
    "def", "class", "if", "elif", "else", "while", "for", "in", "return", "break", "continue", "pass", "and", "or", "not",
    "is", "None", "True", "False", "global", "nonlocal", "import", "from", "as", "lambda", "del", "try", "except",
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

    EP expr() {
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
        if (!at(s)) throw VxError(std::string("Oczekiwano '") + s + "', jest '" + describe(peek()) + "'", peek().line);
        p++;
    }
    static std::string describe(const Tok& t) {
        switch (t.t) {
            case TT::Newline: return "koniec linii";
            case TT::Indent: return "wcięcie";
            case TT::Dedent: return "koniec bloku";
            case TT::Eof: return "koniec pliku";
            default: return t.s;
        }
    }
    std::string name() {
        const Tok& t = next();
        if (t.t != TT::Name || KEYWORDS.count(t.s)) throw VxError("Oczekiwano nazwy, jest '" + describe(t) + "'", t.line);
        return t.s;
    }

    Block block() {
        expect(":");
        Block out;
        if (peek().t != TT::Newline) {
            out.push_back(simple());
            while (accept(";")) { if (peek().t == TT::Newline) break; out.push_back(simple()); }
            if (peek().t == TT::Newline) p++;
            return out;
        }
        p++;
        if (peek().t != TT::Indent) throw VxError("Oczekiwano wcięcia (bloku kodu)", peek().line);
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
        if (t.t == TT::Op && t.s == "@") {      // dekoratory – pomijamy (np. @staticmethod)
            while (peek().t != TT::Newline && peek().t != TT::Eof) p++;
            p++;
            return;
        }
        out.push_back(simple());
        while (accept(";")) { if (peek().t == TT::Newline) break; out.push_back(simple()); }
        if (peek().t == TT::Newline) p++;
        else if (peek().t != TT::Eof && peek().t != TT::Dedent) throw VxError("Niespodziewane '" + describe(peek()) + "'", peek().line);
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
            if (accept("(")) { if (!at(")")) s->e = expr(); while (accept(",")) expr(); expect(")"); }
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
            if (!at(":")) { expr(); if (accept("as")) s->name = name(); }
            Block h = block();
            if (s->orelse.empty()) s->orelse = std::move(h);
        }
        if (accept("else")) { Block b = block(); for (auto& x : b) s->body.push_back(std::move(x)); }
        if (accept("finally")) {
            // Uproszczenie: finally wykonuje się po bloku try i po obsłudze błędu.
            Block fin = block();
            s->conds.emplace_back(nullptr, std::move(fin));     // conds[0].second = blok finally
        }
        return s;
    }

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
                while (accept(",")) { dotted(); if (accept("as")) name(); }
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
                    s->names.push_back(name()); if (accept("as")) name();
                    while (accept(",")) { if (at(")")) break; s->names.push_back(name()); if (accept("as")) name(); }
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
            static const std::set<std::string> aug = {"+=", "-=", "*=", "/=", "%=", "//=", "**="};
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
            default: throw VxError("Nie można przypisać do tego wyrażenia", e->line);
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
            if (accept("*") || accept("**")) { if (peek().t == TT::Name) name(); if (!accept(",")) break; continue; }
            Param pr;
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
        EP first = arith();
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
            items.push_back(arith());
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
        if (peek().t == TT::Op && (peek().s == "-" || peek().s == "+")) {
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
                    if (accept("*") || accept("**")) {}
                    if (peek().t == TT::Name && peek(1).t == TT::Op && peek(1).s == "=") {
                        c->ops.push_back(next().s); p++;
                        c->items2.push_back(expr());
                    } else {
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
                if (accept(":")) { slice = true; if (!at("]")) hi = expr(); if (accept(":")) expr(); }
                expect("]");
                auto ix = std::make_unique<Expr>(slice ? EK::Slice : EK::Index, t.line);
                ix->a = std::move(e); ix->b = std::move(lo); ix->c = std::move(hi);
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
            case TT::Num: { auto e = std::make_unique<Expr>(EK::Num, t.line); e->num = t.num; return e; }
            case TT::Str: {
                auto e = std::make_unique<Expr>(EK::Str, t.line);
                e->s = t.s;
                while (peek().t == TT::Str) e->s += next().s;
                return e;
            }
            case TT::FStr: return fstring(t.s, t.line);
            case TT::Name:
                if (t.s == "None") return std::make_unique<Expr>(EK::Nil, t.line);
                if (t.s == "True") return std::make_unique<Expr>(EK::True, t.line);
                if (t.s == "False") return std::make_unique<Expr>(EK::False, t.line);
                if (KEYWORDS.count(t.s)) throw VxError("Niespodziewane słowo '" + t.s + "'", t.line);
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
        throw VxError("Niespodziewane '" + describe(t) + "'", t.line);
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
                if (j >= s.size()) throw VxError("Niezamknięte { w f-napisie", line);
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
