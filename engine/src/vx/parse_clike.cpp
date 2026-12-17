// Składnia C-podobna (C#/C++/Java/JS) dla VX: klamry, średniki, typy przy zmiennych (ignorowane), klasy z polami,
// konstruktory, this, ++/--, for(;;), foreach, ?:, &&, ||, !, $"napis {x}". Buduje to samo drzewo co VX.
#include <cctype>
#include <set>
#include <unordered_map>

#include "ast.h"
#include "vx.h"

namespace vx {

namespace {

enum class CT { Num, Str, IStr, Name, Op, Eof };
struct CTok { CT t; std::string s; int line; double num = 0; };

std::vector<CTok> lexC(const std::string& src) {
    std::vector<CTok> out;
    size_t i = 0;
    int line = 1;
    auto isId = [](unsigned char c) { return std::isalnum(c) || c == '_' || c >= 0x80; };
    while (i < src.size()) {
        char c = src[i];
        if (c == '\n') { line++; i++; continue; }
        if (std::isspace((unsigned char)c)) { i++; continue; }
        if (c == '/' && i + 1 < src.size() && src[i + 1] == '/') { while (i < src.size() && src[i] != '\n') i++; continue; }
        if (c == '#' ) { while (i < src.size() && src[i] != '\n') i++; continue; }        // #include, #lang, #pragma
        if (c == '/' && i + 1 < src.size() && src[i + 1] == '*') {
            i += 2;
            while (i + 1 < src.size() && !(src[i] == '*' && src[i + 1] == '/')) { if (src[i] == '\n') line++; i++; }
            i += 2;
            continue;
        }
        if (std::isdigit((unsigned char)c) || (c == '.' && i + 1 < src.size() && std::isdigit((unsigned char)src[i + 1]))) {
            size_t st = i;
            if (src.compare(i, 2, "0x") == 0) { i += 2; while (i < src.size() && std::isxdigit((unsigned char)src[i])) i++; out.push_back({CT::Num, src.substr(st, i - st), line, (double)std::stoll(src.substr(st + 2, i - st - 2), nullptr, 16)}); continue; }
            while (i < src.size() && (std::isdigit((unsigned char)src[i]) || src[i] == '.' || src[i] == '_')) i++;
            if (i < src.size() && (src[i] == 'e' || src[i] == 'E')) { i++; if (src[i] == '+' || src[i] == '-') i++; while (i < src.size() && std::isdigit((unsigned char)src[i])) i++; }
            std::string t;
            for (size_t k = st; k < i; k++) if (src[k] != '_') t += src[k];
            if (i < src.size() && (src[i] == 'f' || src[i] == 'F' || src[i] == 'd' || src[i] == 'L')) i++;     // 1.5f, 10L
            out.push_back({CT::Num, t, line, std::stod(t)});
            continue;
        }
        bool interp = (c == '$' && i + 1 < src.size() && src[i + 1] == '"') || (c == '`');
        if (c == '"' || c == '\'' || interp) {
            char q = c == '`' ? '`' : (interp ? '"' : c);
            i += (c == '$') ? 2 : 1;
            std::string s;
            int st = line;
            while (i < src.size() && src[i] != q) {
                if (src[i] == '\n') line++;
                if (src[i] == '\\' && i + 1 < src.size()) {
                    char n = src[i + 1];
                    s += n == 'n' ? '\n' : n == 't' ? '\t' : n;
                    i += 2;
                    continue;
                }
                if (q == '`' && src[i] == '$' && i + 1 < src.size() && src[i + 1] == '{') { i++; continue; }  // JS: ${x}
                s += src[i++];
            }
            if (i >= src.size()) throw VxError("Niezamknięty napis", st);
            i++;
            out.push_back({interp ? CT::IStr : CT::Str, s, st});
            continue;
        }
        if (isId((unsigned char)c)) {
            size_t st = i;
            while (i < src.size() && isId((unsigned char)src[i])) i++;
            out.push_back({CT::Name, src.substr(st, i - st), line});
            continue;
        }
        static const char* ops[] = {"<<=", ">>=", "===", "!==", "==", "!=", "<=", ">=", "&&", "||", "++", "--", "+=", "-=", "*=", "/=", "%=",
                                    "->", "=>", "::", "**", "<<", ">>"};
        bool done = false;
        for (auto o : ops) {
            size_t n = std::char_traits<char>::length(o);
            if (src.compare(i, n, o) == 0) { out.push_back({CT::Op, o, line}); i += n; done = true; break; }
        }
        if (done) continue;
        if (std::string("+-*/%<>=!?:;,.()[]{}&|^~@").find(c) == std::string::npos) throw VxError(std::string("Nieznany znak '") + c + "'", line);
        out.push_back({CT::Op, std::string(1, c), line});
        i++;
    }
    out.push_back({CT::Eof, "", line});
    return out;
}

const std::set<std::string> TYPES = {"int", "float", "double", "string", "bool", "var", "let", "const", "auto", "void", "long", "char",
    "object", "dynamic", "Vector3", "Vector2", "List", "Dictionary", "Entity", "uint", "short", "byte", "decimal", "String", "Object",
    "number", "boolean", "any", "val", "final", "static", "public", "private", "protected", "override", "virtual", "readonly", "async",
    "internal", "sealed", "abstract", "unsigned", "signed", "inline", "constexpr", "std"};
const std::set<std::string> MODIFIERS = {"public", "private", "protected", "static", "override", "virtual", "readonly", "const",
    "final", "async", "internal", "sealed", "abstract", "inline", "constexpr", "export", "unsafe", "extern", "volatile"};

class CParser {
public:
    explicit CParser(std::vector<CTok> t) : toks(std::move(t)) {}

    Block program() {
        Block out;
        while (peek().t != CT::Eof) topLevel(out);
        return out;
    }

private:
    std::vector<CTok> toks;
    size_t p = 0;
    std::string className;
    std::set<std::string> classNames;

    const CTok& peek(int o = 0) { return toks[std::min(p + o, toks.size() - 1)]; }
    const CTok& next() { return toks[p++]; }
    bool at(const char* s, int o = 0) { const CTok& t = peek(o); return (t.t == CT::Op || t.t == CT::Name) && t.s == s; }
    bool accept(const char* s) { if (at(s)) { p++; return true; } return false; }
    void expect(const char* s) { if (!accept(s)) throw VxError(std::string("Oczekiwano '") + s + "', jest '" + peek().s + "'", peek().line); }
    std::string name() {
        const CTok& t = next();
        if (t.t != CT::Name) throw VxError("Oczekiwano nazwy, jest '" + t.s + "'", t.line);
        return t.s;
    }

    EP mk(EK k, int l) { return std::make_unique<Expr>(k, l); }
    EP nameE(const std::string& n, int l) { auto e = mk(EK::Name, l); e->s = n; return e; }
    SP exprStmt(EP e, int l) { auto s = std::make_unique<Stmt>(SK::Expr, l); s->e = std::move(e); return s; }

    void skipModifiers() { while (peek().t == CT::Name && MODIFIERS.count(peek().s)) p++; }

    /** Pomija nazwę typu: int, List<int>, int[], std::vector<T>, Vector3? */
    void skipType() {
        name();
        while (accept("::") || accept(".")) name();
        if (at("<")) {
            int depth = 0;
            do {
                if (at("<")) depth++;
                else if (at(">")) depth--;
                else if (at(">>")) depth -= 2;
                p++;
            } while (depth > 0 && peek().t != CT::Eof);
        }
        while (at("[") && at("]", 1)) p += 2;
        accept("?"); accept("*"); accept("&");
    }

    /** Czy od bieżącej pozycji jest deklaracja „Typ nazwa” (a nie wyrażenie)? */
    bool looksLikeDecl() {
        size_t save = p;
        if (peek().t != CT::Name) return false;
        bool knownType = TYPES.count(peek().s) || classNames.count(peek().s);
        try {
            skipModifiers();
            if (peek().t != CT::Name) { p = save; return false; }
            skipType();
            bool ok = peek().t == CT::Name && (at("=", 1) || at(";", 1) || at(",", 1) || at("(", 1) || at(":", 1) || at(")", 1) || at("in", 1));
            if (ok && !knownType && !(at("=", 1) || at(";", 1) || at("(", 1))) ok = false;
            p = save;
            return ok;
        } catch (VxError&) { p = save; return false; }
    }

    // ---------------------------------------------------------------- poziom pliku
    void topLevel(Block& out) {
        if (accept(";")) return;
        if (at("using") || at("import") || at("package") || at("namespace")) {
            bool ns = at("namespace");
            p++;
            while (!at(";") && !at("{") && peek().t != CT::Eof) p++;
            if (ns && accept("{")) { while (!at("}") && peek().t != CT::Eof) topLevel(out); expect("}"); }
            else accept(";");
            return;
        }
        skipModifiers();
        if (at("class") || at("struct")) { out.push_back(classDecl()); return; }
        if (at("def") || at("func") || at("fn") || at("function")) { p++; out.push_back(function(name(), false)); return; }
        if (looksLikeDecl()) {
            size_t save = p;
            skipModifiers(); skipType();
            std::string n = name();
            if (at("(")) { out.push_back(function(n, false)); return; }
            p = save;
        }
        statement(out);
    }

    SP classDecl() {
        int l = next().line;
        auto s = std::make_unique<Stmt>(SK::Class, l);
        s->name = name();
        classNames.insert(s->name);
        if (at("<")) skipType();
        if (accept(":") || accept("extends")) {
            accept("public");
            std::string base = name();
            while (accept(".") || accept("::")) base = name();
            if (at("<")) { p--; skipType(); }
            s->e = nameE(base, l);
            while (accept(",") || accept("implements")) { name(); }
        }
        std::string saved = className;
        className = s->name;
        expect("{");
        // pola (z wartościami) → __init__, konstruktor → treść __init__
        Block fieldInits;
        std::vector<Param> ctorParams;
        Block ctorBody;
        bool haveCtor = false;
        while (!accept("}")) {
            if (accept(";")) continue;
            skipModifiers();
            if (at("class") || at("struct")) { classDecl(); continue; }
            int ml = peek().line;
            if ((at(className.c_str()) && at("(", 1)) || at("constructor") || at("__init__")) {
                p++;
                haveCtor = true;
                expect("(");
                ctorParams = params();
                expect(")");
                if (accept(":")) { while (!at("{")) p++; }   // listy inicjalizacyjne C++/base(...)
                ctorBody = block();
                continue;
            }
            if (at("def") || at("func") || at("fn") || at("function")) { p++; std::string n = name(); s->body.push_back(function(n, true)); continue; }
            // metoda albo pole
            size_t save = p;
            if (peek().t == CT::Name && at("(", 1)) { std::string n = name(); s->body.push_back(function(n, true)); continue; }
            std::string ty = peek().s;
            skipType();
            std::string n = name();
            if (at("(")) { s->body.push_back(function(n == "Update" ? "update" : n == "Start" ? "start" : n, true)); continue; }
            (void)save;
            do {
                EP v = accept("=") ? expr() : defaultFor(ty, ml);
                auto a = std::make_unique<Stmt>(SK::Assign, ml);
                auto t = mk(EK::Attr, ml);
                t->a = nameE("self", ml);
                t->s = n;
                a->targets.push_back(std::move(t));
                a->v = std::move(v);
                fieldInits.push_back(std::move(a));
                fields.insert(n);
                if (accept(",")) n = name(); else break;
            } while (true);
            accept(";");
        }
        if (!fieldInits.empty() || haveCtor) {
            auto init = std::make_unique<Stmt>(SK::Def, l);
            init->name = "__init__";
            init->params.push_back(Param{"self", nullptr});
            for (auto& pr : ctorParams) init->params.push_back(std::move(pr));
            // super().__init__() z klasy bazowej, gdy istnieje
            for (auto& st : fieldInits) init->body.push_back(std::move(st));
            for (auto& st : ctorBody) init->body.push_back(std::move(st));
            if (init->body.empty()) init->body.push_back(std::make_unique<Stmt>(SK::Pass, l));
            s->body.push_back(std::move(init));
        }
        className = saved;
        return s;
    }
    std::set<std::string> fields;

    EP defaultFor(const std::string& ty, int l) {
        static const std::set<std::string> nums = {"int", "float", "double", "long", "short", "byte", "decimal", "uint", "number", "char"};
        if (nums.count(ty)) { auto e = mk(EK::Num, l); e->num = 0; return e; }
        if (ty == "bool" || ty == "boolean") return mk(EK::False, l);
        if (ty == "string" || ty == "String") { auto e = mk(EK::Str, l); return e; }
        if (ty == "List" || ty == "vector") return mk(EK::List, l);
        if (ty == "Dictionary" || ty == "Map" || ty == "map") return mk(EK::Dict, l);
        return mk(EK::Nil, l);
    }

    std::vector<Param> params() {
        std::vector<Param> ps;
        while (!at(")")) {
            skipModifiers();
            accept("ref"); accept("out"); accept("in");
            // „Typ nazwa” albo samo „nazwa” (JS) albo „nazwa: Typ” (TS)
            std::string n;
            if (peek().t == CT::Name && (at(",", 1) || at(")", 1) || at("=", 1) || at(":", 1))) { n = name(); if (accept(":")) skipType(); }
            else { skipType(); n = name(); }
            Param pr;
            pr.name = n;
            if (accept("=")) pr.def = expr();
            ps.push_back(std::move(pr));
            if (!accept(",")) break;
        }
        return ps;
    }

    SP function(const std::string& n, bool method) {
        int l = peek().line;
        auto s = std::make_unique<Stmt>(SK::Def, l);
        s->name = n;
        if (method) s->params.push_back(Param{"self", nullptr});
        expect("(");
        for (auto& pr : params()) s->params.push_back(std::move(pr));
        expect(")");
        if (accept(":") || accept("->")) skipType();      // typ zwracany TS/Rust
        accept("const"); accept("override");
        if (accept("=>")) { auto r = std::make_unique<Stmt>(SK::Return, l); r->e = expr(); accept(";"); s->body.push_back(std::move(r)); return s; }
        s->body = block();
        if (s->body.empty()) s->body.push_back(std::make_unique<Stmt>(SK::Pass, l));
        return s;
    }

    Block block() {
        Block out;
        if (!accept("{")) { statement(out); return out; }
        while (!accept("}")) {
            if (peek().t == CT::Eof) throw VxError("Brak zamykającej klamry }", peek().line);
            statement(out);
        }
        return out;
    }

    // ---------------------------------------------------------------- instrukcje
    void statement(Block& out) {
        const CTok t = peek();
        int l = t.line;
        if (accept(";")) return;
        if (at("{")) { Block b = block(); for (auto& s : b) out.push_back(std::move(s)); return; }
        if (t.t == CT::Name) {
            if (t.s == "if") {
                p++;
                auto s = std::make_unique<Stmt>(SK::If, l);
                expect("("); EP c = expr(); expect(")");
                s->conds.emplace_back(std::move(c), block());
                while (at("else")) {
                    p++;
                    if (accept("if")) { expect("("); EP c2 = expr(); expect(")"); s->conds.emplace_back(std::move(c2), block()); }
                    else { s->orelse = block(); break; }
                }
                out.push_back(std::move(s));
                return;
            }
            if (t.s == "while") {
                p++;
                auto s = std::make_unique<Stmt>(SK::While, l);
                expect("("); s->e = expr(); expect(")");
                s->body = block();
                out.push_back(std::move(s));
                return;
            }
            if (t.s == "do") {
                // do { } while (c);  →  while True: ciało; if not c: break
                p++;
                auto s = std::make_unique<Stmt>(SK::While, l);
                s->e = mk(EK::True, l);
                s->body = block();
                expect("while"); expect("(");
                auto brk = std::make_unique<Stmt>(SK::If, l);
                auto notc = mk(EK::Unary, l); notc->s = "not"; notc->a = expr();
                Block b; b.push_back(std::make_unique<Stmt>(SK::Break, l));
                brk->conds.emplace_back(std::move(notc), std::move(b));
                s->body.push_back(std::move(brk));
                expect(")"); accept(";");
                out.push_back(std::move(s));
                return;
            }
            if (t.s == "foreach" || (t.s == "for" && isForEach())) {
                p++;
                expect("(");
                if (peek().t == CT::Name && !(at("in", 1) || at(":", 1) || at("of", 1))) skipType();
                auto s = std::make_unique<Stmt>(SK::For, l);
                s->e = nameE(name(), l);
                if (!(accept("in") || accept(":") || accept("of"))) throw VxError("foreach: oczekiwano 'in'", l);
                s->v = expr();
                expect(")");
                s->body = block();
                out.push_back(std::move(s));
                return;
            }
            if (t.s == "for") {
                // for (init; warunek; krok) → init; while warunek: ciało; krok  (continue wykonuje krok)
                p++;
                expect("(");
                Block init;
                if (!at(";")) simpleInto(init);
                expect(";");
                EP cond = at(";") ? mk(EK::True, l) : expr();
                expect(";");
                Block step;
                while (!at(")")) { simpleInto(step); accept(","); }
                expect(")");
                for (auto& x : init) out.push_back(std::move(x));
                auto w = std::make_unique<Stmt>(SK::While, l);
                w->e = std::move(cond);
                Block body = block();
                // kroki przed każdym continue i na końcu
                w->body = withStepBeforeContinue(std::move(body), step);
                for (auto& x : cloneBlock(step)) w->body.push_back(std::move(x));
                out.push_back(std::move(w));
                return;
            }
            if (t.s == "return") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Return, l);
                if (!at(";") && !at("}")) s->e = expr();
                accept(";");
                out.push_back(std::move(s));
                return;
            }
            if (t.s == "break") { p++; accept(";"); out.push_back(std::make_unique<Stmt>(SK::Break, l)); return; }
            if (t.s == "continue") { p++; accept(";"); out.push_back(std::make_unique<Stmt>(SK::Continue, l)); return; }
            if (t.s == "throw") { p++; auto s = std::make_unique<Stmt>(SK::Raise, l); s->e = expr(); accept(";"); out.push_back(std::move(s)); return; }
            if (t.s == "try") {
                p++;
                auto s = std::make_unique<Stmt>(SK::Try, l);
                s->body = block();
                if (accept("catch")) {
                    if (accept("(")) { if (!at(")")) { if (peek().t == CT::Name && peek(1).t == CT::Name) skipType(); if (peek().t == CT::Name) s->name = name(); } expect(")"); }
                    s->orelse = block();
                }
                if (accept("finally")) s->conds.emplace_back(nullptr, block());
                out.push_back(std::move(s));
                return;
            }
            if (t.s == "class" || t.s == "struct") { out.push_back(classDecl()); return; }
            if ((t.s == "function" || t.s == "func" || t.s == "fn" || t.s == "def") && peek(1).t == CT::Name) { p++; out.push_back(function(name(), false)); return; }
            if (t.s == "switch") { switchStmt(out); return; }
        }
        simpleInto(out);
        accept(";");
    }

    bool isForEach() {
        // for (var x in lista) / for (auto& x : v) / for (const x of a)
        size_t i = p + 2;
        int depth = 0;
        while (i < toks.size()) {
            const CTok& t = toks[i];
            if (t.s == "(") depth++;
            if (t.s == ")") { if (depth == 0) return false; depth--; }
            if (depth == 0 && t.s == ";") return false;
            if (depth == 0 && (t.s == "in" || t.s == "of" || (t.s == ":" && t.t == CT::Op))) return true;
            i++;
        }
        return false;
    }

    void switchStmt(Block& out) {
        int l = next().line;
        expect("(");
        EP subject = expr();
        expect(")");
        expect("{");
        // switch → if/elif na zmiennej pomocniczej
        std::string tmp = "__sw" + std::to_string(l);
        auto as = std::make_unique<Stmt>(SK::Assign, l);
        as->targets.push_back(nameE(tmp, l));
        as->v = std::move(subject);
        out.push_back(std::move(as));
        auto s = std::make_unique<Stmt>(SK::If, l);
        while (!accept("}")) {
            int cl = peek().line;
            bool isDefault = accept("default");
            EP cond;
            if (!isDefault) {
                expect("case");
                auto c = mk(EK::Compare, cl);
                c->ops.push_back("==");
                c->items.push_back(nameE(tmp, cl));
                c->items.push_back(expr());
                cond = std::move(c);
            }
            expect(":");
            Block body;
            while (!at("case") && !at("default") && !at("}")) {
                if (at("break")) { p++; accept(";"); continue; }
                statement(body);
            }
            if (isDefault) s->orelse = std::move(body);
            else s->conds.emplace_back(std::move(cond), std::move(body));
        }
        if (!s->conds.empty()) out.push_back(std::move(s));
        else for (auto& x : s->orelse) out.push_back(std::move(x));
    }

    // kopie kroku pętli for (drzewo nie jest współdzielone)
    Block cloneBlock(const Block& b) {
        Block out;
        for (auto& s : b) out.push_back(cloneS(s.get()));
        return out;
    }
    EP cloneE(const Expr* e) {
        if (!e) return nullptr;
        auto r = std::make_unique<Expr>(e->k, e->line);
        r->num = e->num; r->s = e->s; r->ops = e->ops; r->fmts = e->fmts; r->texts = e->texts;
        for (auto& x : e->items) r->items.push_back(cloneE(x.get()));
        for (auto& x : e->items2) r->items2.push_back(cloneE(x.get()));
        r->a = cloneE(e->a.get()); r->b = cloneE(e->b.get()); r->c = cloneE(e->c.get());
        return r;
    }
    SP cloneS(const Stmt* s) {
        auto r = std::make_unique<Stmt>(s->k, s->line);
        r->e = cloneE(s->e.get()); r->v = cloneE(s->v.get());
        for (auto& t : s->targets) r->targets.push_back(cloneE(t.get()));
        r->op = s->op; r->name = s->name; r->names = s->names;
        return r;
    }
    Block withStepBeforeContinue(Block body, const Block& step) {
        Block out;
        for (auto& s : body) {
            if (s->k == SK::Continue) { for (auto& x : cloneBlock(step)) out.push_back(std::move(x)); out.push_back(std::move(s)); continue; }
            if (s->k == SK::If) {
                for (auto& c : s->conds) c.second = withStepBeforeContinue(std::move(c.second), step);
                s->orelse = withStepBeforeContinue(std::move(s->orelse), step);
            }
            if (s->k == SK::Try) { s->body = withStepBeforeContinue(std::move(s->body), step); s->orelse = withStepBeforeContinue(std::move(s->orelse), step); }
            out.push_back(std::move(s));
        }
        return out;
    }

    /** Deklaracja, przypisanie, ++/-- albo wyrażenie (bez średnika). */
    void simpleInto(Block& out) {
        int l = peek().line;
        if (looksLikeDecl()) {
            skipModifiers();
            std::string ty = peek().s;
            skipType();
            do {
                std::string n = name();
                if (at("[")) { while (!at("=") && !at(";") && !at(",")) p++; }      // int a[10];
                auto s = std::make_unique<Stmt>(SK::Assign, l);
                s->targets.push_back(nameE(n, l));
                s->v = accept("=") ? expr() : defaultFor(ty, l);
                s->op = "decl";
                declared.insert(n);
                out.push_back(std::move(s));
            } while (accept(","));
            return;
        }
        if (at("++") || at("--")) {
            std::string op = next().s == "++" ? "+" : "-";
            EP t = postfix();
            out.push_back(aug(std::move(t), op, l));
            return;
        }
        EP e = expr();
        if (at("++") || at("--")) { std::string op = next().s == "++" ? "+" : "-"; out.push_back(aug(std::move(e), op, l)); return; }
        if (accept("=")) {
            auto s = std::make_unique<Stmt>(SK::Assign, l);
            s->targets.push_back(std::move(e));
            EP v = expr();
            while (accept("=")) { s->targets.push_back(std::move(v)); v = expr(); }
            s->v = std::move(v);
            out.push_back(std::move(s));
            return;
        }
        static const char* augs[] = {"+=", "-=", "*=", "/=", "%="};
        for (auto a : augs) if (at(a)) {
            p++;
            auto s = std::make_unique<Stmt>(SK::Aug, l);
            s->op = std::string(a).substr(0, 1);
            s->e = std::move(e);
            s->v = expr();
            out.push_back(std::move(s));
            return;
        }
        out.push_back(exprStmt(std::move(e), l));
    }
    std::set<std::string> declared;

    SP aug(EP target, const std::string& op, int l) {
        auto s = std::make_unique<Stmt>(SK::Aug, l);
        s->op = op;
        s->e = std::move(target);
        auto one = mk(EK::Num, l); one->num = 1;
        s->v = std::move(one);
        return s;
    }

    // ---------------------------------------------------------------- wyrażenia
public:
    EP expr() {
        // lambda: (a, b) => wyr  /  x => wyr
        if (peek().t == CT::Name && at("=>", 1)) {
            int l = peek().line;
            auto e = mk(EK::Lambda, l);
            e->params.push_back(Param{name(), nullptr});
            p++;
            e->a = expr();
            return e;
        }
        if (at("(")) {
            size_t save = p, depth = 0;
            size_t i = p;
            for (; i < toks.size(); i++) { if (toks[i].s == "(") depth++; if (toks[i].s == ")") { if (--depth == 0) break; } }
            if (i + 1 < toks.size() && toks[i + 1].s == "=>") {
                int l = peek().line;
                p++;
                auto e = mk(EK::Lambda, l);
                while (!at(")")) { if (peek(1).t == CT::Name) skipType(); e->params.push_back(Param{name(), nullptr}); accept(","); }
                expect(")"); expect("=>");
                if (at("{")) {
                    // lambda z blokiem – zamieniamy na funkcję lokalną nie da się w wyrażeniu; obsługujemy tylko return
                    p++;
                    if (!accept("return")) throw VxError("Lambda z klamrami: użyj samego wyrażenia albo 'return wyrażenie;'", l);
                    e->a = expr(); accept(";"); expect("}");
                } else e->a = expr();
                return e;
            }
            p = save;
        }
        return ternary();
    }
private:
    EP ternary() {
        EP c = orE();
        if (at("?") && !at(".", 1)) {
            int l = next().line;
            auto e = mk(EK::Cond, l);
            e->c = std::move(c);
            e->a = expr();
            expect(":");
            e->b = expr();
            return e;
        }
        if (at("??")) {}
        return c;
    }
    EP orE() { EP a = andE(); while (at("||") || at("or")) { int l = next().line; auto e = mk(EK::Or, l); e->a = std::move(a); e->b = andE(); a = std::move(e); } return a; }
    EP andE() { EP a = cmp(); while (at("&&") || at("and")) { int l = next().line; auto e = mk(EK::And, l); e->a = std::move(a); e->b = cmp(); a = std::move(e); } return a; }
    EP cmp() {
        EP a = add();
        while (peek().t == CT::Op && (at("==") || at("!=") || at("<") || at(">") || at("<=") || at(">=") || at("===") || at("!=="))) {
            const CTok& t = next();
            std::string op = t.s == "===" ? "==" : t.s == "!==" ? "!=" : t.s;
            auto e = mk(EK::Compare, t.line);
            e->ops.push_back(op);
            e->items.push_back(std::move(a));
            e->items.push_back(add());
            a = std::move(e);
        }
        if (at("in") && !at("(", 1)) { int l = next().line; auto e = mk(EK::Compare, l); e->ops.push_back("in"); e->items.push_back(std::move(a)); e->items.push_back(add()); a = std::move(e); }
        return a;
    }
    EP bin(const std::string& op, EP a, EP b, int l) { auto e = mk(EK::Bin, l); e->s = op; e->a = std::move(a); e->b = std::move(b); return e; }
    EP add() { EP a = mul(); while (peek().t == CT::Op && (at("+") || at("-"))) { const CTok& t = next(); std::string o = t.s; int l = t.line; a = bin(o, std::move(a), mul(), l); } return a; }
    EP mul() {
        EP a = unary();
        while (peek().t == CT::Op && (at("*") || at("/") || at("%") || at("**"))) {
            const CTok& t = next(); std::string o = t.s; int l = t.line;
            a = bin(o, std::move(a), unary(), l);
        }
        return a;
    }
    EP unary() {
        if (at("!") || at("not")) { int l = next().line; auto e = mk(EK::Unary, l); e->s = "not"; e->a = unary(); return e; }
        if (at("-") || at("+")) { const CTok& t = next(); auto e = mk(EK::Unary, t.line); e->s = t.s; e->a = unary(); return e; }
        if (at("new")) {
            p++;
            int l = peek().line;
            std::string n = name();
            while (accept(".") || accept("::")) n = name();
            if (at("<")) { p--; skipType(); }
            if (at("[")) { p++; EP sz = at("]") ? nullptr : expr(); expect("]");
                // new int[n] → [0]*n ;  new int[]{1,2} → lista
                if (accept("{")) { auto L = mk(EK::List, l); while (!accept("}")) { L->items.push_back(expr()); accept(","); } return L; }
                auto L = mk(EK::List, l); auto z = mk(EK::Num, l); L->items.push_back(std::move(z));
                return bin("*", std::move(L), std::move(sz), l);
            }
            // new List<int>() → [] ; new Dictionary<..>() → {} ; new Klasa(a) → Klasa(a)
            if (n == "List" || n == "ArrayList" || n == "Array" || n == "vector") {
                auto L = mk(EK::List, l);
                if (accept("(")) { while (!at(")")) p++; expect(")"); }
                if (accept("{")) { while (!accept("}")) { L->items.push_back(expr()); accept(","); } }
                return L;
            }
            if (n == "Dictionary" || n == "Map" || n == "HashMap" || n == "map" || n == "Object") {
                auto D = mk(EK::Dict, l);
                if (accept("(")) { while (!at(")")) p++; expect(")"); }
                if (accept("{")) {
                    while (!accept("}")) { expect("{"); D->items2.push_back(expr()); expect(","); D->items.push_back(expr()); expect("}"); accept(","); }
                }
                return D;
            }
            auto c = mk(EK::Call, l);
            c->a = nameE(n == "Vector3" ? "Vec3" : n, l);
            expect("(");
            while (!at(")")) { c->items.push_back(expr()); if (!accept(",")) break; }
            expect(")");
            return c;
        }
        return postfix();
    }
    EP postfix() {
        EP e = atom();
        while (true) {
            int l = peek().line;
            if (at("(")) {
                p++;
                auto c = mk(EK::Call, l);
                c->a = std::move(e);
                while (!at(")")) {
                    if (peek().t == CT::Name && at(":", 1)) { c->ops.push_back(name()); p++; c->items2.push_back(expr()); }   // C#: f(size: 2)
                    else c->items.push_back(expr());
                    if (!accept(",")) break;
                }
                expect(")");
                e = std::move(c);
            } else if (at("[")) {
                p++;
                auto ix = mk(EK::Index, l);
                ix->a = std::move(e);
                ix->b = expr();
                expect("]");
                e = std::move(ix);
            } else if (at(".") || at("->") || (at("?") && at(".", 1))) {
                if (at("?")) p++;
                p++;
                auto a = mk(EK::Attr, l);
                a->a = std::move(e);
                a->s = mapMember(name());
                e = std::move(a);
            } else if (at("::")) {
                p++;
                auto a = mk(EK::Attr, l);
                a->a = std::move(e);
                a->s = name();
                e = std::move(a);
            } else break;
        }
        return e;
    }
    static std::string mapMember(const std::string& n) {
        // typowe nazwy C#/JS → VX
        static const std::unordered_map<std::string, std::string> m = {
            {"Add", "append"}, {"push", "append"}, {"push_back", "append"}, {"Remove", "remove"}, {"Count", "__len"}, {"Length", "__len"},
            {"length", "__len"}, {"size", "__len"}, {"ToString", "__str"}, {"Contains", "__contains"}, {"Clear", "clear"},
            {"Insert", "insert"}, {"IndexOf", "index"}, {"ToUpper", "upper"}, {"ToLower", "lower"}, {"Trim", "strip"}, {"Split", "split"},
            {"Replace", "replace"}, {"StartsWith", "startswith"}, {"EndsWith", "endswith"}, {"Keys", "keys"}, {"Values", "values"},
            {"ContainsKey", "__containskey"}, {"includes", "__contains"}, {"indexOf", "index"}, {"toUpperCase", "upper"},
            {"toLowerCase", "lower"}, {"pop_back", "pop"}, {"RemoveAt", "pop"}, {"Sort", "sort"}, {"Reverse", "reverse"},
        };
        auto it = m.find(n);
        return it == m.end() ? n : it->second;
    }

    EP atom() {
        const CTok t = next();
        int l = t.line;
        switch (t.t) {
            case CT::Num: { auto e = mk(EK::Num, l); e->num = t.num; return e; }
            case CT::Str: { auto e = mk(EK::Str, l); e->s = t.s; return e; }
            case CT::IStr: return interp(t.s, l);
            case CT::Name:
                if (t.s == "true" || t.s == "True") return mk(EK::True, l);
                if (t.s == "false" || t.s == "False") return mk(EK::False, l);
                if (t.s == "null" || t.s == "nullptr" || t.s == "None" || t.s == "undefined" || t.s == "nil") return mk(EK::Nil, l);
                if (t.s == "this" || t.s == "self") return nameE("self", l);
                if (t.s == "base" || t.s == "super") { auto c = mk(EK::Call, l); c->a = nameE("super", l); return c; }
                if (t.s == "Math" || t.s == "Mathf") return nameE("Math", l);
                if (t.s == "Console" || t.s == "Debug") { auto e = nameE("__console", l); return e; }
                if (t.s == "std" && at("::")) { p++; std::string n = name(); return nameE(n == "cout" ? "print" : n, l); }
                if (t.s == "typeof") { expect("("); EP x = expr(); expect(")"); auto c = mk(EK::Call, l); c->a = nameE("type", l); c->items.push_back(std::move(x)); return c; }
                return nameE(t.s, l);
            case CT::Op:
                if (t.s == "(") { EP e = expr(); expect(")"); return e; }
                if (t.s == "[") { auto L = mk(EK::List, l); while (!accept("]")) { L->items.push_back(expr()); accept(","); } return L; }
                if (t.s == "{") {
                    auto D = mk(EK::Dict, l);
                    while (!accept("}")) {
                        EP k;
                        if (peek().t == CT::Name && at(":", 1)) { k = mk(EK::Str, l); k->s = name(); }
                        else k = expr();
                        expect(":");
                        D->items2.push_back(std::move(k));
                        D->items.push_back(expr());
                        accept(",");
                    }
                    return D;
                }
                break;
            default: break;
        }
        throw VxError("Niespodziewane '" + t.s + "'", l);
    }

    EP interp(const std::string& s, int line) {
        // $"Punkty: {score}" → f-string (te same części co w VX)
        auto e = mk(EK::FStr, line);
        std::string sb;
        for (size_t i = 0; i < s.size(); i++) {
            if (s[i] == '{' && i + 1 < s.size() && s[i + 1] == '{') { sb += '{'; i++; continue; }
            if (s[i] == '}' && i + 1 < s.size() && s[i + 1] == '}') { sb += '}'; i++; continue; }
            if (s[i] == '{') {
                size_t j = s.find('}', i);
                if (j == std::string::npos) throw VxError("Niezamknięte { w napisie", line);
                std::string inner = s.substr(i + 1, j - i - 1), fmt;
                size_t colon = inner.find(':');
                if (colon != std::string::npos) { fmt = inner.substr(colon + 1); inner = inner.substr(0, colon); if (!fmt.empty() && (fmt[0] == 'F' || fmt[0] == 'N')) fmt = "." + fmt.substr(1) + "f"; }
                CParser sub(lexC(inner));
                for (auto& tk : sub.toks) tk.line = line;
                e->texts.push_back(sb); sb.clear();
                e->items.push_back(sub.expr());
                e->fmts.push_back(fmt);
                i = j;
                continue;
            }
            sb += s[i];
        }
        e->texts.push_back(sb);
        return e;
    }
};

// ---------------------------------------------------------------- przepisanie zakresów (C: zmienne globalne, pola bez this)

struct Scoper {
    std::set<std::string> globals;     // zmienne z poziomu pliku
    void collectDecl(const Block& b, std::set<std::string>& out) {
        for (auto& s : b) {
            if (s->k == SK::Assign && s->op == "decl") for (auto& t : s->targets) if (t->k == EK::Name) out.insert(t->s);
            if (s->k == SK::For && s->e && s->e->k == EK::Name) out.insert(s->e->s);
            if (s->k == SK::If) { for (auto& c : s->conds) collectDecl(c.second, out); collectDecl(s->orelse, out); }
            if (s->k == SK::While || s->k == SK::For || s->k == SK::Try) { collectDecl(s->body, out); collectDecl(s->orelse, out); }
        }
    }
    void collectAssigned(const Block& b, std::set<std::string>& out) {
        for (auto& s : b) {
            if (s->k == SK::Assign) for (auto& t : s->targets) if (t->k == EK::Name) out.insert(t->s);
            if (s->k == SK::Aug && s->e->k == EK::Name) out.insert(s->e->s);
            if (s->k == SK::If) { for (auto& c : s->conds) collectAssigned(c.second, out); collectAssigned(s->orelse, out); }
            if (s->k == SK::While || s->k == SK::For || s->k == SK::Try) { collectAssigned(s->body, out); collectAssigned(s->orelse, out); }
        }
    }
    // pola klasy użyte bez this → self.pole
    void fieldsE(EP& e, const std::set<std::string>& fields, const std::set<std::string>& locals) {
        if (!e) return;
        if (e->k == EK::Name && fields.count(e->s) && !locals.count(e->s)) {
            auto a = std::make_unique<Expr>(EK::Attr, e->line);
            auto self = std::make_unique<Expr>(EK::Name, e->line);
            self->s = "self";
            a->a = std::move(self);
            a->s = e->s;
            e = std::move(a);
            return;
        }
        if (e->k == EK::Lambda) return;
        if (e->k == EK::Attr) { fieldsE(e->a, fields, locals); return; }
        fieldsE(e->a, fields, locals); fieldsE(e->b, fields, locals); fieldsE(e->c, fields, locals);
        for (auto& x : e->items) fieldsE(x, fields, locals);
        for (auto& x : e->items2) fieldsE(x, fields, locals);
    }
    void fieldsB(Block& b, const std::set<std::string>& fields, const std::set<std::string>& locals) {
        for (auto& s : b) {
            fieldsE(s->e, fields, locals); fieldsE(s->v, fields, locals);
            for (auto& t : s->targets) fieldsE(t, fields, locals);
            for (auto& c : s->conds) { fieldsE(c.first, fields, locals); fieldsB(c.second, fields, locals); }
            fieldsB(s->body, fields, locals); fieldsB(s->orelse, fields, locals);
        }
    }
    void function(Stmt* f, const std::set<std::string>* fields) {
        std::set<std::string> locals;
        for (auto& pr : f->params) locals.insert(pr.name);
        collectDecl(f->body, locals);
        // przypisania do zmiennych globalnych (zadeklarowanych na poziomie pliku, a nie lokalnie) → global
        std::set<std::string> assigned;
        collectAssigned(f->body, assigned);
        auto g = std::make_unique<Stmt>(SK::Global, f->line);
        for (auto& n : assigned) if (globals.count(n) && !locals.count(n)) g->names.push_back(n);
        if (fields) fieldsB(f->body, *fields, locals);
        if (!g->names.empty()) f->body.insert(f->body.begin(), std::move(g));
    }
};

}  // namespace

/** Zakresy jak w C/C#/Verse: zmienne z poziomu pliku są globalne w funkcjach, pola klasy dostępne bez this/Self,
 *  Start/Update/Draw (Unity) i OnBegin (Verse) działają jak start/update/draw. */
void applyCScoping(Block& b) {
    Scoper sc;
    for (auto& s : b) if (s->k == SK::Assign) for (auto& t : s->targets) if (t->k == EK::Name) sc.globals.insert(t->s);
    for (auto& s : b) {
        if (s->k == SK::Def) sc.function(s.get(), nullptr);
        if (s->k == SK::Class) {
            // pola dziedziczone po Behaviour (ustawia je silnik w add())
            std::set<std::string> fields = {"entity", "transform", "gameObject"};
            for (auto& m : s->body) {
                if (m->k == SK::Assign && m->targets.size() == 1 && m->targets[0]->k == EK::Name) fields.insert(m->targets[0]->s);
                if (m->k == SK::Def && m->name == "__init__")
                    for (auto& st : m->body)
                        if (st->k == SK::Assign && st->targets[0]->k == EK::Attr && st->targets[0]->a->k == EK::Name && st->targets[0]->a->s == "self") fields.insert(st->targets[0]->s);
            }
            for (auto& m : s->body) if (m->k == SK::Def) sc.function(m.get(), &fields);
            // metody Unity w klasach: Update → update, Start → start
            for (auto& m : s->body) if (m->k == SK::Def) {
                if (m->name == "Update") m->name = "update";
                else if (m->name == "Start" || m->name == "Awake") m->name = "start";
                else if (m->name == "OnCollisionEnter" || m->name == "OnCollision") m->name = "on_collision";
            }
        }
    }
    std::set<std::string> defined;
    for (auto& s : b) if (s->k == SK::Def) defined.insert(s->name);
    const char* alias[][2] = {{"start", "Start"}, {"start", "OnBegin"}, {"start", "main"}, {"update", "Update"}, {"draw", "Draw"}, {"draw", "OnGUI"}};
    for (auto& a : alias) {
        if (defined.count(a[1]) && !defined.count(a[0])) {
            auto st = std::make_unique<Stmt>(SK::Assign, 0);
            auto t = std::make_unique<Expr>(EK::Name, 0); t->s = a[0];
            auto v = std::make_unique<Expr>(EK::Name, 0); v->s = a[1];
            st->targets.push_back(std::move(t));
            st->v = std::move(v);
            b.push_back(std::move(st));
            defined.insert(a[0]);
        }
    }
}

Block parseCLike(const std::string& src) {
    CParser p(lexC(src));
    Block b = p.program();
    applyCScoping(b);
    return b;
}

}  // namespace vx
