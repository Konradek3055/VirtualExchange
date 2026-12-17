// Edytor VX Engine – widok Sceny (kamera latająca, wybór, uchwyty przesuń/obróć/skaluj w osiach świata albo
// obiektu, przyciąganie, widżet osi, upuszczanie zasobów) i widok Gry (proporcje ekranu, wejście, pauza).
#include "editor.h"

#define GLFW_INCLUDE_NONE
#include <GLFW/glfw3.h>
#include <imgui.h>
#include <imgui_internal.h>

#include <algorithm>
#include <cmath>

namespace vxe {

namespace {

constexpr float FOV = 55;

// macierz obrotu (Y·X·Z jak w silniku) → kąty Eulera w stopniach
V3 eulerFrom(const M4& m) {
    auto el = [&](int r, int c) { return m.m[c * 4 + r]; };
    float sx = -el(1, 2);
    sx = std::max(-1.0f, std::min(1.0f, sx));
    float x = std::asin(sx), y, z;
    if (std::fabs(sx) < 0.9999f) { y = std::atan2(el(0, 2), el(2, 2)); z = std::atan2(el(1, 0), el(1, 1)); }
    else { y = std::atan2(-el(2, 0), el(0, 0)); z = 0; }
    const float k = 57.2957795f;
    return {x * k, y * k, z * k};
}

M4 axisAngle(V3 a, float deg) {
    a = a.norm();
    float r = deg * 0.0174532925f, c = std::cos(r), s = std::sin(r), t = 1 - c;
    M4 m = M4::identity();
    m.m[0] = t * a.x * a.x + c; m.m[1] = t * a.x * a.y + s * a.z; m.m[2] = t * a.x * a.z - s * a.y;
    m.m[4] = t * a.x * a.y - s * a.z; m.m[5] = t * a.y * a.y + c; m.m[6] = t * a.y * a.z + s * a.x;
    m.m[8] = t * a.x * a.z + s * a.y; m.m[9] = t * a.y * a.z - s * a.x; m.m[10] = t * a.z * a.z + c;
    return m;
}

V3 jv3(const Json& a, float def) { return a.isArr() && a.size() == 3 ? V3((float)a[0].num(def), (float)a[1].num(def), (float)a[2].num(def)) : V3(def, def, def); }
Json v3j(V3 v) { Json a = Json::array(); a.push(std::round(v.x * 1000) / 1000.0); a.push(std::round(v.y * 1000) / 1000.0); a.push(std::round(v.z * 1000) / 1000.0); return a; }

float segDist(float px, float py, float ax, float ay, float bx, float by, float* tOut = nullptr) {
    float vx = bx - ax, vy = by - ay, l2 = vx * vx + vy * vy;
    float t = l2 > 0 ? std::max(0.f, std::min(1.f, ((px - ax) * vx + (py - ay) * vy) / l2)) : 0;
    if (tOut) *tOut = t;
    return std::hypot(px - (ax + vx * t), py - (ay + vy * t));
}

const ImU32 AXIS_COL[3] = {IM_COL32(232, 64, 64, 255), IM_COL32(110, 205, 60, 255), IM_COL32(64, 128, 255, 255)};
const ImU32 HOT = IM_COL32(255, 220, 60, 255);

}  // namespace

V3 Editor::camFwd() const { return V3(std::cos(pitch) * std::sin(yaw), std::sin(pitch), std::cos(pitch) * std::cos(yaw)); }

bool Editor::ensureTarget(Target& t, int w, int h) {
    if (w == t.w && h == t.h && t.fbo) return true;
    t.w = w; t.h = h;
    if (!t.fbo) { glGenFramebuffers(1, &t.fbo); glGenTextures(1, &t.color); glGenRenderbuffers(1, &t.depth); }
    glBindTexture(GL_TEXTURE_2D, t.color);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glBindRenderbuffer(GL_RENDERBUFFER, t.depth);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, w, h);
    glBindFramebuffer(GL_FRAMEBUFFER, t.fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t.color, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, t.depth);
    bool ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    return ok;
}

bool Editor::toScreen(V3 p, float& sx, float& sy, float vw, float vh) const {
    M4 vp = M4::perspective(FOV, vw / vh, 0.1f, 500) * M4::lookAt(camEye, pivot(), V3(0, 1, 0));
    float x = vp.m[0] * p.x + vp.m[4] * p.y + vp.m[8] * p.z + vp.m[12];
    float y = vp.m[1] * p.x + vp.m[5] * p.y + vp.m[9] * p.z + vp.m[13];
    float w = vp.m[3] * p.x + vp.m[7] * p.y + vp.m[11] * p.z + vp.m[15];
    if (w < 0.05f) return false;
    sx = (x / w * 0.5f + 0.5f) * vw;
    sy = (1 - (y / w * 0.5f + 0.5f)) * vh;
    return true;
}

void Editor::mouseRay(float mx, float my, float vw, float vh, V3& o, V3& d) const {
    float x = 2 * mx / vw - 1, y = 1 - 2 * my / vh;
    float t = 1.0f / std::tan(FOV * 0.0087266463f), aspect = vw / vh;
    V3 f = camFwd(), up(0, 1, 0);
    if (std::fabs(f.dot(up)) > 0.999f) up = V3(0, 0, 1);
    V3 r = f.cross(up).norm(), u = r.cross(f);
    o = camEye;
    d = (r * (x * aspect / t) + u * (y / t) + f).norm();
}

V3 Editor::groundAt(float mx, float my, float vw, float vh, float y) {
    V3 o, d;
    mouseRay(mx, my, vw, vh, o, d);
    if (std::fabs(d.y) > 1e-4f) {
        float k = (y - o.y) / d.y;
        if (k > 0 && k < 400) return o + d * k;
    }
    return o + d * 10.0f;
}

void Editor::tickPlay(float dt, const Input& in) {
    if (!play || gameTicked) return;
    gameTicked = true;
    if (paused && !stepOnce) return;
    float step = stepOnce ? 1.0f / 60 : dt;
    stepOnce = false;
    play->frame(step, gameW, gameH, in);
}

// ---------------------------------------------------------------------------- uchwyty

bool Editor::gizmo(float ox, float oy, float mx, float my, float vw, float vh, bool hovered, bool draw) {
    Json* e = selEntity();
    if (!e || play || gizmoMode == 0) return false;
    M4 world;
    if (!edit->entityWorld(selected, world)) return false;
    V3 c(world.m[12], world.m[13], world.m[14]);
    float cx, cy;
    if (!toScreen(c, cx, cy, vw, vh)) return false;
    // osie: świata albo obiektu (dla obrotu i skali zawsze obiektu przy skali)
    V3 ax[3] = {V3(1, 0, 0), V3(0, 1, 0), V3(0, 0, 1)};
    bool local = localSpace || gizmoMode == 3;
    if (local) for (int i = 0; i < 3; i++) ax[i] = world.dir(ax[i]).norm();
    float L = (c - camEye).len() * 0.17f;
    ImDrawList* dl = ImGui::GetWindowDrawList();
    float ex[3], ey[3];
    bool vis[3];
    for (int a = 0; a < 3; a++) vis[a] = toScreen(c + ax[a] * L, ex[a], ey[a], vw, vh);
    // ---- wybór uchwytu pod kursorem
    int hover = -1;
    if (hovered && gizmoAxis < 0) {
        float best = 10;
        if (gizmoMode == 1 || gizmoMode == 3) {
            if (std::hypot(mx - cx, my - cy) < 9) { hover = 6; best = 0; }
            for (int a = 0; a < 3 && hover != 6; a++) {
                if (!vis[a]) continue;
                float t, d = segDist(mx, my, cx, cy, ex[a], ey[a], &t);
                if (d < best && t > 0.2f) { best = d; hover = a; }
            }
            if (gizmoMode == 1 && hover < 0) {
                // kwadraty płaszczyzn (YZ, XZ, XY) przy środku
                for (int p = 0; p < 3; p++) {
                    int a1 = (p + 1) % 3, a2 = (p + 2) % 3;
                    V3 q[4] = {c + (ax[a1] * 0.0f + ax[a2] * 0.0f) * L, c + ax[a1] * (0.3f * L), c + (ax[a1] + ax[a2]) * (0.3f * L), c + ax[a2] * (0.3f * L)};
                    float sx[4], sy[4];
                    bool ok = true;
                    for (int k = 0; k < 4; k++) ok &= toScreen(q[k], sx[k], sy[k], vw, vh);
                    if (!ok) continue;
                    // punkt w czworokącie: znaki iloczynów wektorowych
                    int pos = 0, neg = 0;
                    for (int k = 0; k < 4; k++) {
                        float cr = (sx[(k + 1) % 4] - sx[k]) * (my - sy[k]) - (sy[(k + 1) % 4] - sy[k]) * (mx - sx[k]);
                        if (cr > 0) pos++; else neg++;
                    }
                    if (pos == 4 || neg == 4) { hover = 3 + p; break; }
                }
            }
        } else if (gizmoMode == 2) {
            for (int a = 0; a < 3; a++) {
                int a1 = (a + 1) % 3, a2 = (a + 2) % 3;
                float px = 0, py = 0;
                bool have = false;
                for (int k = 0; k <= 48; k++) {
                    float t = 6.2831853f * k / 48;
                    float sx, sy;
                    if (!toScreen(c + (ax[a1] * std::cos(t) + ax[a2] * std::sin(t)) * L, sx, sy, vw, vh)) { have = false; continue; }
                    if (have) { float d = segDist(mx, my, px, py, sx, sy); if (d < best) { best = d; hover = a; } }
                    px = sx; py = sy; have = true;
                }
            }
        }
    }
    int active = gizmoAxis >= 0 ? gizmoAxis : hover;
    if (draw) {
        ImVec2 C(ox + cx, oy + cy);
        if (gizmoMode == 2) {
            for (int a = 0; a < 3; a++) {
                int a1 = (a + 1) % 3, a2 = (a + 2) % 3;
                std::vector<ImVec2> pts;
                for (int k = 0; k <= 64; k++) {
                    float t = 6.2831853f * k / 64, sx, sy;
                    V3 p = c + (ax[a1] * std::cos(t) + ax[a2] * std::sin(t)) * L;
                    // tylna połowa okręgu słabiej
                    if (toScreen(p, sx, sy, vw, vh)) pts.push_back(ImVec2(ox + sx, oy + sy));
                }
                dl->AddPolyline(pts.data(), (int)pts.size(), active == a ? HOT : AXIS_COL[a], 0, active == a ? 3.5f : 2.4f);
            }
            dl->AddCircle(C, 5, IM_COL32(255, 255, 255, 200), 16, 1.5f);
            if (gizmoAxis >= 0) {
                char b[32];
                snprintf(b, sizeof b, "%.1f°", gizmoAccum[0]);
                dl->AddText(ImVec2(C.x + 14, C.y - 30), IM_COL32(255, 255, 255, 255), b);
            }
        } else {
            if (gizmoMode == 1) {
                for (int p = 0; p < 3; p++) {
                    int a1 = (p + 1) % 3, a2 = (p + 2) % 3;
                    V3 q[4] = {c + ax[a1] * (0.08f * L) + ax[a2] * (0.08f * L), c + ax[a1] * (0.3f * L) + ax[a2] * (0.08f * L), c + (ax[a1] + ax[a2]) * (0.3f * L), c + ax[a1] * (0.08f * L) + ax[a2] * (0.3f * L)};
                    ImVec2 s[4];
                    bool ok = true;
                    for (int k = 0; k < 4; k++) { float sx, sy; ok &= toScreen(q[k], sx, sy, vw, vh); s[k] = ImVec2(ox + sx, oy + sy); }
                    if (!ok) continue;
                    ImU32 col = active == 3 + p ? HOT : (AXIS_COL[p] & 0x00ffffff) | 0x70000000;
                    dl->AddConvexPolyFilled(s, 4, col);
                }
            }
            for (int a = 0; a < 3; a++) {
                if (!vis[a]) continue;
                ImU32 col = active == a ? HOT : AXIS_COL[a];
                ImVec2 p1(ox + ex[a], oy + ey[a]);
                dl->AddLine(C, p1, col, active == a ? 3.5f : 2.6f);
                ImVec2 d(p1.x - C.x, p1.y - C.y);
                float len = std::max(1.0f, std::hypot(d.x, d.y));
                d = ImVec2(d.x / len, d.y / len);
                ImVec2 n(-d.y, d.x);
                if (gizmoMode == 1) dl->AddTriangleFilled(ImVec2(p1.x + d.x * 14, p1.y + d.y * 14), ImVec2(p1.x + n.x * 6, p1.y + n.y * 6), ImVec2(p1.x - n.x * 6, p1.y - n.y * 6), col);
                else dl->AddRectFilled(ImVec2(p1.x - 6, p1.y - 6), ImVec2(p1.x + 6, p1.y + 6), col, 1);
            }
            dl->AddCircleFilled(C, 6, active == 6 ? HOT : IM_COL32(235, 235, 240, 230));
        }
        return false;
    }
    // ---- przeciąganie
    ImGuiIO& io = ImGui::GetIO();
    bool snapNow = snap || io.KeyCtrl;
    // macierz rodzica (tylko obrót+przesunięcie): delty świata → przestrzeń rodzica
    M4 parentRot = M4::identity();
    int pid = (int)(*e)["parent"].num(0);
    if (pid) {
        M4 pw;
        if (edit->entityWorld(pid, pw)) {
            V3 s(V3(pw.m[0], pw.m[1], pw.m[2]).len(), V3(pw.m[4], pw.m[5], pw.m[6]).len(), V3(pw.m[8], pw.m[9], pw.m[10]).len());
            for (int i = 0; i < 3; i++) { pw.m[i] /= std::max(1e-6f, s.x); pw.m[4 + i] /= std::max(1e-6f, s.y); pw.m[8 + i] /= std::max(1e-6f, s.z); }
            pw.m[12] = pw.m[13] = pw.m[14] = 0;
            parentRot = pw;
        }
    }
    auto toParent = [&](V3 d) { return inverse(parentRot).dir(d); };
    V3 ro, rd;
    mouseRay(mx, my, vw, vh, ro, rd);
    // punkt promienia najbliższy prostej (c, axis)
    auto axisParam = [&](V3 axis) {
        V3 w0 = ro - c;
        float a = rd.dot(rd), b = rd.dot(axis), cc = axis.dot(axis), d = rd.dot(w0), ee = axis.dot(w0);
        float den = a * cc - b * b;
        if (std::fabs(den) < 1e-6f) return 0.0f;
        return (a * ee - b * d) / den;
    };
    auto planeHit = [&](V3 n, V3& out) {
        float den = rd.dot(n);
        if (std::fabs(den) < 1e-5f) return false;
        float t = (c - ro).dot(n) / den;
        if (t < 0) return false;
        out = ro + rd * t;
        return true;
    };
    if (hover >= 0 && ImGui::IsMouseClicked(ImGuiMouseButton_Left)) {
        gizmoAxis = hover;
        gizmoStartVal = *e;
        gizmoAccum[0] = gizmoAccum[1] = gizmoAccum[2] = 0;
        gizmoStartMouse[0] = mx; gizmoStartMouse[1] = my;
        gizmoStartPos = c;
        if (gizmoMode == 1) {
            if (hover < 3) gizmoStartHit = c + ax[hover] * axisParam(ax[hover]);
            else if (hover < 6) planeHit(ax[hover - 3], gizmoStartHit);
            else planeHit(camFwd(), gizmoStartHit);
        }
        if (gizmoMode == 2) gizmoStartAngle = std::atan2(my - cy, mx - cx);
        // Alt + przeciągnięcie = kopia (jak w Unreal)
        if (io.KeyAlt) { int keep = selected; duplicateEntity(keep); gizmoStartVal = *selEntity(); }
        return true;
    }
    if (gizmoAxis < 0) return hover >= 0;
    if (!ImGui::IsMouseDown(ImGuiMouseButton_Left)) { gizmoAxis = -1; snapshot(); return true; }
    Json& ent = *selEntity();
    const Json& st = gizmoStartVal;
    if (gizmoMode == 1) {
        V3 delta;
        if (gizmoAxis < 3) delta = c + ax[gizmoAxis] * axisParam(ax[gizmoAxis]) - gizmoStartHit;
        else {
            V3 hit;
            V3 n = gizmoAxis < 6 ? ax[gizmoAxis - 3] : camFwd();
            if (!planeHit(n, hit)) return true;
            delta = hit - gizmoStartHit;
        }
        V3 p0 = jv3(st["pos"], 0);
        V3 np = p0 + toParent(delta);
        if (snapNow) { np.x = std::round(np.x / snapMove) * snapMove; np.y = std::round(np.y / snapMove) * snapMove; np.z = std::round(np.z / snapMove) * snapMove;
            // tylko osie, którymi ruszamy
            if (gizmoAxis < 3 && !local) { if (gizmoAxis != 0) np.x = p0.x; if (gizmoAxis != 1) np.y = p0.y; if (gizmoAxis != 2) np.z = p0.z; } }
        ent.set("pos", v3j(np));
        applySelected();
    } else if (gizmoMode == 2) {
        float ang = std::atan2(my - cy, mx - cx);
        float dDeg = (ang - gizmoStartAngle) * 57.2957795f;
        while (dDeg > 180) dDeg -= 360;
        while (dDeg < -180) dDeg += 360;
        // kierunek obrotu zgodny z tym, jak oś patrzy na kamerę
        V3 axis = ax[gizmoAxis];
        if (axis.dot(camEye - c) < 0) dDeg = -dDeg;
        gizmoAccum[0] = -dDeg;
        float applied = -dDeg;
        if (snapNow) applied = std::round(applied / snapRot) * snapRot;
        V3 r0 = jv3(st["rot"], 0);
        M4 R0 = M4::rotate(r0);
        M4 Rw = parentRot * R0;
        M4 Rn = axisAngle(axis, applied) * Rw;
        V3 eul = eulerFrom(inverse(parentRot) * Rn);
        ent.set("rot", v3j(eul));
        applySelected();
    } else if (gizmoMode == 3) {
        V3 s0 = jv3(st["scale"], 1);
        V3 ns = s0;
        if (gizmoAxis == 6) {
            float k = std::max(0.02f, 1 + (mx - gizmoStartMouse[0] - (my - gizmoStartMouse[1])) * 0.008f);
            ns = s0 * k;
        } else if (gizmoAxis < 3) {
            float vx = ex[gizmoAxis] - cx, vy = ey[gizmoAxis] - cy, len = std::max(4.0f, std::hypot(vx, vy));
            float k = std::max(0.02f, 1 + ((mx - gizmoStartMouse[0]) * vx + (my - gizmoStartMouse[1]) * vy) / (len * len));
            float* comp = gizmoAxis == 0 ? &ns.x : gizmoAxis == 1 ? &ns.y : &ns.z;
            *comp *= k;
        }
        if (snapNow) { ns.x = std::max(snapScale, std::round(ns.x / snapScale) * snapScale); ns.y = std::max(snapScale, std::round(ns.y / snapScale) * snapScale); ns.z = std::max(snapScale, std::round(ns.z / snapScale) * snapScale); }
        ent.set("scale", v3j(ns));
        applySelected();
    }
    return true;
}

void Editor::axisWidget(float ox, float oy, float vw) {
    // mały widżet osi w prawym górnym rogu (kliknięcie = widok wzdłuż osi)
    ImDrawList* dl = ImGui::GetWindowDrawList();
    float R = 34;
    ImVec2 c(ox + vw - R - 14, oy + R + 14);
    dl->AddCircleFilled(c, R + 6, IM_COL32(20, 22, 26, 150));
    M4 view = M4::lookAt(V3(0, 0, 0), camFwd(), V3(0, 1, 0));
    struct A { V3 d; ImU32 col; const char* n; float yaw, pitch; };
    A axes[6] = {{V3(1, 0, 0), AXIS_COL[0], "X", -1.5708f, 0}, {V3(0, 1, 0), AXIS_COL[1], "Y", yaw, -1.5607f}, {V3(0, 0, 1), AXIS_COL[2], "Z", 3.14159f, 0},
                 {V3(-1, 0, 0), AXIS_COL[0] & 0x80ffffff, "", 1.5708f, 0}, {V3(0, -1, 0), AXIS_COL[1] & 0x80ffffff, "", yaw, 1.5607f}, {V3(0, 0, -1), AXIS_COL[2] & 0x80ffffff, "", 0, 0}};
    // od najdalszych
    int order[6] = {0, 1, 2, 3, 4, 5};
    std::sort(order, order + 6, [&](int a, int b) { return view.dir(axes[a].d).z < view.dir(axes[b].d).z; });
    ImGuiIO& io = ImGui::GetIO();
    for (int k : order) {
        V3 v = view.dir(axes[k].d);
        ImVec2 p(c.x + v.x * R, c.y - v.y * R);
        if (axes[k].n[0]) dl->AddLine(c, p, axes[k].col, 2.5f);
        dl->AddCircleFilled(p, axes[k].n[0] ? 9 : 6, axes[k].col);
        if (axes[k].n[0]) dl->AddText(ImVec2(p.x - 4, p.y - 8), IM_COL32(15, 15, 15, 255), axes[k].n);
        if (ImGui::IsMouseClicked(ImGuiMouseButton_Left) && std::hypot(io.MousePos.x - p.x, io.MousePos.y - p.y) < 10) {
            V3 pv = pivot();
            yaw = axes[k].yaw; pitch = axes[k].pitch;
            camEye = pv - camFwd() * pivotDist;
        }
    }
}

// ---------------------------------------------------------------------------- widok Sceny

void Editor::sceneView(float dt) {
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    bool open = ImGui::Begin("Scena");
    ImGui::PopStyleVar();
    if (!open) { ImGui::End(); return; }
    ImVec2 avail = ImGui::GetContentRegionAvail();
    int w = std::max(16, (int)avail.x), h = std::max(16, (int)avail.y);
    ensureTarget(sceneRT, w, h);
    ImVec2 origin = ImGui::GetCursorScreenPos();
    ImGuiIO& io = ImGui::GetIO();
    float mx = io.MousePos.x - origin.x, my = io.MousePos.y - origin.y;
    bool hovered = ImGui::IsWindowHovered() && mx >= 0 && my >= 0 && mx < w && my < h;
    bool focused = ImGui::IsWindowFocused();
    static bool flying = false, orbiting = false, panning = false;
    // ---- kamera
    if (hovered && ImGui::IsMouseClicked(ImGuiMouseButton_Right)) { flying = true; ImGui::SetWindowFocus(); }
    if (hovered && ImGui::IsMouseClicked(ImGuiMouseButton_Left) && io.KeyAlt) orbiting = true;
    if (hovered && (ImGui::IsMouseClicked(ImGuiMouseButton_Middle) || (gizmoMode == 0 && ImGui::IsMouseClicked(ImGuiMouseButton_Left) && !io.KeyAlt))) panning = true;
    if (!ImGui::IsMouseDown(ImGuiMouseButton_Right)) flying = false;
    if (!ImGui::IsMouseDown(ImGuiMouseButton_Left)) orbiting = false;
    if (!ImGui::IsMouseDown(ImGuiMouseButton_Middle) && !(gizmoMode == 0 && ImGui::IsMouseDown(ImGuiMouseButton_Left))) panning = false;
    if (flying) {
        yaw -= io.MouseDelta.x * 0.0045f;
        pitch = std::max(-1.55f, std::min(1.55f, pitch - io.MouseDelta.y * 0.0045f));
        V3 f = camFwd(), r = f.cross(V3(0, 1, 0)).norm();
        float sp = flySpeed * (io.KeyShift ? 3.0f : 1.0f) * dt;
        if (ImGui::IsKeyDown(ImGuiKey_W)) camEye += f * sp;
        if (ImGui::IsKeyDown(ImGuiKey_S)) camEye += f * -sp;
        if (ImGui::IsKeyDown(ImGuiKey_D)) camEye += r * sp;
        if (ImGui::IsKeyDown(ImGuiKey_A)) camEye += r * -sp;
        if (ImGui::IsKeyDown(ImGuiKey_E)) camEye += V3(0, sp, 0);
        if (ImGui::IsKeyDown(ImGuiKey_Q)) camEye += V3(0, -sp, 0);
        if (io.MouseWheel != 0) flySpeed = std::max(0.5f, std::min(200.0f, flySpeed * std::pow(1.2f, io.MouseWheel)));
    } else if (orbiting) {
        V3 pv = pivot();
        yaw -= io.MouseDelta.x * 0.006f;
        pitch = std::max(-1.55f, std::min(1.55f, pitch - io.MouseDelta.y * 0.006f));
        camEye = pv - camFwd() * pivotDist;
    } else if (panning) {
        V3 f = camFwd(), r = f.cross(V3(0, 1, 0)).norm(), u = r.cross(f);
        camEye += (r * -io.MouseDelta.x + u * io.MouseDelta.y) * (pivotDist * 0.0016f);
    } else if (hovered && io.MouseWheel != 0) {
        V3 pv = pivot();
        float nd = std::max(0.5f, std::min(600.0f, pivotDist * std::pow(0.86f, io.MouseWheel)));
        camEye = pv - camFwd() * nd;
        pivotDist = nd;
    }
    if (focused && !flying && !io.WantTextInput && !play) {
        if (ImGui::IsKeyPressed(ImGuiKey_Q)) gizmoMode = 0;
        if (ImGui::IsKeyPressed(ImGuiKey_W)) gizmoMode = 1;
        if (ImGui::IsKeyPressed(ImGuiKey_E)) gizmoMode = 2;
        if (ImGui::IsKeyPressed(ImGuiKey_R)) gizmoMode = 3;
        if (ImGui::IsKeyPressed(ImGuiKey_F) && selected) focusSelected();
        if (ImGui::IsKeyPressed(ImGuiKey_Delete) && selected) deleteEntity(selected);
    }
    // ---- uchwyty i wybór
    bool gizmoHot = false;
    if (!play && selected && !flying && !orbiting) gizmoHot = gizmo(origin.x, origin.y, mx, my, (float)w, (float)h, hovered, false);
    if (!play && hovered && !flying && !orbiting && gizmoMode != 0 && !io.KeyAlt && ImGui::IsMouseClicked(ImGuiMouseButton_Left) && !gizmoHot) {
        edit->setEditorCamera(camEye, pivot(), FOV);
        int id = edit->pick(mx, my);
        select(id);
    }
    // ---- render
    Engine* eng = play ? play.get() : edit.get();
    Input none;
    if (!play) {
        edit->setEditorCamera(camEye, pivot(), FOV);
        edit->setEditorOverlay(true);
        edit->frame(dt, w, h, none);
    }
    FrameData fd = eng->frameData();
    fd.width = w; fd.height = h;
    fd.view = M4::lookAt(camEye, pivot(), V3(0, 1, 0));
    fd.proj = M4::perspective(FOV, (float)w / h, 0.1f, 500);
    fd.camPos = camEye;
    fd.grid = showGrid;
    if (!showColliders) { fd.lines.clear(); fd.lineColors.clear(); }
    fd.tris2d.clear();
    fd.batches2d.clear();
    if (play) { V3 f = camFwd(); fd.shadowCenter = pivot() + V3(f.x, 0, f.z) * (fd.shadowSize * 0.3f); }
    GLint prev = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &prev);
    glBindFramebuffer(GL_FRAMEBUFFER, sceneRT.fbo);
    renderer.draw(fd, eng->meshes(), eng->textures());
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prev);
    ImGui::Image((ImTextureID)(intptr_t)sceneRT.color, ImVec2((float)w, (float)h), ImVec2(0, 1), ImVec2(1, 0));
    // upuszczanie zasobów z Projektu
    if (ImGui::BeginDragDropTarget()) {
        if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ASSET")) {
            std::string s((const char*)pl->Data, pl->DataSize);
            size_t bar = s.find('|');
            edit->setEditorCamera(camEye, pivot(), FOV);
            int target = edit->pick(mx, my);
            Json* te = project::entity(proj, target, sceneName);
            if (te && (*te)["shape"].str() == "plane" && s.substr(0, bar) != "image") target = 0;   // na podłogę = nowy obiekt
            dropAssetOnScene(s.substr(bar + 1), s.substr(0, bar), groundAt(mx, my, (float)w, (float)h), target);
        }
        ImGui::EndDragDropTarget();
    }
    if (!play && selected) gizmo(origin.x, origin.y, mx, my, (float)w, (float)h, hovered, true);
    axisWidget(origin.x, origin.y, (float)w);
    // pasek nakładki (lewy górny róg)
    ImGui::SetCursorScreenPos(ImVec2(origin.x + 8, origin.y + 8));
    ImGui::PushStyleColor(ImGuiCol_ChildBg, ImVec4(0.08f, 0.08f, 0.09f, 0.82f));
    ImGui::PushStyleVar(ImGuiStyleVar_ChildRounding, 5);
    ImGui::BeginChild("nakladka", ImVec2(0, 0), ImGuiChildFlags_AutoResizeX | ImGuiChildFlags_AutoResizeY | ImGuiChildFlags_AlwaysUseWindowPadding);
    ImGui::Checkbox("Siatka", &showGrid);
    ImGui::SameLine();
    ImGui::Checkbox("Kolidery i światła", &showColliders);
    ImGui::SameLine();
    ImGui::Checkbox("Statystyki", &showStats);
    ImGui::SameLine();
    ImGui::SetNextItemWidth(90);
    ImGui::SliderFloat("##lot", &flySpeed, 0.5f, 100, "lot %.0f", ImGuiSliderFlags_Logarithmic);
    if (ImGui::IsItemHovered()) ImGui::SetTooltip("Prędkość latania kamerą (PPM + WSAD; kółko w trakcie lotu też zmienia)");
    if (showStats) {
        ImGui::Text("Rysowania: %d   Trójkąty: %d   Obiekty: %zu   %.0f FPS", renderer.drawCalls(), renderer.triangles(), eng->entityCount(), fps);
        ImGui::Text("Światła: %zu   Kości: %zu", fd.lights.size(), fd.bones.size() / 16);
    }
    ImGui::EndChild();
    ImGui::PopStyleVar();
    ImGui::PopStyleColor();
    if (play) {
        ImGui::GetWindowDrawList()->AddRect(origin, ImVec2(origin.x + w, origin.y + h), IM_COL32(0, 112, 224, 200), 0.0f, 0, 2.0f);
        ImGui::GetWindowDrawList()->AddText(ImVec2(origin.x + 10, origin.y + h - 24), IM_COL32(140, 190, 255, 255), "Gra działa – widok sceny z kamery edytora");
    }
    ImGui::End();
}

// ---------------------------------------------------------------------------- widok Gry

void Editor::gameView(float dt) {
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    bool open = ImGui::Begin("Gra");
    ImGui::PopStyleVar();
    if (!open) {
        ImGui::End();
        if (play) { Input none; tickPlay(dt, none); }
        return;
    }
    // pasek: proporcje, pauza
    ImGui::SetCursorPos(ImVec2(8, 4));
    const char* aspects[] = {"Dowolne proporcje", "16:9 (PC)", "9:16 (telefon)", "4:3"};
    ImGui::SetNextItemWidth(150);
    ImGui::Combo("##prop", &gameAspect, aspects, 4);
    ImGui::SameLine();
    if (!play) ImGui::TextDisabled("Podgląd z kamery startowej – naciśnij Play");
    else ImGui::TextColored(paused ? ImVec4(1, 0.8f, 0.3f, 1) : ImVec4(0.45f, 0.85f, 0.45f, 1), paused ? "PAUZA" : "Gra działa – klawiatura i mysz trafiają do gry");
    ImVec2 avail = ImGui::GetContentRegionAvail();
    float aw = avail.x, ah = avail.y - 2;
    float W = aw, H = ah;
    if (gameAspect) {
        float r = gameAspect == 1 ? 16.0f / 9 : gameAspect == 2 ? 9.0f / 16 : 4.0f / 3;
        if (aw / ah > r) W = ah * r; else H = aw / r;
    }
    int w = std::max(16, (int)W), h = std::max(16, (int)H);
    gameW = w; gameH = h;
    ensureTarget(gameRT, w, h);
    ImVec2 base = ImGui::GetCursorScreenPos();
    ImVec2 origin(base.x + (aw - w) * 0.5f, base.y + (ah - h) * 0.5f);
    ImGuiIO& io = ImGui::GetIO();
    float mx = io.MousePos.x - origin.x, my = io.MousePos.y - origin.y;
    bool hovered = ImGui::IsWindowHovered() && mx >= 0 && my >= 0 && mx < w && my < h;
    GLint prev = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &prev);
    glBindFramebuffer(GL_FRAMEBUFFER, gameRT.fbo);
    if (play) {
        Input in;
        if (hovered || ImGui::IsWindowFocused()) {
            struct K { ImGuiKey k; const char* n; } keys[] = {
                {ImGuiKey_LeftArrow, "left"}, {ImGuiKey_RightArrow, "right"}, {ImGuiKey_UpArrow, "up"}, {ImGuiKey_DownArrow, "down"},
                {ImGuiKey_Space, "space"}, {ImGuiKey_Enter, "enter"}, {ImGuiKey_LeftShift, "shift"}, {ImGuiKey_LeftCtrl, "ctrl"}, {ImGuiKey_Tab, "tab"}};
            for (auto& k : keys) if (ImGui::IsKeyDown(k.k)) in.keysDown.push_back(k.n);
            for (int c = 0; c < 26; c++) if (ImGui::IsKeyDown((ImGuiKey)(ImGuiKey_A + c))) in.keysDown.push_back(std::string(1, (char)('a' + c)));
            for (int c = 0; c < 10; c++) if (ImGui::IsKeyDown((ImGuiKey)(ImGuiKey_0 + c))) in.keysDown.push_back(std::string(1, (char)('0' + c)));
        }
        if (hovered && ImGui::IsMouseDown(ImGuiMouseButton_Left)) in.touches.push_back({0, mx, my, true});
        tickPlay(dt, in);
        renderer.draw(play->frameData(), play->meshes(), play->textures());
    } else {
        // podgląd: scena z edytora widziana kamerą startową, bez pomocy edytora
        edit->setEditorOverlay(false);
        FrameData fd = edit->frameData();
        const Json& cam = sceneJson()["environment"]["camera"];
        V3 p = cam["pos"].isArr() ? V3((float)cam["pos"][0].num(), (float)cam["pos"][1].num(), (float)cam["pos"][2].num()) : V3(0, 6, 12);
        V3 t = cam["target"].isArr() ? V3((float)cam["target"][0].num(), (float)cam["target"][1].num(), (float)cam["target"][2].num()) : V3(0, 0, 0);
        fd.width = w; fd.height = h;
        fd.view = M4::lookAt(p, t, V3(0, 1, 0));
        fd.proj = M4::perspective((float)cam["fov"].num(60), (float)w / h, 0.1f, 500);
        fd.camPos = p;
        V3 f = (t - p).norm();
        fd.shadowCenter = t + V3(f.x, 0, f.z) * (fd.shadowSize * 0.3f);
        fd.grid = false;
        fd.lines.clear();
        fd.lineColors.clear();
        for (auto& it : fd.items) it.selected = false;
        fd.tris2d.clear();
        fd.batches2d.clear();
        renderer.draw(fd, edit->meshes(), edit->textures());
        edit->setEditorOverlay(true);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prev);
    ImGui::SetCursorScreenPos(origin);
    ImGui::Image((ImTextureID)(intptr_t)gameRT.color, ImVec2((float)w, (float)h), ImVec2(0, 1), ImVec2(1, 0));
    if (play && !play->error().empty()) {
        ImGui::SetCursorScreenPos(ImVec2(origin.x + 10, origin.y + h - 60));
        if (ImGui::Button("Pokaż błąd w skrypcie")) {
            std::string e = play->error();
            size_t ln = e.find("Linia ");
            int line = ln != std::string::npos ? std::atoi(e.c_str() + ln + 6) : -1;
            for (auto& [f, c] : proj["scripts"].fields()) if (e.find(f) != std::string::npos) { openScript(f, line); break; }
            if (line > 0 && e.find(".vx") == std::string::npos) openScript(codeFile, line);
        }
    }
    ImGui::End();
}

// ---------------------------------------------------------------------------- zasoby na scenę

void Editor::dropAssetOnScene(const std::string& name, const std::string& kind, V3 at, int targetId) {
    if (play) { status("Zatrzymaj grę, żeby zmieniać scenę"); return; }
    Json* target = targetId ? project::entity(proj, targetId, sceneName) : nullptr;
    auto place = [&](Json& e) {
        Json p = Json::array();
        p.push(std::round(at.x * 100) / 100); p.push(std::round(at.y * 100) / 100); p.push(std::round(at.z * 100) / 100);
        e.set("pos", p);
    };
    if (kind == "model") {
        Json e = project::newEntity(proj, "cube");
        std::string stem = name.substr(name.find_last_of('/') + 1);
        stem = stem.substr(0, stem.find_last_of('.'));
        e.set("name", stem);
        e.set("model", name);
        e.set("color", "#ffffff");
        // dopasowanie rozmiaru: modele bywają w centymetrach – wysokość ok. 1,8 m
        int mi = edit->modelIndex(name);
        float k = 1;
        if (const ModelAsset* m = edit->model(mi)) {
            float hgt = std::max({m->bmax.y - m->bmin.y, (m->bmax.x - m->bmin.x) * 0.5f, 0.001f});
            if (hgt > 20 || hgt < 0.05f) k = 1.8f / hgt;
            k = std::round(k * 10000) / 10000;
            at.y -= m->bmin.y * k;
            if (!m->clips.empty()) {
                // preferuj klip „Idle/Survey/Walk”, inaczej pierwszy
                std::string pick = m->clips[0].name;
                for (auto& c : m->clips) { std::string n = c.name; for (auto& ch : n) ch = (char)std::tolower((unsigned char)ch); if (n.find("idle") != std::string::npos || n.find("survey") != std::string::npos) { pick = c.name; break; } }
                e.set("animation", pick);
            }
        }
        Json sc = Json::array(); sc.push(k); sc.push(k); sc.push(k);
        e.set("scale", sc);
        place(e);
        addEntity(e, false);
        status("Dodano model " + name);
    } else if (kind == "image") {
        if (target) { target->set("texture", name); if ((*target)["color"].str() == "#e0e0e0") target->set("color", "#ffffff"); select(targetId); applySelected(); snapshot(); status("Tekstura → " + (*target)["name"].str()); }
        else {
            Json e = project::newEntity(proj, "cube");
            e.set("name", "Obraz");
            e.set("texture", name);
            e.set("color", "#ffffff");
            Json sc = Json::array(); sc.push(2.0); sc.push(2.0); sc.push(0.1); e.set("scale", sc);
            at.y += 1;
            place(e);
            addEntity(e, false);
        }
    } else if (kind == "sound") {
        if (target) { target->set("sound", name); select(targetId); applySelected(); snapshot(); status("Dźwięk → " + (*target)["name"].str() + " (gra w pętli, słychać go w pobliżu)"); }
        else {
            Json e = project::newEntity(proj, "sphere");
            e.set("name", "Dźwięk");
            e.set("sound", name);
            e.set("visible", false);
            e.set("shadow", false);
            place(e);
            addEntity(e, false);
        }
    } else if (kind == "script") {
        // pierwsza klasa zachowania z pliku
        std::string src = proj["scripts"][name].str(), cls;
        size_t i = src.find("class ");
        if (i != std::string::npos) { size_t j = i + 6; while (j < src.size() && (std::isalnum((unsigned char)src[j]) || src[j] == '_')) cls += src[j++]; }
        if (target && !cls.empty()) { target->set("script", cls); select(targetId); applySelected(); snapshot(); status("Zachowanie " + cls + " → " + (*target)["name"].str()); }
        else status(cls.empty() ? "Ten plik nie ma klasy zachowania (class Nazwa(Behaviour))" : "Upuść skrypt na obiekt w scenie albo w Hierarchii");
    } else if (kind == "prefab") {
        Json added = project::instancePrefab(proj, name, at, sceneName);
        if (added.size()) { rebuild(); select((int)added[0].num()); snapshot(); status("Wstawiono prefab " + name); }
    } else if (kind == "scene") switchScene(name);
    else if (kind == "graph") {
        if (target) { target->set("script", "Graf_" + name.substr(0, name.find('.'))); select(targetId); applySelected(); snapshot(); }
    }
}

}  // namespace vxe
