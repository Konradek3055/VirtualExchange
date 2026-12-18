// VX – maszyna wirtualna skryptów silnika VirtualExchange Engine.
//
// Własny język VX (wcięcia, def, class, listy, słowniki, f-stringi, wyrażenia listowe) kompilowany
// do kodu bajtowego i wykonywany przez własną VM.
//
// Piaskownica: skrypt nie ma dostępu do plików, sieci ani systemu – tylko do funkcji, które zarejestruje
// gospodarz (silnik). Limity: instrukcje na jedno wejście do VM, głębokość wywołań, rozmiar list/napisów,
// pamięć obiektów.
#pragma once

#include <cstdint>
#include <cstddef>
#include <functional>
#include <memory>
#include <random>
#include <stdexcept>
#include <string>
#include <string_view>
#include <new>
#include <unordered_map>
#include <vector>

#if defined(_MSC_VER)
#define VX_INLINE __forceinline
#else
#define VX_INLINE inline __attribute__((always_inline))
#endif

namespace vx {

struct Obj;
struct VM;


enum class VT : uint8_t { Nil, Bool, Num, Obj };

struct Value {
    VT t = VT::Nil;
    bool fl = false;        // number is a float (1.0, 2/1, math.sqrt…); otherwise an int-like number (exact up to 2^53)
    union { bool b; double n; Obj* o; };
    Value() : n(0) {}
    static Value nil() { return Value(); }
    static Value boolean(bool v) { Value x; x.t = VT::Bool; x.b = v; return x; }
    static Value num(double v) { Value x; x.t = VT::Num; x.n = v; return x; }
    static Value fnum(double v) { Value x; x.t = VT::Num; x.fl = true; x.n = v; return x; }
    static Value numf(double v, bool isFloat) { Value x; x.t = VT::Num; x.fl = isFloat; x.n = v; return x; }
    static Value obj(Obj* v) { Value x; x.t = VT::Obj; x.o = v; return x; }
    bool isNil() const { return t == VT::Nil; }
    bool isNum() const { return t == VT::Num; }
    bool isBool() const { return t == VT::Bool; }
    bool isObj() const { return t == VT::Obj; }
};

enum class OT : uint8_t { Str, List, Dict, Func, Closure, Upval, Native, Class, Inst, Bound, Range, Iter, Vec, Gen, Desc, Lazy, Bytes, BigInt };

struct Obj {
    OT type;
    bool marked = false;
    uint8_t pool = 0;       // klasa rozmiaru w puli VM (0 = zwykłe new/delete)
    uint32_t bigSize = 0;   // rozmiar dużego obiektu poza pulą (rozliczany w limicie pamięci)
    Obj* next = nullptr;
    explicit Obj(OT t) : type(t) {}
    virtual ~Obj() = default;
};

struct ObjStr : Obj {
    std::string s;
    size_t hash;
    // Strings up to INTERN_MAX bytes are interned (one object per text, equality = same pointer, hash known).
    // Longer ones are not: equal by content, hash computed on first use, and while a single local variable owns one
    // (`s += x` in a loop) it is appended in place instead of copied – O(n) instead of O(n²).
    bool interned = true;
    bool hashed = true;
    bool owned = false;
    ObjStr(std::string v, size_t h) : Obj(OT::Str), s(std::move(v)), hash(h) {}
    size_t getHash() { if (!hashed) { hash = std::hash<std::string>()(s); hashed = true; } return hash; }
};
constexpr size_t INTERN_MAX = 256;

struct ValueHash { size_t operator()(const Value& v) const; };
struct ValueEq { bool operator()(const Value& a, const Value& b) const; };

using ValVec = std::vector<Value>;     // tablica wartości (listy, słowniki); zwykły alokator – własna pula nie dała stałego zysku

struct ObjList : Obj {
    ValVec v;
    bool tuple = false;
    ObjList() : Obj(OT::List) {}
};

/** Słownik z zachowaną kolejnością wstawiania (jak w Pythonie).
 *  Małe słowniki (do SMALL elementów) bez tablicy mieszającej – szukanie liniowe jest szybsze i nie alokuje. */
struct ObjDict : Obj {
    static constexpr size_t SMALL = 8;
    ValVec keys, vals;
    bool isSet = false;     // zbiór: te same struktury, wartości nieużywane
    // Open-addressing index over keys (0 = empty, otherwise position + 1); empty while the dict is small.
    // One allocation for the whole table instead of one node per key (std::unordered_map).
    std::vector<uint32_t> index;
    ObjDict() : Obj(OT::Dict) {}
    static size_t mix(size_t h) { h ^= h >> 33; h *= 0xff51afd7ed558ccdULL; h ^= h >> 33; return h; }
    size_t slot(const Value& k) const {
        if (index.empty()) {
            const size_t n = keys.size();
            if (k.t == VT::Obj && k.o->type == OT::Str && ((ObjStr*)k.o)->interned) {     // interned text: same object = same key
                for (size_t i = 0; i < n; i++) if (keys[i].t == VT::Obj && keys[i].o == k.o) return i;
                return SIZE_MAX;
            }
            if (k.t == VT::Num) {
                for (size_t i = 0; i < n; i++) if (keys[i].t == VT::Num && keys[i].n == k.n) return i;
                return SIZE_MAX;
            }
            ValueEq eq;
            for (size_t i = 0; i < n; i++) if (eq(keys[i], k)) return i;
            return SIZE_MAX;
        }
        ValueEq eq;
        size_t mask = index.size() - 1;
        for (size_t h = mix(ValueHash()(k)) & mask;; h = (h + 1) & mask) {
            uint32_t e = index[h];
            if (!e) return SIZE_MAX;
            if (eq(keys[e - 1], k)) return e - 1;
        }
    }
    Value* find(const Value& k) { size_t i = slot(k); return i == SIZE_MAX ? nullptr : &vals[i]; }
    void set(const Value& k, const Value& v) {
        size_t i = slot(k);
        if (i != SIZE_MAX) { vals[i] = v; return; }
        keys.push_back(k); vals.push_back(v);
        if (!index.empty()) { if (keys.size() * 2 > index.size()) reindex(index.size() * 2); else insertIndex(keys.size() - 1); }
        else if (keys.size() > SMALL) reindex(32);
    }
    bool erase(const Value& k) {
        size_t i = slot(k);
        if (i == SIZE_MAX) return false;
        keys.erase(keys.begin() + i); vals.erase(vals.begin() + i);
        if (!index.empty()) reindex(index.size());       // positions after i moved
        return true;
    }
    void clear() { keys.clear(); vals.clear(); index.clear(); }
private:
    void insertIndex(size_t i) {
        size_t mask = index.size() - 1;
        size_t h = mix(ValueHash()(keys[i])) & mask;
        while (index[h]) h = (h + 1) & mask;
        index[h] = (uint32_t)(i + 1);
    }
    void reindex(size_t n) {
        while (n < keys.size() * 2) n *= 2;
        index.assign(n, 0);
        for (size_t i = 0; i < keys.size(); i++) insertIndex(i);
    }
};

struct UpvalDesc { bool local; uint16_t index; };

struct ObjFunc : Obj {
    std::string name;
    int nparams = 0;            // łącznie z domyślnymi
    int ndefaults = 0;
    int nlocals = 0;
    std::vector<ObjStr*> paramNames;
    std::vector<uint32_t> code;
    std::vector<int> lines;
    std::vector<Value> consts;
    std::vector<UpvalDesc> upvals;
    std::vector<uint32_t> gcache;   // pamięć podręczna zmiennych globalnych: stała → indeks w globals + 1
    bool isMethod = false;
    bool isGenerator = false;   // contains yield: calling it returns a generator
    int npos = 0;               // parametry pozycyjne przed *args
    ObjDict* globals = nullptr; // module globals (nullptr = the VM's root globals)
    int varargs = -1, varkw = -1;   // sloty *args / **kwargs (−1: brak)
    ObjFunc() : Obj(OT::Func) {}
};

struct ObjUpval : Obj {
    Value* loc;
    Value closed;
    ObjUpval* nextOpen = nullptr;
    explicit ObjUpval(Value* l) : Obj(OT::Upval), loc(l) {}
};

struct ObjClass;

struct ObjClosure : Obj {
    ObjFunc* fn;
    std::vector<ObjUpval*> up;
    std::vector<Value> defaults;
    ObjClass* owner = nullptr;      // klasa metody (dla super())
    explicit ObjClosure(ObjFunc* f) : Obj(OT::Closure), fn(f) {}
};

using KwArgs = std::vector<std::pair<ObjStr*, Value>>;
using NativeFn = std::function<Value(VM&, int argc, Value* args, const KwArgs* kw)>;

struct ObjNative : Obj {
    std::string name;
    NativeFn fn;
    Value self;                       // dla metod typów wbudowanych
    ObjNative(std::string n, NativeFn f) : Obj(OT::Native), name(std::move(n)), fn(std::move(f)) {}
};

struct ObjClass : Obj {
    ObjStr* name;
    ObjClass* base = nullptr;                     // first base (kept for simple single-inheritance code paths)
    std::vector<ObjClass*> bases;                 // all bases, in declaration order
    std::vector<ObjClass*> mro;                   // C3 linearisation: this class first (empty = only this class)
    std::unordered_map<ObjStr*, Value> methods;   // methods and class attributes
    uint32_t fieldHint = 0;                       // most fields an instance had: new instances reserve this many
    bool hasProp = false;                         // a property was stored here (setattr must check descriptors)
    bool anyProp() const {
        if (mro.empty()) return hasProp;
        for (ObjClass* c : mro) if (c->hasProp) return true;
        return false;
    }
    explicit ObjClass(ObjStr* n) : Obj(OT::Class), name(n) {}
    Value* lookup(ObjStr* k) {
        if (mro.empty()) { auto it = methods.find(k); return it == methods.end() ? nullptr : &it->second; }
        for (ObjClass* c : mro) { auto it = c->methods.find(k); if (it != c->methods.end()) return &it->second; }
        return nullptr;
    }
    /** Lookup starting after class `after` in this class's MRO (for super()). */
    Value* lookupAfter(ObjClass* after, ObjStr* k) {
        bool past = false;
        for (ObjClass* c : mro.empty() ? std::vector<ObjClass*>{this} : mro) {
            if (past) { auto it = c->methods.find(k); if (it != c->methods.end()) return &it->second; }
            if (c == after) past = true;
        }
        return nullptr;
    }
    bool isSubclassOf(const ObjClass* k) const {
        if (k == this) return true;
        for (ObjClass* c : mro) if (c == k) return true;
        return false;
    }
};

/** Exact integer outside ±2^53 (sign + magnitude, base 2^32). Smaller integers are plain numbers. */
struct ObjBigInt : Obj {
    bool neg = false;
    std::vector<uint32_t> mag;
    ObjBigInt() : Obj(OT::BigInt) {}
};
struct VM;
bool isIntLike(Value v);
double bigToDouble(Value v);
bool bigArith(VM& vm, int op, Value a, Value b, Value& out);
int bigCompare(VM& vm, Value a, Value b);
std::string bigToString(Value v);
size_t bigHash(Value v);
bool parseBigInt(VM& vm, const std::string& s, Value& out);

/** Immutable byte string (Python `bytes`): b"..." literals, str.encode(), bytes(...). Not interned. */
struct ObjBytes : Obj {
    std::string data;
    explicit ObjBytes(std::string d) : Obj(OT::Bytes), data(std::move(d)) {}
};

/** Lazy iterator of map / filter / zip / enumerate: produces items only while being iterated (like Python). */
struct ObjLazy : Obj {
    enum Kind : uint8_t { Map, Filter, Zip, Enumerate } kind;
    Value fn;                   // map/filter function (filter: None = truthiness)
    std::vector<Value> its;     // source iterators (ObjIter)
    double counter = 0;         // enumerate
    bool done = false;
    explicit ObjLazy(Kind k) : Obj(OT::Lazy), kind(k) {}
};

/** Descriptor stored in a class: staticmethod, classmethod or property (getter + optional setter). */
struct ObjDesc : Obj {
    enum Kind : uint8_t { Static, ClassMethod, Property } kind;
    Value fn, setter;
    ObjDesc(Kind k, Value f) : Obj(OT::Desc), kind(k), fn(f) {}
};

/** Pola obiektu: tablica par (kolejność dodania) + przy większej liczbie pól mały indeks mieszający.
 *  Bez alokacji na każde pole (std::unordered_map alokuje węzeł na pole) – tworzenie obiektów jest kilka razy szybsze. */
class FieldMap {
public:
    using Entry = std::pair<ObjStr*, Value>;
    using iterator = std::vector<Entry>::iterator;
    iterator begin() { return items.begin(); }
    iterator end() { return items.end(); }
    size_t size() const { return items.size(); }
    bool empty() const { return items.empty(); }
    iterator find(ObjStr* k) {
        if (table.empty()) {
            for (auto it = items.begin(); it != items.end(); ++it) if (it->first == k) return it;
            return items.end();
        }
        size_t mask = table.size() - 1;
        for (size_t h = hash(k) & mask;; h = (h + 1) & mask) {
            uint32_t i = table[h];
            if (i == 0) return items.end();
            if (items[i - 1].first == k) return items.begin() + (i - 1);
        }
    }
    size_t count(ObjStr* k) { return find(k) != end() ? 1 : 0; }
    void reserve(size_t n) { items.reserve(n); }
    Value& operator[](ObjStr* k) {
        auto it = find(k);
        if (it != items.end()) return it->second;
        items.emplace_back(k, Value());
        if (!table.empty()) { if (items.size() * 2 > table.size()) rehash(table.size() * 2); else insertIndex(items.size() - 1); }
        else if (items.size() > SMALL) rehash(32);
        return items.back().second;
    }
private:
    static constexpr size_t SMALL = 8;
    std::vector<Entry> items;
    std::vector<uint32_t> table;     // 0 = pusto, inaczej indeks+1
    static size_t hash(ObjStr* k) { auto x = (uintptr_t)k; x ^= x >> 17; x *= 0xed5ad4bbu; x ^= x >> 11; return (size_t)x; }
    void insertIndex(size_t i) {
        size_t mask = table.size() - 1;
        size_t h = hash(items[i].first) & mask;
        while (table[h]) h = (h + 1) & mask;
        table[h] = (uint32_t)(i + 1);
    }
    void rehash(size_t n) { table.assign(n, 0); for (size_t i = 0; i < items.size(); i++) insertIndex(i); }
};

struct ObjInst : Obj {
    ObjClass* cls;
    FieldMap fields;
    /** Dane gospodarza (np. obiekt sceny silnika) – nie są dostępne ze skryptu. */
    void* host = nullptr;
    explicit ObjInst(ObjClass* c) : Obj(OT::Inst), cls(c) {}
};

struct ObjBound : Obj {
    Value self;
    Value method;
    ObjBound(Value s, Value m) : Obj(OT::Bound), self(s), method(m) {}
};

struct ObjRange : Obj {
    double start, stop, step;
    ObjRange(double a, double b, double s) : Obj(OT::Range), start(a), stop(b), step(s) {}
    int64_t size() const;
};

/** Natywny wektor 3D (Vec3) – liczby w obiekcie, działania w C++ bez wywołań metod VX. */
struct ObjVec : Obj {
    double x, y, z;
    ObjVec(double a, double b, double c) : Obj(OT::Vec), x(a), y(b), z(c) {}
};

struct ObjIter : Obj {
    Value src;
    int64_t i = 0;
    explicit ObjIter(Value s) : Obj(OT::Iter), src(s) {}
};

/** Błąd skryptu: komunikat po polsku z numerem linii. */
struct VxError : std::runtime_error {
    int line;
    std::string kind;       // klasa błędu dla skryptu (pusty = Error)
    Value payload;          // obiekt błędu zgłoszony przez raise (nil = utworzyć z kind i komunikatu)
    bool fatal = false;     // limit piaskownicy (czas, pamięć): skrypt nie może go złapać przez except
    VxError(const std::string& m, int l = 0, std::string k = {}) : std::runtime_error(m), line(l), kind(std::move(k)) {}
    std::string full() const { return line > 0 ? "Line " + std::to_string(line) + ": " + what() : what(); }
};

struct Limits {
    int64_t instructionsPerRun = 5'000'000;   // na jedno wywołanie z gospodarza (np. update jednej klatki)
    int maxDepth = 200;
    size_t maxCollection = 1'000'000;
    size_t maxString = 1'000'000;
    size_t maxObjects = 2'000'000;
    size_t maxPoolBytes = 256u << 20;         // pamięć puli obiektów VM (zwalniana razem z VM)
    size_t maxStringBytes = 512u << 20;       // all live text together (strings live outside the pool)
};

struct ObjGen;
struct CallFrame {
    ObjClosure* cl;
    const uint32_t* ip;
    uint32_t base;          // first slot index (slot 0 = first parameter / self); 32 bits keep the frame at 40 bytes
    uint32_t ret;           // where the result goes after return
    bool init = false;      // __init__: zwraca obiekt zamiast None
    uint8_t binop = 0;      // inlined operator method (op + 1): NotImplemented → TypeError
    ObjGen* gen = nullptr;  // this frame runs a generator (yield suspends it)
};

struct Handler { size_t frame; size_t stack; uint32_t target; };

/** Generator: a suspended function. Its frame (locals + temporaries) and try-blocks are saved here between yields. */
struct ObjGen : Obj {
    ObjClosure* cl;
    std::vector<Value> saved;           // stack slice of the frame from its base
    uint32_t ip = 0;                    // offset into cl->fn->code
    std::vector<Handler> handlers;      // try-blocks of the frame (frame = 0, stack relative to base)
    bool running = false, done = false;
    bool inYieldFrom = false;           // suspended inside `yield from` (resumes the same instruction)
    explicit ObjGen(ObjClosure* c) : Obj(OT::Gen), cl(c) {}
};

struct VM {
    VM();
    ~VM();
    VM(const VM&) = delete;
    VM& operator=(const VM&) = delete;

    Limits limits;
    std::function<void(const std::string&)> print = [](const std::string&) {};
    std::string printPending;                       // print(..., end=...) text not yet ended by a newline
    std::function<void(const std::string&)> printErr;   // sys.stderr lines (empty: same as print)
    std::string errPending;
    std::vector<std::string> sysArgv, sysPath;      // sys.argv / sys.path (set by the host; empty in games)
    int hostMaxDepth = 0;                           // recursion cap set by the host; sys.setrecursionlimit cannot exceed it
    void emitText(const std::string& text, bool err, bool flush = false);   // writes text, whole lines go to the host
    void installSysNatives();
    bool inlineBinop(uint32_t op, Value a, Value b);
    ObjStr* binopNames[13] = {};

    /** Kompiluje i wykonuje kod modułu (definicje funkcji, klas, zmienne globalne). */
    void run(const std::string& source, const std::string& name = "main");
    /** Kompiluje bez wykonania – zwraca błąd składni albo pusty napis. */
    static std::string check(const std::string& source);

    Value call(Value fn, const std::vector<Value>& args);
    Value global(const std::string& name);
    bool hasGlobal(const std::string& name);
    void setGlobal(const std::string& name, Value v);
    void defineNative(const std::string& name, NativeFn fn);
    /** Wartości trzymane przez gospodarza – nie zostaną zwolnione przez GC. */
    std::vector<Value> roots;
    /** Opcjonalnie: wywołanie przy znakowaniu (gospodarz oznacza swoje obiekty). */
    std::function<void(VM&)> markHost;

    // ---- obiekty
    ObjStr* str(std::string_view s);
    Value strv(std::string_view s) { return Value::obj(str(s)); }
    ObjList* list();
    ObjDict* dict();
    Value bytes(std::string d) {
        if (d.size() > limits.maxString) error("bytes object too large");
        return Value::obj(alloc<ObjBytes>(std::move(d)));
    }
    Value vec(double x, double y, double z) { return Value::obj(alloc<ObjVec>(x, y, z)); }
    template <class T, class... A> T* alloc(A&&... a);
    void mark(Value v);
    void markObj(Obj* o);
    size_t strBytes = 0, nextGcBytes = 32u << 20;   // text bytes since the last GC / threshold
    void gc();
    size_t objectCount() const { return nobjects; }

    // ---- pomocnicze (używane przez funkcje wbudowane i silnik)
    std::string toStr(Value v, bool repr = false);
    bool truthy(Value v) const;
    bool equal(Value a, Value b);
    double numArg(Value v, const char* what);
    int64_t intArg(Value v, const char* what);
    [[noreturn]] void error(const std::string& m);
    /** Błąd konkretnej klasy (TypeError, IndexError, KeyError, …) – do złapania przez except. */
    [[noreturn]] void fail(const char* kind, const std::string& m);
    [[noreturn]] void failKey(Value key, const std::string& m);    // KeyError with args == (key,) like Python
    /** raise wartość: instancja/klasa błędu albo dowolna wartość (staje się Error). */
    [[noreturn]] void throwValue(Value v);
    /** Obiekt błędu klasy `kind` z komunikatem. */
    Value makeError(const std::string& kind, const std::string& msg);
    Value curExc;                                   // obsługiwany właśnie błąd (dla samego `raise`)
    std::unordered_map<std::string, ObjClass*> errClasses;
    std::mt19937_64 rng{12345};                     // losowość osobna dla każdej VM (projektu)
    Value getAttr(Value obj, ObjStr* name);
    void setAttr(Value obj, ObjStr* name, Value v);
    Value getIndex(Value obj, Value idx);
    void setIndex(Value obj, Value idx, Value v);
    Value iterate(Value src);          // iterator
    bool iterNext(ObjIter* it, Value& out);
    int64_t length(Value v);
    Value callValue(Value fn, int argc, Value* args, const KwArgs* kw = nullptr);
    int compare(Value a, Value b);
    const char* typeName(Value v);
    int64_t instructionsLeft = 0;
    int currentLine();

    // ---- wnętrze
    static constexpr size_t STACK_MAX = 1 << 16;
    std::vector<Value> stack;     // stały rozmiar (wskaźniki upvalue wskazują na sloty)
    size_t sp = 0;
    /** Call-frame stack. A thin wrapper over std::vector so that push_back is always inlined in the call path. */
    struct FrameStack {
        CallFrame* d = nullptr;
        size_t n = 0, cap = 0;
        FrameStack() = default;
        FrameStack(const FrameStack&) = delete;
        FrameStack& operator=(const FrameStack&) = delete;
        ~FrameStack() { delete[] d; }
        void grow(size_t want) {
            size_t c = cap ? cap * 2 : 64;
            while (c < want) c *= 2;
            CallFrame* nd = new CallFrame[c];
            for (size_t i = 0; i < n; i++) nd[i] = d[i];
            delete[] d;
            d = nd; cap = c;
        }
        VX_INLINE void push_back(const CallFrame& f) { if (n == cap) [[unlikely]] grow(n + 1); d[n++] = f; }
        VX_INLINE CallFrame& back() { return d[n - 1]; }
        VX_INLINE void pop_back() { n--; }
        VX_INLINE size_t size() const { return n; }
        VX_INLINE bool empty() const { return n == 0; }
        void clear() { n = 0; }
        void resize(size_t k) { if (k > cap) grow(k); for (size_t i = n; i < k; i++) d[i] = CallFrame{}; n = k; }
        void reserve(size_t k) { if (k > cap) grow(k); }
        CallFrame& operator[](size_t i) { return d[i]; }
        CallFrame* begin() { return d; }
        CallFrame* end() { return d + n; }
    } frames;
    VX_INLINE void push(Value v) { if (sp >= STACK_MAX) [[unlikely]] stackOverflow(); stack[sp++] = v; }
    [[noreturn]] void stackOverflow();
    VX_INLINE Value pop() { return stack[--sp]; }
    VX_INLINE Value& peek(size_t d = 0) { return stack[sp - 1 - d]; }
    /** Limit pracy: liczony na skokach wstecz (pętle) i wywołaniach – nie na każdej instrukcji. */
    void budget(int64_t cost) { if ((instructionsLeft -= cost) < 0) [[unlikely]] outOfBudget(); }
    [[noreturn]] void outOfBudget();
    [[noreturn]] void outOfMemory();
    std::vector<Handler> handlers;
    ObjDict* globals;
    ObjDict* modules;
    /** Loads the source of a module that is not built in: `import name` → (source, path). Not set = file imports
     *  are disabled (sandbox). The host decides where modules may come from. */
    std::function<bool(const std::string& name, std::string& source, std::string& path)> moduleLoader;
    ObjDict* compilingGlobals = nullptr;      // set while compiling a module: functions get these globals
    std::vector<std::string> importing;       // modules being imported right now (cycle detection)
    Value importModule(ObjStr* name);
    Value bindMember(Value self, Value m, ObjClass* cls);
    void computeMro(ObjClass* c);
    /** json module (pure; every profile). Called by the VM constructor. */
    void installJson();
    void installHashlib();
    bool installVxModule(const std::string& name);
    void installRegexNatives();
    std::unordered_map<std::string, std::shared_ptr<void>> reCache;     // compiled regular expressions
    /** Standard profile: fs, os, socket, http. Only for trusted hosts like the `vx` program – never for games. */
    void installStandard(const std::vector<std::string>& args);
    std::vector<int64_t> openSockets;
    /** Runs a generator to its next yield. false = finished (StopIteration). */
    bool resumeGen(ObjGen* g, Value& out, Value send = Value::nil(), const Value* thr = nullptr);   // send()/throw()
    Value notImplemented;                           // the NotImplemented singleton (binary dunders return it to decline)
    bool isNotImpl(Value v) const { return v.isObj() && notImplemented.isObj() && v.o == notImplemented.o; }
    Value genThrow;                                 // exception thrown into a generator as it resumes
    std::vector<std::function<void()>> onDestroy;      // host/stdlib cleanup (closes sockets)     // sockets opened by this VM (only these may be used or closed)
    /** Rejestruje moduł dostępny przez import (np. math, random, silnik). */
    ObjDict* module(const std::string& name);
    ObjUpval* openUpvals = nullptr;
    // Internowanie napisów: własna tablica z otwartym adresowaniem (hash liczony raz, bez kopii tekstu)
    std::vector<ObjStr*> itab;
    size_t icount = 0;
    void internInsert(ObjStr* s);
    // Pula pamięci dla małych obiektów (klasy rozmiaru co 16 B do 256 B)
    static constexpr size_t POOL_GRAN = 16, POOL_MAX = 256;
    struct FreeNode { FreeNode* next; };
    FreeNode* freeLists[POOL_MAX / POOL_GRAN + 1] = {};
    std::vector<void*> poolChunks;
    size_t poolBytes = 0;
    void* poolAlloc(size_t n, uint8_t& cls);
    void freeObj(Obj* o);
    void poolFree(void* p, uint8_t cls, size_t big = 0);
    Obj* objects = nullptr;
    size_t nobjects = 0;
    size_t nextGc = 50000;
    bool gcPending = false;
    int nativeDepth = 0;     // GC tylko poza funkcjami wbudowanymi (ich obiekty tymczasowe nie są na stosie)
    struct NativeScope { VM& vm; explicit NativeScope(VM& v) : vm(v) { vm.nativeDepth++; } ~NativeScope() { vm.nativeDepth--; } };
    void safePoint() { if (gcPending && nativeDepth == 0) gc(); }
    ObjStr* s_init; ObjStr* s_str; ObjStr* s_len;
    std::unordered_map<const char*, ObjStr*> nameCache;
    int dataDepth = 0;      // głębokość rekurencji toStr/equal/compare

    void execute(size_t stopDepth);
    void callAt(size_t callee, int argc, const KwArgs* kw, bool selfInSlot);
    void enterClosure(ObjClosure* cl, size_t base, size_t ret, int argc, const KwArgs* kw, bool init);
    Value instanceOp(Value a, const char* name, Value b, bool& done);
    ObjUpval* capture(size_t slot);
    void closeUpvals(size_t from);
    void builtins();
    Value invokeBuiltinMethod(Value recv, ObjStr* name, int argc, Value* args, const KwArgs* kw, bool& found);
    bool genMethod(ObjGen* g, const std::string& m, int argc, Value* a, Value& result);
    Value binary(int op, Value a, Value b);
    bool contains(Value container, Value item);
};

template <class T, class... A> T* VM::alloc(A&&... a) {
    if (nobjects >= nextGc) gcPending = true;
    if (nobjects >= limits.maxObjects) [[unlikely]] outOfMemory();
    uint8_t cls = 0;
    static_assert(alignof(T) <= POOL_GRAN, "the pool gives 16-byte alignment");
    void* mem = poolAlloc(sizeof(T), cls);
    T* o;
    try { o = new (mem) T(std::forward<A>(a)...); } catch (...) { poolFree(mem, cls, cls ? 0 : sizeof(T)); throw; }
    o->pool = cls;
    if (!cls) o->bigSize = (uint32_t)sizeof(T);
    o->next = objects;
    objects = o;
    nobjects++;
    return o;
}

/** Kompilacja źródła do funkcji modułu (używane przez VM::run). */
ObjFunc* compile(VM& vm, const std::string& src, const std::string& name);

std::string fmtNum(double d);

}  // namespace vx
