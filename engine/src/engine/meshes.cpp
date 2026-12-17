// Siatki wbudowane: sześcian, kula, płaszczyzna, walec, stożek, piramida, dysk, torus, kapsuła (rozmiar 1).
#include <cmath>

#include "engine.h"

namespace vxe {

namespace {

constexpr float PI = 3.14159265358979f;

struct B {
    MeshData m;
    uint32_t v(V3 p, V3 n) {
        m.verts.insert(m.verts.end(), {p.x, p.y, p.z, n.x, n.y, n.z});
        return (uint32_t)(m.verts.size() / 6 - 1);
    }
    void t(uint32_t a, uint32_t b, uint32_t c) { m.idx.insert(m.idx.end(), {a, b, c}); }
    void quad(V3 a, V3 b, V3 c, V3 d, V3 n) { uint32_t i = v(a, n), j = v(b, n), k = v(c, n), l = v(d, n); t(i, j, k); t(i, k, l); }
};

}  // namespace

MeshData buildMesh(int kind) {
    B b;
    switch (kind) {
        case MESH_CUBE: {
            float h = 0.5f;
            b.quad({-h, -h, h}, {h, -h, h}, {h, h, h}, {-h, h, h}, {0, 0, 1});
            b.quad({h, -h, -h}, {-h, -h, -h}, {-h, h, -h}, {h, h, -h}, {0, 0, -1});
            b.quad({h, -h, h}, {h, -h, -h}, {h, h, -h}, {h, h, h}, {1, 0, 0});
            b.quad({-h, -h, -h}, {-h, -h, h}, {-h, h, h}, {-h, h, -h}, {-1, 0, 0});
            b.quad({-h, h, h}, {h, h, h}, {h, h, -h}, {-h, h, -h}, {0, 1, 0});
            b.quad({-h, -h, -h}, {h, -h, -h}, {h, -h, h}, {-h, -h, h}, {0, -1, 0});
            break;
        }
        case MESH_SPHERE: case MESH_CAPSULE: {
            int st = 24, sl = 16;
            bool cap = kind == MESH_CAPSULE;
            for (int i = 0; i <= sl; i++) {
                float phi = PI * i / sl;
                for (int j = 0; j <= st; j++) {
                    float th = 2 * PI * j / st;
                    V3 n{std::sin(phi) * std::cos(th), std::cos(phi), std::sin(phi) * std::sin(th)};
                    V3 p = n * 0.5f;
                    if (cap) { p = V3(n.x * 0.5f, n.y * 0.25f + (n.y > 0 ? 0.25f : -0.25f), n.z * 0.5f); }
                    b.v(p, n);
                }
            }
            for (int i = 0; i < sl; i++)
                for (int j = 0; j < st; j++) {
                    uint32_t a = i * (st + 1) + j, c = a + st + 1;
                    b.t(a, a + 1, c); b.t(a + 1, c + 1, c);
                }
            break;
        }
        case MESH_PLANE:
            b.quad({-0.5f, 0, 0.5f}, {0.5f, 0, 0.5f}, {0.5f, 0, -0.5f}, {-0.5f, 0, -0.5f}, {0, 1, 0});
            b.m.bmin = {-0.5f, -0.05f, -0.5f}; b.m.bmax = {0.5f, 0.0f, 0.5f};
            break;
        case MESH_DISC: {
            int seg = 24;
            uint32_t c = b.v({0, 0, 0}, {0, 1, 0});
            for (int i = 0; i <= seg; i++) { float a = 2 * PI * i / seg; b.v({0.5f * std::cos(a), 0, -0.5f * std::sin(a)}, {0, 1, 0}); }
            for (int i = 0; i < seg; i++) b.t(c, c + 1 + i, c + 2 + i);
            break;
        }
        case MESH_CYLINDER: case MESH_CONE: {
            int seg = 24;
            bool cone = kind == MESH_CONE;
            float top = cone ? 0.0f : 0.5f;
            for (int i = 0; i < seg; i++) {
                float a0 = 2 * PI * i / seg, a1 = 2 * PI * (i + 1) / seg;
                V3 p0{std::cos(a0) * 0.5f, -0.5f, std::sin(a0) * 0.5f}, p1{std::cos(a1) * 0.5f, -0.5f, std::sin(a1) * 0.5f};
                V3 q0{std::cos(a0) * top, 0.5f, std::sin(a0) * top}, q1{std::cos(a1) * top, 0.5f, std::sin(a1) * top};
                float ny = cone ? 0.5f : 0.0f;
                V3 n0 = V3(std::cos(a0), ny, std::sin(a0)).norm(), n1 = V3(std::cos(a1), ny, std::sin(a1)).norm();
                uint32_t i0 = b.v(p0, n0), i1 = b.v(p1, n1), i2 = b.v(q1, n1), i3 = b.v(q0, n0);
                b.t(i0, i2, i1); b.t(i0, i3, i2);
                uint32_t c = b.v({0, -0.5f, 0}, {0, -1, 0});
                uint32_t e0 = b.v(p0, {0, -1, 0}), e1 = b.v(p1, {0, -1, 0});
                b.t(c, e0, e1);
                if (!cone) { uint32_t ct = b.v({0, 0.5f, 0}, {0, 1, 0}); uint32_t f0 = b.v(q0, {0, 1, 0}), f1 = b.v(q1, {0, 1, 0}); b.t(ct, f1, f0); }
            }
            break;
        }
        case MESH_PYRAMID: {
            V3 apex{0, 0.5f, 0};
            V3 c[4] = {{-0.5f, -0.5f, 0.5f}, {0.5f, -0.5f, 0.5f}, {0.5f, -0.5f, -0.5f}, {-0.5f, -0.5f, -0.5f}};
            for (int i = 0; i < 4; i++) {
                V3 a = c[i], d = c[(i + 1) % 4];
                V3 n = (d - a).cross(apex - a).norm();
                uint32_t x = b.v(a, n), y = b.v(d, n), z = b.v(apex, n);
                b.t(x, y, z);
            }
            b.quad(c[3], c[2], c[1], c[0], {0, -1, 0});
            break;
        }
        case MESH_TORUS: {
            int st = 32, sl = 12;
            float R = 0.35f, r = 0.15f;
            for (int i = 0; i <= st; i++) {
                float u = 2 * PI * i / st;
                for (int j = 0; j <= sl; j++) {
                    float w = 2 * PI * j / sl;
                    V3 n{std::cos(u) * std::cos(w), std::sin(w), std::sin(u) * std::cos(w)};
                    V3 p{(R + r * std::cos(w)) * std::cos(u), r * std::sin(w), (R + r * std::cos(w)) * std::sin(u)};
                    b.v(p, n);
                }
            }
            for (int i = 0; i < st; i++)
                for (int j = 0; j < sl; j++) {
                    uint32_t a = i * (sl + 1) + j, c = a + sl + 1;
                    b.t(a, c, a + 1); b.t(a + 1, c, c + 1);
                }
            b.m.bmin = {-0.5f, -0.15f, -0.5f}; b.m.bmax = {0.5f, 0.15f, 0.5f};
            break;
        }
        default: break;
    }
    return b.m;
}

}  // namespace vxe
