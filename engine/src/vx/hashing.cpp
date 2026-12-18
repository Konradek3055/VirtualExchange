// hashlib for VX: sha256, sha1, md5 (pure computation, available in every profile).
// The Python-style objects (update / digest / hexdigest) are written in VX on top of __hash_bytes(name, data).
#include <cstdint>
#include <cstring>
#include <string>

#include "vx.h"

namespace vx {

namespace {

uint32_t rotr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }
uint32_t rotl(uint32_t x, int n) { return (x << n) | (x >> (32 - n)); }

std::string pad(const std::string& m, bool bigEndian) {
    std::string d = m;
    uint64_t bits = (uint64_t)m.size() * 8;
    d += (char)0x80;
    while (d.size() % 64 != 56) d += '\0';
    for (int i = 0; i < 8; i++) d += (char)(bigEndian ? (bits >> (56 - 8 * i)) : (bits >> (8 * i)));
    return d;
}

std::string sha256(const std::string& m) {
    static const uint32_t K[64] = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
        0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
    uint32_t h[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
    std::string d = pad(m, true);
    for (size_t off = 0; off < d.size(); off += 64) {
        uint32_t w[64];
        for (int i = 0; i < 16; i++) w[i] = (uint32_t)(unsigned char)d[off + 4 * i] << 24 | (uint32_t)(unsigned char)d[off + 4 * i + 1] << 16 | (uint32_t)(unsigned char)d[off + 4 * i + 2] << 8 | (unsigned char)d[off + 4 * i + 3];
        for (int i = 16; i < 64; i++) {
            uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3), s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = h[0], b = h[1], c = h[2], dd = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
        for (int i = 0; i < 64; i++) {
            uint32_t S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25), ch = (e & f) ^ (~e & g), t1 = hh + S1 + ch + K[i] + w[i];
            uint32_t S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22), mj = (a & b) ^ (a & c) ^ (b & c), t2 = S0 + mj;
            hh = g; g = f; f = e; e = dd + t1; dd = c; c = b; b = a; a = t1 + t2;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += dd; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
    }
    std::string out;
    for (uint32_t x : h) for (int i = 3; i >= 0; i--) out += (char)(x >> (8 * i));
    return out;
}

std::string sha1(const std::string& m) {
    uint32_t h[5] = {0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0};
    std::string d = pad(m, true);
    for (size_t off = 0; off < d.size(); off += 64) {
        uint32_t w[80];
        for (int i = 0; i < 16; i++) w[i] = (uint32_t)(unsigned char)d[off + 4 * i] << 24 | (uint32_t)(unsigned char)d[off + 4 * i + 1] << 16 | (uint32_t)(unsigned char)d[off + 4 * i + 2] << 8 | (unsigned char)d[off + 4 * i + 3];
        for (int i = 16; i < 80; i++) w[i] = rotl(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
        uint32_t a = h[0], b = h[1], c = h[2], dd = h[3], e = h[4];
        for (int i = 0; i < 80; i++) {
            uint32_t f, k;
            if (i < 20) { f = (b & c) | (~b & dd); k = 0x5A827999; }
            else if (i < 40) { f = b ^ c ^ dd; k = 0x6ED9EBA1; }
            else if (i < 60) { f = (b & c) | (b & dd) | (c & dd); k = 0x8F1BBCDC; }
            else { f = b ^ c ^ dd; k = 0xCA62C1D6; }
            uint32_t t = rotl(a, 5) + f + e + k + w[i];
            e = dd; dd = c; c = rotl(b, 30); b = a; a = t;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += dd; h[4] += e;
    }
    std::string out;
    for (uint32_t x : h) for (int i = 3; i >= 0; i--) out += (char)(x >> (8 * i));
    return out;
}

std::string md5(const std::string& m) {
    static const uint32_t K[64] = {
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501, 0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be,
        0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821, 0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a, 0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c,
        0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70, 0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1, 0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1,
        0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391};
    static const int R[64] = {7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
                              4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21};
    uint32_t h[4] = {0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476};
    std::string d = pad(m, false);
    for (size_t off = 0; off < d.size(); off += 64) {
        uint32_t w[16];
        for (int i = 0; i < 16; i++) w[i] = (uint32_t)(unsigned char)d[off + 4 * i] | (uint32_t)(unsigned char)d[off + 4 * i + 1] << 8 | (uint32_t)(unsigned char)d[off + 4 * i + 2] << 16 | (uint32_t)(unsigned char)d[off + 4 * i + 3] << 24;
        uint32_t a = h[0], b = h[1], c = h[2], dd = h[3];
        for (int i = 0; i < 64; i++) {
            uint32_t f; int g;
            if (i < 16) { f = (b & c) | (~b & dd); g = i; }
            else if (i < 32) { f = (dd & b) | (~dd & c); g = (5 * i + 1) % 16; }
            else if (i < 48) { f = b ^ c ^ dd; g = (3 * i + 5) % 16; }
            else { f = c ^ (b | ~dd); g = (7 * i) % 16; }
            uint32_t t = dd; dd = c; c = b;
            b = b + rotl(a + f + K[i] + w[g], R[i]);
            a = t;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += dd;
    }
    std::string out;
    for (uint32_t x : h) for (int i = 0; i < 4; i++) out += (char)(x >> (8 * i));
    return out;
}

const char* HASHLIB_SRC = R"VX(
class _Hash:
    def __init__(self, name, data=b""):
        self.name = name
        self._data = b""
        self.update(data)
    def update(self, data):
        if not isinstance(data, bytes):
            raise TypeError("Strings must be encoded before hashing")
        self._data = self._data + data
    def digest(self):
        return __hash_bytes(self.name, self._data)
    def hexdigest(self):
        return self.digest().hex()
    def copy(self):
        h = _Hash(self.name)
        h._data = self._data
        return h

def sha256(data=b""):
    return _Hash("sha256", data)
def sha1(data=b""):
    return _Hash("sha1", data)
def md5(data=b""):
    return _Hash("md5", data)
def new(name, data=b""):
    if name not in ("sha256", "sha1", "md5"):
        raise ValueError("unsupported hash type " + name)
    return _Hash(name, data)
)VX";

}  // namespace

ObjFunc* compile(VM& vm, const std::string& src, const std::string& name);

void VM::installHashlib() {
    defineNative("__hash_bytes", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 2 || !a[1].isObj() || a[1].o->type != OT::Bytes) vm.fail("TypeError", "hash: expected bytes");
        const std::string& n = ((ObjStr*)a[0].o)->s;
        const std::string& d = ((ObjBytes*)a[1].o)->data;
        vm.budget((int64_t)d.size() / 16 + 1);
        if (n == "sha256") return vm.bytes(sha256(d));
        if (n == "sha1") return vm.bytes(sha1(d));
        if (n == "md5") return vm.bytes(md5(d));
        vm.fail("ValueError", "unsupported hash type " + n);
    });
    ObjDict* m = module("hashlib");
    ObjDict* saved = compilingGlobals;
    compilingGlobals = m;
    ObjFunc* fn;
    try { fn = compile(*this, HASHLIB_SRC, "hashlib"); } catch (...) { compilingGlobals = saved; throw; }
    compilingGlobals = saved;
    roots.push_back(Value::obj(fn));
    ObjClosure* cl = alloc<ObjClosure>(fn);
    roots.back() = Value::obj(cl);
    call(Value::obj(cl), {});
    roots.pop_back();
}

}  // namespace vx
