// Matematyka 3D silnika: wektory, macierze 4×4 (kolumnowe, jak w OpenGL).
#pragma once
#include <cmath>

namespace vxe {

struct V3 {
    float x = 0, y = 0, z = 0;
    V3() = default;
    V3(float a, float b, float c) : x(a), y(b), z(c) {}
    V3 operator+(V3 o) const { return {x + o.x, y + o.y, z + o.z}; }
    V3 operator-(V3 o) const { return {x - o.x, y - o.y, z - o.z}; }
    V3 operator*(float k) const { return {x * k, y * k, z * k}; }
    V3 operator-() const { return {-x, -y, -z}; }
    V3& operator+=(V3 o) { x += o.x; y += o.y; z += o.z; return *this; }
    float dot(V3 o) const { return x * o.x + y * o.y + z * o.z; }
    V3 cross(V3 o) const { return {y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x}; }
    float len() const { return std::sqrt(dot(*this)); }
    V3 norm() const { float l = len(); return l > 1e-8f ? *this * (1.0f / l) : V3(0, 0, 0); }
};

struct M4 {
    float m[16];
    static M4 identity() { M4 r{}; r.m[0] = r.m[5] = r.m[10] = r.m[15] = 1; return r; }
    M4 operator*(const M4& b) const {
        M4 r{};
        for (int c = 0; c < 4; c++)
            for (int rr = 0; rr < 4; rr++) {
                float s = 0;
                for (int k = 0; k < 4; k++) s += m[k * 4 + rr] * b.m[c * 4 + k];
                r.m[c * 4 + rr] = s;
            }
        return r;
    }
    V3 point(V3 v) const { return {m[0] * v.x + m[4] * v.y + m[8] * v.z + m[12], m[1] * v.x + m[5] * v.y + m[9] * v.z + m[13], m[2] * v.x + m[6] * v.y + m[10] * v.z + m[14]}; }
    V3 dir(V3 v) const { return {m[0] * v.x + m[4] * v.y + m[8] * v.z, m[1] * v.x + m[5] * v.y + m[9] * v.z, m[2] * v.x + m[6] * v.y + m[10] * v.z}; }
    static M4 translate(V3 t) { M4 r = identity(); r.m[12] = t.x; r.m[13] = t.y; r.m[14] = t.z; return r; }
    static M4 scale(V3 s) { M4 r = identity(); r.m[0] = s.x; r.m[5] = s.y; r.m[10] = s.z; return r; }
    /** Obrót w stopniach: najpierw Z, potem X, potem Y (jak w Unity: yaw-pitch-roll). */
    static M4 rotate(V3 deg) {
        float rx = deg.x * 0.0174532925f, ry = deg.y * 0.0174532925f, rz = deg.z * 0.0174532925f;
        M4 X = identity(), Y = identity(), Z = identity();
        X.m[5] = std::cos(rx); X.m[6] = std::sin(rx); X.m[9] = -std::sin(rx); X.m[10] = std::cos(rx);
        Y.m[0] = std::cos(ry); Y.m[2] = -std::sin(ry); Y.m[8] = std::sin(ry); Y.m[10] = std::cos(ry);
        Z.m[0] = std::cos(rz); Z.m[1] = std::sin(rz); Z.m[4] = -std::sin(rz); Z.m[5] = std::cos(rz);
        return Y * X * Z;
    }
    static M4 perspective(float fovDeg, float aspect, float n, float f) {
        M4 r{};
        float t = 1.0f / std::tan(fovDeg * 0.0087266463f);
        r.m[0] = t / aspect; r.m[5] = t; r.m[10] = (f + n) / (n - f); r.m[11] = -1; r.m[14] = 2 * f * n / (n - f);
        return r;
    }
    static M4 ortho(float l, float r_, float b, float t, float n, float f) {
        M4 r = identity();
        r.m[0] = 2 / (r_ - l); r.m[5] = 2 / (t - b); r.m[10] = -2 / (f - n);
        r.m[12] = -(r_ + l) / (r_ - l); r.m[13] = -(t + b) / (t - b); r.m[14] = -(f + n) / (f - n);
        return r;
    }
    static M4 lookAt(V3 eye, V3 at, V3 up) {
        V3 f = (at - eye).norm();
        if (std::fabs(f.dot(up.norm())) > 0.999f) up = V3(0, 0, 1);
        V3 s = f.cross(up).norm(), u = s.cross(f);
        M4 r = identity();
        r.m[0] = s.x; r.m[4] = s.y; r.m[8] = s.z;
        r.m[1] = u.x; r.m[5] = u.y; r.m[9] = u.z;
        r.m[2] = -f.x; r.m[6] = -f.y; r.m[10] = -f.z;
        r.m[12] = -s.dot(eye); r.m[13] = -u.dot(eye); r.m[14] = f.dot(eye);
        return r;
    }
};

struct Color { float r = 1, g = 1, b = 1, a = 1; };

}  // namespace vxe
