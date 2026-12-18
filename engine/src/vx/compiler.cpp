// Kompilator drzewa składni do kodu bajtowego VM.
#include <cmath>
#include <set>
#include <unordered_map>

#include "ast.h"
#include "ops.h"
#include "vx.h"

namespace vx {

namespace {

struct Loop { uint32_t start; std::vector<size_t> breaks, continues; size_t tryLevel = 0; };

struct FuncState {
    ObjFunc* fn;
    FuncState* enclosing = nullptr;
    bool module = false;
    std::unordered_map<std::string, int> locals;
    std::set<std::string> globals;
    std::vector<std::string> upvalNames;
    std::vector<Loop> loops;
    /** Aktywne bloki try w tej funkcji (od zewnętrznego): blok finally albo null (sam except). */
    std::vector<const Block*> tries;
};

class Compiler {
public:
    Compiler(VM& vm) : vm(vm) {}

    ObjFunc* module(const Block& body, const std::string& name) {
        ObjFunc* fn = vm.alloc<ObjFunc>();
        vm.roots.push_back(Value::obj(fn));
        fn->name = name;
        fn->globals = vm.compilingGlobals;
        FuncState fs;
        fs.fn = fn;
        fs.module = true;
        cur = &fs;
        for (auto& s : body) stmt(s.get());
        emit(OP_NIL, 0, 0);
        emit(OP_RETURN, 0, 0);
        fn->nlocals = (int)fs.locals.size() + extraLocals(fs);
        vm.roots.pop_back();
        return fn;
    }

private:
    VM& vm;
    FuncState* cur = nullptr;
    int tempCounter = 0;

    static int extraLocals(FuncState&) { return 0; }

    // ------------------------------------------------------------------ emisja
    size_t emit(Op op, uint32_t arg, int line) {
        if (arg > 0xFFFFFF) throw VxError("Script too large (instruction argument overflow)", line);
        cur->fn->code.push_back(enc(op, arg));
        cur->fn->lines.push_back(line);
        return cur->fn->code.size() - 1;
    }
    size_t raw(uint32_t w, int line) { cur->fn->code.push_back(w); cur->fn->lines.push_back(line); return cur->fn->code.size() - 1; }
    uint32_t here() const { return (uint32_t)cur->fn->code.size(); }
    void patch(size_t at, uint32_t target) { cur->fn->code[at] = enc(opOf(cur->fn->code[at]), target); }
    void patchRaw(size_t at, uint32_t v) { cur->fn->code[at] = v; }

    uint32_t constant(Value v) {
        auto& c = cur->fn->consts;
        for (size_t i = 0; i < c.size(); i++) {
            if (c[i].t == v.t && ((v.isNum() && c[i].n == v.n && c[i].fl == v.fl && std::signbit(c[i].n) == std::signbit(v.n)) || (v.isObj() && c[i].o == v.o))) return (uint32_t)i;
        }
        c.push_back(v);
        return (uint32_t)(c.size() - 1);
    }
    uint32_t nameConst(const std::string& s) { return constant(vm.strv(s)); }

    int newTemp() {
        int slot = (int)cur->locals.size();
        cur->locals["\x01t" + std::to_string(tempCounter++)] = slot;
        if (slot + 1 > cur->fn->nlocals) cur->fn->nlocals = slot + 1;
        return slot;
    }

    // ------------------------------------------------------------------ analiza zakresu (jak w Pythonie)
    void collectTarget(Expr* e, std::set<std::string>& out) {
        if (!e) return;
        if (e->k == EK::Name) out.insert(e->s);
        else if (e->k == EK::List || e->k == EK::Tuple) for (auto& x : e->items) collectTarget(x.get(), out);
    }
    void collectExpr(Expr* e, std::set<std::string>& out) {
        if (!e) return;
        if (e->k == EK::ListComp || e->k == EK::DictComp) collectTarget(e->items[0].get(), out);
        if (e->k == EK::Lambda) return;
        if (e->k == EK::Bind) out.insert(e->s);
        collectExpr(e->a.get(), out); collectExpr(e->b.get(), out); collectExpr(e->c.get(), out);
        for (auto& x : e->items) collectExpr(x.get(), out);
        collectExpr(e->starArgs.get(), out); collectExpr(e->starKw.get(), out);
        for (auto& x : e->items2) collectExpr(x.get(), out);
    }
    void collect(const Block& b, std::set<std::string>& out, std::set<std::string>& globs) {
        for (auto& s : b) {
            switch (s->k) {
                case SK::Assign: for (auto& t : s->targets) collectTarget(t.get(), out); collectExpr(s->v.get(), out); break;
                case SK::Aug: collectTarget(s->e.get(), out); break;
                case SK::For: collectTarget(s->e.get(), out); collect(s->body, out, globs); collect(s->orelse, out, globs); break;
                case SK::Def: case SK::Class: out.insert(s->name); break;
                case SK::Import:
                    if (s->names.empty()) out.insert(s->alias.empty() ? s->name.substr(0, s->name.find('.')) : s->alias);
                    else for (auto& n : s->names) if (n != "*") out.insert(n.find('\x01') != std::string::npos ? n.substr(n.find('\x01') + 1) : n);
                    break;
                case SK::Global: for (auto& n : s->names) globs.insert(s->op == "nonlocal" ? "\x02" + n : n); break;
                case SK::If: for (auto& c : s->conds) { collectExpr(c.first.get(), out); collect(c.second, out, globs); } collect(s->orelse, out, globs); break;
                case SK::While: collectExpr(s->e.get(), out); collect(s->body, out, globs); collect(s->orelse, out, globs); break;
                case SK::Try:
                    collect(s->body, out, globs); collect(s->orelse, out, globs); collect(s->fin, out, globs);
                    for (auto& c : s->conds) collect(c.second, out, globs);
                    for (auto& n : s->names) if (!n.empty()) out.insert(n);
                    break;
                case SK::Expr: case SK::Return: case SK::Assert: collectExpr(s->e.get(), out); collectExpr(s->v.get(), out); break;
                default: break;
            }
        }
    }

    // ------------------------------------------------------------------ nazwy
    int resolveUpval(FuncState* fs, const std::string& n) {
        if (!fs->enclosing || fs->enclosing->module) return -1;
        for (size_t i = 0; i < fs->upvalNames.size(); i++) if (fs->upvalNames[i] == n) return (int)i;
        FuncState* enc = fs->enclosing;
        auto it = enc->locals.find(n);
        if (it != enc->locals.end() && !enc->globals.count(n)) {
            fs->upvalNames.push_back(n);
            fs->fn->upvals.push_back({true, (uint16_t)it->second});
            return (int)fs->upvalNames.size() - 1;
        }
        if (enc->globals.count(n)) return -1;
        int up = resolveUpval(enc, n);
        if (up < 0) return -1;
        fs->upvalNames.push_back(n);
        fs->fn->upvals.push_back({false, (uint16_t)up});
        return (int)fs->upvalNames.size() - 1;
    }

    /** Slot zmiennej lokalnej (bez upvalue/globalnej) albo -1. */
    int localSlot(const std::string& n) {
        if (cur->module || cur->globals.count(n)) return -1;
        auto it = cur->locals.find(n);
        return it == cur->locals.end() ? -1 : it->second;
    }

    void loadName(const std::string& n, int line) {
        if (!cur->module && !cur->globals.count(n)) {
            auto it = cur->locals.find(n);
            if (it != cur->locals.end()) { emit(OP_GET_LOCAL, it->second, line); return; }
            int up = resolveUpval(cur, n);
            if (up >= 0) { emit(OP_GET_UPVAL, up, line); return; }
        }
        emit(OP_GET_GLOBAL, nameConst(n), line);
    }

    void storeName(const std::string& n, int line) {
        if (!cur->module && !cur->globals.count(n)) {
            auto it = cur->locals.find(n);
            if (it != cur->locals.end()) { emit(OP_SET_LOCAL, it->second, line); return; }
            int up = resolveUpval(cur, n);
            if (up >= 0) { emit(OP_SET_UPVAL, up, line); return; }
        }
        emit(OP_SET_GLOBAL, nameConst(n), line);
    }

    // Wartość na stosie → cel przypisania (zdejmuje wartość)
    void store(Expr* t) {
        switch (t->k) {
            case EK::Name: storeName(t->s, t->line); break;
            case EK::Attr: expr(t->a.get()); emit(OP_SWAP, 0, t->line); emit(OP_SET_ATTR, nameConst(t->s), t->line); break;
            case EK::Index:
                // stos: val → potrzebujemy obj idx val
                expr(t->a.get()); expr(t->b.get());
                emit(OP_SET_INDEX, 1, t->line);     // arg 1: wartość jest pod obiektem i indeksem
                break;
            case EK::Slice:
                if (t->starArgs) throw VxError("Slice assignment with a step is not supported", t->line);
                expr(t->a.get());
                if (t->b) expr(t->b.get()); else emit(OP_NIL, 0, t->line);
                if (t->c) expr(t->c.get()); else emit(OP_NIL, 0, t->line);
                emit(OP_SET_SLICE, 0, t->line);
                break;
            case EK::List: case EK::Tuple:
                emit(OP_UNPACK, (uint32_t)t->items.size(), t->line);
                for (auto& x : t->items) store(x.get());
                break;
            default: throw VxError("Cannot assign to this expression", t->line);
        }
    }

    // ------------------------------------------------------------------ instrukcje
    void block(const Block& b) { for (auto& s : b) stmt(s.get()); }

    void stmt(Stmt* s) {
        int l = s->line;
        switch (s->k) {
            case SK::Expr:
                expr(s->e.get());
                emit(OP_POP, 0, l);
                break;
            case SK::Assign:
                if (s->targets.size() == 1 && (s->targets[0]->k == EK::Tuple || s->targets[0]->k == EK::List) &&
                    (s->v->k == EK::Tuple || s->v->k == EK::List) && s->v->items.size() == s->targets[0]->items.size() &&
                    s->v->items.size() >= 2 && s->v->items.size() <= 255) {
                    // `a, b = x, y` / `self.x, self.y = x, y`: values straight onto the stack, no tuple object
                    // (same order as Python: all values first, left to right, then the targets left to right)
                    for (auto& x : s->v->items) expr(x.get());
                    emit(OP_REVERSE, (uint32_t)s->v->items.size(), l);
                    for (auto& x : s->targets[0]->items) store(x.get());
                    break;
                }
                expr(s->v.get());
                for (size_t i = 0; i < s->targets.size(); i++) {
                    if (i + 1 < s->targets.size()) emit(OP_DUP, 0, l);
                    store(s->targets[i].get());
                }
                break;
            case SK::Aug: {
                Expr* t = s->e.get();
                uint32_t op = binop(s->op, l);
                if (int sl = t->k == EK::Name ? localSlot(t->s) : -1; sl >= 0 && sl < 0x10000) {
                    expr(s->v.get()); emit(OP_AUG_LOCAL, (uint32_t)sl | (op << 16), l);   // x op= v na zmiennej lokalnej
                } else if (t->k == EK::Name) {
                    loadName(t->s, l); expr(s->v.get()); emit(OP_BIN, op, l); storeName(t->s, l);
                } else if (t->k == EK::Attr) {
                    expr(t->a.get()); emit(OP_DUP, 0, l); emit(OP_GET_ATTR, nameConst(t->s), l);
                    expr(s->v.get()); emit(OP_BIN, op, l);
                    emit(OP_SET_ATTR, nameConst(t->s), l);
                } else if (t->k == EK::Index) {
                    expr(t->a.get()); expr(t->b.get()); emit(OP_DUP2, 0, l); emit(OP_GET_INDEX, 0, l);
                    expr(s->v.get()); emit(OP_BIN, op, l);
                    emit(OP_SET_INDEX, 0, l);
                } else throw VxError("Cannot modify this expression", l);
                break;
            }
            case SK::If: {
                std::vector<size_t> ends;
                for (auto& c : s->conds) {
                    expr(c.first.get());
                    size_t jf = emit(OP_JUMP_IF_FALSE, 0, l);
                    block(c.second);
                    ends.push_back(emit(OP_JUMP, 0, l));
                    patch(jf, here());
                }
                block(s->orelse);
                for (auto e : ends) patch(e, here());
                break;
            }
            case SK::While: {
                uint32_t start = here();
                cur->loops.push_back({start, {}, {}, cur->tries.size()});
                expr(s->e.get());
                size_t jf = emit(OP_JUMP_IF_FALSE, 0, l);
                block(s->body);
                emit(OP_JUMP, start, l);
                patch(jf, here());
                block(s->orelse);
                endLoop(start);
                break;
            }
            case SK::For: {
                int it = newTemp();
                expr(s->v.get());
                emit(OP_GET_ITER, 0, l);
                emit(OP_SET_LOCAL, it, l);
                uint32_t start = here();
                cur->loops.push_back({start, {}, {}, cur->tries.size()});
                int vs = s->e->k == EK::Name ? localSlot(s->e->s) : -1;
                size_t fi;
                if (vs >= 0 && vs < 0x1000 && it < 0x1000) { fi = emit(OP_FOR_LOCAL, (uint32_t)it | ((uint32_t)vs << 12), l); raw(0, l); }
                else { fi = emit(OP_FOR_ITER, it, l); raw(0, l); store(s->e.get()); }
                block(s->body);
                emit(OP_JUMP, start, l);
                patchRaw(fi + 1, here());
                block(s->orelse);
                endLoop(start);
                break;
            }
            case SK::Break:
                if (cur->loops.empty()) throw VxError("'break' outside loop", l);
                unwindTries(cur->loops.back().tryLevel, l);
                cur->loops.back().breaks.push_back(emit(OP_JUMP, 0, l));
                break;
            case SK::Continue:
                if (cur->loops.empty()) throw VxError("'continue' outside loop", l);
                unwindTries(cur->loops.back().tryLevel, l);
                emit(OP_JUMP, cur->loops.back().start, l);
                break;
            case SK::Pass: case SK::Global: break;
            case SK::Return:
                if (cur->module) throw VxError("'return' outside function", l);
                if (s->e) expr(s->e.get()); else emit(OP_NIL, 0, l);
                unwindTries(0, l);
                emit(OP_RETURN, 0, l);
                break;
            case SK::Def:
                for (auto& d : s->decos) expr(d.get());
                function(s->name, s->params, s->body, nullptr, l, false);
                for (size_t i = 0; i < s->decos.size(); i++) emit(OP_CALL, 1, l);
                storeName(s->name, l);
                break;
            case SK::Class: classDef(s); break;
            case SK::Import:
                if (s->names.empty() && s->alias.empty() && s->name.find('.') != std::string::npos)
                    throw VxError("Use 'import " + s->name + " as name' or 'from " + s->name + " import x'", l);
                emit(OP_IMPORT, nameConst(s->name), l);
                if (s->names.empty()) storeName(s->alias.empty() ? s->name.substr(0, s->name.find('.')) : s->alias, l);
                else if (s->names.size() == 1 && s->names[0] == "*") emit(OP_IMPORT_STAR, 0, l);
                else {
                    for (auto& n : s->names) {
                        size_t sep = n.find('\x01');
                        std::string src = n.substr(0, sep), dst = sep == std::string::npos ? n : n.substr(sep + 1);
                        emit(OP_DUP, 0, l); emit(OP_GET_ATTR, nameConst(src), l); storeName(dst, l);
                    }
                    emit(OP_POP, 0, l);
                }
                break;
            case SK::Del: {
                Expr* t = s->e.get();
                if (t->k == EK::Index) { expr(t->a.get()); expr(t->b.get()); emit(OP_DEL_INDEX, 0, l); }
                else if (t->k == EK::Name) { emit(OP_NIL, 0, l); storeName(t->s, l); }
                else throw VxError("del supports a list/dict item or a variable", l);
                break;
            }
            case SK::Assert: {
                expr(s->e.get());
                size_t jf = emit(OP_JUMP_IF_FALSE, 0, l);
                size_t jok = emit(OP_JUMP, 0, l);
                patch(jf, here());
                loadName("AssertionError", l);
                if (s->v) { expr(s->v.get()); emit(OP_CALL, 1, l); } else emit(OP_CALL, 0, l);
                emit(OP_RAISE, 0, l);
                patch(jok, here());
                break;
            }
            case SK::Raise:
                if (s->e) { expr(s->e.get()); emit(OP_RAISE, 0, l); }
                else emit(OP_RAISE, 1, l);          // samo raise: ponownie zgłasza obsługiwany błąd
                break;
            case SK::Try: {
                // [finally: TRY_BEGIN F] [except: TRY_BEGIN H] ciało [TRY_END] else … JUMP koniec
                // H: (błąd na stosie) dopasowanie klauzul except; brak dopasowania → RAISE (dalej do F)
                // F: (błąd na stosie) finally; RAISE.   Koniec: [TRY_END F] finally
                bool hasFin = !s->fin.empty();
                size_t fb = 0;
                if (hasFin) { fb = emit(OP_TRY_BEGIN, 0, l); cur->tries.push_back(&s->fin); }
                if (!s->conds.empty()) {
                    size_t tb = emit(OP_TRY_BEGIN, 0, l);
                    cur->tries.push_back(nullptr);
                    block(s->body);
                    cur->tries.pop_back();
                    emit(OP_TRY_END, 0, l);
                    block(s->orelse);
                    std::vector<size_t> ends{emit(OP_JUMP, 0, l)};
                    patch(tb, here());
                    bool catchAll = false;
                    for (size_t i = 0; i < s->conds.size() && !catchAll; i++) {
                        auto& [type, body] = s->conds[i];
                        size_t jf = 0;
                        if (type) { emit(OP_DUP, 0, l); expr(type.get()); emit(OP_EXC_MATCH, 0, l); jf = emit(OP_JUMP_IF_FALSE, 0, l); }
                        else catchAll = true;
                        if (!s->names[i].empty()) storeName(s->names[i], l); else emit(OP_POP, 0, l);
                        block(body);
                        ends.push_back(emit(OP_JUMP, 0, l));
                        if (type) patch(jf, here());
                    }
                    if (!catchAll) emit(OP_RAISE, 0, l);     // żadna klauzula nie pasuje – błąd idzie dalej
                    for (auto j : ends) patch(j, here());
                } else block(s->body);
                if (hasFin) {
                    cur->tries.pop_back();
                    emit(OP_TRY_END, 0, l);
                    size_t jn = emit(OP_JUMP, 0, l);
                    patch(fb, here());
                    block(s->fin);
                    emit(OP_RAISE, 0, l);
                    patch(jn, here());
                    block(s->fin);
                }
                break;
            }
        }
    }

    /** Przed break/continue/return: zdejmuje bloki try do poziomu `level` i wykonuje ich finally. */
    void unwindTries(size_t level, int l) {
        if (cur->tries.size() <= level) return;
        auto saved = cur->tries;
        for (size_t i = saved.size(); i-- > level;) {
            emit(OP_TRY_END, 0, l);
            cur->tries.resize(i);
            if (saved[i]) block(*saved[i]);
        }
        cur->tries = saved;
    }

    void endLoop(uint32_t start) {
        Loop lp = std::move(cur->loops.back());
        cur->loops.pop_back();
        for (auto b : lp.breaks) patch(b, here());
        (void)start;
    }

    void classDef(Stmt* s) {
        int l = s->line;
        for (auto& d : s->decos) expr(d.get());
        emit(OP_CLASS, nameConst(s->name), l);
        for (auto& b : s->targets) { expr(b.get()); emit(OP_INHERIT, 0, l); }
        std::set<std::string> members;          // names already defined in this class body (for @name.setter)
        for (auto& m : s->body) {
            if (m->k == SK::Def) {
                std::vector<Expr*> ds;
                for (auto& d : m->decos) ds.push_back(d.get());     // staticmethod/classmethod/property are real descriptors
                for (size_t k = 0; k < ds.size(); k++) {
                    Expr* d = ds[k];
                    // @celsius.setter refers to a member defined earlier in this class: take it from the class object
                    if (d->k == EK::Attr && d->a->k == EK::Name && members.count(d->a->s)) {
                        emit(OP_PICK, (uint32_t)k, d->line);                     // the class is k slots below the top
                        emit(OP_GET_ATTR, nameConst(d->a->s), d->line);
                        emit(OP_GET_ATTR, nameConst(d->s), d->line);
                    } else expr(d);
                }
                function(m->name, m->params, m->body, nullptr, m->line, true);
                for (size_t i = 0; i < ds.size(); i++) emit(OP_CALL, 1, m->line);
                emit(OP_METHOD, nameConst(m->name), m->line);
                members.insert(m->name);
            } else if (m->k == SK::Assign && m->targets.size() == 1 && m->targets[0]->k == EK::Name) {
                expr(m->v.get());
                emit(OP_METHOD, nameConst(m->targets[0]->s), m->line);
            } else if (m->k == SK::Class || m->k == SK::Pass || m->k == SK::Expr) {
                // klasy zagnieżdżone i opisy pomijamy
            } else throw VxError("A class body may contain only methods (def) and attributes (name = value)", m->line);
        }
        for (size_t i = 0; i < s->decos.size(); i++) emit(OP_CALL, 1, l);
        storeName(s->name, l);
    }

    void function(const std::string& name, const std::vector<Param>& params, const Block& body, Expr* lambdaBody, int line, bool method) {
        // Wartości domyślne liczone w zakresie definicji
        int nd = 0;
        for (auto& p : params) if (p.def) { expr(p.def.get()); nd++; }
        ObjFunc* fn = vm.alloc<ObjFunc>();
        uint32_t k = constant(Value::obj(fn));
        fn->name = name;
        fn->globals = vm.compilingGlobals;
        fn->ndefaults = nd;
        fn->isMethod = method;
        FuncState fs;
        fs.fn = fn;
        fs.enclosing = cur;
        // zwykłe parametry w slotach 0..n-1, potem *args i **kwargs
        int npos = -1;
        for (auto& p : params) {
            if (p.star == 1) { npos = (int)fs.locals.size(); continue; }
            if (p.star) continue;
            if (fs.locals.count(p.name)) throw VxError("Duplicate parameter '" + p.name + "'", line);
            fs.locals[p.name] = (int)fs.locals.size();
            fn->paramNames.push_back(vm.str(p.name));
        }
        fn->nparams = (int)fs.locals.size();
        for (auto& p : params) {
            if (!p.star) continue;
            if (fs.locals.count(p.name)) throw VxError("Duplicate parameter '" + p.name + "'", line);
            int slot = (int)fs.locals.size();
            fs.locals[p.name] = slot;
            if (p.star == 1) fn->varargs = slot; else fn->varkw = slot;
        }
        fn->npos = npos >= 0 ? npos : fn->nparams;
        std::set<std::string> assigned, globs;
        if (lambdaBody) { collectExpr(lambdaBody, assigned); } else collect(body, assigned, globs);
        for (auto& g : globs) if (g[0] != '\x02') fs.globals.insert(g);
        for (auto& n : assigned) if (!globs.count(n) && !globs.count("\x02" + n) && !fs.locals.count(n)) fs.locals[n] = (int)fs.locals.size();
        fn->nlocals = (int)fs.locals.size();
        FuncState* saved = cur;
        cur = &fs;
        if (lambdaBody) { expr(lambdaBody); emit(OP_RETURN, 0, line); }
        else { block(body); emit(OP_NIL, 0, line); emit(OP_RETURN, 0, line); }
        if ((int)fs.locals.size() > fn->nlocals) fn->nlocals = (int)fs.locals.size();
        cur = saved;
        emit(OP_CLOSURE, k | ((uint32_t)nd << 16), line);
    }

    // ------------------------------------------------------------------ wyrażenia
    uint32_t binop(const std::string& o, int l) {
        static const std::unordered_map<std::string, BinOp> ops = {
            {"+", B_ADD}, {"-", B_SUB}, {"*", B_MUL}, {"/", B_DIV}, {"//", B_IDIV}, {"%", B_MOD}, {"**", B_POW}, {"@", B_MATMUL},
            {"&", B_AND}, {"|", B_OR}, {"^", B_XOR}, {"<<", B_SHL}, {">>", B_SHR}};
        if (auto it = ops.find(o); it != ops.end()) return it->second;
        throw VxError("Unknown operator " + o, l);
    }
    uint32_t cmpop(const std::string& o) {
        static const std::unordered_map<std::string, CmpOp> ops = {
            {"<", C_LT}, {">", C_GT}, {"<=", C_LE}, {">=", C_GE}, {"==", C_EQ}, {"!=", C_NE}, {"in", C_IN}, {"is", C_IS}, {"is not", C_IS_NOT}};
        auto it = ops.find(o);
        return it != ops.end() ? it->second : C_NOT_IN;
    }

    void expr(Expr* e) {
        int l = e->line;
        switch (e->k) {
            case EK::Num: {
                if (!e->isFloat && std::fabs(e->num) >= 9007199254740992.0 && !e->s.empty()) {   // exact big integer literal
                    Value big;
                    if (parseBigInt(vm, e->s, big)) { emit(OP_CONST, constant(big), l); break; }
                }
                emit(OP_CONST, constant(Value::numf(e->num, e->isFloat)), l);
                break;
            }
            case EK::Str: emit(OP_CONST, constant(vm.strv(e->s)), l); break;
            case EK::Bytes: emit(OP_CONST, constant(vm.bytes(e->s)), l); break;
            case EK::Bind:      // name := value   (num == 1: the expression's value is True – used by match patterns)
                expr(e->a.get());
                emit(OP_DUP, 0, l);
                storeName(e->s, l);
                if (e->num == 1) { emit(OP_POP, 0, l); emit(OP_TRUE, 0, l); }
                break;
            case EK::Nil: emit(OP_NIL, 0, l); break;
            case EK::True: emit(OP_TRUE, 0, l); break;
            case EK::False: emit(OP_FALSE, 0, l); break;
            case EK::Name: loadName(e->s, l); break;
            case EK::FStr: {
                int n = 0;
                for (size_t i = 0; i < e->items.size(); i++) {
                    if (!e->texts[i].empty()) { emit(OP_CONST, constant(vm.strv(e->texts[i])), l); n++; }
                    expr(e->items[i].get());
                    emit(OP_FORMAT, e->fmts[i].empty() ? 0xFFFFFF : constant(vm.strv(e->fmts[i])), l);
                    n++;
                }
                if (!e->texts.back().empty()) { emit(OP_CONST, constant(vm.strv(e->texts.back())), l); n++; }
                emit(OP_BUILD_STRING, n, l);
                break;
            }
            case EK::List: for (auto& x : e->items) expr(x.get()); emit(OP_BUILD_LIST, (uint32_t)e->items.size(), l); break;
            case EK::Tuple: for (auto& x : e->items) expr(x.get()); emit(OP_BUILD_TUPLE, (uint32_t)e->items.size(), l); break;
            case EK::Set: for (auto& x : e->items) expr(x.get()); emit(OP_BUILD_SET, (uint32_t)e->items.size(), l); break;
            case EK::Yield:
                if (cur->module) throw VxError("'yield' outside function", l);
                cur->fn->isGenerator = true;
                if (e->a) expr(e->a.get()); else emit(OP_NIL, 0, l);
                emit(OP_YIELD, 0, l);           // leaves the value sent in (None) on the stack
                break;
            case EK::YieldFrom:
                if (cur->module) throw VxError("'yield' outside function", l);
                cur->fn->isGenerator = true;
                expr(e->a.get());
                emit(OP_GET_ITER, 0, l);
                emit(OP_YIELD_FROM, 0, l);      // repeats itself until the inner iterator ends; then None
                break;
            case EK::Dict:
                for (size_t i = 0; i < e->items.size(); i++) { expr(e->items2[i].get()); expr(e->items[i].get()); }
                emit(OP_BUILD_DICT, (uint32_t)e->items.size(), l);
                break;
            case EK::Unary:
                expr(e->a.get());
                emit(e->s == "not" ? OP_NOT : e->s == "-" ? OP_NEG : e->s == "~" ? OP_BNOT : OP_POS, 0, l);
                break;
            case EK::Bin: {
                expr(e->a.get());
                uint32_t op = binop(e->s, l);
                if (e->b->k == EK::Num && (e->b->isFloat || std::fabs(e->b->num) < 9007199254740992.0)) { uint32_t k = constant(Value::numf(e->b->num, e->b->isFloat)); if (k < 0x100000) { emit(OP_BIN_K, op | (k << 4), l); break; } }
                expr(e->b.get());
                emit(OP_BIN, op, l);
                break;
            }
            case EK::And: { expr(e->a.get()); size_t j = emit(OP_JUMP_IF_FALSE_KEEP, 0, l); emit(OP_POP, 0, l); expr(e->b.get()); patch(j, here()); break; }
            case EK::Or: { expr(e->a.get()); size_t j = emit(OP_JUMP_IF_TRUE_KEEP, 0, l); emit(OP_POP, 0, l); expr(e->b.get()); patch(j, here()); break; }
            case EK::Compare: {
                if (e->ops.size() == 1) {
                    expr(e->items[0].get());
                    uint32_t c = cmpop(e->ops[0]);
                    if (e->items[1]->k == EK::Num && c <= C_NE && (e->items[1]->isFloat || std::fabs(e->items[1]->num) < 9007199254740992.0)) { uint32_t k = constant(Value::numf(e->items[1]->num, e->items[1]->isFloat)); if (k < 0x100000) { emit(OP_CMP_K, c | (k << 4), l); break; } }
                    expr(e->items[1].get());
                    emit(OP_CMP, c, l);
                    break;
                }
                int t = newTemp();
                std::vector<size_t> ends;
                expr(e->items[0].get());
                for (size_t i = 0; i < e->ops.size(); i++) {
                    expr(e->items[i + 1].get());
                    bool last = i + 1 == e->ops.size();
                    if (!last) { emit(OP_DUP, 0, l); emit(OP_SET_LOCAL, t, l); }
                    emit(OP_CMP, cmpop(e->ops[i]), l);
                    if (!last) { ends.push_back(emit(OP_JUMP_IF_FALSE_KEEP, 0, l)); emit(OP_POP, 0, l); emit(OP_GET_LOCAL, t, l); }
                }
                for (auto j : ends) patch(j, here());
                break;
            }
            case EK::Cond: {
                expr(e->c.get());
                size_t jf = emit(OP_JUMP_IF_FALSE, 0, l);
                expr(e->a.get());
                size_t je = emit(OP_JUMP, 0, l);
                patch(jf, here());
                expr(e->b.get());
                patch(je, here());
                break;
            }
            case EK::Call: call(e); break;
            case EK::Index: expr(e->a.get()); expr(e->b.get()); emit(OP_GET_INDEX, 0, l); break;
            case EK::Slice:
                expr(e->a.get());
                if (e->b) expr(e->b.get()); else emit(OP_NIL, 0, l);
                if (e->c) expr(e->c.get()); else emit(OP_NIL, 0, l);
                if (e->starArgs) expr(e->starArgs.get()); else emit(OP_NIL, 0, l);
                emit(OP_SLICE, 0, l);
                break;
            case EK::Attr:
                if (isSuper(e->a.get())) { loadSelf(l); emit(OP_GET_SUPER, nameConst(e->s), l); break; }
                if (int sl = e->a->k == EK::Name ? localSlot(e->a->s) : -1; sl >= 0 && sl < 0x100) {
                    uint32_t k = nameConst(e->s);
                    if (k < 0x10000) { emit(OP_LOCAL_ATTR, (uint32_t)sl | (k << 8), l); break; }     // self.x
                }
                expr(e->a.get());
                emit(OP_GET_ATTR, nameConst(e->s), l);
                break;
            case EK::Lambda: function("<lambda>", e->params, Block(), e->a.get(), l, false); break;
            case EK::ListComp: case EK::DictComp: comprehension(e); break;
        }
    }

    bool isSuper(Expr* e) { return e->k == EK::Call && e->a->k == EK::Name && e->a->s == "super"; }
    void loadSelf(int l) {
        if (cur->module || !cur->fn->isMethod || cur->fn->nparams == 0) throw VxError("super() works only inside a method", l);
        emit(OP_GET_LOCAL, 0, l);
    }

    void call(Expr* e) {
        int l = e->line;
        if (e->starArgs || e->starKw) {
            // f(a, *lista, k=1, **słownik) → fn, [a], lista|None, {k: 1}, słownik|None, CALL_EX
            expr(e->a.get());
            for (auto& x : e->items) expr(x.get());
            emit(OP_BUILD_LIST, (uint32_t)e->items.size(), l);
            if (e->starArgs) expr(e->starArgs.get()); else emit(OP_NIL, 0, l);
            for (size_t i = 0; i < e->ops.size(); i++) { emit(OP_CONST, nameConst(e->ops[i]), l); expr(e->items2[i].get()); }
            emit(OP_BUILD_DICT, (uint32_t)e->ops.size(), l);
            if (e->starKw) expr(e->starKw.get()); else emit(OP_NIL, 0, l);
            emit(OP_CALL_EX, 0, l);
            return;
        }
        bool kw = !e->ops.empty();
        if (e->a->k == EK::Attr && !kw) {
            // obj.metoda(args) – bez tworzenia obiektu metody
            if (isSuper(e->a->a.get())) { loadSelf(l); emit(OP_GET_SUPER, nameConst(e->a->s), l); }
            else {
                expr(e->a->a.get());
                for (auto& x : e->items) expr(x.get());
                emit(OP_INVOKE, (uint32_t)e->items.size(), l);
                raw(nameConst(e->a->s), l);
                return;
            }
        } else expr(e->a.get());
        for (auto& x : e->items) expr(x.get());
        if (kw) {
            for (auto& x : e->items2) expr(x.get());
            ObjList* names = vm.list();
            vm.roots.push_back(Value::obj(names));
            for (auto& n : e->ops) names->v.push_back(vm.strv(n));
            uint32_t k = constant(Value::obj(names));
            vm.roots.pop_back();
            emit(OP_CALL_KW, (uint32_t)e->items.size() | ((uint32_t)e->ops.size() << 12), l);
            raw(k, l);
        } else emit(OP_CALL, (uint32_t)e->items.size(), l);
    }

    void comprehension(Expr* e) {
        int l = e->line;
        bool dict = e->k == EK::DictComp;
        int acc = newTemp(), it = newTemp();
        emit(dict ? OP_BUILD_DICT : OP_BUILD_LIST, 0, l);
        emit(OP_SET_LOCAL, acc, l);
        expr(e->b.get());
        emit(OP_GET_ITER, 0, l);
        emit(OP_SET_LOCAL, it, l);
        uint32_t start = here();
        size_t fi = emit(OP_FOR_ITER, it, l);
        raw(0, l);
        store(e->items[0].get());
        size_t jf = 0;
        if (e->c) { expr(e->c.get()); jf = emit(OP_JUMP_IF_FALSE, 0, l); }
        if (dict) { expr(e->items2[0].get()); expr(e->a.get()); emit(OP_DICT_SET, acc, l); }
        else { expr(e->a.get()); emit(OP_LIST_APPEND, acc, l); }
        if (e->c) patch(jf, here());
        emit(OP_JUMP, start, l);
        patchRaw(fi + 1, here());
        emit(OP_GET_LOCAL, acc, l);
    }
};

}  // namespace

ObjFunc* compile(VM& vm, const std::string& src, const std::string& name) {
    Block b = parseVx(src);
    Compiler c(vm);
    return c.module(b, name);
}

ObjFunc* compileBlock(VM& vm, const Block& b, const std::string& name) {
    Compiler c(vm);
    return c.module(b, name);
}

}  // namespace vx
