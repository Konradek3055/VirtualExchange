// Silnik: scena, fizyka, kamera, wejście, rysowanie 2D i wiązania z językiem VX.
#include "engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <functional>
#include <unordered_set>

#include "../app/visual.h"
#include "../render/font_atlas.h"

namespace vxe {

// Biblioteka standardowa silnika napisana w VX (jak moduły Unity/Unreal): zachowania, wektory, timery, animacje.
static const char* PRELUDE = R"VX(
import math

class Behaviour:
    def start(self):
        pass
    def update(self, dt):
        pass


class Vec3:
    def __init__(self, x=0, y=0, z=0):
        self.x = x
        self.y = y
        self.z = z
    def __add__(self, o): return Vec3(self.x + o.x, self.y + o.y, self.z + o.z)
    def __sub__(self, o): return Vec3(self.x - o.x, self.y - o.y, self.z - o.z)
    def __mul__(self, k): return Vec3(self.x * k, self.y * k, self.z * k)
    def __neg__(self): return Vec3(-self.x, -self.y, -self.z)
    def length(self): return math.sqrt(self.x * self.x + self.y * self.y + self.z * self.z)
    def normalized(self):
        l = self.length()
        return Vec3(self.x / l, self.y / l, self.z / l) if l > 0 else Vec3()
    def dot(self, o): return self.x * o.x + self.y * o.y + self.z * o.z
    def cross(self, o): return Vec3(self.y * o.z - self.z * o.y, self.z * o.x - self.x * o.z, self.x * o.y - self.y * o.x)
    def __str__(self): return f"Vec3({self.x:.2f}, {self.y:.2f}, {self.z:.2f})"


_timers = []
_tweens = []

def after(seconds, fn):
    t = [time() + seconds, 0, fn, True]
    _timers.append(t)
    return t

def every(seconds, fn):
    t = [time() + seconds, seconds, fn, True]
    _timers.append(t)
    return t

def cancel(t):
    t[3] = False

def _ease(kind, t):
    if kind == "in": return t * t
    if kind == "out": return 1 - (1 - t) * (1 - t)
    if kind == "bounce":
        if t < 1 / 2.75: return 7.5625 * t * t
        if t < 2 / 2.75:
            t -= 1.5 / 2.75
            return 7.5625 * t * t + 0.75
        if t < 2.5 / 2.75:
            t -= 2.25 / 2.75
            return 7.5625 * t * t + 0.9375
        t -= 2.625 / 2.75
        return 7.5625 * t * t + 0.984375
    if kind == "elastic":
        if t == 0 or t == 1: return t
        return math.pow(2, -10 * t) * math.sin((t * 10 - 0.75) * (2 * math.pi / 3)) + 1
    if kind == "linear": return t
    return t * t * (3 - 2 * t)

def tween(obj, attr, to, duration=0.5, ease="smooth", done=None):
    _tweens.append([obj, attr, getattr(obj, attr), to, time(), max(0.001, duration), ease, done])

def _engine_tick():
    now = time()
    for t in list(_timers):
        if not t[3]:
            _timers.remove(t)
        elif now >= t[0]:
            t[2]()
            if t[1] > 0:
                t[0] = now + t[1]
            elif t in _timers:
                _timers.remove(t)
    for tw in list(_tweens):
        k = min(1, (now - tw[4]) / tw[5])
        setattr(tw[0], tw[1], tw[2] + (tw[3] - tw[2]) * _ease(tw[6], k))
        if k >= 1:
            _tweens.remove(tw)
            if tw[7]:
                tw[7]()
)VX";

using vx::KwArgs;
using vx::ObjInst;
using vx::ObjList;
using vx::ObjStr;
using vx::Value;
using vx::VM;

uint32_t packColor(Color c) {
    auto ch = [](float v) { return (uint32_t)std::lround(std::max(0.0f, std::min(1.0f, v)) * 255); };
    return ch(c.r) | (ch(c.g) << 8) | (ch(c.b) << 16) | (ch(c.a) << 24);
}

static Color unpack(uint32_t p) { return {(p & 255) / 255.0f, ((p >> 8) & 255) / 255.0f, ((p >> 16) & 255) / 255.0f, ((p >> 24) & 255) / 255.0f}; }

V3 Entity::halfExt() const {
    V3 h = (lmax - lmin) * 0.5f;
    return {std::fabs(h.x * scale.x), std::fabs(h.y * scale.y), std::fabs(h.z * scale.z)};
}
V3 Entity::center() const {
    V3 c = (lmin + lmax) * 0.5f;
    return pos + M4::rotate(rot).dir(c * scale);
}
// Granice w świecie: obrócone pudełko → najmniejszy prostopadłościan osiowy, który je zawiera
static V3 worldHalf(const Entity& e) {
    V3 h = e.halfExt();
    if (e.rot.x == 0 && e.rot.y == 0 && e.rot.z == 0) return h;
    M4 r = M4::rotate(e.rot);
    return {std::fabs(r.m[0]) * h.x + std::fabs(r.m[4]) * h.y + std::fabs(r.m[8]) * h.z,
            std::fabs(r.m[1]) * h.x + std::fabs(r.m[5]) * h.y + std::fabs(r.m[9]) * h.z,
            std::fabs(r.m[2]) * h.x + std::fabs(r.m[6]) * h.y + std::fabs(r.m[10]) * h.z};
}
V3 Entity::aabbMin() const { return center() - worldHalf(*this); }
V3 Entity::aabbMax() const { return center() + worldHalf(*this); }

// ====================================================================== kolory

static const std::unordered_map<std::string, uint32_t> NAMED = {
    {"white", 0xffffff}, {"black", 0x000000}, {"red", 0xe53935}, {"green", 0x43a047}, {"blue", 0x1e88e5}, {"yellow", 0xfdd835},
    {"orange", 0xfb8c00}, {"purple", 0x8e24aa}, {"pink", 0xec407a}, {"gray", 0x9e9e9e}, {"grey", 0x9e9e9e}, {"cyan", 0x00bcd4},
    {"brown", 0x795548}, {"lime", 0xc0ca33}, {"teal", 0x00897b}, {"navy", 0x1a237e}, {"gold", 0xffc107}, {"silver", 0xbdbdbd},
    {"sky", 0x87ceeb}, {"grass", 0x5d9e3a}, {"sand", 0xe6c98a}, {"water", 0x2b7bb9}, {"dark", 0x1b1f27}, {"light", 0xeceff1},
};

static Color parseColor(VM& vm, Value v, Color def = {}) {
    if (v.isNil()) return def;
    if (v.isObj() && v.o->type == vx::OT::Str) {
        std::string s = ((ObjStr*)v.o)->s;
        if (!s.empty() && s[0] == '#') {
            std::string h = s.substr(1);
            if (h.size() == 3 || h.size() == 4) { std::string e; for (char c : h) { e += c; e += c; } h = e; }
            if (h.size() != 6 && h.size() != 8) vm.error("Zły kolor: " + s);
            unsigned long x = std::stoul(h, nullptr, 16);
            Color c;
            if (h.size() == 8) { c.r = ((x >> 24) & 255) / 255.0f; c.g = ((x >> 16) & 255) / 255.0f; c.b = ((x >> 8) & 255) / 255.0f; c.a = (x & 255) / 255.0f; }
            else { c.r = ((x >> 16) & 255) / 255.0f; c.g = ((x >> 8) & 255) / 255.0f; c.b = (x & 255) / 255.0f; }
            return c;
        }
        std::string low = s;
        for (auto& ch : low) ch = (char)std::tolower((unsigned char)ch);
        auto it = NAMED.find(low);
        if (it == NAMED.end()) vm.error("Nieznany kolor '" + s + "' (użyj np. \"#ff8800\", \"red\" albo (r, g, b))");
        uint32_t x = it->second;
        return {((x >> 16) & 255) / 255.0f, ((x >> 8) & 255) / 255.0f, (x & 255) / 255.0f, 1};
    }
    if (v.isObj() && v.o->type == vx::OT::List) {
        auto& l = ((ObjList*)v.o)->v;
        if (l.size() < 3) vm.error("Kolor jako krotka: (r, g, b) albo (r, g, b, a)");
        float c[4] = {1, 1, 1, 1};
        bool big = false;
        for (size_t i = 0; i < l.size() && i < 4; i++) { c[i] = (float)vm.numArg(l[i], "kolor"); if (i < 3 && c[i] > 1.0f) big = true; }
        if (big) { for (int i = 0; i < 3; i++) c[i] /= 255.0f; if (l.size() > 3 && c[3] > 1) c[3] /= 255.0f; }
        return {c[0], c[1], c[2], c[3]};
    }
    vm.error(std::string("Zły kolor (typ ") + vm.typeName(v) + ")");
}

static uint32_t argColor(VM& vm, Value v, uint32_t def = 0xffffffff) { return v.isNil() ? def : packColor(parseColor(vm, v)); }

// ====================================================================== rysowanie 2D

static constexpr float SOLID_U = (font::ATLAS_W - 1.5f) / font::ATLAS_W, SOLID_V = (font::ATLAS_H - 1.5f) / font::ATLAS_H;

void Engine::use2DTex(int t) {
    if (fd.batches2d.empty() || fd.batches2d.back().tex != t) {
        if (!fd.batches2d.empty() && fd.batches2d.back().start == fd.tris2d.size()) fd.batches2d.back().tex = t;
        else fd.batches2d.push_back({t, (uint32_t)fd.tris2d.size(), 0});
    }
}

void Engine::sprite(int t, float x, float y, float w, float h, float rot, uint32_t c, float u0, float v0, float u1, float v1) {
    if (fd.tris2d.size() > 600000) return;
    use2DTex(t);
    float cx = x + w * 0.5f, cy = y + h * 0.5f, cs = std::cos(rot * 0.0174533f), sn = std::sin(rot * 0.0174533f);
    auto P = [&](float px, float py, float u, float v) {
        float dx = px - cx, dy = py - cy;
        return V2{cx + dx * cs - dy * sn, cy + dx * sn + dy * cs, u, v, c};
    };
    V2 a = P(x, y, u0, v0), b = P(x + w, y, u1, v0), d = P(x + w, y + h, u1, v1), e = P(x, y + h, u0, v1);
    fd.tris2d.insert(fd.tris2d.end(), {a, b, d, a, d, e});
}

void Engine::tri(float x1, float y1, float x2, float y2, float x3, float y3, uint32_t c) {
    if (fd.tris2d.size() > 600000) return;
    use2DTex(-1);
    fd.tris2d.push_back({x1, y1, SOLID_U, SOLID_V, c});
    fd.tris2d.push_back({x2, y2, SOLID_U, SOLID_V, c});
    fd.tris2d.push_back({x3, y3, SOLID_U, SOLID_V, c});
}

void Engine::rect(float x, float y, float w, float h, uint32_t c) {
    tri(x, y, x + w, y, x + w, y + h, c);
    tri(x, y, x + w, y + h, x, y + h, c);
}

void Engine::circle(float x, float y, float r, uint32_t c, int seg) {
    for (int i = 0; i < seg; i++) {
        float a0 = 6.2831853f * i / seg, a1 = 6.2831853f * (i + 1) / seg;
        tri(x, y, x + std::cos(a0) * r, y + std::sin(a0) * r, x + std::cos(a1) * r, y + std::sin(a1) * r, c);
    }
}

void Engine::line(float x1, float y1, float x2, float y2, float w, uint32_t c) {
    float dx = x2 - x1, dy = y2 - y1, l = std::sqrt(dx * dx + dy * dy);
    if (l < 1e-6f) return;
    float nx = -dy / l * w * 0.5f, ny = dx / l * w * 0.5f;
    tri(x1 + nx, y1 + ny, x2 + nx, y2 + ny, x2 - nx, y2 - ny, c);
    tri(x1 + nx, y1 + ny, x2 - nx, y2 - ny, x1 - nx, y1 - ny, c);
}

static uint32_t nextCp(const std::string& s, size_t& i) {
    unsigned char c = s[i];
    if (c < 0x80) { i++; return c; }
    int n = (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : 4;
    uint32_t cp = c & (n == 2 ? 0x1F : n == 3 ? 0x0F : 0x07);
    for (int k = 1; k < n && i + k < s.size(); k++) cp = (cp << 6) | (s[i + k] & 0x3F);
    i += n;
    return cp;
}

static const font::Glyph* glyphFor(uint32_t cp) {
    static std::unordered_map<uint32_t, const font::Glyph*> map;
    if (map.empty()) for (int i = 0; i < font::GLYPHS; i++) map[font::glyphs[i].cp] = &font::glyphs[i];
    auto it = map.find(cp);
    if (it != map.end()) return it->second;
    it = map.find('?');
    return it->second;
}

float Engine::textWidth(const std::string& s, float size) {
    float k = size / font::LINE_H, w = 0, best = 0;
    for (size_t i = 0; i < s.size();) {
        uint32_t cp = nextCp(s, i);
        if (cp == '\n') { best = std::max(best, w); w = 0; continue; }
        w += glyphFor(cp)->adv * k;
    }
    return std::max(best, w);
}

float Engine::text(const std::string& s, float x, float y, float size, uint32_t c, int align) {
    use2DTex(-1);
    float k = size / font::LINE_H;
    float w = textWidth(s, size);
    float x0 = align == 1 ? x - w / 2 : align == 2 ? x - w : x;
    float cx = x0, cy = y;
    for (size_t i = 0; i < s.size();) {
        uint32_t cp = nextCp(s, i);
        if (cp == '\n') { cx = x0; cy += size * 1.2f; continue; }
        const font::Glyph* g = glyphFor(cp);
        if (cp != ' ') {
            float gx = cx + g->xoff * k, gw = g->w * k, gh = g->h * k;
            float u0 = (float)g->x / font::ATLAS_W, v0 = (float)g->y / font::ATLAS_H;
            float u1 = (float)(g->x + g->w) / font::ATLAS_W, v1 = (float)(g->y + g->h) / font::ATLAS_H;
            if (fd.tris2d.size() < 600000) {
                fd.tris2d.push_back({gx, cy, u0, v0, c}); fd.tris2d.push_back({gx + gw, cy, u1, v0, c}); fd.tris2d.push_back({gx + gw, cy + gh, u1, v1, c});
                fd.tris2d.push_back({gx, cy, u0, v0, c}); fd.tris2d.push_back({gx + gw, cy + gh, u1, v1, c}); fd.tris2d.push_back({gx, cy + gh, u0, v1, c});
            }
        }
        cx += g->adv * k;
    }
    return w;
}

// ====================================================================== wiązania VX

namespace {

ObjStr* K(VM& vm, const char* s) { return vm.str(s); }

double fieldNum(VM& vm, ObjInst* in, const char* k, double def) {
    auto it = in->fields.find(K(vm, k));
    if (it == in->fields.end()) return def;
    if (it->second.isNum()) return it->second.n;
    if (it->second.isBool()) return it->second.b ? 1 : 0;
    return def;
}

Value kw(const KwArgs* kw, const char* n) {
    if (kw) for (auto& [k, v] : *kw) if (k->s == n) return v;
    return Value::nil();
}

double num(VM& vm, int argc, Value* a, int i, const KwArgs* k, const char* name, double def) {
    if (i < argc && !a[i].isNil()) return vm.numArg(a[i], name);
    Value v = kw(k, name);
    return v.isNil() ? def : vm.numArg(v, name);
}

Value argOrKw(int argc, Value* a, int i, const KwArgs* k, const char* name) {
    if (i < argc) return a[i];
    return kw(k, name);
}

Entity* ent(VM& vm, Value v) {
    if (!v.isObj() || v.o->type != vx::OT::Inst || !((ObjInst*)v.o)->host) vm.error("Oczekiwano obiektu sceny (Entity)");
    auto* e = (Entity*)((ObjInst*)v.o)->host;
    if (e->dead) vm.error("Ten obiekt został już usunięty (destroy)");
    return e;
}

Value tuple(VM& vm, std::initializer_list<double> xs) {
    ObjList* l = vm.list();
    l->tuple = true;
    for (double x : xs) l->v.push_back(Value::num(x));
    return Value::obj(l);
}

const char* SHAPES[] = {"cube", "sphere", "plane", "cylinder", "cone", "pyramid", "disc", "torus", "capsule"};

}  // namespace

void Engine::bind() {
    VM& vm = *vmp;
    auto def = [&](const char* n, vx::NativeFn f) { vm.defineNative(n, std::move(f)); };

    // ---- klasa Entity (obiekty sceny)
    entityClass = vm.alloc<vx::ObjClass>(vm.str("Entity"));
    vm.roots.push_back(Value::obj(entityClass));
    auto method = [&](const char* n, vx::NativeFn f) { entityClass->methods[vm.str(n)] = Value::obj(vm.alloc<vx::ObjNative>(n, std::move(f))); };
    method("destroy", [](VM& vm, int, Value* a, const KwArgs*) { ent(vm, a[0])->dead = true; return Value::nil(); });
    method("look_at", [](VM& vm, int argc, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        V3 t;
        if (argc >= 2 && a[1].isObj() && a[1].o->type == vx::OT::Inst) { Entity* o = ent(vm, a[1]); t = V3((float)fieldNum(vm, o->inst, "x", 0), (float)fieldNum(vm, o->inst, "y", 0), (float)fieldNum(vm, o->inst, "z", 0)); }
        else t = V3((float)vm.numArg(a[1], "look_at"), (float)vm.numArg(a[2], "look_at"), (float)vm.numArg(a[3], "look_at"));
        V3 p((float)fieldNum(vm, e->inst, "x", 0), (float)fieldNum(vm, e->inst, "y", 0), (float)fieldNum(vm, e->inst, "z", 0));
        V3 d = t - p;
        e->inst->fields[vm.str("ry")] = Value::num(std::atan2(d.x, d.z) * 57.29578);
        e->inst->fields[vm.str("rx")] = Value::num(-std::atan2(d.y, std::sqrt(d.x * d.x + d.z * d.z)) * 57.29578);
        return Value::nil();
    });
    method("forward", [](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        double ry = fieldNum(vm, e->inst, "ry", 0) * 0.0174533, rx = fieldNum(vm, e->inst, "rx", 0) * 0.0174533;
        return tuple(vm, {std::sin(ry) * std::cos(rx), -std::sin(rx), std::cos(ry) * std::cos(rx)});
    });
    method("right", [](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        double ry = fieldNum(vm, e->inst, "ry", 0) * 0.0174533;
        return tuple(vm, {std::cos(ry), 0, -std::sin(ry)});
    });
    method("distance", [](VM& vm, int argc, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        double x = fieldNum(vm, e->inst, "x", 0), y = fieldNum(vm, e->inst, "y", 0), z = fieldNum(vm, e->inst, "z", 0);
        double ox, oy, oz;
        if (argc >= 2 && a[1].isObj() && a[1].o->type == vx::OT::Inst) { Entity* o = ent(vm, a[1]); ox = fieldNum(vm, o->inst, "x", 0); oy = fieldNum(vm, o->inst, "y", 0); oz = fieldNum(vm, o->inst, "z", 0); }
        else { ox = vm.numArg(a[1], "distance"); oy = vm.numArg(a[2], "distance"); oz = argc > 3 ? vm.numArg(a[3], "distance") : 0; }
        return Value::num(std::sqrt((x - ox) * (x - ox) + (y - oy) * (y - oy) + (z - oz) * (z - oz)));
    });
    method("touching", [](VM& vm, int argc, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        if (argc < 2) {
            ObjList* l = vm.list();
            for (Entity* c : e->contacts) if (!c->dead) l->v.push_back(Value::obj(c->inst));
            return Value::obj(l);
        }
        Entity* o = ent(vm, a[1]);
        for (Entity* c : e->contacts) if (c == o) return Value::boolean(true);
        // bez fizyki: zwykłe nakładanie się prostopadłościanów
        V3 a0 = e->aabbMin(), a1 = e->aabbMax(), b0 = o->aabbMin(), b1 = o->aabbMax();
        return Value::boolean(a0.x <= b1.x && a1.x >= b0.x && a0.y <= b1.y && a1.y >= b0.y && a0.z <= b1.z && a1.z >= b0.z);
    });
    method("push", [](VM& vm, int argc, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        auto& f = e->inst->fields;
        auto add = [&](const char* k, int i) { if (i < argc) { auto key = vm.str(k); double v = fieldNum(vm, e->inst, k, 0); f[key] = Value::num(v + vm.numArg(a[i], "push")); } };
        add("vx", 1); add("vy", 2); add("vz", 3);
        return Value::nil();
    });
    method("add", [](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        Value b = a[1];
        if (!b.isObj() || b.o->type != vx::OT::Inst) vm.error("add(): oczekiwano obiektu klasy (zachowania) z metodą update")
            ;
        ((ObjInst*)b.o)->fields[vm.str("entity")] = a[0];
        auto key = vm.str("_scripts");
        auto it = e->inst->fields.find(key);
        ObjList* l;
        if (it == e->inst->fields.end() || !it->second.isObj()) { l = vm.list(); e->inst->fields[key] = Value::obj(l); }
        else l = (ObjList*)it->second.o;
        l->v.push_back(b);
        auto* in = (ObjInst*)b.o;
        if (Value* st = in->cls->lookup(vm.str("start"))) vm.callValue(Value::obj(vm.alloc<vx::ObjBound>(b, *st)), 0, nullptr);
        return b;
    });

    // ---- animacje szkieletowe (modele glTF)
    method("play", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        Entity* e = ent(vm, a[0]);
        sync();
        const ModelAsset* m = model(e->model);
        if (!m) vm.error("play(): obiekt nie ma modelu z animacjami (ustaw e.model = \"plik.glb\")");
        std::string name = argc > 1 ? vm.toStr(a[1]) : (m->clips.empty() ? "" : m->clips[0].name);
        int clip = -1;
        for (size_t i = 0; i < m->clips.size(); i++) if (m->clips[i].name == name) clip = (int)i;
        if (clip < 0) {
            // bez względu na wielkość liter, potem po numerze
            std::string low = name;
            for (auto& c : low) c = (char)std::tolower((unsigned char)c);
            for (size_t i = 0; i < m->clips.size() && clip < 0; i++) {
                std::string n = m->clips[i].name;
                for (auto& c : n) c = (char)std::tolower((unsigned char)c);
                if (n == low) clip = (int)i;
            }
            if (clip < 0 && a[1].isNum() && a[1].n >= 0 && a[1].n < m->clips.size()) clip = (int)a[1].n;
        }
        if (clip < 0) {
            std::string list;
            for (auto& c : m->clips) list += (list.empty() ? "" : ", ") + c.name;
            vm.error("play(): model nie ma animacji '" + name + "' (są: " + (list.empty() ? "brak" : list) + ")");
        }
        Value restart = kw(k, "restart");
        bool loop = kw(k, "loop").isNil() ? true : vm.truthy(kw(k, "loop"));
        float speed = (float)num(vm, 0, a, 9, k, "speed", 1), fadeT = (float)num(vm, 0, a, 9, k, "fade", 0.25);
        if (e->anim.clip == clip && !vm.truthy(restart)) { e->anim.loop = loop; e->anim.speed = speed; return Value::nil(); }
        if (e->anim.clip >= 0 && fadeT > 0) { e->prevAnim = e->anim; e->fade = 0; e->fadeLen = fadeT; } else e->fadeLen = 0;
        e->anim = Entity::Track{clip, 0, speed, loop, 1};
        e->inst->fields[vm.str("anim")] = vm.strv(m->clips[clip].name);
        return Value::nil();
    });
    method("stop_anim", [](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        e->anim.clip = -1; e->fadeLen = 0;
        e->inst->fields[vm.str("anim")] = Value::nil();
        return Value::nil();
    });
    method("animations", [this](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        sync();
        ObjList* l = vm.list();
        if (const ModelAsset* m = model(e->model)) for (auto& c : m->clips) l->v.push_back(vm.strv(c.name));
        return Value::obj(l);
    });
    method("anim_time", [](VM& vm, int, Value* a, const KwArgs*) { return Value::num(ent(vm, a[0])->anim.time); });
    method("anim_done", [this](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        const ModelAsset* m = model(e->model);
        if (!m || e->anim.clip < 0) return Value::boolean(true);
        return Value::boolean(!e->anim.loop && e->anim.time >= m->clips[e->anim.clip].duration);
    });
    method("bone", [this](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        const ModelAsset* m = model(e->model);
        std::string n = vm.toStr(a[1]);
        if (m) for (size_t i = 0; i < m->nodes.size() && i < e->nodeWorld.size(); i++)
            if (m->nodes[i].name == n) { V3 p = (e->world * e->nodeWorld[i]).point(V3()); return tuple(vm, {p.x, p.y, p.z}); }
        vm.error("bone(): brak kości '" + n + "'");
    });
    method("bones", [this](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        ObjList* l = vm.list();
        if (const ModelAsset* m = model(e->model)) for (auto& n : m->nodes) l->v.push_back(vm.strv(n.name));
        return Value::obj(l);
    });
    method("size", [this](VM& vm, int, Value* a, const KwArgs*) {
        Entity* e = ent(vm, a[0]);
        sync();
        V3 h = e->halfExt() * 2.0f;
        return tuple(vm, {h.x, h.y, h.z});
    });
    method("play_sound", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        Entity* e = ent(vm, a[0]);
        auto bytes = soundBytes(vm.toStr(argOrKw(argc, a, 1, k, "name")));
        if (!bytes) return Value::num(0);
        float vol = (float)num(vm, argc, a, 2, k, "volume", 1);
        int id = mix.play(bytes, 0, 0, (float)num(vm, 0, a, 9, k, "pitch", 1), vm.truthy(kw(k, "loop")), false);
        if (id) { positional.push_back({id, e, vol, (float)num(vm, 0, a, 9, k, "range", 25)}); updatePositional(); }
        return Value::num(id);
    });

    // ---- tworzenie obiektów
    def("spawn", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        std::string shape = "cube";
        Value sv = argOrKw(argc, a, 0, k, "shape");
        if (sv.isObj() && sv.o->type == vx::OT::Str) shape = ((ObjStr*)sv.o)->s;
        int mesh = -1;
        for (int i = 0; i < MESH_BUILTIN_COUNT; i++) if (shape == SHAPES[i]) mesh = i;
        // spawn("lis.glb") albo spawn(model="lis.glb") – model 3D zamiast kształtu
        std::string ex = assets::ext(shape);
        if (mesh < 0 && (ex == "glb" || ex == "gltf" || ex == "obj")) mesh = MESH_CUBE;
        if (mesh < 0 && shape == "light") mesh = MESH_SPHERE;
        if (mesh < 0) vm.error("spawn(): nieznany kształt '" + shape + "' (cube, sphere, plane, cylinder, cone, pyramid, disc, torus, capsule)");
        if (ents.size() >= 20000) vm.error("Za dużo obiektów na scenie (limit 20000)");
        auto e = std::make_unique<Entity>();
        e->mesh = mesh;
        ObjInst* in = vm.alloc<ObjInst>(entityClass);
        in->host = e.get();
        e->inst = in;
        auto& f = in->fields;
        f[vm.str("shape")] = vm.strv(shape == "light" || ex == "glb" || ex == "gltf" || ex == "obj" ? "cube" : shape);
        if (ex == "glb" || ex == "gltf" || ex == "obj") f[vm.str("model")] = vm.strv(shape);
        if (shape == "light") { f[vm.str("light")] = vm.strv("point"); f[vm.str("shadow")] = Value::boolean(false); f[vm.str("visible")] = Value::boolean(false); }
        f[vm.str("x")] = Value::num(num(vm, argc, a, 1, k, "x", 0));
        f[vm.str("y")] = Value::num(num(vm, argc, a, 2, k, "y", 0));
        f[vm.str("z")] = Value::num(num(vm, argc, a, 3, k, "z", 0));
        for (const char* n : {"rx", "ry", "rz", "vx", "vy", "vz"}) f[vm.str(n)] = Value::num(0);
        double sx = 1, sy = 1, sz = 1;
        Value size = kw(k, "size");
        if (size.isNum()) sx = sy = sz = size.n;
        else if (size.isObj() && size.o->type == vx::OT::List) {
            auto& l = ((ObjList*)size.o)->v;
            if (l.size() != 3) vm.error("size=(szerokość, wysokość, głębokość)");
            sx = vm.numArg(l[0], "size"); sy = vm.numArg(l[1], "size"); sz = vm.numArg(l[2], "size");
        }
        if (mesh == MESH_PLANE && !size.isObj() && !size.isNum()) { sx = sz = 10; }
        f[vm.str("sx")] = Value::num(sx); f[vm.str("sy")] = Value::num(sy); f[vm.str("sz")] = Value::num(sz);
        f[vm.str("color")] = kw(k, "color").isNil() ? vm.strv("white") : kw(k, "color");
        if (shape != "light") f[vm.str("visible")] = Value::boolean(true);
        f[vm.str("name")] = vm.strv("");
        f[vm.str("tag")] = vm.strv("");
        f[vm.str("_id")] = Value::num(nextRuntimeId++);
        f[vm.str("on_ground")] = Value::boolean(false);
        Value body = kw(k, "body");
        f[vm.str("body")] = body.isNil() ? (mesh == MESH_PLANE ? vm.strv("static") : vm.strv("none")) : body;
        // pozostałe argumenty nazwane → pola (name, tag, gravity, bounce, emissive...)
        if (k) for (auto& [kk, v] : *k) {
            const std::string& n = kk->s;
            if (n == "shape" || n == "x" || n == "y" || n == "z" || n == "size" || n == "color" || n == "body") continue;
            f[kk] = v;
        }
        Entity* raw = e.get();
        ents.push_back(std::move(e));
        (void)raw;
        return Value::obj(in);
    });
    def("find", [this](VM& vm, int, Value* a, const KwArgs*) {
        for (auto& e : ents) {
            if (e->dead) continue;
            auto it = e->inst->fields.find(vm.str("name"));
            if (it != e->inst->fields.end() && vm.equal(it->second, a[0])) return Value::obj(e->inst);
        }
        return Value::nil();
    });
    def("with_tag", [this](VM& vm, int, Value* a, const KwArgs*) {
        ObjList* l = vm.list();
        for (auto& e : ents) {
            if (e->dead) continue;
            auto it = e->inst->fields.find(vm.str("tag"));
            if (it != e->inst->fields.end() && vm.equal(it->second, a[0])) l->v.push_back(Value::obj(e->inst));
        }
        return Value::obj(l);
    });
    def("entities", [this](VM& vm, int, Value*, const KwArgs*) {
        ObjList* l = vm.list();
        for (auto& e : ents) if (!e->dead) l->v.push_back(Value::obj(e->inst));
        return Value::obj(l);
    });
    def("clear_scene", [this](VM&, int, Value*, const KwArgs*) { for (auto& e : ents) e->dead = true; follow = nullptr; return Value::nil(); });

    // ---- kamera i świat
    def("camera", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        scene3D = true;
        camPos = V3((float)num(vm, argc, a, 0, k, "x", camPos.x), (float)num(vm, argc, a, 1, k, "y", camPos.y), (float)num(vm, argc, a, 2, k, "z", camPos.z));
        camTarget = V3((float)num(vm, argc, a, 3, k, "tx", camTarget.x), (float)num(vm, argc, a, 4, k, "ty", camTarget.y), (float)num(vm, argc, a, 5, k, "tz", camTarget.z));
        fov = (float)num(vm, argc, a, 6, k, "fov", fov);
        follow = nullptr;
        return Value::nil();
    });
    def("camera_follow", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        scene3D = true;
        follow = a[0].isNil() ? nullptr : ent(vm, a[0]);
        followDist = (float)num(vm, argc, a, 1, k, "distance", 8);
        followHeight = (float)num(vm, argc, a, 2, k, "height", 4);
        followSmooth = (float)num(vm, argc, a, 3, k, "smooth", 6);
        Value rot = kw(k, "rotate");
        camFollowRot = rot.isNil() ? true : vm.truthy(rot);
        fov = (float)num(vm, 0, a, 9, k, "fov", fov);
        return Value::nil();
    });
    def("sun", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        fd.sunDir = V3((float)num(vm, argc, a, 0, k, "dx", -0.4), (float)num(vm, argc, a, 1, k, "dy", -1), (float)num(vm, argc, a, 2, k, "dz", -0.3)).norm();
        Color c = parseColor(vm, argOrKw(argc, a, 3, k, "color"), {1, 0.97f, 0.9f});
        float p = (float)num(vm, argc, a, 4, k, "power", 1);
        fd.sunColor = {c.r * p, c.g * p, c.b * p, 1};
        return Value::nil();
    });
    def("ambient", [this](VM& vm, int argc, Value* a, const KwArgs* k) { fd.ambient = parseColor(vm, argOrKw(argc, a, 0, k, "color")); return Value::nil(); });
    def("sky", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        fd.skyTop = parseColor(vm, argOrKw(argc, a, 0, k, "top"));
        fd.skyBottom = parseColor(vm, argOrKw(argc, a, 1, k, "bottom"), fd.skyTop);
        fd.fogColor = fd.skyBottom;
        return Value::nil();
    });
    def("background", [this](VM& vm, int argc, Value* a, const KwArgs* k) { fd.skyTop = fd.skyBottom = parseColor(vm, argOrKw(argc, a, 0, k, "color")); return Value::nil(); });
    def("fog", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        fd.fogColor = parseColor(vm, argOrKw(argc, a, 0, k, "color"), fd.skyBottom);
        fd.fogNear = (float)num(vm, argc, a, 1, k, "near", 30);
        fd.fogFar = (float)num(vm, argc, a, 2, k, "far", 120);
        return Value::nil();
    });
    def("shadows", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        shadowsOn = argc == 0 || vm.truthy(a[0]);
        shadowSize = (float)std::max(5.0, std::min(200.0, num(vm, argc, a, 1, k, "size", shadowSize)));
        return Value::nil();
    });
    def("exposure", [this](VM& vm, int argc, Value* a, const KwArgs* k) { fd.exposure = (float)num(vm, argc, a, 0, k, "value", 1); return Value::nil(); });
    def("sun_disc", [this](VM& vm, int argc, Value* a, const KwArgs*) { fd.sunDisc = argc == 0 || vm.truthy(a[0]); return Value::nil(); });
    def("emit", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        V3 p((float)num(vm, argc, a, 0, k, "x", 0), (float)num(vm, argc, a, 1, k, "y", 0), (float)num(vm, argc, a, 2, k, "z", 0));
        int count = (int)std::max(1.0, std::min(500.0, num(vm, argc, a, 3, k, "count", 20)));
        Color c0 = parseColor(vm, kw(k, "color"), {1, 0.8f, 0.3f, 1});
        Color c1 = parseColor(vm, kw(k, "color2"), Color{c0.r, c0.g * 0.3f, c0.b * 0.2f, 0});
        float speed = (float)num(vm, 0, a, 9, k, "speed", 4), life = (float)num(vm, 0, a, 9, k, "life", 0.8);
        float size = (float)num(vm, 0, a, 9, k, "size", 0.25), grav = (float)num(vm, 0, a, 9, k, "gravity", 0.3);
        float spread = (float)num(vm, 0, a, 9, k, "spread", 1);
        V3 dir((float)num(vm, 0, a, 9, k, "dx", 0), (float)num(vm, 0, a, 9, k, "dy", 1), (float)num(vm, 0, a, 9, k, "dz", 0));
        static uint32_t seed = 12345;
        auto rnd = [&]() { seed = seed * 1664525u + 1013904223u; return (seed >> 8) / 16777216.0f; };
        for (int i = 0; i < count && parts.size() < 4000; i++) {
            V3 r(rnd() * 2 - 1, rnd() * 2 - 1, rnd() * 2 - 1);
            V3 v = (dir.norm() * (1 - spread) + r.norm() * spread).norm() * (speed * (0.5f + rnd()));
            float l = life * (0.6f + rnd() * 0.8f);
            parts.push_back({p, v, l, l, size, size * 0.2f, grav, 1.5f, c0, c1});
        }
        return Value::nil();
    });
    def("gravity", [this](VM& vm, int argc, Value* a, const KwArgs* k) { gravity = (float)num(vm, argc, a, 0, k, "g", 20); return Value::nil(); });
    def("raycast", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        V3 o((float)num(vm, argc, a, 0, k, "x", 0), (float)num(vm, argc, a, 1, k, "y", 0), (float)num(vm, argc, a, 2, k, "z", 0));
        V3 d = V3((float)num(vm, argc, a, 3, k, "dx", 0), (float)num(vm, argc, a, 4, k, "dy", -1), (float)num(vm, argc, a, 5, k, "dz", 0)).norm();
        float maxd = (float)num(vm, argc, a, 6, k, "max", 100);
        Value ignore = kw(k, "ignore");
        sync();
        Entity* best = nullptr;
        float bt = maxd;
        for (auto& e : ents) {
            if (e->dead || !e->visible) continue;
            if (ignore.isObj() && ignore.o == e->inst) continue;
            V3 mn = e->aabbMin(), mx = e->aabbMax();
            float t0 = 0, t1 = bt;
            bool hit = true;
            for (int ax = 0; ax < 3 && hit; ax++) {
                float oo = ax == 0 ? o.x : ax == 1 ? o.y : o.z, dd = ax == 0 ? d.x : ax == 1 ? d.y : d.z;
                float lo = ax == 0 ? mn.x : ax == 1 ? mn.y : mn.z, hi = ax == 0 ? mx.x : ax == 1 ? mx.y : mx.z;
                if (std::fabs(dd) < 1e-8f) { if (oo < lo || oo > hi) hit = false; continue; }
                float ta = (lo - oo) / dd, tb = (hi - oo) / dd;
                if (ta > tb) std::swap(ta, tb);
                t0 = std::max(t0, ta); t1 = std::min(t1, tb);
                if (t0 > t1) hit = false;
            }
            if (hit && t0 < bt) { bt = t0; best = e.get(); }
        }
        if (!best) return Value::nil();
        vx::ObjDict* r = vm.dict();
        r->set(vm.strv("entity"), Value::obj(best->inst));
        r->set(vm.strv("distance"), Value::num(bt));
        V3 p = o + d * bt;
        r->set(vm.strv("x"), Value::num(p.x)); r->set(vm.strv("y"), Value::num(p.y)); r->set(vm.strv("z"), Value::num(p.z));
        return Value::obj(r);
    });

    // ---- 2D
    def("screen", [this](VM& vm, int argc, Value* a, const KwArgs* k) { virtW = (float)std::max(50.0, std::min(4000.0, num(vm, argc, a, 0, k, "width", 360))); return Value::nil(); });
    def("width", [this](VM&, int, Value*, const KwArgs*) { return Value::num(fd.virtW); });
    def("height", [this](VM&, int, Value*, const KwArgs*) { return Value::num(fd.virtH); });
    def("rect", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        rect((float)num(vm, argc, a, 0, k, "x", 0), (float)num(vm, argc, a, 1, k, "y", 0), (float)num(vm, argc, a, 2, k, "w", 10), (float)num(vm, argc, a, 3, k, "h", 10),
             argColor(vm, argOrKw(argc, a, 4, k, "color")));
        return Value::nil();
    });
    def("circle", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        float r = (float)num(vm, argc, a, 2, k, "r", 10);
        circle((float)num(vm, argc, a, 0, k, "x", 0), (float)num(vm, argc, a, 1, k, "y", 0), r, argColor(vm, argOrKw(argc, a, 3, k, "color")),
               std::max(16, std::min(72, (int)(r * 1.2f))));
        return Value::nil();
    });
    def("line", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        line((float)num(vm, argc, a, 0, k, "x1", 0), (float)num(vm, argc, a, 1, k, "y1", 0), (float)num(vm, argc, a, 2, k, "x2", 0), (float)num(vm, argc, a, 3, k, "y2", 0),
             (float)num(vm, argc, a, 5, k, "width", 2), argColor(vm, argOrKw(argc, a, 4, k, "color")));
        return Value::nil();
    });
    def("tri", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        if (argc < 6) vm.error("tri(x1, y1, x2, y2, x3, y3, kolor)");
        tri((float)vm.numArg(a[0], "tri"), (float)vm.numArg(a[1], "tri"), (float)vm.numArg(a[2], "tri"), (float)vm.numArg(a[3], "tri"),
            (float)vm.numArg(a[4], "tri"), (float)vm.numArg(a[5], "tri"), argColor(vm, argOrKw(argc, a, 6, k, "color")));
        return Value::nil();
    });
    def("poly", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        auto pts = ((ObjList*)a[0].o)->v;
        uint32_t c = argColor(vm, argOrKw(argc, a, 1, k, "color"));
        auto P = [&](size_t i, float& x, float& y) { auto& p = ((ObjList*)pts[i].o)->v; x = (float)vm.numArg(p[0], "poly"); y = (float)vm.numArg(p[1], "poly"); };
        if (pts.size() < 3) return Value::nil();
        float x0, y0; P(0, x0, y0);
        for (size_t i = 1; i + 1 < pts.size(); i++) { float x1, y1, x2, y2; P(i, x1, y1); P(i + 1, x2, y2); tri(x0, y0, x1, y1, x2, y2, c); }
        return Value::nil();
    });
    def("text", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        std::string s = vm.toStr(argOrKw(argc, a, 0, k, "text"));
        Value al = argOrKw(argc, a, 5, k, "align");
        int align = 0;
        if (al.isObj() && al.o->type == vx::OT::Str) { auto& t = ((ObjStr*)al.o)->s; align = t == "center" ? 1 : t == "right" ? 2 : 0; }
        float w = text(s, (float)num(vm, argc, a, 1, k, "x", 0), (float)num(vm, argc, a, 2, k, "y", 0), (float)num(vm, argc, a, 3, k, "size", 20),
                       argColor(vm, argOrKw(argc, a, 4, k, "color")), align);
        return Value::num(w);
    });
    def("text_width", [this](VM& vm, int argc, Value* a, const KwArgs* k) { return Value::num(textWidth(vm.toStr(a[0]), (float)num(vm, argc, a, 1, k, "size", 20))); });

    // ---- wejście
    def("use_pad", [this](VM& vm, int argc, Value* a, const KwArgs* k) { padOn = argc == 0 || vm.truthy(a[0]); padButtons = (int)num(vm, argc, a, 1, k, "buttons", 2); return Value::nil(); });
    def("pad", [this](VM& vm, int, Value*, const KwArgs*) {
        vx::ObjDict* d = vm.dict();
        auto b = [&](const char* n, bool v) { d->set(vm.strv(n), Value::boolean(v)); };
        b("left", pad.left); b("right", pad.right); b("up", pad.up); b("down", pad.down); b("a", pad.a); b("b", pad.b);
        d->set(vm.strv("x"), Value::num(pad.sx)); d->set(vm.strv("y"), Value::num(pad.sy));
        return Value::obj(d);
    });
    def("taps", [this](VM& vm, int, Value*, const KwArgs*) {
        ObjList* l = vm.list();
        for (auto& [x, y] : tapsNow) l->v.push_back(tuple(vm, {x, y}));
        return Value::obj(l);
    });
    def("touches", [this](VM& vm, int, Value*, const KwArgs*) {
        ObjList* l = vm.list();
        for (auto& [x, y] : touchesNow) l->v.push_back(tuple(vm, {x, y}));
        return Value::obj(l);
    });
    def("key", [this](VM& vm, int, Value* a, const KwArgs*) {
        std::string n = vm.toStr(a[0]);
        for (auto& k : input.keysDown) if (k == n) return Value::boolean(true);
        return Value::boolean(false);
    });

    // ---- dźwięk (odtwarza platforma)
    def("sfx", [this](VM& vm, int, Value* a, const KwArgs*) { emitAudio("sfx:" + vm.toStr(a[0])); return Value::nil(); });
    def("tone", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        emitAudio("tone:" + vx::fmtNum(num(vm, argc, a, 0, k, "freq", 440)) + ":" + vx::fmtNum(num(vm, argc, a, 1, k, "duration", 0.2)));
        return Value::nil();
    });
    def("music", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        emitAudio("music:" + vx::fmtNum(num(vm, argc, a, 0, k, "seed", 1)) + ":" + vx::fmtNum(num(vm, argc, a, 1, k, "quality", 0.8)));
        return Value::nil();
    });
    def("stop_music", [this](VM&, int, Value*, const KwArgs*) { emitAudio("music:stop"); return Value::nil(); });
    def("time", [this](VM&, int, Value*, const KwArgs*) { return Value::num(time); });

    // ---- zasoby, sprite'y, efekty obrazu, dźwięk z plików
    def("sprite", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        std::string name = vm.toStr(argOrKw(argc, a, 0, k, "image"));
        int t = textureIndex(name, true);
        if (t < 0) vm.error("sprite(): nie ma obrazu '" + name + "'");
        const TextureData& td = texList[t];
        int cols = (int)std::max(1.0, num(vm, 0, a, 9, k, "cols", 1)), rows = (int)std::max(1.0, num(vm, 0, a, 9, k, "rows", 1));
        int frame = (int)num(vm, 0, a, 9, k, "frame", 0);
        frame = ((frame % (cols * rows)) + cols * rows) % (cols * rows);
        float fw = (float)td.w / cols, fh = (float)td.h / rows;
        float w = (float)num(vm, argc, a, 3, k, "w", fw), h = (float)num(vm, argc, a, 4, k, "h", (kw(k, "w").isNil() && argc <= 3) ? fh : w * fh / fw);
        float x = (float)num(vm, argc, a, 1, k, "x", 0), y = (float)num(vm, argc, a, 2, k, "y", 0);
        if (vm.truthy(kw(k, "center"))) { x -= w / 2; y -= h / 2; }
        float u0 = (float)(frame % cols) / cols, v0 = (float)(frame / cols) / rows, u1 = u0 + 1.0f / cols, v1 = v0 + 1.0f / rows;
        if (vm.truthy(kw(k, "flip"))) std::swap(u0, u1);
        if (vm.truthy(kw(k, "flip_y"))) std::swap(v0, v1);
        sprite(t, x, y, w, h, (float)num(vm, argc, a, 5, k, "rot", 0), argColor(vm, kw(k, "color")), u0, v0, u1, v1);
        return Value::nil();
    });
    def("image_size", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        int t = textureIndex(vm.toStr(argOrKw(argc, a, 0, k, "image")), true);
        if (t < 0) return Value::nil();
        return tuple(vm, {(double)texList[t].w, (double)texList[t].h});
    });
    def("pixel_art", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        int t = textureIndex(vm.toStr(argOrKw(argc, a, 0, k, "image")), true);
        if (t >= 0) { texList[t].nearest = argc < 2 || vm.truthy(a[1]); texList[t].version++; }
        return Value::nil();
    });
    def("bloom", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        fd.bloom = (float)std::max(0.0, std::min(3.0, num(vm, argc, a, 0, k, "strength", 0.6)));
        fd.bloomThreshold = (float)std::max(0.1, std::min(2.0, num(vm, argc, a, 1, k, "threshold", 0.85)));
        return Value::nil();
    });
    def("vignette", [this](VM& vm, int argc, Value* a, const KwArgs* k) { fd.vignette = (float)std::max(0.0, std::min(1.0, num(vm, argc, a, 0, k, "strength", 0.4))); return Value::nil(); });
    def("ambient_occlusion", [this](VM& vm, int argc, Value* a, const KwArgs* k) { fd.ssao = (float)std::max(0.0, std::min(1.0, num(vm, argc, a, 0, k, "strength", 0.6))); return Value::nil(); });
    def("play_sound", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        auto bytes = soundBytes(vm.toStr(argOrKw(argc, a, 0, k, "name")));
        if (!bytes) return Value::num(0);
        return Value::num(mix.play(bytes, (float)num(vm, argc, a, 1, k, "volume", 1), (float)num(vm, 0, a, 9, k, "pan", 0),
                                   (float)num(vm, 0, a, 9, k, "pitch", 1), vm.truthy(kw(k, "loop")), false));
    });
    def("play_music", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        auto bytes = soundBytes(vm.toStr(argOrKw(argc, a, 0, k, "name")));
        if (!bytes) return Value::num(0);
        emitAudio("music:stop");
        Value loop = kw(k, "loop");
        musicId = mix.play(bytes, (float)num(vm, argc, a, 1, k, "volume", 0.7), 0, 1, loop.isNil() ? true : vm.truthy(loop), true);
        return Value::num(musicId);
    });
    def("stop_sound", [this](VM& vm, int argc, Value* a, const KwArgs*) { if (argc > 0) mix.stop((int)vm.numArg(a[0], "stop_sound")); return Value::nil(); });
    def("sound_playing", [this](VM& vm, int argc, Value* a, const KwArgs*) { return Value::boolean(argc > 0 && mix.playing((int)vm.numArg(a[0], "sound_playing"))); });
    def("volume", [this](VM& vm, int argc, Value* a, const KwArgs* k) { mix.setMaster((float)std::max(0.0, std::min(1.0, num(vm, argc, a, 0, k, "value", 0.9)))); return Value::nil(); });
    def("joint", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        if (argc < 2) vm.error("joint(a, b, length=None, stiffness=1)");
        Entity* e1 = ent(vm, a[0]);
        Entity* e2 = ent(vm, a[1]);
        sync();
        float len = (float)num(vm, argc, a, 2, k, "length", (e2->pos - e1->pos).len());
        joints.push_back({e1, e2, len, (float)std::max(0.0, std::min(1.0, num(vm, argc, a, 3, k, "stiffness", 1)))});
        return Value::nil();
    });
    def("unjoint", [this](VM& vm, int argc, Value* a, const KwArgs*) {
        Entity* e1 = argc > 0 ? ent(vm, a[0]) : nullptr;
        joints.erase(std::remove_if(joints.begin(), joints.end(), [&](const Joint& j) { return !e1 || j.a == e1 || j.b == e1; }), joints.end());
        return Value::nil();
    });
    def("load_scene", [this](VM& vm, int argc, Value* a, const KwArgs*) {
        std::string n = argc > 0 ? vm.toStr(a[0]) : "";
        if (!project.isObj() || !project["scenes"][n].isObj()) vm.error("load_scene(): nie ma sceny '" + n + "'");
        pendingScene = n;
        return Value::nil();
    });
    def("scene_name", [this](VM& vm, int, Value*, const KwArgs*) { return vm.strv(sceneName); });
    def("spawn_prefab", [this](VM& vm, int argc, Value* a, const KwArgs* k) {
        std::string n = argc > 0 ? vm.toStr(a[0]) : "";
        const Json& pf = project["prefabs"][n];
        if (!pf.isObj()) vm.error("spawn_prefab(): nie ma prefabu '" + n + "'");
        V3 at((float)num(vm, argc, a, 1, k, "x", 0), (float)num(vm, argc, a, 2, k, "y", 0), (float)num(vm, argc, a, 3, k, "z", 0));
        Value root = instantiate(pf, at);
        if (!root.isNil() && !started) {}
        return root;
    });

    // silnik jako moduł: import engine / from engine import *
    vx::ObjDict* mod = vm.module("engine");
    for (size_t i = 0; i < vm.globals->keys.size(); i++) mod->set(vm.globals->keys[i], vm.globals->vals[i]);
    mod->set(vm.strv("Entity"), Value::obj(entityClass));
    vm.setGlobal("Entity", Value::obj(entityClass));
    // Unity-podobne zachowanie bazowe: class Gracz(Behaviour)
    vm.run(PRELUDE, "engine");
    for (const char* n : {"Behaviour", "Vec3", "after", "every", "tween", "cancel"}) mod->set(vm.strv(n), vm.global(n));
    vm.markHost = [this](VM& v) { for (auto& e : ents) v.markObj(e->inst); };
}

// ====================================================================== cykl życia

Engine::Engine() : vmp(std::make_unique<VM>()) {
    for (int i = 0; i < MESH_BUILTIN_COUNT; i++) meshList.push_back(buildMesh(i));
    vmp->print = [this](const std::string& s) { logLines.push_back(s); if (logLines.size() > 200) logLines.erase(logLines.begin()); };
    vmp->limits.instructionsPerRun = 20'000'000;
    bind();
}

Engine::~Engine() = default;

std::string Engine::load(const std::string& src) {
    err.clear();
    try {
        vmp->run(src, "gra");
    } catch (vx::VxError& e) {
        err = e.full();
    } catch (std::exception& e) {
        err = e.what();
    }
    return err;
}

void Engine::scriptError(const std::string& e) {
    if (err.empty()) err = e;
}

void Engine::callHook(const char* name, std::vector<Value> args) {
    if (!err.empty()) return;
    Value fn = vmp->global(name);
    if (fn.isNil()) return;
    try { vmp->call(fn, args); } catch (vx::VxError& e) { scriptError(e.full()); } catch (std::exception& e) { scriptError(e.what()); }
}

// ====================================================================== zasoby

bool Engine::readAsset(const std::string& name, std::vector<uint8_t>& out) {
    if (!assets::safeName(name)) return false;
    auto it = embedded.find(name);
    if (it != embedded.end()) { out.assign(it->second.begin(), it->second.end()); return true; }
    return reader && reader(name, out);
}

int Engine::textureIndex(const std::string& name, bool srgb) {
    if (name.empty()) return -1;
    std::string key = name + (srgb ? "" : "#L");
    auto it = texByName.find(key);
    if (it != texByName.end()) return it->second;
    std::vector<uint8_t> b;
    TextureData td;
    std::string e;
    int idx = -1;
    if (readAsset(name, b) && assets::decodeImage(b, td, e)) {
        td.name = name;
        td.srgb = srgb;
        texList.push_back(std::move(td));
        idx = (int)texList.size() - 1;
    } else logLines.push_back("Brak obrazu '" + name + "'" + (e.empty() ? "" : ": " + e));
    texByName[key] = idx;
    return idx;
}

int Engine::modelIndex(const std::string& name) {
    if (name.empty()) return -1;
    auto it = modelByName.find(name);
    if (it != modelByName.end()) return it->second;
    modelByName[name] = -1;
    std::vector<uint8_t> b;
    if (!readAsset(name, b)) { logLines.push_back("Brak modelu '" + name + "'"); return -1; }
    assets::Sink sink;
    sink.addMesh = [this](MeshData&& m) { meshList.push_back(std::move(m)); return (int)meshList.size() - 1; };
    sink.addMaterial = [this](const Material& m) { matList.push_back(m); return (int)matList.size() - 1; };
    sink.texture = [this](const std::string& n, bool srgb) { return textureIndex(n, srgb); };
    sink.addTexture = [this](const std::string& key, TextureData&& t) {
        auto f = texByName.find(key);
        if (f != texByName.end()) return f->second;
        texList.push_back(std::move(t));
        texByName[key] = (int)texList.size() - 1;
        return (int)texList.size() - 1;
    };
    AssetReader rd = [this](const std::string& n, std::vector<uint8_t>& o) { return readAsset(n, o); };
    ModelAsset m;
    std::string e;
    std::string ex = assets::ext(name);
    bool ok = ex == "obj" ? assets::loadObj(name, b, rd, sink, m, e) : assets::loadGltf(name, b, rd, sink, m, e);
    if (!ok) { logLines.push_back("Model '" + name + "': " + e); return -1; }
    models.push_back(std::move(m));
    modelByName[name] = (int)models.size() - 1;
    return (int)models.size() - 1;
}

std::shared_ptr<const std::vector<uint8_t>> Engine::soundBytes(const std::string& name) {
    auto it = soundCache.find(name);
    if (it != soundCache.end()) return it->second;
    auto v = std::make_shared<std::vector<uint8_t>>();
    std::shared_ptr<const std::vector<uint8_t>> r;
    if (readAsset(name, *v) && !v->empty()) r = v;
    else logLines.push_back("Brak dźwięku '" + name + "'");
    soundCache[name] = r;
    return r;
}

void Engine::emitAudio(const std::string& ev) {
    if (audio.size() < 64) audio.push_back(ev);
    if (ev == "music:stop" && musicId) { mix.stop(musicId); musicId = 0; }
    if (!editMode) mix.event(ev);
}

void Engine::updatePositional() {
    V3 fwd = (camTarget - camPos).norm(), right = fwd.cross(V3(0, 1, 0)).norm();
    for (auto it = positional.begin(); it != positional.end();) {
        if (!mix.playing(it->id) || !it->e || it->e->dead) { if (it->e && it->e->dead) mix.stop(it->id); it = positional.erase(it); continue; }
        V3 d = it->e->pos - camPos;
        float dist = d.len();
        float att = std::max(0.0f, 1.0f - dist / std::max(0.1f, it->range));
        float pan = dist > 0.01f ? std::max(-0.9f, std::min(0.9f, d.norm().dot(right))) : 0;
        mix.set(it->id, it->vol * att * att, pan, 1);
        ++it;
    }
}

Value Engine::instantiate(const Json& prefab, V3 at) {
    VM& vm = *vmp;
    // prefab: {"entities": [...]} – pierwszy obiekt to korzeń; id wewnątrz prefabu są lokalne
    const Json& list = prefab["entities"];
    if (!list.isArr() || list.size() == 0) return Value::nil();
    std::unordered_map<int, int> remap;
    for (auto& e : list.items()) remap[(int)e["id"].num(0)] = nextRuntimeId++;
    Value root = Value::nil();
    std::vector<std::pair<Entity*, const Json*>> made;
    for (auto& e : list.items()) {
        Json j = e;
        int nid = remap[(int)e["id"].num(0)];
        j.set("id", Json((double)nid));
        bool isRoot = !e.has("parent") || !remap.count((int)e["parent"].num(0));
        if (isRoot) {
            const Json& p = e["pos"];
            V3 off = p.isArr() && p.size() == 3 ? V3((float)p[0].num(), (float)p[1].num(), (float)p[2].num()) : V3();
            Json np = Json::array();
            np.push(Json((double)(at.x + (root.isNil() ? 0 : off.x)))); np.push(Json((double)(at.y + (root.isNil() ? 0 : off.y)))); np.push(Json((double)(at.z + (root.isNil() ? 0 : off.z))));
            j.set("pos", np);
        }
        addEntityJson(j);
        Entity* me = findById(nid);
        if (!me) continue;
        if (root.isNil()) root = Value::obj(me->inst);
        made.push_back({me, &e});
    }
    vm.roots.push_back(root);
    for (auto& [me, e] : made) {
        int pid = (int)(*e)["parent"].num(0);
        if (pid && remap.count(pid)) if (Entity* par = findById(remap[pid])) me->inst->fields[vm.str("parent")] = Value::obj(par->inst);
        attachScript(me, (*e)["script"].str());
    }
    vm.roots.pop_back();
    return root;
}

Entity* Engine::findById(int id) {
    VM& vm = *vmp;
    for (auto& e : ents) if (!e->dead && (int)fieldNum(vm, e->inst, "_id", 0) == id) return e.get();
    return nullptr;
}

void Engine::attachScript(Entity* me, const std::string& cls) {
    if (editMode || cls.empty()) return;
    VM& vm = *vmp;
    Value c = vm.global(cls);
    if (c.isNil()) throw std::runtime_error("Obiekt '" + vm.toStr(me->inst->fields[vm.str("name")]) + "': nie ma klasy zachowania '" + cls + "'");
    Value b = vm.call(c, {});
    vm.roots.push_back(b);
    Value* add = entityClass->lookup(vm.str("add"));
    Value args[2] = {Value::obj(me->inst), b};
    vm.callValue(*add, 2, args);
    vm.roots.pop_back();
}

void Engine::loadSceneNow(const std::string& name) {
    // nowa scena: obiekty znikają, skrypty i stan globalny gry zostają (jak SceneManager.LoadScene)
    for (auto& e : ents) e->dead = true;
    follow = nullptr;
    joints.clear();
    parts.clear();
    for (auto& p : positional) mix.stop(p.id);
    positional.clear();
    destroyMarked();
    const Json& scene = project["scenes"][name];
    sceneName = name;
    applyEnvironment(scene["environment"]);
    try {
        for (auto& e : scene["entities"].items()) addEntityJson(e);
        for (auto& e : scene["entities"].items()) {
            Entity* me = findById((int)e["id"].num(0));
            if (!me) continue;
            int pid = (int)e["parent"].num(0);
            if (pid) if (Entity* par = findById(pid)) me->inst->fields[vmp->str("parent")] = Value::obj(par->inst);
            attachScript(me, e["script"].str());
        }
        startSounds(scene["entities"]);
        callHook("on_scene", {vmp->strv(name)});
    } catch (vx::VxError& er) { scriptError(er.full()); } catch (std::exception& er) { scriptError(er.what()); }
}


void Engine::startSounds(const Json& list) {
    for (auto& e : list.items()) {
        std::string snd = e["sound"].str();
        if (snd.empty()) continue;
        Entity* me = findById((int)e["id"].num(0));
        auto bytes = soundBytes(snd);
        if (!me || !bytes) continue;
        int id = mix.play(bytes, 0, 0, 1, e["sound_loop"].boolean(true), false);
        if (id) positional.push_back({id, me, (float)e["sound_volume"].num(1), (float)e["sound_range"].num(25)});
    }
}

Json Engine::entityJson(int id) {
    VM& vm = *vmp;
    sync();
    Entity* e = findById(id);
    Json j = Json::object();
    if (!e) return j;
    auto arr = [](V3 v) { Json a = Json::array(); a.push(std::round(v.x * 1000) / 1000); a.push(std::round(v.y * 1000) / 1000); a.push(std::round(v.z * 1000) / 1000); return a; };
    j.set("id", id);
    j.set("pos", arr(e->pos));
    j.set("rot", arr(e->rot));
    j.set("scale", arr(e->scale));
    j.set("vel", arr(e->vel));
    for (auto& [k, v] : e->inst->fields) {
        const std::string& n = k->s;
        if (n.empty() || n[0] == '_' || n == "x" || n == "y" || n == "z" || n == "rx" || n == "ry" || n == "rz" || n == "sx" || n == "sy" || n == "sz" ||
            n == "vx" || n == "vy" || n == "vz") continue;
        if (v.isNum()) j.set(n, v.n);
        else if (v.isBool()) j.set(n, v.b);
        else if (v.isObj() && v.o->type == vx::OT::Str) j.set(n, ((ObjStr*)v.o)->s);
        else if (v.isObj() && v.o->type == vx::OT::Inst && ((ObjInst*)v.o)->host) {
            if (n == "parent") j.set("parent", (int)fieldNum(vm, ((ObjInst*)v.o), "_id", 0));
        } else if (!v.isNil()) j.set(n, vm.toStr(v));
    }
    j.set("on_ground", e->onGround);
    if (const ModelAsset* m = model(e->model)) {
        Json clips = Json::array();
        for (auto& c : m->clips) clips.push(c.name);
        j.set("_clips", clips);
        if (e->anim.clip >= 0) j.set("_anim", m->clips[e->anim.clip].name);
    }
    return j;
}

Json Engine::listEntities() {
    VM& vm = *vmp;
    Json out = Json::array();
    for (auto& e : ents) {
        if (e->dead) continue;
        Json x = Json::object();
        x.set("id", (int)fieldNum(vm, e->inst, "_id", 0));
        auto nm = e->inst->fields.find(vm.str("name"));
        x.set("name", nm != e->inst->fields.end() ? vm.toStr(nm->second) : "");
        x.set("parent", e->parent ? (int)fieldNum(vm, e->parent->inst, "_id", 0) : 0);
        x.set("kind", e->light ? "light" : e->model >= 0 ? "model" : "shape");
        x.set("shape", e->mesh >= 0 && e->mesh < MESH_BUILTIN_COUNT ? SHAPES[e->mesh] : "cube");
        out.push(x);
    }
    return out;
}

void Engine::animPreview(int id, const std::string& clip, float t, float speed) {
    sync();
    Entity* e = findById(id);
    if (!e) return;
    const ModelAsset* m = model(e->model);
    if (!m) return;
    for (size_t i = 0; i < m->clips.size(); i++)
        if (m->clips[i].name == clip) { e->anim.clip = (int)i; e->anim.time = t; e->anim.speed = speed; e->anim.loop = true; e->fadeLen = 0; }
}

bool Engine::entityWorld(int id, M4& out) {
    Entity* e = findById(id);
    if (!e) return false;
    out = e->world;
    return true;
}

V3 Engine::entityBoundsMin(int id) { Entity* e = findById(id); return e ? e->aabbMin() : V3(); }
V3 Engine::entityBoundsMax(int id) { Entity* e = findById(id); return e ? e->aabbMax() : V3(); }

float Engine::animTime(int id) {
    Entity* e = findById(id);
    return e ? e->anim.time : 0;
}

// ====================================================================== projekty

Value Engine::jsonToValue(const Json& j) {
    VM& vm = *vmp;
    switch (j.type()) {
        case Json::Null: return Value::nil();
        case Json::Bool: return Value::boolean(j.boolean());
        case Json::Num: return Value::num(j.num());
        case Json::Str: return vm.strv(j.str());
        case Json::Arr: {
            ObjList* l = vm.list();
            l->tuple = j.size() <= 4;
            vm.roots.push_back(Value::obj(l));
            for (auto& x : j.items()) l->v.push_back(jsonToValue(x));
            vm.roots.pop_back();
            return Value::obj(l);
        }
        case Json::Obj: {
            vx::ObjDict* d = vm.dict();
            vm.roots.push_back(Value::obj(d));
            for (auto& [k, v] : j.fields()) d->set(vm.strv(k), jsonToValue(v));
            vm.roots.pop_back();
            return Value::obj(d);
        }
    }
    return Value::nil();
}

Value Engine::callNative(const char* name, std::vector<Value> args, std::vector<std::pair<std::string, Value>> kw) {
    VM& vm = *vmp;
    Value fn = vm.global(name);
    KwArgs k;
    for (auto& [n, v] : kw) k.push_back({vm.str(n), v});
    std::vector<Value> keep = args;
    for (auto& [n, v] : kw) keep.push_back(v);
    vm.roots.insert(vm.roots.end(), keep.begin(), keep.end());
    Value r;
    try { r = vm.callValue(fn, (int)args.size(), args.data(), k.empty() ? nullptr : &k); }
    catch (...) { vm.roots.resize(vm.roots.size() - keep.size()); throw; }
    vm.roots.resize(vm.roots.size() - keep.size());
    return r;
}

void Engine::applyEnvironment(const Json& env) {
    VM& vm = *vmp;
    auto col = [&](const char* k, const char* def) { return vm.strv(env[k].str(def)); };
    auto v3 = [&](const Json& a, V3 d) { return a.isArr() && a.size() == 3 ? V3((float)a[0].num(), (float)a[1].num(), (float)a[2].num()) : d; };
    callNative("sky", {col("sky_top", "#4a90d9"), col("sky_bottom", "#cfe6f5")});
    V3 sd = v3(env["sun"], V3(-0.5f, -1, -0.35f));
    callNative("sun", {Value::num(sd.x), Value::num(sd.y), Value::num(sd.z), col("sun_color", "#fff4e0"), Value::num(env["sun_power"].num(1))});
    callNative("ambient", {col("ambient", "#8fa6c4")});
    const Json& fogj = env["fog"];
    callNative("fog", {vm.strv(fogj[0].str(env["sky_bottom"].str("#cfe6f5"))), Value::num(fogj[1].num(40)), Value::num(fogj[2].num(150))});
    callNative("shadows", {Value::boolean(env["shadows"].boolean(true)), Value::num(env["shadow_size"].num(25))});
    callNative("exposure", {Value::num(env["exposure"].num(1))});
    callNative("gravity", {Value::num(env["gravity"].num(20))});
    const Json& cam = env["camera"];
    if (cam.isObj()) {
        V3 p = v3(cam["pos"], V3(0, 5, 12)), t = v3(cam["target"], V3(0, 0, 0));
        callNative("camera", {Value::num(p.x), Value::num(p.y), Value::num(p.z), Value::num(t.x), Value::num(t.y), Value::num(t.z), Value::num(cam["fov"].num(60))});
    }
    if (env.has("screen_width")) virtW = (float)env["screen_width"].num(360);
    fd.bloom = (float)env["bloom"].num(0);
    fd.bloomThreshold = (float)env["bloom_threshold"].num(0.85);
    fd.vignette = (float)env["vignette"].num(0);
    fd.ssao = (float)env["ssao"].num(0);
    fd.sunDisc = env["sun_disc"].boolean(true);
}


void Engine::applyEntityJson(int id, const Json& j) {
    VM& vm = *vmp;
    Entity* e = findById(id);
    if (!e) return;
    auto& f = e->inst->fields;
    auto setv = [&](const char* k, Value v) { f[vm.str(k)] = v; };
    auto trip = [&](const Json& a, const char* x, const char* y, const char* z) {
        if (a.isArr() && a.size() == 3) { setv(x, Value::num(a[0].num())); setv(y, Value::num(a[1].num())); setv(z, Value::num(a[2].num())); }
    };
    trip(j["pos"], "x", "y", "z");
    trip(j["rot"], "rx", "ry", "rz");
    trip(j["scale"], "sx", "sy", "sz");
    if (j.has("shape")) {
        std::string sh = j["shape"].str("cube");
        for (int i = 0; i < MESH_BUILTIN_COUNT; i++) if (sh == SHAPES[i]) e->mesh = i;
        setv("shape", vm.strv(sh));
    }
    for (const char* k : {"color", "body", "name", "tag", "pattern", "pattern_color", "script", "model", "texture", "normal_map", "animation",
                          "light", "light_color", "collider", "parent_bone", "sound"})
        if (j.has(k)) setv(k, j[k].isStr() && j[k].str().empty() ? Value::nil() : jsonToValue(j[k]));
    for (const char* k : {"roughness", "metal", "emissive", "pattern_scale", "gravity", "bounce", "friction", "uv_scale", "intensity", "range",
                          "spot_angle", "mass", "sound_volume", "sound_range"})
        if (j.has(k)) setv(k, Value::num(j[k].num()));
    for (const char* k : {"visible", "shadow", "trigger", "lit", "sound_loop"})
        if (j.has(k)) setv(k, Value::boolean(j[k].boolean(true)));
    // zmiana animacji w edytorze → od razu widać nowy klip
    if (j.has("animation")) e->modelName = "\x01";
    const Json& props = j["props"];
    if (props.isObj()) for (auto& [k, v] : props.fields()) f[vm.str(k)] = jsonToValue(v);
}

void Engine::addEntityJson(const Json& j) {
    VM& vm = *vmp;
    Value inst = callNative("spawn", {vm.strv(j["shape"].str("cube"))});
    auto* in = (ObjInst*)inst.o;
    int id = (int)j["id"].num(0);
    in->fields[vm.str("_id")] = Value::num(id);
    applyEntityJson(id, j);
    // Rodzic (po id) – ustawiany po utworzeniu wszystkich obiektów w loadProject
}

void Engine::removeEntity(int id) {
    if (Entity* e = findById(id)) e->dead = true;
    destroyMarked();
}

std::string Engine::loadProject(const Json& proj, bool edit, const std::string& sceneName) {
    err.clear();
    editMode = edit;
    VM& vm = *vmp;
    try {
        if (proj["format"].str() != "vx-project") throw std::runtime_error("To nie jest projekt VX (brak \"format\": \"vx-project\")");
        std::string sn = sceneName.empty() ? proj["settings"]["start_scene"].str("main") : sceneName;
        project = proj;
        this->sceneName = sn;
        embedded.clear();
        for (auto& [name, a] : proj["assets"].fields())
            if (a["data"].isStr()) embedded[name] = assets::base64Decode(a["data"].str());
        const Json& scene = proj["scenes"][sn];
        if (!scene.isObj()) throw std::runtime_error("Brak sceny '" + sn + "'");
        if (proj["settings"].has("screen_width")) virtW = (float)proj["settings"]["screen_width"].num(360);
        applyEnvironment(scene["environment"]);
        // Skrypty: wszystkie pliki poza main.vx (klasy zachowań), na końcu main.vx (start/update/draw)
        const Json& scripts = proj["scripts"];
        if (!edit) {
            for (auto& [name, code] : scripts.fields()) {
                if (name == "main.vx") continue;
                try { vm.run(code.str(), name); } catch (vx::VxError& e) { throw std::runtime_error(name + ": " + e.full()); }
            }
            // skrypty wizualne (grafy / bloki) → klasy Graf_<nazwa>
            for (auto& [name, g] : proj["graphs"].fields()) {
                std::string gerr, code = visual::compile(name, g, gerr);
                if (!gerr.empty()) throw std::runtime_error("graf " + name + ": " + gerr);
                try { vm.run(code, "graf " + name); } catch (vx::VxError& e) { throw std::runtime_error("graf " + name + ": " + e.full()); }
            }
        } else {
            for (auto& [name, code] : scripts.fields()) {
                std::string c = vx::VM::check(code.str());
                if (!c.empty()) logLines.push_back(name + ": " + c);
            }
        }
        for (auto& e : scene["entities"].items()) addEntityJson(e);
        // hierarchia i zachowania
        for (auto& e : scene["entities"].items()) {
            int pid = (int)e["parent"].num(0);
            Entity* me = findById((int)e["id"].num(0));
            if (!me) continue;
            if (pid) if (Entity* par = findById(pid)) me->inst->fields[vm.str("parent")] = Value::obj(par->inst);
            attachScript(me, e["script"].str());
        }
        if (!edit) startSounds(scene["entities"]);
        if (!edit && scripts.has("main.vx")) {
            try { vm.run(scripts["main.vx"].str(), "main.vx"); } catch (vx::VxError& e) { throw std::runtime_error("main.vx: " + e.full()); }
        }
    } catch (vx::VxError& e) {
        err = e.full();
    } catch (std::exception& e) {
        err = e.what();
    }
    if (edit) started = true;   // w edytorze start() nie jest wołane
    return err;
}

int Engine::pick(float px, float py) {
    if (!fd.has3D) return 0;
    sync();
    float x = 2 * px / fd.width - 1, y = 1 - 2 * py / fd.height;
    // odwrotność projekcji: kierunek promienia w przestrzeni kamery
    float t = 1.0f / std::tan(fov * 0.0087266463f), aspect = (float)fd.width / std::max(1, fd.height);
    V3 dirCam(x * aspect / t, y / t, -1);
    V3 f = (camTarget - camPos).norm(), up(0, 1, 0);
    if (std::fabs(f.dot(up)) > 0.999f) up = V3(0, 0, 1);
    V3 r = f.cross(up).norm(), u = r.cross(f);
    V3 d = (r * dirCam.x + u * dirCam.y + f * -dirCam.z).norm();
    Entity* best = nullptr;
    float bt = 1e9f;
    for (auto& e : ents) {
        if (e->dead || !e->visible) continue;
        V3 mn = e->aabbMin(), mx = e->aabbMax();
        float t0 = 0, t1 = bt;
        bool hit = true;
        for (int ax = 0; ax < 3 && hit; ax++) {
            float oo = ax == 0 ? camPos.x : ax == 1 ? camPos.y : camPos.z, dd = ax == 0 ? d.x : ax == 1 ? d.y : d.z;
            float lo = ax == 0 ? mn.x : ax == 1 ? mn.y : mn.z, hi = ax == 0 ? mx.x : ax == 1 ? mx.y : mx.z;
            if (std::fabs(dd) < 1e-8f) { if (oo < lo || oo > hi) hit = false; continue; }
            float ta = (lo - oo) / dd, tb = (hi - oo) / dd;
            if (ta > tb) std::swap(ta, tb);
            t0 = std::max(t0, ta); t1 = std::min(t1, tb);
            if (t0 > t1) hit = false;
        }
        // płaszczyzny są „za” obiektami – wybieramy je tylko, gdy nic innego nie trafiło
        if (hit && e->mesh == MESH_PLANE) t0 += 1000;
        if (hit && t0 < bt) { bt = t0; best = e.get(); }
    }
    return best ? (int)fieldNum(*vmp, best->inst, "_id", 0) : 0;
}

std::vector<std::string> Engine::takeAudio() { std::vector<std::string> a; a.swap(audio); return a; }

void Engine::sync() {
    VM& vm = *vmp;
    static const char* bodies[] = {"none", "dynamic", "static", "kinematic"};
    auto strField = [&](ObjInst* in, const char* k) -> const std::string* {
        auto it = in->fields.find(vm.str(k));
        if (it == in->fields.end() || !it->second.isObj() || it->second.o->type != vx::OT::Str) return nullptr;
        return &((ObjStr*)it->second.o)->s;
    };
    for (auto& up : ents) {
        Entity* e = up.get();
        if (e->dead) continue;
        ObjInst* in = e->inst;
        e->pos = V3((float)fieldNum(vm, in, "x", 0), (float)fieldNum(vm, in, "y", 0), (float)fieldNum(vm, in, "z", 0));
        e->rot = V3((float)fieldNum(vm, in, "rx", 0), (float)fieldNum(vm, in, "ry", 0), (float)fieldNum(vm, in, "rz", 0));
        e->scale = V3((float)fieldNum(vm, in, "sx", 1), (float)fieldNum(vm, in, "sy", 1), (float)fieldNum(vm, in, "sz", 1));
        e->vel = V3((float)fieldNum(vm, in, "vx", 0), (float)fieldNum(vm, in, "vy", 0), (float)fieldNum(vm, in, "vz", 0));
        e->grav = (float)fieldNum(vm, in, "gravity", 1);
        e->bounce = (float)fieldNum(vm, in, "bounce", 0);
        e->friction = (float)fieldNum(vm, in, "friction", 0.85);
        e->emissive = (float)fieldNum(vm, in, "emissive", 0);
        e->visible = fieldNum(vm, in, "visible", 1) != 0;
        e->shadow = fieldNum(vm, in, "shadow", e->mesh == MESH_PLANE || e->mesh == MESH_DISC ? 0 : 1) != 0;
        e->lit = fieldNum(vm, in, "lit", 1) != 0;
        e->mat.rough = (float)fieldNum(vm, in, "roughness", 0.6);
        e->mat.metal = (float)fieldNum(vm, in, "metal", 0);
        e->mat.patScale = (float)fieldNum(vm, in, "pattern_scale", 1);
        e->mat.pattern = 0;
        e->uvScale = (float)fieldNum(vm, in, "uv_scale", 1);
        e->mass = (float)std::max(0.01, fieldNum(vm, in, "mass", 1));
        e->trigger = fieldNum(vm, in, "trigger", 0) != 0;
        if (const std::string* pat = strField(in, "pattern")) {
            static const char* names[] = {"", "checker", "grid", "noise", "stripes", "bricks", "wood", "tiles"};
            for (int i = 1; i < 8; i++) if (*pat == names[i]) e->mat.pattern = i;
        }
        auto pc = in->fields.find(vm.str("pattern_color"));
        if (pc != in->fields.end()) { try { e->mat.patColor = parseColor(vm, pc->second); } catch (vx::VxError& er) { scriptError(er.what()); } }
        else e->mat.patColor = Color{0, 0, 0, 0.25f};
        auto it = in->fields.find(vm.str("color"));
        try { e->color = it == in->fields.end() ? Color{} : parseColor(vm, it->second); } catch (vx::VxError& er) { scriptError(er.what()); }
        e->body = 0;
        if (const std::string* b = strField(in, "body")) for (int i = 0; i < 4; i++) if (*b == bodies[i]) e->body = i;
        auto pt = in->fields.find(vm.str("parent"));
        e->parent = (pt != in->fields.end() && pt->second.isObj() && pt->second.o->type == vx::OT::Inst && ((ObjInst*)pt->second.o)->host)
                        ? (Entity*)((ObjInst*)pt->second.o)->host : nullptr;
        if (e->parent && e->parent->dead) e->parent = nullptr;
        // model 3D
        const std::string* mn = strField(in, "model");
        std::string want = mn ? *mn : "";
        if (want != e->modelName) {
            e->modelName = want;
            e->model = modelIndex(want);
            e->anim = {}; e->prevAnim = {}; e->fadeLen = 0;
            e->nodeWorld.clear();
            e->animDirty = true;
            if (const ModelAsset* m = model(e->model)) {
                // automatyczna animacja z pola "animation" (edytor / projekt)
                if (const std::string* an = strField(in, "animation"))
                    for (size_t i = 0; i < m->clips.size(); i++) if (m->clips[i].name == *an) e->anim = Entity::Track{(int)i, 0, 1, true, 1};
            }
        }
        if (const ModelAsset* m = model(e->model)) { e->lmin = m->bmin; e->lmax = m->bmax; }
        else if (e->mesh == MESH_PLANE) { e->lmin = {-0.5f, -0.25f, -0.5f}; e->lmax = {0.5f, 0.0f, 0.5f}; }
        else { e->lmin = {-0.5f, -0.5f, -0.5f}; e->lmax = {0.5f, 0.5f, 0.5f}; }
        // tekstury na kształtach i modelach
        const std::string* tn = strField(in, "texture");
        std::string tw = tn ? *tn : "";
        if (tw != e->texName) { e->texName = tw; e->tex = textureIndex(tw, true); }
        const std::string* nn = strField(in, "normal_map");
        std::string nw = nn ? *nn : "";
        if (nw != e->normalName) { e->normalName = nw; e->normalTex = textureIndex(nw, false); }
        // światło
        e->light = 0;
        if (const std::string* l = strField(in, "light")) e->light = *l == "point" ? 1 : *l == "spot" ? 2 : 0;
        if (e->light) {
            auto lc = in->fields.find(vm.str("light_color"));
            try { e->lightColor = lc == in->fields.end() ? e->color : parseColor(vm, lc->second); } catch (vx::VxError& er) { scriptError(er.what()); }
            e->intensity = (float)fieldNum(vm, in, "intensity", 1);
            e->range = (float)std::max(0.1, fieldNum(vm, in, "range", 10));
            e->spotAngle = (float)std::max(1.0, std::min(170.0, fieldNum(vm, in, "spot_angle", 35)));
        }
        // kolider
        e->collider = 0;
        if (const std::string* c = strField(in, "collider")) e->collider = *c == "sphere" ? 1 : *c == "capsule" ? 2 : *c == "none" ? 3 : 0;
        else if (e->model < 0 && e->mesh == MESH_SPHERE) e->collider = 1;
        else if (e->model < 0 && e->mesh == MESH_CAPSULE) e->collider = 2;
        const std::string* bn = strField(in, "parent_bone");
        e->boneName = bn ? *bn : "";
    }
}

// ====================================================================== fizyka (pudełka obrócone, kule, kapsuły, wyzwalacze, stawy)

namespace {

struct Shape {
    int kind;        // 0 OBB, 1 kula, 2 kapsuła
    V3 c, ax[3], h;  // środek, osie, połówki
    float r = 0;     // promień (kula, kapsuła)
    V3 p0, p1;       // odcinek kapsuły
};

Shape shapeOf(const Entity& e) {
    Shape s;
    s.kind = e.collider == 1 ? 1 : e.collider == 2 ? 2 : 0;
    s.c = e.center();
    M4 r = M4::rotate(e.rot);
    s.ax[0] = V3(r.m[0], r.m[1], r.m[2]); s.ax[1] = V3(r.m[4], r.m[5], r.m[6]); s.ax[2] = V3(r.m[8], r.m[9], r.m[10]);
    s.h = e.halfExt();
    if (s.kind == 1) s.r = std::max(s.h.x, std::max(s.h.y, s.h.z));
    if (s.kind == 2) {
        s.r = std::max(s.h.x, s.h.z);
        float half = std::max(0.0f, s.h.y - s.r);
        s.p0 = s.c - s.ax[1] * half; s.p1 = s.c + s.ax[1] * half;
    }
    return s;
}

V3 closestOnBox(const Shape& b, V3 p) {
    V3 d = p - b.c, q = b.c;
    float hh[3] = {b.h.x, b.h.y, b.h.z};
    for (int i = 0; i < 3; i++) { float t = std::max(-hh[i], std::min(hh[i], d.dot(b.ax[i]))); q += b.ax[i] * t; }
    return q;
}

V3 closestOnSeg(V3 a, V3 b, V3 p) {
    V3 ab = b - a;
    float l = ab.dot(ab);
    float t = l > 1e-9f ? std::max(0.0f, std::min(1.0f, (p - a).dot(ab) / l)) : 0;
    return a + ab * t;
}

void segSeg(V3 p1, V3 q1, V3 p2, V3 q2, V3& c1, V3& c2) {
    V3 d1 = q1 - p1, d2 = q2 - p2, r = p1 - p2;
    float a = d1.dot(d1), e = d2.dot(d2), f = d2.dot(r), s, t;
    if (a <= 1e-9f && e <= 1e-9f) { c1 = p1; c2 = p2; return; }
    if (a <= 1e-9f) { s = 0; t = std::max(0.0f, std::min(1.0f, f / e)); }
    else {
        float c = d1.dot(r);
        if (e <= 1e-9f) { t = 0; s = std::max(0.0f, std::min(1.0f, -c / a)); }
        else {
            float b = d1.dot(d2), den = a * e - b * b;
            s = den > 1e-9f ? std::max(0.0f, std::min(1.0f, (b * f - c * e) / den)) : 0;
            t = (b * s + f) / e;
            if (t < 0) { t = 0; s = std::max(0.0f, std::min(1.0f, -c / a)); }
            else if (t > 1) { t = 1; s = std::max(0.0f, std::min(1.0f, (b - c) / a)); }
        }
    }
    c1 = p1 + d1 * s; c2 = p2 + d2 * t;
}

// Kula (środek p, promień r) kontra kształt b. Normalna od b do kuli.
bool sphereVs(V3 p, float r, const Shape& b, V3& n, float& depth) {
    V3 q;
    float rb = 0;
    if (b.kind == 0) {
        q = closestOnBox(b, p);
        V3 d = p - q;
        float l = d.len();
        if (l > r) return false;
        if (l > 1e-5f) { n = d * (1 / l); depth = r - l; return true; }
        // środek kuli w pudełku – wyjście najkrótszą drogą
        V3 loc = p - b.c;
        float hh[3] = {b.h.x, b.h.y, b.h.z}, best = 1e9f;
        for (int i = 0; i < 3; i++) {
            float x = loc.dot(b.ax[i]), pen = hh[i] - std::fabs(x);
            if (pen < best) { best = pen; n = b.ax[i] * (x < 0 ? -1.0f : 1.0f); }
        }
        depth = best + r;
        return true;
    }
    if (b.kind == 1) { q = b.c; rb = b.r; }
    else { q = closestOnSeg(b.p0, b.p1, p); rb = b.r; }
    V3 d = p - q;
    float l = d.len();
    if (l >= r + rb) return false;
    n = l > 1e-5f ? d * (1 / l) : V3(0, 1, 0);
    depth = r + rb - l;
    return true;
}

bool boxBox(const Shape& a, const Shape& b, V3& n, float& depth) {
    V3 t = a.c - b.c;
    float ha[3] = {a.h.x, a.h.y, a.h.z}, hb[3] = {b.h.x, b.h.y, b.h.z};
    depth = 1e9f;
    auto test = [&](V3 L) -> bool {
        float l = L.len();
        if (l < 1e-6f) return true;
        L = L * (1 / l);
        float ra = 0, rb = 0;
        for (int i = 0; i < 3; i++) { ra += ha[i] * std::fabs(a.ax[i].dot(L)); rb += hb[i] * std::fabs(b.ax[i].dot(L)); }
        float d = t.dot(L), o = ra + rb - std::fabs(d);
        if (o < 0) return false;
        if (o < depth - 1e-4f) { depth = o; n = d < 0 ? -L : L; }
        return true;
    };
    // osie ścian mają pierwszeństwo (stabilne stanie na podłodze), potem iloczyny krawędzi
    for (int i = 0; i < 3; i++) if (!test(b.ax[i])) return false;
    for (int i = 0; i < 3; i++) if (!test(a.ax[i])) return false;
    float faceDepth = depth;
    V3 faceN = n;
    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) if (!test(a.ax[i].cross(b.ax[j]))) return false;
    if (depth > faceDepth * 0.95f) { depth = faceDepth; n = faceN; }
    return true;
}

// Kontakt a–b: normalna wskazuje od b do a.
bool contact(const Shape& a, const Shape& b, V3& n, float& depth) {
    if (a.kind == 1) return sphereVs(a.c, a.r, b, n, depth);
    if (b.kind == 1) { if (!sphereVs(b.c, b.r, a, n, depth)) return false; n = -n; return true; }
    if (a.kind == 2 && b.kind == 2) {
        V3 c1, c2;
        segSeg(a.p0, a.p1, b.p0, b.p1, c1, c2);
        V3 d = c1 - c2;
        float l = d.len();
        if (l >= a.r + b.r) return false;
        n = l > 1e-5f ? d * (1 / l) : V3(0, 1, 0);
        depth = a.r + b.r - l;
        return true;
    }
    if (a.kind == 2) {
        // punkt odcinka najbliższy pudełku (kilka przybliżeń), potem kula–pudełko
        V3 p = closestOnSeg(a.p0, a.p1, b.c);
        for (int i = 0; i < 3; i++) p = closestOnSeg(a.p0, a.p1, closestOnBox(b, p));
        return sphereVs(p, a.r, b, n, depth);
    }
    if (b.kind == 2) { if (!contact(b, a, n, depth)) return false; n = -n; return true; }
    return boxBox(a, b, n, depth);
}

}  // namespace

void Engine::physics(float step) {
    VM& vm = *vmp;
    std::vector<Entity*> bodies;
    for (auto& e : ents) {
        if (e->dead) continue;
        e->contacts.clear();
        std::swap(e->triggerPrev, e->triggerNow);
        e->triggerNow.clear();
        if ((e->body != 0 || e->trigger) && e->collider != 3) bodies.push_back(e.get());
    }
    for (Entity* e : bodies) {
        e->onGround = false;
        if (e->body != 1) { if (e->body == 3) e->pos += e->vel * step; continue; }
        e->vel.y -= gravity * e->grav * step;
        // podział kroku przy dużych prędkościach (mniej przenikania przez cienkie ściany)
        e->pos += e->vel * step;
    }
    // faza szeroka: sortowanie po osi X
    std::vector<std::pair<float, Entity*>> order;
    std::vector<Shape> shapes(bodies.size());
    std::vector<V3> mins(bodies.size()), maxs(bodies.size());
    for (size_t i = 0; i < bodies.size(); i++) { mins[i] = bodies[i]->aabbMin(); maxs[i] = bodies[i]->aabbMax(); }
    std::vector<size_t> idx(bodies.size());
    for (size_t i = 0; i < idx.size(); i++) idx[i] = i;
    std::sort(idx.begin(), idx.end(), [&](size_t a, size_t b) { return mins[a].x < mins[b].x; });
    for (int iter = 0; iter < 2; iter++) {
        for (size_t i = 0; i < bodies.size(); i++) shapes[i] = shapeOf(*bodies[i]);
        for (size_t ii = 0; ii < idx.size(); ii++) {
            size_t i = idx[ii];
            for (size_t jj = ii + 1; jj < idx.size(); jj++) {
                size_t j = idx[jj];
                if (mins[j].x > maxs[i].x + 0.01f) break;
                Entity *a = bodies[i], *b = bodies[j];
                if (mins[i].y > maxs[j].y || mins[j].y > maxs[i].y || mins[i].z > maxs[j].z || mins[j].z > maxs[i].z) continue;
                bool trig = a->trigger || b->trigger;
                if (!trig && a->body != 1 && b->body != 1) continue;
                size_t ia = i, ib = j;
                if (!trig && a->body != 1) { std::swap(a, b); std::swap(ia, ib); }
                V3 n;
                float depth;
                if (!contact(shapes[ia], shapes[ib], n, depth)) continue;
                if (trig) {
                    if (iter == 0) { a->triggerNow.push_back(b); b->triggerNow.push_back(a); }
                    continue;
                }
                float share = 1;
                if (b->body == 1) share = b->mass / (a->mass + b->mass);
                a->pos += n * (depth * share);
                if (b->body == 1) b->pos += n * (-depth * (1 - share));
                auto resolve = [](Entity* e, V3 nn, float k) {
                    float vn = e->vel.dot(nn);
                    if (vn < 0) e->vel += nn * (-vn * (1 + e->bounce) * k);
                };
                if (b->body == 1) {
                    // wymiana pędu wzdłuż normalnej
                    float va = a->vel.dot(n), vb = b->vel.dot(n);
                    if (va - vb < 0) {
                        float bounce = std::max(a->bounce, b->bounce);
                        float jimp = -(1 + bounce) * (va - vb) / (1 / a->mass + 1 / b->mass);
                        a->vel += n * (jimp / a->mass);
                        b->vel += n * (-jimp / b->mass);
                    }
                } else resolve(a, n, 1);
                if (b->body == 3) a->pos += b->vel * step * (n.y > 0.5f ? 1.0f : 0.0f);   // stojąc na platformie, jedź z nią
                if (n.y > 0.5f) a->onGround = true;
                if (n.y < -0.5f && b->body == 1) b->onGround = true;
                if (iter == 0) { a->contacts.push_back(b); b->contacts.push_back(a); }
                mins[ia] = a->aabbMin(); maxs[ia] = a->aabbMax();
                mins[ib] = b->aabbMin(); maxs[ib] = b->aabbMax();
            }
        }
    }
    // stawy (więzy odległości)
    for (auto& j : joints) {
        if (j.a->dead || j.b->dead) continue;
        V3 d = j.b->pos - j.a->pos;
        float l = d.len();
        if (l < 1e-5f) continue;
        V3 corr = d * ((l - j.length) / l * j.stiffness);
        bool da = j.a->body == 1, db = j.b->body == 1;
        if (da && db) { j.a->pos += corr * 0.5f; j.b->pos += corr * -0.5f; }
        else if (da) j.a->pos += corr;
        else if (db) j.b->pos += corr * -1.0f;
        V3 nn = d * (1 / l);
        if (da) j.a->vel += nn * (-(j.a->vel.dot(nn) - (db ? j.b->vel.dot(nn) : 0)) * 0.5f * j.stiffness);
        if (db) j.b->vel += nn * (-(j.b->vel.dot(nn) - (da ? j.a->vel.dot(nn) : 0)) * 0.5f * j.stiffness);
    }
    joints.erase(std::remove_if(joints.begin(), joints.end(), [](const Joint& j) { return j.a->dead || j.b->dead; }), joints.end());
    for (Entity* e : bodies) {
        if (e->body != 1) continue;
        if (e->onGround) { float f = std::max(0.0f, 1.0f - e->friction * 8 * step); e->vel.x *= f; e->vel.z *= f; if (std::fabs(e->vel.y) < 0.05f) e->vel.y = 0; }
        auto& fl = e->inst->fields;
        fl[vm.str("x")] = Value::num(e->pos.x); fl[vm.str("y")] = Value::num(e->pos.y); fl[vm.str("z")] = Value::num(e->pos.z);
        fl[vm.str("vx")] = Value::num(e->vel.x); fl[vm.str("vy")] = Value::num(e->vel.y); fl[vm.str("vz")] = Value::num(e->vel.z);
        fl[vm.str("on_ground")] = Value::boolean(e->onGround);
    }
    for (Entity* e : bodies) if (e->body == 3) { auto& fl = e->inst->fields; fl[vm.str("x")] = Value::num(e->pos.x); fl[vm.str("y")] = Value::num(e->pos.y); fl[vm.str("z")] = Value::num(e->pos.z); }
    // Zdarzenia dla skryptów: on_collision, on_trigger_enter, on_trigger_exit
    auto fire = [&](Entity* e, const char* name, const std::vector<Entity*>& others) -> bool {
        if (others.empty()) return true;
        auto it = e->inst->fields.find(vm.str("_scripts"));
        if (it == e->inst->fields.end() || !it->second.isObj()) return true;
        auto scripts = ((ObjList*)it->second.o)->v;
        for (Value s : scripts) {
            Value* m = ((ObjInst*)s.o)->cls->lookup(vm.str(name));
            if (!m) continue;
            for (Entity* o : others) {
                if (o->dead || !o->inst) continue;
                try { Value arg = Value::obj(o->inst); vm.call(Value::obj(vm.alloc<vx::ObjBound>(s, *m)), {arg}); }
                catch (vx::VxError& er) { scriptError(er.full()); return false; }
            }
        }
        return true;
    };
    for (Entity* e : bodies) {
        if (!fire(e, "on_collision", e->contacts)) return;
        std::vector<Entity*> enter, exit;
        for (Entity* o : e->triggerNow) if (std::find(e->triggerPrev.begin(), e->triggerPrev.end(), o) == e->triggerPrev.end()) enter.push_back(o);
        for (Entity* o : e->triggerPrev) if (std::find(e->triggerNow.begin(), e->triggerNow.end(), o) == e->triggerNow.end()) exit.push_back(o);
        if (!fire(e, "on_trigger_enter", enter) || !fire(e, "on_trigger_exit", exit)) return;
        if (!e->triggerNow.empty() && !fire(e, "on_trigger_stay", e->triggerNow)) return;
    }
}

void Engine::destroyMarked() {
    std::unordered_set<Entity*> dead;
    for (auto& e : ents) if (e->dead) dead.insert(e.get());
    if (dead.empty()) return;
    if (follow && dead.count(follow)) follow = nullptr;
    // Obiekt skryptu żyje dalej w VM (inne skrypty mogą go trzymać), ale traci połączenie z silnikiem.
    for (Entity* e : dead) if (e->inst) e->inst->host = nullptr;
    for (auto& p : positional) if (p.e && dead.count(p.e)) { mix.stop(p.id); p.e = nullptr; }
    positional.erase(std::remove_if(positional.begin(), positional.end(), [](const Positional& p) { return !p.e; }), positional.end());
    joints.erase(std::remove_if(joints.begin(), joints.end(), [&](const Joint& j) { return dead.count(j.a) || dead.count(j.b); }), joints.end());
    for (auto& e : ents) {
        if (e->dead) continue;
        if (e->parent && dead.count(e->parent)) e->parent = nullptr;
        for (auto* c : {&e->contacts, &e->triggerNow, &e->triggerPrev})
            c->erase(std::remove_if(c->begin(), c->end(), [&](Entity* x) { return dead.count(x) > 0; }), c->end());
    }
    ents.erase(std::remove_if(ents.begin(), ents.end(), [](auto& e) { return e->dead; }), ents.end());
}

void Engine::updatePad() {
    pad = {};
    float W = fd.virtW, H = fd.virtH;
    for (auto& k : input.keysDown) {
        if (k == "left" || k == "a") pad.left = true;
        if (k == "right" || k == "d") pad.right = true;
        if (k == "up" || k == "w") pad.up = true;
        if (k == "down" || k == "s") pad.down = true;
        if (k == "space" || k == "z" || k == "enter") pad.a = true;
        if (k == "x" || k == "shift") pad.b = true;
    }
    pad.a = pad.a || input.a;
    pad.b = pad.b || input.b;
    float sx = input.stickX, sy = input.stickY;
    if (padOn && touchUi) {
        // lewa połowa dołu ekranu = drążek, prawa = przyciski
        float cx = W * 0.2f, cy = H - W * 0.22f, rad = W * 0.13f;
        float bx = W * 0.84f, by = H - W * 0.2f, br = W * 0.085f;
        for (auto& [x, y] : touchesNow) {
            if (x < W * 0.5f && y > H * 0.55f) { sx = std::max(-1.0f, std::min(1.0f, (x - cx) / rad)); sy = std::max(-1.0f, std::min(1.0f, (y - cy) / rad)); }
            if (std::hypot(x - bx, y - by) < br * 1.4f) pad.a = true;
            if (padButtons > 1 && std::hypot(x - (bx - br * 2.3f), y - (by + br * 0.6f)) < br * 1.4f) pad.b = true;
        }
    }
    if (pad.left) sx = -1; if (pad.right) sx = 1; if (pad.up) sy = -1; if (pad.down) sy = 1;
    pad.sx = sx; pad.sy = sy;
    pad.left = pad.left || sx < -0.4f; pad.right = pad.right || sx > 0.4f;
    pad.up = pad.up || sy < -0.4f; pad.down = pad.down || sy > 0.4f;
}

void Engine::drawPad() {
    if (!padOn || !touchUi) return;
    float W = fd.virtW, H = fd.virtH;
    float cx = W * 0.2f, cy = H - W * 0.22f, rad = W * 0.13f;
    circle(cx, cy, rad, 0x30ffffff, 40);
    circle(cx + pad.sx * rad * 0.6f, cy + pad.sy * rad * 0.6f, rad * 0.45f, 0x70ffffff, 32);
    float bx = W * 0.84f, by = H - W * 0.2f, br = W * 0.085f;
    circle(bx, by, br, pad.a ? 0xc0ffffff : 0x50ffffff, 32);
    text("A", bx, by - br * 0.45f, br * 0.9f, 0xff202020, 1);
    if (padButtons > 1) {
        circle(bx - br * 2.3f, by + br * 0.6f, br * 0.85f, pad.b ? 0xc0ffffff : 0x50ffffff, 32);
        text("B", bx - br * 2.3f, by + br * 0.6f - br * 0.4f, br * 0.8f, 0xff202020, 1);
    }
}

// ====================================================================== animacja szkieletowa

void Engine::animate(Entity* e, float step) {
    const ModelAsset* m = model(e->model);
    if (!m) { e->nodeWorld.clear(); return; }
    size_t n = m->nodes.size();
    std::vector<V3> T(n), S(n);
    std::vector<Quat> R(n);
    for (size_t i = 0; i < n; i++) { T[i] = m->nodes[i].t; R[i] = m->nodes[i].r; S[i] = m->nodes[i].s; }
    auto advance = [&](Entity::Track& tr) {
        if (tr.clip < 0 || tr.clip >= (int)m->clips.size()) return;
        float dur = std::max(1e-4f, m->clips[tr.clip].duration);
        tr.time += step * tr.speed;
        if (tr.loop) { tr.time = std::fmod(tr.time, dur); if (tr.time < 0) tr.time += dur; }
        else tr.time = std::max(0.0f, std::min(dur, tr.time));
    };
    advance(e->anim);
    if (e->anim.clip >= 0 && e->anim.clip < (int)m->clips.size()) assets::sampleClip(m->clips[e->anim.clip], e->anim.time, T, R, S);
    if (e->fadeLen > 0 && e->prevAnim.clip >= 0 && e->prevAnim.clip < (int)m->clips.size()) {
        advance(e->prevAnim);
        e->fade += step;
        float w = std::min(1.0f, e->fade / e->fadeLen);
        std::vector<V3> T2(n), S2(n);
        std::vector<Quat> R2(n);
        for (size_t i = 0; i < n; i++) { T2[i] = m->nodes[i].t; R2[i] = m->nodes[i].r; S2[i] = m->nodes[i].s; }
        assets::sampleClip(m->clips[e->prevAnim.clip], e->prevAnim.time, T2, R2, S2);
        for (size_t i = 0; i < n; i++) {
            T[i] = T2[i] + (T[i] - T2[i]) * w;
            S[i] = S2[i] + (S[i] - S2[i]) * w;
            R[i] = Quat::slerp(R2[i], R[i], w);
        }
        if (w >= 1) e->fadeLen = 0;
    }
    e->nodeWorld.assign(n, M4::identity());
    std::vector<char> done(n, 0);
    std::function<const M4&(size_t, int)> world = [&](size_t i, int depth) -> const M4& {
        if (done[i]) return e->nodeWorld[i];
        M4 local = trs(T[i], R[i], S[i]);
        int p = m->nodes[i].parent;
        e->nodeWorld[i] = (p >= 0 && p < (int)n && depth < 128) ? world((size_t)p, depth + 1) * local : local;
        done[i] = 1;
        return e->nodeWorld[i];
    };
    for (size_t i = 0; i < n; i++) world(i, 0);
    e->boneNode = -1;
}

void Engine::build3D() {
    fd.items.clear();
    fd.shadows.clear();
    fd.bones.clear();
    fd.lights.clear();
    fd.lines.clear();
    fd.lineColors.clear();
    fd.grid = overlay;
    fd.has3D = scene3D || !ents.empty();
    if (!fd.has3D) return;
    for (auto& e : ents) if (e->model >= 0) animate(e.get(), editMode && !overlay ? 0 : dt);
    // Macierze świata z hierarchią rodzic → dziecko (także przyczepienie do kości modelu rodzica)
    for (auto& e : ents) e->world = M4::translate(e->pos) * M4::rotate(e->rot) * M4::scale(e->scale);
    std::function<M4(Entity*, int)> parentChain = [&](Entity* e, int depth) -> M4 {
        Entity* p = e->parent;
        if (!p || depth > 32) return M4::identity();
        M4 pm = parentChain(p, depth + 1) * M4::translate(p->pos) * M4::rotate(p->rot);
        if (!e->boneName.empty() && p->model >= 0) {
            const ModelAsset* m = model(p->model);
            for (size_t i = 0; m && i < m->nodes.size() && i < p->nodeWorld.size(); i++)
                if (m->nodes[i].name == e->boneName) { pm = pm * M4::scale(p->scale) * p->nodeWorld[i]; break; }
        }
        return pm;
    };
    for (auto& e : ents) if (e->parent) e->world = parentChain(e.get(), 0) * e->world;
    if (follow && !follow->dead) {
        float ry = camFollowRot ? follow->rot.y * 0.0174533f : 0;
        V3 want = follow->pos + V3(-std::sin(ry) * followDist, followHeight, -std::cos(ry) * followDist);
        float k = std::min(1.0f, followSmooth * dt);
        if (frameNo <= 1) k = 1;
        camPos = camPos + (want - camPos) * k;
        camTarget = camTarget + ((follow->pos + V3(0, 1, 0)) - camTarget) * std::min(1.0f, k * 1.5f);
    }
    float aspect = (float)fd.width / std::max(1, fd.height);
    fd.view = M4::lookAt(camPos, camTarget, V3(0, 1, 0));
    fd.proj = M4::perspective(fov, aspect, 0.1f, 500);
    fd.camPos = camPos;
    fd.shadowMap = shadowsOn;
    fd.shadowSize = shadowSize;
    {
        V3 fwd = (camTarget - camPos).norm();
        fd.shadowCenter = camTarget + V3(fwd.x, 0, fwd.z) * (shadowSize * 0.3f);
    }
    // cząsteczki
    fd.particles.clear();
    for (auto& p : parts) {
        float t = 1 - p.life / p.maxLife;
        Color c{p.c0.r + (p.c1.r - p.c0.r) * t, p.c0.g + (p.c1.g - p.c0.g) * t, p.c0.b + (p.c1.b - p.c0.b) * t, (p.c0.a + (p.c1.a - p.c0.a) * t) * std::min(1.0f, p.life * 4)};
        float sz = p.size0 + (p.size1 - p.size0) * t;
        fd.particles.insert(fd.particles.end(), {p.pos.x, p.pos.y, p.pos.z, sz, c.r, c.g, c.b, c.a});
    }
    VM& vm = *vmp;
    for (auto& e : ents) {
        bool sel = selectedId && (int)fieldNum(vm, e->inst, "_id", 0) == selectedId;
        if (e->light) {
            Light L;
            L.pos = V3(e->world.m[12], e->world.m[13], e->world.m[14]);
            L.dir = e->world.dir(V3(0, 0, 1)).norm();
            L.color = e->lightColor;
            L.intensity = e->intensity;
            L.range = e->range;
            L.type = e->light == 2 ? 1 : 0;
            if (L.type == 1) { L.outer = std::cos(e->spotAngle * 0.5f * 0.0174533f); L.inner = std::cos(e->spotAngle * 0.4f * 0.0174533f); }
            fd.lights.push_back(L);
            if (overlay) {
                // ikona światła: mały krzyżyk, zasięg dla zaznaczonego
                Color c{1, 0.85f, 0.3f, 1};
                for (int ax = 0; ax < 3; ax++) { V3 d(ax == 0 ? 0.3f : 0, ax == 1 ? 0.3f : 0, ax == 2 ? 0.3f : 0); fd.lines.push_back({L.pos - d, L.pos + d}); fd.lineColors.push_back(c); }
                if (sel) for (int i = 0; i < 48; i++) {
                    float a0 = 6.2831853f * i / 48, a1 = 6.2831853f * (i + 1) / 48;
                    fd.lines.push_back({L.pos + V3(std::cos(a0), 0, std::sin(a0)) * L.range, L.pos + V3(std::cos(a1), 0, std::sin(a1)) * L.range}); fd.lineColors.push_back(c);
                    if (L.type == 1) { fd.lines.push_back({L.pos, L.pos + L.dir * L.range}); fd.lineColors.push_back(c); break; }
                }
            }
        }
        if (!e->visible) continue;
        const ModelAsset* m = model(e->model);
        if (m) {
            for (size_t ni = 0; ni < m->nodes.size(); ni++) {
                const ModelNode& node = m->nodes[ni];
                if (node.group < 0 || node.group >= (int)m->groups.size()) continue;
                int boneOff = -1, boneCnt = 0;
                M4 mm = e->world * (ni < e->nodeWorld.size() ? e->nodeWorld[ni] : M4::identity());
                if (node.skin >= 0 && node.skin < (int)m->skins.size() && !e->nodeWorld.empty()) {
                    const ModelSkin& sk = m->skins[node.skin];
                    boneOff = (int)(fd.bones.size() / 16);
                    boneCnt = (int)sk.joints.size();
                    for (size_t j = 0; j < sk.joints.size(); j++) {
                        int jn = sk.joints[j];
                        M4 jm = (jn >= 0 && jn < (int)e->nodeWorld.size() ? e->nodeWorld[jn] : M4::identity()) * sk.invBind[j];
                        fd.bones.insert(fd.bones.end(), jm.m, jm.m + 16);
                    }
                    mm = e->world;
                }
                for (const ModelPrim& p : m->groups[node.group]) {
                    Item3D it{p.mesh, mm, e->color, e->emissive, e->lit};
                    it.mat = p.mat >= 0 && p.mat < (int)matList.size() ? matList[p.mat] : Material();
                    if (e->tex >= 0) it.mat.texAlbedo = e->tex;
                    if (e->normalTex >= 0) it.mat.texNormal = e->normalTex;
                    it.color = Color{e->color.r * it.mat.base.r, e->color.g * it.mat.base.g, e->color.b * it.mat.base.b, e->color.a * it.mat.base.a};
                    if (e->mat.pattern) { it.mat.pattern = e->mat.pattern; it.mat.patColor = e->mat.patColor; it.mat.patScale = e->mat.patScale; }
                    it.castShadow = e->shadow;
                    it.boneOffset = boneOff;
                    it.boneCount = boneCnt;
                    it.selected = sel && editMode;
                    if (it.mat.alpha == 2 || it.color.a < 0.999f) it.depth = (V3(mm.m[12], mm.m[13], mm.m[14]) - camPos).len();
                    fd.items.push_back(it);
                }
            }
        } else {
            Item3D it{e->mesh, e->world, e->color, e->emissive, e->lit};
            it.mat = e->mat;
            it.mat.texAlbedo = e->tex;
            it.mat.texNormal = e->normalTex;
            it.mat.uvScale[0] = it.mat.uvScale[1] = e->uvScale;
            it.castShadow = e->shadow;
            it.selected = sel && editMode;
            if (it.color.a < 0.999f) it.depth = (V3(e->world.m[12], e->world.m[13], e->world.m[14]) - camPos).len();
            fd.items.push_back(it);
        }
        if (overlay && sel && (e->body != 0 || e->trigger) && e->collider != 3) {
            // obrys kolidera zaznaczonego obiektu (zielony jak w Unity)
            Shape s = shapeOf(*e);
            Color c{0.45f, 1, 0.45f, 1};
            if (s.kind == 0) {
                V3 h[3] = {s.ax[0] * s.h.x, s.ax[1] * s.h.y, s.ax[2] * s.h.z};
                auto corner = [&](int i) { return s.c + h[0] * (i & 1 ? 1.0f : -1.0f) + h[1] * (i & 2 ? 1.0f : -1.0f) + h[2] * (i & 4 ? 1.0f : -1.0f); };
                for (int i = 0; i < 8; i++) for (int b = 0; b < 3; b++) if (!(i & (1 << b))) { fd.lines.push_back({corner(i), corner(i | (1 << b))}); fd.lineColors.push_back(c); }
            } else {
                V3 a = s.kind == 2 ? s.p0 : s.c, b = s.kind == 2 ? s.p1 : s.c;
                for (int plane = 0; plane < 3; plane++)
                    for (int i = 0; i < 32; i++) {
                        float a0 = 6.2831853f * i / 32, a1 = 6.2831853f * (i + 1) / 32;
                        auto P = [&](float ang, V3 c0) {
                            V3 u = plane == 0 ? s.ax[0] : plane == 1 ? s.ax[1] : s.ax[0], v = plane == 0 ? s.ax[2] : plane == 1 ? s.ax[2] : s.ax[1];
                            if (plane == 1) { u = s.ax[0]; v = s.ax[2]; }
                            return c0 + (u * std::cos(ang) + v * std::sin(ang)) * s.r;
                        };
                        V3 c0 = plane == 1 ? b : a;
                        fd.lines.push_back({P(a0, c0), P(a1, c0)}); fd.lineColors.push_back(c);
                        if (s.kind == 2 && plane == 1) { fd.lines.push_back({P(a0, a), P(a1, a)}); fd.lineColors.push_back(c); }
                    }
                if (s.kind == 2) for (int i = 0; i < 4; i++) {
                    V3 d = (i & 1 ? s.ax[0] : s.ax[2]) * (i & 2 ? s.r : -s.r);
                    fd.lines.push_back({a + d, b + d}); fd.lineColors.push_back(c);
                }
            }
        }
    }
    // Cienie: plama pod obiektem na najbliższej powierzchni poniżej (gdy nie ma mapy cieni)
    if (!shadowsOn) {
        std::vector<Entity*> ground;
        for (auto& e : ents) if (e->visible && (e->body == 2 || e->mesh == MESH_PLANE)) ground.push_back(e.get());
        for (auto& e : ents) {
            if (!e->visible || !e->shadow || fd.shadows.size() > 400) continue;
            V3 p = V3(e->world.m[12], e->world.m[13], e->world.m[14]);
            float bottom = e->aabbMin().y, bestY = -1e9f;
            for (Entity* g : ground) {
                if (g == e.get()) continue;
                V3 mn = g->aabbMin(), mx = g->aabbMax();
                if (p.x < mn.x || p.x > mx.x || p.z < mn.z || p.z > mx.z) continue;
                if (mx.y <= bottom + 0.05f && mx.y > bestY) bestY = mx.y;
            }
            if (bestY < -1e8f) continue;
            float h = bottom - bestY;
            V3 he = e->halfExt();
            float size = std::max(he.x, he.z) * 2 * (1.1f + h * 0.08f);
            float alpha = std::max(0.0f, 0.45f - h * 0.04f);
            if (alpha <= 0.01f) continue;
            fd.shadows.push_back({MESH_DISC, M4::translate(V3(p.x, bestY + 0.02f, p.z)) * M4::scale(V3(size, 1, size)), Color{0, 0, 0, alpha}, 0, false});
        }
    }
    // przezroczyste od najdalszych
    std::stable_sort(fd.items.begin(), fd.items.end(), [](const Item3D& a, const Item3D& b) {
        bool ta = a.depth > 0, tb = b.depth > 0;
        if (ta != tb) return !ta;
        return ta && a.depth > b.depth;
    });
}

void Engine::frame(float step, int width, int height, const Input& in) {
    dt = std::max(0.0f, std::min(step, 0.1f));
    time += dt;
    frameNo++;
    input = in;
    fd.width = std::max(1, width);
    fd.height = std::max(1, height);
    // Jednostki 2D: krótszy bok ekranu = screen() (domyślnie 360) – tekst i HUD mają ten sam rozmiar w pionie i poziomie
    if (fd.width >= fd.height) { fd.virtH = virtW; fd.virtW = virtW * fd.width / fd.height; }
    else { fd.virtW = virtW; fd.virtH = virtW * fd.height / fd.width; }
    fd.tris2d.clear();
    fd.batches2d.clear();
    VM& vm = *vmp;
    vm.setGlobal("__time", Value::num(time));
    if (!pendingScene.empty() && !editMode) { std::string n = pendingScene; pendingScene.clear(); loadSceneNow(n); }
    // dotyk w jednostkach 2D
    float k = fd.virtW / fd.width;
    touchesNow.clear();
    tapsNow.clear();
    std::vector<int> ids;
    for (auto& t : in.touches) {
        if (!t.down) continue;
        touchesNow.push_back({t.x * k, t.y * k});
        ids.push_back(t.id);
        if (std::find(prevTouchIds.begin(), prevTouchIds.end(), t.id) == prevTouchIds.end()) tapsNow.push_back({t.x * k, t.y * k});
    }
    prevTouchIds = ids;
    updatePad();

    if (err.empty() && !editMode) {
        if (!started) { started = true; callHook("start", {}); }
        callHook("_engine_tick", {});
        callHook("update", {Value::num(dt)});
        // zachowania obiektów (Behaviour.update)
        for (size_t i = 0; i < ents.size() && err.empty(); i++) {
            Entity* e = ents[i].get();
            if (e->dead) continue;
            auto it = e->inst->fields.find(vm.str("_scripts"));
            if (it == e->inst->fields.end() || !it->second.isObj() || it->second.o->type != vx::OT::List) continue;
            auto scripts = ((ObjList*)it->second.o)->v;
            for (Value s : scripts) {
                Value* m = ((ObjInst*)s.o)->cls->lookup(vm.str("update"));
                if (!m) continue;
                try { vm.call(Value::obj(vm.alloc<vx::ObjBound>(s, *m)), {Value::num(dt)}); }
                catch (vx::VxError& er) { scriptError(er.full()); break; }
            }
        }
        sync();
        physics(dt);
        destroyMarked();
        sync();
    }
    if (editMode) { sync(); parts.clear(); }
    for (auto& p : parts) {
        p.life -= dt;
        p.vel.y -= gravity * p.grav * dt;
        p.vel = p.vel * std::max(0.0f, 1.0f - p.drag * dt);
        p.pos += p.vel * dt;
    }
    parts.erase(std::remove_if(parts.begin(), parts.end(), [](const Particle& p) { return p.life <= 0; }), parts.end());
    build3D();
    if (!positional.empty()) updatePositional();
    if (err.empty() && !editMode) callHook("draw", {});
    if (!editMode) drawPad();
    if (!err.empty()) {
        rect(0, 0, fd.virtW, fd.virtH, 0xd0101018);
        text("Błąd w skrypcie gry", 16, 24, 22, 0xff6a6aff, 0);
        // zawijanie komunikatu
        std::string msg = err, lineTxt;
        float y = 60;
        size_t pos = 0;
        while (pos < msg.size() && y < fd.virtH - 30) {
            size_t n = std::min<size_t>(38, msg.size() - pos);
            text(msg.substr(pos, n), 16, y, 16, 0xffeeeeee, 0);
            pos += n;
            y += 22;
        }
    }
}

}  // namespace vxe
