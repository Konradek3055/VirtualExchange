// Exact integers beyond 2^53 (Python-style arbitrary precision).
//
// Small integers stay plain numbers in Value (fast path, exact up to 2^53). When an integer operation leaves that
// range, the VM switches to ObjBigInt: sign + magnitude in base 2^32. Results that fit back into 2^53 become plain
// numbers again. Size is limited (MAX_WORDS) and the work is charged to the VM budget, so the sandbox stays safe.
#include <algorithm>
#include <cmath>
#include <cstring>

#include "ops.h"
#include "vx.h"

namespace vx {

namespace {

constexpr double SAFE = 9007199254740992.0;      // 2^53
constexpr size_t MAX_WORDS = 4096;               // 131072 bits ≈ 39 000 decimal digits

using Mag = std::vector<uint32_t>;

void trim(Mag& m) { while (!m.empty() && m.back() == 0) m.pop_back(); }

int cmpMag(const Mag& a, const Mag& b) {
    if (a.size() != b.size()) return a.size() < b.size() ? -1 : 1;
    for (size_t i = a.size(); i-- > 0;) if (a[i] != b[i]) return a[i] < b[i] ? -1 : 1;
    return 0;
}

Mag addMag(const Mag& a, const Mag& b) {
    Mag r(std::max(a.size(), b.size()) + 1, 0);
    uint64_t carry = 0;
    for (size_t i = 0; i < r.size(); i++) {
        uint64_t s = carry + (i < a.size() ? a[i] : 0) + (i < b.size() ? b[i] : 0);
        r[i] = (uint32_t)s;
        carry = s >> 32;
    }
    trim(r);
    return r;
}

Mag subMag(const Mag& a, const Mag& b) {   // |a| >= |b|
    Mag r(a.size(), 0);
    int64_t borrow = 0;
    for (size_t i = 0; i < a.size(); i++) {
        int64_t s = (int64_t)a[i] - borrow - (i < b.size() ? b[i] : 0);
        borrow = s < 0;
        r[i] = (uint32_t)(s + (borrow << 32));
    }
    trim(r);
    return r;
}

Mag mulMag(const Mag& a, const Mag& b) {
    if (a.empty() || b.empty()) return {};
    Mag r(a.size() + b.size(), 0);
    for (size_t i = 0; i < a.size(); i++) {
        uint64_t carry = 0;
        for (size_t j = 0; j < b.size(); j++) {
            uint64_t t = (uint64_t)a[i] * b[j] + r[i + j] + carry;
            r[i + j] = (uint32_t)t;
            carry = t >> 32;
        }
        r[i + b.size()] = (uint32_t)carry;
    }
    trim(r);
    return r;
}

// divide magnitude by a small number, returns remainder
uint32_t divSmall(Mag& a, uint32_t d) {
    uint64_t rem = 0;
    for (size_t i = a.size(); i-- > 0;) {
        uint64_t cur = (rem << 32) | a[i];
        a[i] = (uint32_t)(cur / d);
        rem = cur % d;
    }
    trim(a);
    return (uint32_t)rem;
}

// long division (bit by bit over words, shift-subtract): q = a / b, r = a % b (magnitudes)
void divMag(const Mag& a, const Mag& b, Mag& q, Mag& r) {
    q.assign(a.size(), 0);
    r.clear();
    if (b.size() == 1) {
        Mag t = a;
        uint32_t rem = divSmall(t, b[0]);
        q = t;
        if (rem) r.push_back(rem);
        return;
    }
    for (size_t i = a.size() * 32; i-- > 0;) {
        // r = r << 1 | bit
        uint32_t carry = (a[i / 32] >> (i % 32)) & 1;
        for (auto& w : r) { uint32_t nc = w >> 31; w = (w << 1) | carry; carry = nc; }
        if (carry) r.push_back(carry);
        if (cmpMag(r, b) >= 0) { r = subMag(r, b); q[i / 32] |= 1u << (i % 32); }
    }
    trim(q);
    trim(r);
}

struct Big { bool neg = false; Mag mag; };

Big fromDouble(double d) {      // d is integral
    Big b;
    b.neg = d < 0;
    double x = std::fabs(d);
    while (x >= 1) {
        double hi = std::floor(x / 4294967296.0);
        b.mag.push_back((uint32_t)(x - hi * 4294967296.0));
        x = hi;
    }
    trim(b.mag);
    return b;
}

double toDouble(const Big& b) {
    double r = 0;
    for (size_t i = b.mag.size(); i-- > 0;) r = r * 4294967296.0 + b.mag[i];
    return b.neg ? -r : r;
}

Big toBig(VM& vm, Value v) {
    if (v.isObj() && v.o->type == OT::BigInt) { auto* o = (ObjBigInt*)v.o; return {o->neg, o->mag}; }
    if (v.isBool()) return fromDouble(v.b ? 1 : 0);
    if (!v.isNum() || v.fl || v.n != std::floor(v.n)) vm.fail("TypeError", "big int operation needs integers");
    return fromDouble(v.n);
}

Value make(VM& vm, Big b) {
    trim(b.mag);
    if (b.mag.size() > MAX_WORDS) vm.fail("OverflowError", "integer too large (limit about 39000 digits)");
    double d = toDouble(b);
    if (std::fabs(d) < SAFE) return Value::num(b.mag.empty() ? 0.0 : d);
    auto* o = vm.alloc<ObjBigInt>();
    o->neg = b.neg && !b.mag.empty();
    o->mag = std::move(b.mag);
    return Value::obj(o);
}

Big addBig(const Big& a, const Big& b) {
    if (a.neg == b.neg) return {a.neg, addMag(a.mag, b.mag)};
    int c = cmpMag(a.mag, b.mag);
    if (c == 0) return {};
    if (c > 0) return {a.neg, subMag(a.mag, b.mag)};
    return {b.neg, subMag(b.mag, a.mag)};
}

}  // namespace

bool isIntLike(Value v) {
    return (v.isNum() && !v.fl && v.n == std::floor(v.n)) || v.isBool() || (v.isObj() && v.o->type == OT::BigInt);
}

double bigToDouble(Value v) { auto* o = (ObjBigInt*)v.o; return toDouble({o->neg, o->mag}); }

// Integer arithmetic with exact results. Returns false when the operation is not an exact integer operation
// (then the caller uses floats or reports a type error).
bool bigArith(VM& vm, int op, Value a, Value b, Value& out) {
    if (!isIntLike(a) || !isIntLike(b)) return false;
    Big x = toBig(vm, a), y = toBig(vm, b);
    vm.budget((int64_t)(x.mag.size() + 1) * (int64_t)(y.mag.size() + 1) / 4 + 1);
    switch (op) {
        case B_ADD: out = make(vm, addBig(x, y)); return true;
        case B_SUB: y.neg = !y.neg && !y.mag.empty(); out = make(vm, addBig(x, y)); return true;
        case B_MUL: out = make(vm, {x.neg != y.neg, mulMag(x.mag, y.mag)}); return true;
        case B_IDIV: case B_MOD: {
            if (y.mag.empty()) vm.fail("ZeroDivisionError", "integer division or modulo by zero");
            Mag q, r;
            divMag(x.mag, y.mag, q, r);
            Big Q{x.neg != y.neg, q}, R{x.neg, r};
            // Python floor semantics: remainder has the sign of the divisor
            if (!R.mag.empty() && x.neg != y.neg) {
                Q = addBig(Q, {true, {1}});
                R = addBig(R, y);
            }
            out = make(vm, op == B_IDIV ? Q : R);
            return true;
        }
        case B_POW: {
            if (y.neg) return false;                  // negative exponent → float
            if (y.mag.size() > 1) vm.fail("OverflowError", "exponent too large");
            uint32_t e = y.mag.empty() ? 0 : y.mag[0];
            Big r{false, {1}}, base = x;
            while (e) {
                if (e & 1) { r = {r.neg != base.neg, mulMag(r.mag, base.mag)}; if (r.mag.size() > MAX_WORDS) vm.fail("OverflowError", "integer too large (limit about 39000 digits)"); }
                e >>= 1;
                if (e) { base = {false, mulMag(base.mag, base.mag)}; if (base.mag.size() > MAX_WORDS) vm.fail("OverflowError", "integer too large (limit about 39000 digits)"); }
                vm.budget((int64_t)r.mag.size() * (int64_t)base.mag.size() / 4 + 1);
            }
            out = make(vm, r);
            return true;
        }
        default: return false;
    }
}

int bigCompare(VM& vm, Value a, Value b) {
    if (!isIntLike(a) || !isIntLike(b)) {       // big int vs float
        double x = a.isObj() && a.o->type == OT::BigInt ? bigToDouble(a) : vm.numArg(a, "compare");
        double y = b.isObj() && b.o->type == OT::BigInt ? bigToDouble(b) : vm.numArg(b, "compare");
        return x < y ? -1 : x > y ? 1 : 0;
    }
    Big x = toBig(vm, a), y = toBig(vm, b);
    if (x.neg != y.neg) return x.neg ? -1 : 1;
    int c = cmpMag(x.mag, y.mag);
    return x.neg ? -c : c;
}

std::string bigToString(Value v) {
    auto* o = (ObjBigInt*)v.o;
    Mag m = o->mag;
    std::string digits;
    while (!m.empty()) {
        uint32_t r = divSmall(m, 1000000000);
        char buf[16];
        snprintf(buf, sizeof buf, m.empty() ? "%u" : "%09u", r);
        digits.insert(0, buf);
    }
    if (digits.empty()) digits = "0";
    return o->neg ? "-" + digits : digits;
}

size_t bigHash(Value v) {
    auto* o = (ObjBigInt*)v.o;
    size_t h = o->neg ? 0x9e3779b97f4a7c15ull : 0;
    for (uint32_t w : o->mag) h = h * 1000003 ^ w;
    return h;
}

// int("123…") for long decimal literals and strings
bool parseBigInt(VM& vm, const std::string& s, Value& out) {
    size_t i = 0;
    bool neg = false;
    while (i < s.size() && (s[i] == ' ' || s[i] == '\t')) i++;
    if (i < s.size() && (s[i] == '+' || s[i] == '-')) neg = s[i++] == '-';
    Big b;
    size_t digits = 0;
    for (; i < s.size(); i++) {
        if (s[i] == '_') continue;
        if (s[i] == ' ' || s[i] == '\t' || s[i] == '\n') break;
        if (s[i] < '0' || s[i] > '9') return false;
        // b = b * 10 + d
        uint64_t carry = (uint64_t)(s[i] - '0');
        for (auto& w : b.mag) { uint64_t t = (uint64_t)w * 10 + carry; w = (uint32_t)t; carry = t >> 32; }
        if (carry) b.mag.push_back((uint32_t)carry);
        if (++digits > 40000) vm.fail("ValueError", "integer string too long");
    }
    for (; i < s.size(); i++) if (s[i] != ' ' && s[i] != '\t' && s[i] != '\n') return false;
    if (digits == 0) return false;
    b.neg = neg;
    out = make(vm, b);
    return true;
}

}  // namespace vx
