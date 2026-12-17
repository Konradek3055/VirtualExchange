#include "editor.h"

#define GLFW_INCLUDE_NONE
#include <GLFW/glfw3.h>
#include <imgui.h>
#include <misc/cpp/imgui_stdlib.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <filesystem>

#include "../../src/core/png.h"

namespace fs = std::filesystem;

namespace vxe {

namespace {

const char* SHAPES[] = {"cube", "sphere", "plane", "cylinder", "cone", "pyramid", "disc", "torus", "capsule"};
const char* BODIES[] = {"none", "static", "dynamic", "kinematic"};
const char* PATTERNS[] = {"", "checker", "grid", "noise", "stripes", "bricks", "wood", "tiles"};
const char* PATTERN_NAMES[] = {"(brak)", "szachownica", "siatka", "szum", "paski", "cegły", "drewno", "kafelki"};

bool parseHex(const std::string& s, float c[4]) {
    if (s.size() < 4 || s[0] != '#') return false;
    std::string h = s.substr(1);
    if (h.size() == 3 || h.size() == 4) { std::string e; for (char x : h) { e += x; e += x; } h = e; }
    if (h.size() != 6 && h.size() != 8) return false;
    unsigned long v = std::stoul(h, nullptr, 16);
    if (h.size() == 6) { c[0] = ((v >> 16) & 255) / 255.f; c[1] = ((v >> 8) & 255) / 255.f; c[2] = (v & 255) / 255.f; c[3] = 1; }
    else { c[0] = ((v >> 24) & 255) / 255.f; c[1] = ((v >> 16) & 255) / 255.f; c[2] = ((v >> 8) & 255) / 255.f; c[3] = (v & 255) / 255.f; }
    return true;
}

std::string toHex(const float c[4], bool alpha) {
    char b[16];
    auto ch = [](float v) { return (int)std::lround(std::max(0.f, std::min(1.f, v)) * 255); };
    if (alpha && c[3] < 0.999f) snprintf(b, sizeof b, "#%02x%02x%02x%02x", ch(c[0]), ch(c[1]), ch(c[2]), ch(c[3]));
    else snprintf(b, sizeof b, "#%02x%02x%02x", ch(c[0]), ch(c[1]), ch(c[2]));
    return b;
}

bool editVec3(const char* label, Json& obj, const char* key, float speed, float def) {
    float v[3] = {def, def, def};
    const Json& a = obj[key];
    for (int i = 0; i < 3 && a.isArr(); i++) v[i] = (float)a[(size_t)i].num(def);
    if (ImGui::DragFloat3(label, v, speed)) {
        Json n = Json::array();
        for (float x : v) n.push((double)std::round(x * 1000) / 1000);
        obj.set(key, n);
        return true;
    }
    return false;
}

bool editColor(const char* label, Json& obj, const char* key, const char* def, bool alpha = false) {
    float c[4] = {1, 1, 1, 1};
    if (!parseHex(obj[key].str(def), c)) parseHex(def, c);
    bool ch = alpha ? ImGui::ColorEdit4(label, c, ImGuiColorEditFlags_AlphaBar) : ImGui::ColorEdit3(label, c);
    if (ch) obj.set(key, toHex(c, alpha));
    return ch;
}

bool editFloat(const char* label, Json& obj, const char* key, float def, float speed, float lo, float hi) {
    float v = (float)obj[key].num(def);
    if (ImGui::DragFloat(label, &v, speed, lo, hi)) { obj.set(key, (double)std::round(v * 1000) / 1000); return true; }
    return false;
}

bool editCombo(const char* label, Json& obj, const char* key, const char* const* values, const char* const* names, int n, const char* def) {
    std::string cur = obj[key].str(def);
    int idx = 0;
    for (int i = 0; i < n; i++) if (cur == values[i]) idx = i;
    if (ImGui::Combo(label, &idx, names, n)) { obj.set(key, values[idx]); return true; }
    return false;
}

}  // namespace

Editor::Editor(GLFWwindow* w, std::string p) : win(w), path(std::move(p)) {
    std::string err;
    if (!path.empty() && !project::load(path, proj, err)) { log("Błąd: " + err); path.clear(); }
    if (path.empty() && proj.isNull()) proj = project::create("Nowy projekt");
    std::string r = renderer.init();
    if (!r.empty()) log("Shadery: " + r);
    rebuild();
    undoBase = proj.dump();
    if (proj["scripts"].has("main.vx")) scriptBuffer = proj["scripts"]["main.vx"].str();
    setTitle();
    log("Witaj w VX Engine. Prawy przycisk – obrót kamery, kółko – przybliżenie, środkowy – przesuwanie, F – pokaż zaznaczony, F5 – Play.");
}

Editor::~Editor() {
    if (fbo) { glDeleteFramebuffers(1, &fbo); glDeleteTextures(1, &colorTex); }
}

void Editor::log(const std::string& s) {
    console.push_back(s);
    if (console.size() > 500) console.erase(console.begin());
}

void Editor::setTitle() {
    std::string t = "VX Engine – " + proj["name"].str("projekt") + (path.empty() ? "" : " (" + fs::path(path).filename().string() + ")") + (dirty ? " *" : "");
    glfwSetWindowTitle(win, t.c_str());
}

void Editor::rebuild() {
    edit = std::make_unique<Engine>();
    std::string e = edit->loadProject(proj, true);
    if (!e.empty()) log("Scena: " + e);
    for (auto& l : edit->log()) log(l);
    edit->setSelected(selected);
}

void Editor::snapshot() {
    std::string now = proj.dump();
    if (now == undoBase) return;
    undo.push_back(undoBase);
    if (undo.size() > 100) undo.erase(undo.begin());
    redo.clear();
    undoBase = now;
    dirty = true;
    setTitle();
}

void Editor::doUndo() {
    if (undo.empty()) return;
    redo.push_back(proj.dump());
    proj = Json::parse(undo.back());
    undo.pop_back();
    undoBase = proj.dump();
    rebuild();
    scriptBuffer = proj["scripts"][currentScript].str();
}

void Editor::doRedo() {
    if (redo.empty()) return;
    undo.push_back(proj.dump());
    proj = Json::parse(redo.back());
    redo.pop_back();
    undoBase = proj.dump();
    rebuild();
    scriptBuffer = proj["scripts"][currentScript].str();
}

void Editor::saveProject(const std::string& p) {
    std::string err;
    if (project::save(p, proj, err)) { path = p; dirty = false; log("Zapisano " + p); setTitle(); }
    else log("Błąd zapisu: " + err);
}

void Editor::openProject(const std::string& p) {
    Json np;
    std::string err;
    if (!project::load(p, np, err)) { log("Błąd: " + err); return; }
    stopPlay();
    proj = np;
    path = p;
    selected = 0;
    undo.clear(); redo.clear();
    undoBase = proj.dump();
    dirty = false;
    currentScript = proj["scripts"].has("main.vx") ? "main.vx" : (proj["scripts"].size() ? proj["scripts"].fields()[0].first : "main.vx");
    scriptBuffer = proj["scripts"][currentScript].str();
    rebuild();
    setTitle();
    log("Otwarto " + p);
}

void Editor::startPlay() {
    for (auto& [name, err] : project::check(proj).fields())
        if (!err.str().empty()) { log("Błąd w " + name + ": " + err.str()); return; }
    play = std::make_unique<Engine>();
    play->setTouchUi(false);
    std::string e = play->loadProject(proj, false);
    if (!e.empty()) log("Błąd: " + e);
    log("▶ Play");
}

void Editor::stopPlay() {
    if (!play) return;
    play.reset();
    log("■ Stop");
}

V3 Editor::camPos() const {
    return orbit + V3(std::cos(pitch) * std::sin(yaw), std::sin(pitch), std::cos(pitch) * std::cos(yaw)) * dist;
}

bool Editor::groundPoint(float mx, float my, float planeY, V3& out) {
    if (vpW <= 0 || vpH <= 0) return false;
    float x = 2 * mx / vpW - 1, y = 1 - 2 * my / vpH;
    float t = 1.0f / std::tan(55 * 0.0087266463f), aspect = (float)vpW / vpH;
    V3 eye = camPos(), f = (orbit - eye).norm(), up(0, 1, 0);
    V3 r = f.cross(up).norm(), u = r.cross(f);
    V3 d = (r * (x * aspect / t) + u * (y / t) + f).norm();
    if (std::fabs(d.y) < 1e-4f) return false;
    float k = (planeY - eye.y) / d.y;
    if (k < 0) return false;
    out = eye + d * k;
    return true;
}

bool Editor::toScreen(V3 p, float& sx, float& sy) const {
    if (vpW <= 0 || vpH <= 0) return false;
    M4 vp = M4::perspective(55, (float)vpW / vpH, 0.1f, 500) * M4::lookAt(camPos(), orbit, V3(0, 1, 0));
    float x = vp.m[0] * p.x + vp.m[4] * p.y + vp.m[8] * p.z + vp.m[12];
    float y = vp.m[1] * p.x + vp.m[5] * p.y + vp.m[9] * p.z + vp.m[13];
    float w = vp.m[3] * p.x + vp.m[7] * p.y + vp.m[11] * p.z + vp.m[15];
    if (w < 0.05f) return false;
    sx = (x / w * 0.5f + 0.5f) * vpW;
    sy = (1 - (y / w * 0.5f + 0.5f)) * vpH;
    return true;
}

/** Uchwyty osi X/Y/Z (czerwona, zielona, niebieska) – przesuwanie, obrót, skala. Zwraca true, gdy mysz je obsłużyła. */
bool Editor::gizmo(float ox, float oy, float mx, float my, bool hovered, bool draw) {
    Json* e = project::entity(proj, selected);
    if (!e || play) return false;
    const Json& pj = (*e)["pos"];
    V3 c((float)pj[(size_t)0].num(), (float)pj[(size_t)1].num(), (float)pj[(size_t)2].num());
    float cx, cy;
    if (!toScreen(c, cx, cy)) return false;
    float L = dist * 0.16f;
    V3 axes[3] = {V3(1, 0, 0), V3(0, 1, 0), V3(0, 0, 1)};
    ImU32 cols[3] = {IM_COL32(235, 70, 70, 255), IM_COL32(90, 210, 90, 255), IM_COL32(80, 140, 255, 255)};
    ImDrawList* dl = ImGui::GetWindowDrawList();
    float ex[3], ey[3];
    int hover = -1;
    float bestD = 9;
    for (int a = 0; a < 3; a++) {
        if (!toScreen(c + axes[a] * L, ex[a], ey[a])) { ex[a] = cx; ey[a] = cy; continue; }
        // odległość kursora od odcinka osi
        float vx = ex[a] - cx, vy = ey[a] - cy, l2 = vx * vx + vy * vy;
        float t = l2 > 0 ? std::max(0.f, std::min(1.f, ((mx - cx) * vx + (my - cy) * vy) / l2)) : 0;
        float d = std::hypot(mx - (cx + vx * t), my - (cy + vy * t));
        if (hovered && d < bestD && t > 0.15f) { bestD = d; hover = a; }
    }
    int active = gizmoAxis >= 0 ? gizmoAxis : hover;
    if (draw) {
    for (int a = 0; a < 3; a++) {
        ImU32 col = a == active ? IM_COL32(255, 230, 80, 255) : cols[a];
        ImVec2 p0(ox + cx, oy + cy), p1(ox + ex[a], oy + ey[a]);
        dl->AddLine(p0, p1, col, 3.0f);
        if (gizmoMode == 0) {
            ImVec2 d(p1.x - p0.x, p1.y - p0.y);
            float len = std::max(1.0f, std::hypot(d.x, d.y));
            d = ImVec2(d.x / len, d.y / len);
            ImVec2 n(-d.y, d.x);
            dl->AddTriangleFilled(ImVec2(p1.x + d.x * 12, p1.y + d.y * 12), ImVec2(p1.x + n.x * 6, p1.y + n.y * 6), ImVec2(p1.x - n.x * 6, p1.y - n.y * 6), col);
        } else if (gizmoMode == 1) dl->AddCircle(p1, 7, col, 16, 3);
        else dl->AddRectFilled(ImVec2(p1.x - 6, p1.y - 6), ImVec2(p1.x + 6, p1.y + 6), col);
    }
    dl->AddCircleFilled(ImVec2(ox + cx, oy + cy), 4, IM_COL32(255, 255, 255, 220));
    return false;
    }
    ImGuiIO& io = ImGui::GetIO();
    if (hover >= 0 && ImGui::IsMouseClicked(ImGuiMouseButton_Left)) { gizmoAxis = hover; return true; }
    if (gizmoAxis >= 0) {
        if (!ImGui::IsMouseDown(ImGuiMouseButton_Left)) { gizmoAxis = -1; snapshot(); return true; }
        int a = gizmoAxis;
        float vx = ex[a] - cx, vy = ey[a] - cy, len = std::hypot(vx, vy);
        if (len > 2) {
            // ruch myszy rzutowany na oś na ekranie → jednostki świata
            float k = (io.MouseDelta.x * vx + io.MouseDelta.y * vy) / (len * len) * L;
            const char* key = gizmoMode == 0 ? "pos" : gizmoMode == 1 ? "rot" : "scale";
            Json v = (*e)[key];
            double vals[3] = {v[(size_t)0].num(gizmoMode == 2 ? 1 : 0), v[(size_t)1].num(gizmoMode == 2 ? 1 : 0), v[(size_t)2].num(gizmoMode == 2 ? 1 : 0)};
            if (gizmoMode == 0) vals[a] += k;
            else if (gizmoMode == 1) vals[a] += k * 45;
            else vals[a] = std::max(0.01, vals[a] + k * 0.5);
            if (io.KeyCtrl) vals[a] = gizmoMode == 1 ? std::round(vals[a] / 15) * 15 : std::round(vals[a] * 4) / 4;
            Json n = Json::array();
            for (double x : vals) n.push(std::round(x * 1000) / 1000);
            e->set(key, n);
            applySelected();
        }
        return true;
    }
    return hover >= 0;
}

void Editor::ensureTarget(int w, int h) {
    if (w == vpW && h == vpH && fbo) return;
    vpW = w; vpH = h;
    if (!fbo) { glGenFramebuffers(1, &fbo); glGenTextures(1, &colorTex); glGenRenderbuffers(1, &depthRb); }
    glBindTexture(GL_TEXTURE_2D, colorTex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glBindRenderbuffer(GL_RENDERBUFFER, depthRb);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, w, h);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, colorTex, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depthRb);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

void Editor::applySelected() {
    if (Json* e = project::entity(proj, selected)) {
        // zmiana kształtu wymaga przebudowy, reszta to szybka aktualizacja pól obiektu
        edit->applyEntityJson(selected, *e);
        dirty = true;
    }
}

// ====================================================================== panele

void Editor::menuBar() {
    if (!ImGui::BeginMainMenuBar()) return;
    if (ImGui::BeginMenu("Plik")) {
        if (ImGui::MenuItem("Nowy projekt")) { stopPlay(); proj = project::create("Nowy projekt"); path.clear(); selected = 0; currentScript = "main.vx"; scriptBuffer = proj["scripts"]["main.vx"].str(); rebuild(); undo.clear(); undoBase = proj.dump(); setTitle(); }
        if (ImGui::MenuItem("Otwórz…", "Ctrl+O")) { showOpen = true; openPath = path; }
        if (ImGui::MenuItem("Zapisz", "Ctrl+S")) { if (path.empty()) { showSaveAs = true; saveAsPath = "projekt.vxp"; } else saveProject(path); }
        if (ImGui::MenuItem("Zapisz jako…")) { showSaveAs = true; saveAsPath = path.empty() ? "projekt.vxp" : path; }
        ImGui::Separator();
        if (ImGui::MenuItem("Zrzut podglądu (PNG)", "F12")) {
            std::vector<uint8_t> px((size_t)vpW * vpH * 4);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            glReadPixels(0, 0, vpW, vpH, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            std::string n = "zrzut_" + std::to_string(std::time(nullptr)) + ".png";
            if (writePng(n, vpW, vpH, px.data(), true)) log("Zapisano " + n);
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Wyjście")) quit = true;
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Edycja")) {
        if (ImGui::MenuItem("Cofnij", "Ctrl+Z", false, !undo.empty())) doUndo();
        if (ImGui::MenuItem("Ponów", "Ctrl+Y", false, !redo.empty())) doRedo();
        ImGui::Separator();
        if (ImGui::BeginMenu("Dodaj obiekt")) {
            for (const char* s : SHAPES) if (ImGui::MenuItem(s)) {
                Json e = project::newEntity(proj, s);
                e.set("pos", Json::parse("[" + std::to_string(orbit.x) + ", " + (std::string(s) == "plane" ? "0" : "1") + ", " + std::to_string(orbit.z) + "]"));
                selected = (int)e["id"].num();
                project::scene(proj).ref("entities").push(e);
                edit->addEntityJson(e);
                edit->setSelected(selected);
                snapshot();
            }
            ImGui::EndMenu();
        }
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Gra")) {
        if (!play && ImGui::MenuItem("▶ Uruchom", "F5")) startPlay();
        if (play && ImGui::MenuItem("■ Zatrzymaj", "F5")) stopPlay();
        ImGui::MenuItem("Polecenia API (dla AI)", nullptr, &showApi);
        ImGui::EndMenu();
    }
    ImGui::SameLine(ImGui::GetWindowWidth() * 0.5f - 60);
    if (!play) { if (ImGui::Button("  ▶ Play  ")) startPlay(); }
    else { if (ImGui::Button("  ■ Stop  ")) stopPlay(); }
    ImGui::EndMainMenuBar();
}

void Editor::hierarchy() {
    ImGui::Begin("Hierarchia");
    auto& list = project::scene(proj).ref("entities").items();
    if (ImGui::Button("+ Obiekt")) ImGui::OpenPopup("dodaj");
    if (ImGui::BeginPopup("dodaj")) {
        for (const char* s : SHAPES) if (ImGui::Selectable(s)) {
            Json e = project::newEntity(proj, s);
            selected = (int)e["id"].num();
            list.push_back(e);
            edit->addEntityJson(e);
            edit->setSelected(selected);
            snapshot();
        }
        ImGui::EndPopup();
    }
    ImGui::SameLine();
    if (ImGui::Button("Duplikuj") && selected) {
        if (Json* e = project::entity(proj, selected)) {
            Json c = *e;
            int id = project::nextId(proj);
            c.set("id", id);
            c.set("name", e->get("name").str() + " (kopia)");
            Json pos = c["pos"];
            if (pos.isArr()) { Json p = Json::array(); p.push(pos[(size_t)0].num() + 1.5); p.push(pos[(size_t)1].num()); p.push(pos[(size_t)2].num()); c.set("pos", p); }
            list.push_back(c);
            selected = id;
            rebuild();
            snapshot();
        }
    }
    ImGui::SameLine();
    if (ImGui::Button("Usuń") && selected) {
        for (size_t i = 0; i < list.size(); i++) if ((int)list[i]["id"].num() == selected) { list.erase(list.begin() + i); break; }
        edit->removeEntity(selected);
        selected = 0;
        snapshot();
    }
    ImGui::Separator();
    // drzewo według rodzica
    std::function<void(int)> node = [&](int parent) {
        for (auto& e : list) {
            if ((int)e["parent"].num(0) != parent) continue;
            int id = (int)e["id"].num();
            bool hasChildren = false;
            for (auto& c : list) if ((int)c["parent"].num(0) == id) hasChildren = true;
            ImGuiTreeNodeFlags fl = ImGuiTreeNodeFlags_OpenOnArrow | ImGuiTreeNodeFlags_SpanAvailWidth | ImGuiTreeNodeFlags_DefaultOpen;
            if (!hasChildren) fl |= ImGuiTreeNodeFlags_Leaf;
            if (id == selected) fl |= ImGuiTreeNodeFlags_Selected;
            std::string label = e["name"].str("obiekt") + (e["script"].str().empty() ? "" : "  [" + e["script"].str() + "]") + "##" + std::to_string(id);
            bool open = ImGui::TreeNodeEx(label.c_str(), fl);
            if (ImGui::IsItemClicked()) { selected = id; edit->setSelected(id); }
            if (open) { node(id); ImGui::TreePop(); }
        }
    };
    node(0);
    ImGui::End();
}

void Editor::inspector() {
    ImGui::Begin("Inspector");
    Json* e = project::entity(proj, selected);
    if (!e) { ImGui::TextDisabled("Zaznacz obiekt w hierarchii albo w podglądzie."); ImGui::End(); return; }
    bool ch = false, rebuildNeeded = false;
    std::string name = (*e)["name"].str();
    if (ImGui::InputText("Nazwa", &name)) { e->set("name", name); ch = true; }
    std::string tag = (*e)["tag"].str();
    if (ImGui::InputText("Tag", &tag)) { e->set("tag", tag); ch = true; }
    if (editCombo("Kształt", *e, "shape", SHAPES, SHAPES, 9, "cube")) { ch = true; rebuildNeeded = true; }
    if (ImGui::CollapsingHeader("Transformacja", ImGuiTreeNodeFlags_DefaultOpen)) {
        ch |= editVec3("Pozycja", *e, "pos", 0.05f, 0);
        ch |= editVec3("Obrót°", *e, "rot", 0.5f, 0);
        ch |= editVec3("Skala", *e, "scale", 0.02f, 1);
        // rodzic
        int parent = (int)(*e)["parent"].num(0);
        std::string pname = "(brak)";
        auto& list = project::scene(proj).ref("entities").items();
        for (auto& o : list) if ((int)o["id"].num() == parent) pname = o["name"].str();
        if (ImGui::BeginCombo("Rodzic", pname.c_str())) {
            if (ImGui::Selectable("(brak)", parent == 0)) { e->set("parent", 0); ch = rebuildNeeded = true; }
            for (auto& o : list) {
                int oid = (int)o["id"].num();
                if (oid == selected) continue;
                if (ImGui::Selectable((o["name"].str() + "##p" + std::to_string(oid)).c_str(), oid == parent)) { e->set("parent", oid); ch = rebuildNeeded = true; }
            }
            ImGui::EndCombo();
        }
    }
    if (ImGui::CollapsingHeader("Materiał", ImGuiTreeNodeFlags_DefaultOpen)) {
        ch |= editColor("Kolor", *e, "color", "#e0e0e0");
        ch |= editFloat("Szorstkość", *e, "roughness", 0.6f, 0.01f, 0.02f, 1);
        ch |= editFloat("Metal", *e, "metal", 0, 0.01f, 0, 1);
        ch |= editFloat("Świecenie", *e, "emissive", 0, 0.01f, 0, 5);
        ch |= editCombo("Wzór", *e, "pattern", PATTERNS, PATTERN_NAMES, 8, "");
        if (!(*e)["pattern"].str().empty()) {
            ch |= editColor("Kolor wzoru", *e, "pattern_color", "#00000040", true);
            ch |= editFloat("Skala wzoru", *e, "pattern_scale", 1, 0.01f, 0.05f, 20);
        }
        bool vis = (*e)["visible"].boolean(true), sh = (*e)["shadow"].boolean(true);
        if (ImGui::Checkbox("Widoczny", &vis)) { e->set("visible", vis); ch = true; }
        ImGui::SameLine();
        if (ImGui::Checkbox("Rzuca cień", &sh)) { e->set("shadow", sh); ch = true; }
    }
    if (ImGui::CollapsingHeader("Fizyka", ImGuiTreeNodeFlags_DefaultOpen)) {
        const char* bodyNames[] = {"brak", "statyczne", "dynamiczne", "kinematyczne"};
        ch |= editCombo("Ciało", *e, "body", BODIES, bodyNames, 4, "none");
        if ((*e)["body"].str() == "dynamic") {
            ch |= editFloat("Grawitacja ×", *e, "gravity", 1, 0.01f, -5, 5);
            ch |= editFloat("Odbicie", *e, "bounce", 0, 0.01f, 0, 1);
            ch |= editFloat("Tarcie", *e, "friction", 0.85f, 0.01f, 0, 2);
        }
    }
    if (ImGui::CollapsingHeader("Skrypt i dane", ImGuiTreeNodeFlags_DefaultOpen)) {
        std::string cls = (*e)["script"].str();
        if (ImGui::InputText("Zachowanie (klasa)", &cls)) { e->set("script", cls); ch = true; }
        ImGui::TextDisabled("Klasa z dowolnego pliku .vx, np. class Gracz(Behaviour)");
        // własne pola (props): liczby, napisy, logiczne
        Json& props = e->ref("props");
        if (!props.isObj()) props = Json::object();
        std::string toRemove;
        for (auto& [k, v] : props.fields()) {
            ImGui::PushID(k.c_str());
            if (v.isNum()) { float x = (float)v.num(); if (ImGui::DragFloat(k.c_str(), &x, 0.05f)) { v = Json((double)x); ch = true; } }
            else if (v.isBool()) { bool b = v.boolean(); if (ImGui::Checkbox(k.c_str(), &b)) { v = Json(b); ch = true; } }
            else { std::string s = v.str(); if (ImGui::InputText(k.c_str(), &s)) { v = Json(s); ch = true; } }
            ImGui::SameLine();
            if (ImGui::SmallButton("×")) toRemove = k;
            ImGui::PopID();
        }
        if (!toRemove.empty()) { props.remove(toRemove); ch = true; }
        static std::string newKey;
        static int newType = 0;
        ImGui::SetNextItemWidth(110);
        ImGui::InputText("##nk", &newKey);
        ImGui::SameLine();
        ImGui::SetNextItemWidth(90);
        const char* types[] = {"liczba", "napis", "tak/nie"};
        ImGui::Combo("##nt", &newType, types, 3);
        ImGui::SameLine();
        if (ImGui::Button("+ pole") && !newKey.empty()) {
            props.set(newKey, newType == 0 ? Json(0.0) : newType == 1 ? Json("") : Json(false));
            newKey.clear();
            ch = true;
        }
    }
    if (ch) {
        if (rebuildNeeded) rebuild(); else applySelected();
        dirty = true;
        setTitle();
    }
    if (ImGui::IsAnyItemActive() == false) snapshot();
    ImGui::End();
}

void Editor::environment() {
    ImGui::Begin("Świat");
    Json& env = project::scene(proj).ref("environment");
    bool ch = false;
    ch |= editColor("Niebo – góra", env, "sky_top", "#4a90d9");
    ch |= editColor("Niebo – horyzont", env, "sky_bottom", "#cfe6f5");
    ch |= editVec3("Kierunek słońca", env, "sun", 0.01f, -0.5f);
    ch |= editColor("Kolor słońca", env, "sun_color", "#fff4e0");
    ch |= editFloat("Moc słońca", env, "sun_power", 1, 0.01f, 0, 4);
    ch |= editColor("Otoczenie", env, "ambient", "#8fa6c4");
    bool sh = env["shadows"].boolean(true);
    if (ImGui::Checkbox("Cienie", &sh)) { env.set("shadows", sh); ch = true; }
    ch |= editFloat("Zasięg cieni", env, "shadow_size", 25, 0.2f, 5, 200);
    ch |= editFloat("Ekspozycja", env, "exposure", 1, 0.01f, 0.2f, 3);
    ch |= editFloat("Grawitacja", env, "gravity", 20, 0.1f, 0, 100);
    Json& fog = env.ref("fog");
    if (!fog.isArr() || fog.size() != 3) { fog = Json::array(); fog.push(env["sky_bottom"].str("#cfe6f5")); fog.push(40.0); fog.push(150.0); }
    float c[4];
    parseHex(fog[(size_t)0].str("#cfe6f5"), c);
    if (ImGui::ColorEdit3("Mgła", c)) { fog.at(0) = Json(toHex(c, false)); ch = true; }
    float fr[2] = {(float)fog[(size_t)1].num(40), (float)fog[(size_t)2].num(150)};
    if (ImGui::DragFloat2("Mgła od–do", fr, 0.5f, 0, 2000)) { fog.at(1) = Json((double)fr[0]); fog.at(2) = Json((double)fr[1]); ch = true; }
    ImGui::Separator();
    ImGui::TextUnformatted("Kamera startowa gry");
    Json& cam = env.ref("camera");
    ch |= editVec3("Pozycja##cam", cam, "pos", 0.05f, 0);
    ch |= editVec3("Cel##cam", cam, "target", 0.05f, 0);
    ch |= editFloat("Pole widzenia", cam, "fov", 60, 0.2f, 20, 120);
    if (ImGui::Button("Ustaw z widoku edytora")) {
        V3 p = camPos();
        cam.set("pos", Json::parse("[" + std::to_string(p.x) + "," + std::to_string(p.y) + "," + std::to_string(p.z) + "]"));
        cam.set("target", Json::parse("[" + std::to_string(orbit.x) + "," + std::to_string(orbit.y) + "," + std::to_string(orbit.z) + "]"));
        ch = true;
    }
    ImGui::Separator();
    std::string pname = proj["name"].str();
    if (ImGui::InputText("Nazwa projektu", &pname)) { proj.set("name", pname); dirty = true; setTitle(); }
    float sw = (float)proj["settings"]["screen_width"].num(360);
    if (ImGui::DragFloat("Szerokość ekranu 2D", &sw, 1, 100, 4000)) { proj.ref("settings").set("screen_width", (double)sw); dirty = true; }
    if (ch) { rebuild(); dirty = true; setTitle(); }
    if (!ImGui::IsAnyItemActive()) snapshot();
    ImGui::End();
}

void Editor::scripts() {
    ImGui::Begin("Skrypty");
    Json& scr = proj.ref("scripts");
    if (!scr.isObj()) scr = Json::object();
    if (ImGui::BeginTabBar("pliki", ImGuiTabBarFlags_AutoSelectNewTabs | ImGuiTabBarFlags_FittingPolicyScroll)) {
        for (auto& [name, code] : scr.fields()) {
            bool sel = name == currentScript;
            if (ImGui::BeginTabItem(name.c_str(), nullptr, sel && ImGui::IsWindowAppearing() ? ImGuiTabItemFlags_SetSelected : 0)) {
                if (currentScript != name) { currentScript = name; scriptBuffer = code.str(); scriptError = vx::VM::check(scriptBuffer); }
                ImGui::EndTabItem();
            }
        }
        if (ImGui::TabItemButton("+", ImGuiTabItemFlags_Trailing)) ImGui::OpenPopup("nowy_plik");
        ImGui::EndTabBar();
    }
    if (ImGui::BeginPopup("nowy_plik")) {
        static std::string nn = "zachowanie.vx";
        ImGui::InputText("Plik", &nn);
        if (ImGui::Button("Utwórz") && !nn.empty()) {
            if (nn.size() < 3 || nn.substr(nn.size() - 3) != ".vx") nn += ".vx";
            std::string cls = fs::path(nn).stem().string();
            if (!cls.empty()) cls[0] = (char)std::toupper((unsigned char)cls[0]);
            scr.set(nn, "class " + cls + "(Behaviour):\n    def start(self):\n        pass\n\n    def update(self, dt):\n        e = self.entity\n");
            currentScript = nn;
            scriptBuffer = scr[nn].str();
            snapshot();
            ImGui::CloseCurrentPopup();
        }
        ImGui::EndPopup();
    }
    if (currentScript != "main.vx" && scr.has(currentScript)) {
        if (ImGui::SmallButton("Usuń plik")) { scr.remove(currentScript); currentScript = "main.vx"; scriptBuffer = scr["main.vx"].str(); snapshot(); }
        ImGui::SameLine();
    }
    if (scriptError.empty()) ImGui::TextColored(ImVec4(0.5f, 0.9f, 0.5f, 1), "Składnia OK");
    else ImGui::TextColored(ImVec4(1, 0.45f, 0.4f, 1), "%s", scriptError.c_str());
    ImGuiInputTextFlags fl = ImGuiInputTextFlags_AllowTabInput;
    if (ImGui::InputTextMultiline("##kod", &scriptBuffer, ImVec2(-1, -1), fl)) {
        // tabulator → 4 spacje (wcięcia jak w języku VX)
        size_t p;
        while ((p = scriptBuffer.find('\t')) != std::string::npos) scriptBuffer.replace(p, 1, "    ");
        scr.set(currentScript, scriptBuffer);
        scriptError = vx::VM::check(scriptBuffer);
        dirty = true;
        setTitle();
    }
    if (ImGui::IsItemDeactivatedAfterEdit()) snapshot();
    ImGui::End();
}

void Editor::consolePanel() {
    ImGui::Begin("Konsola");
    if (ImGui::SmallButton("Wyczyść")) console.clear();
    ImGui::Separator();
    ImGui::BeginChild("log");
    Engine* g = play ? play.get() : nullptr;
    for (auto& l : console) ImGui::TextUnformatted(l.c_str());
    if (g) {
        for (auto& l : g->log()) ImGui::TextUnformatted(l.c_str());
        if (!g->error().empty()) ImGui::TextColored(ImVec4(1, 0.45f, 0.4f, 1), "%s", g->error().c_str());
    }
    if (ImGui::GetScrollY() >= ImGui::GetScrollMaxY() - 20) ImGui::SetScrollHereY(1.0f);
    ImGui::EndChild();
    ImGui::End();
}

void Editor::viewport(float dt) {
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGui::Begin(play ? "Gra###Podgląd" : "Scena###Podgląd");
    ImVec2 avail = ImGui::GetContentRegionAvail();
    int w = std::max(16, (int)avail.x), h = std::max(16, (int)avail.y);
    ensureTarget(w, h);
    ImVec2 origin = ImGui::GetCursorScreenPos();
    ImGuiIO& io = ImGui::GetIO();
    float mx = io.MousePos.x - origin.x, my = io.MousePos.y - origin.y;
    bool hovered = ImGui::IsWindowHovered() && mx >= 0 && my >= 0 && mx < w && my < h;
    Input in;
    bool gizmoHot = false;
    if (!play && selected) {
        // uchwyty: najpierw obsługa myszy (przed wyborem obiektu), rysowanie po obrazie sceny
        gizmoHot = gizmo(origin.x, origin.y, mx, my, hovered, false);
    }
    if (play) {
        // gra: klawiatura i mysz jako dotyk, gdy kursor nad podglądem
        if (hovered || ImGui::IsWindowFocused()) {
            struct K { ImGuiKey k; const char* n; } keys[] = {
                {ImGuiKey_LeftArrow, "left"}, {ImGuiKey_RightArrow, "right"}, {ImGuiKey_UpArrow, "up"}, {ImGuiKey_DownArrow, "down"},
                {ImGuiKey_Space, "space"}, {ImGuiKey_Enter, "enter"}, {ImGuiKey_LeftShift, "shift"}, {ImGuiKey_A, "a"}, {ImGuiKey_D, "d"},
                {ImGuiKey_W, "w"}, {ImGuiKey_S, "s"}, {ImGuiKey_X, "x"}, {ImGuiKey_Z, "z"}, {ImGuiKey_E, "e"}, {ImGuiKey_Q, "q"}};
            for (auto& k : keys) if (ImGui::IsKeyDown(k.k)) in.keysDown.push_back(k.n);
        }
        if (hovered && ImGui::IsMouseDown(ImGuiMouseButton_Left)) in.touches.push_back({0, mx, my, true});
    } else if (hovered) {
        // kamera edytora
        if (ImGui::IsMouseDragging(ImGuiMouseButton_Right)) { yaw -= io.MouseDelta.x * 0.006f; pitch = std::max(-1.5f, std::min(1.5f, pitch + io.MouseDelta.y * 0.006f)); }
        if (ImGui::IsMouseDragging(ImGuiMouseButton_Middle)) {
            V3 eye = camPos(), f = (orbit - eye).norm(), r = f.cross(V3(0, 1, 0)).norm(), u = r.cross(f);
            orbit += (r * -io.MouseDelta.x + u * io.MouseDelta.y) * (dist * 0.0015f);
        }
        if (io.MouseWheel != 0) dist = std::max(1.5f, std::min(400.0f, dist * std::pow(0.88f, io.MouseWheel)));
        if (!io.WantTextInput) {
            if (ImGui::IsKeyPressed(ImGuiKey_W)) gizmoMode = 0;
            if (ImGui::IsKeyPressed(ImGuiKey_E)) gizmoMode = 1;
            if (ImGui::IsKeyPressed(ImGuiKey_R)) gizmoMode = 2;
        }
        // klik = wybór, przeciąganie = przesuwanie po płaszczyźnie (Shift – w pionie)
        if (ImGui::IsMouseClicked(ImGuiMouseButton_Left) && !gizmoHot) {
            int id = edit->pick(mx, my);
            selected = id;
            edit->setSelected(id);
            dragging = false;
            if (Json* e = project::entity(proj, id)) {
                if ((*e)["shape"].str() != "plane") {
                    dragPlaneY = (float)(*e)["pos"][(size_t)1].num();
                    V3 hit;
                    if (groundPoint(mx, my, dragPlaneY, hit)) {
                        dragging = true;
                        dragOffset = V3((float)(*e)["pos"][(size_t)0].num(), dragPlaneY, (float)(*e)["pos"][(size_t)2].num()) - hit;
                    }
                }
            }
        }
        if (dragging && gizmoAxis < 0 && ImGui::IsMouseDragging(ImGuiMouseButton_Left, 3)) {
            if (Json* e = project::entity(proj, selected)) {
                Json pos = (*e)["pos"];
                double x = pos[(size_t)0].num(), y = pos[(size_t)1].num(), z = pos[(size_t)2].num();
                if (io.KeyShift) y -= io.MouseDelta.y * dist * 0.003f;
                else {
                    V3 hit;
                    if (groundPoint(mx, my, dragPlaneY, hit)) {
                        x = hit.x + dragOffset.x; z = hit.z + dragOffset.z;
                        if (io.KeyCtrl) { x = std::round(x * 2) / 2; z = std::round(z * 2) / 2; }   // przyciąganie do siatki 0,5
                    }
                }
                Json np = Json::array();
                np.push(std::round(x * 1000) / 1000); np.push(std::round(y * 1000) / 1000); np.push(std::round(z * 1000) / 1000);
                e->set("pos", np);
                applySelected();
            }
        }
        if (ImGui::IsMouseReleased(ImGuiMouseButton_Left) && dragging) { dragging = false; snapshot(); }
        if (ImGui::IsKeyPressed(ImGuiKey_F) && selected) if (Json* e = project::entity(proj, selected)) {
            orbit = V3((float)(*e)["pos"][(size_t)0].num(), (float)(*e)["pos"][(size_t)1].num(), (float)(*e)["pos"][(size_t)2].num());
            dist = std::max(4.0f, (float)(*e)["scale"][(size_t)0].num(1) * 4);
        }
        if (ImGui::IsKeyPressed(ImGuiKey_Delete) && selected) {
            auto& list = project::scene(proj).ref("entities").items();
            for (size_t i = 0; i < list.size(); i++) if ((int)list[i]["id"].num() == selected) { list.erase(list.begin() + i); break; }
            edit->removeEntity(selected);
            selected = 0;
            snapshot();
        }
    }
    Engine* eng = play ? play.get() : edit.get();
    if (!play) edit->setEditorCamera(camPos(), orbit, 55);
    eng->frame(dt, w, h, in);
    GLint prev = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &prev);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    renderer.draw(eng->frameData(), eng->meshes(), eng->textures());
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prev);
    ImGui::Image((ImTextureID)(intptr_t)colorTex, ImVec2((float)w, (float)h), ImVec2(0, 1), ImVec2(1, 0));
    if (!play && selected) gizmo(origin.x, origin.y, mx, my, hovered, true);
    if (!play) {
        // przełącznik narzędzi (W/E/R)
        ImGui::SetCursorScreenPos(ImVec2(origin.x + 8, origin.y + 34));
        const char* tools[] = {"Przesuń (W)", "Obróć (E)", "Skaluj (R)"};
        for (int i = 0; i < 3; i++) {
            if (i) ImGui::SameLine();
            if (i == gizmoMode) ImGui::PushStyleColor(ImGuiCol_Button, ImVec4(0.2f, 0.45f, 0.8f, 1));
            if (ImGui::SmallButton(tools[i])) gizmoMode = i;
            if (i == gizmoMode) ImGui::PopStyleColor();
        }
    }
    if (!play) {
        ImGui::SetCursorScreenPos(ImVec2(origin.x + 8, origin.y + 6));
        ImVec2 tp = ImGui::GetCursorScreenPos();
        ImGui::GetWindowDrawList()->AddRectFilled(tp, ImVec2(tp.x + std::min((float)w - 16, 960.f), tp.y + 22), IM_COL32(0, 0, 0, 120), 4);
        ImGui::SetCursorScreenPos(ImVec2(tp.x + 6, tp.y + 2));
        ImGui::TextColored(ImVec4(1, 1, 1, 0.85f), "Obiekty: %zu   PPM obrót · kółko zoom · ŚPM przesuw · F pokaż · osie: X czerwona, Y zielona (góra/dół), Z niebieska · Ctrl przyciąganie", eng->entityCount());
    }
    ImGui::End();
    ImGui::PopStyleVar();
}

void Editor::dialogs() {
    if (showOpen) ImGui::OpenPopup("Otwórz projekt");
    if (ImGui::BeginPopupModal("Otwórz projekt", &showOpen, ImGuiWindowFlags_AlwaysAutoResize)) {
        ImGui::InputText("Ścieżka", &openPath);
        ImGui::TextDisabled("Pliki w bieżącym folderze i examples/:");
        std::vector<fs::path> files;
        for (const char* dir : {".", "examples"}) {
            std::error_code ec;
            if (fs::exists(dir, ec)) for (auto& f : fs::directory_iterator(dir, ec)) if (f.path().extension() == ".vxp" || f.path().extension() == ".vx") files.push_back(f.path());
        }
        for (auto& f : files) if (ImGui::Selectable(f.string().c_str())) openPath = f.string();
        if (ImGui::Button("Otwórz")) { openProject(openPath); showOpen = false; ImGui::CloseCurrentPopup(); }
        ImGui::SameLine();
        if (ImGui::Button("Anuluj")) { showOpen = false; ImGui::CloseCurrentPopup(); }
        ImGui::EndPopup();
    }
    if (showSaveAs) ImGui::OpenPopup("Zapisz jako");
    if (ImGui::BeginPopupModal("Zapisz jako", &showSaveAs, ImGuiWindowFlags_AlwaysAutoResize)) {
        ImGui::InputText("Plik .vxp", &saveAsPath);
        if (ImGui::Button("Zapisz")) {
            if (saveAsPath.size() < 4 || saveAsPath.substr(saveAsPath.size() - 4) != ".vxp") saveAsPath += ".vxp";
            saveProject(saveAsPath);
            showSaveAs = false;
            ImGui::CloseCurrentPopup();
        }
        ImGui::SameLine();
        if (ImGui::Button("Anuluj")) { showSaveAs = false; ImGui::CloseCurrentPopup(); }
        ImGui::EndPopup();
    }
    if (showApi) {
        ImGui::Begin("API dla AI", &showApi);
        ImGui::TextWrapped("Ten sam program przyjmuje polecenia JSON (jedno na linię) w trybie: vxengine --api projekt.vxp\n"
                           "Odpowiedź: jedna linia JSON. Przykłady:");
        static const char* ex =
            "{\"cmd\":\"help\"}\n"
            "{\"cmd\":\"add\",\"entity\":{\"shape\":\"sphere\",\"pos\":[0,2,0],\"color\":\"#ff7043\",\"body\":\"dynamic\"}}\n"
            "{\"cmd\":\"set\",\"id\":2,\"entity\":{\"color\":\"red\",\"script\":\"Gracz\"}}\n"
            "{\"cmd\":\"set_script\",\"file\":\"gracz.vx\",\"code\":\"class Gracz(Behaviour):\\n    def update(self, dt):\\n        pass\\n\"}\n"
            "{\"cmd\":\"check\"}\n"
            "{\"cmd\":\"run\",\"frames\":180,\"keys\":[\"right\"],\"screenshot\":\"test.png\"}\n"
            "{\"cmd\":\"save\",\"path\":\"projekt.vxp\"}";
        ImGui::InputTextMultiline("##ex", (char*)ex, std::strlen(ex) + 1, ImVec2(-1, 160), ImGuiInputTextFlags_ReadOnly);
        ImGui::End();
    }
}

void Editor::frame(float dt) {
    ImGuiIO& io = ImGui::GetIO();
    if (io.KeyCtrl && ImGui::IsKeyPressed(ImGuiKey_S)) { if (path.empty()) { showSaveAs = true; saveAsPath = "projekt.vxp"; } else saveProject(path); }
    if (io.KeyCtrl && ImGui::IsKeyPressed(ImGuiKey_O)) { showOpen = true; openPath = path; }
    if (io.KeyCtrl && ImGui::IsKeyPressed(ImGuiKey_Z) && !io.WantTextInput) doUndo();
    if (io.KeyCtrl && ImGui::IsKeyPressed(ImGuiKey_Y) && !io.WantTextInput) doRedo();
    if (ImGui::IsKeyPressed(ImGuiKey_F5)) { if (play) stopPlay(); else startPlay(); }
    ImGuiID dock = ImGui::DockSpaceOverViewport(0, ImGui::GetMainViewport());
    if (layout) { layout(dock); layout = nullptr; }
    menuBar();
    hierarchy();
    viewport(dt);
    inspector();
    environment();
    scripts();
    consolePanel();
    dialogs();
}

}  // namespace vxe
