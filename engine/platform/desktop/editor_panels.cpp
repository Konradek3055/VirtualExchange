// Edytor VX Engine – Inspector (komponenty jak w Unity), Świat (otoczenie, efekty obrazu, kamera startowa),
// Projekt (zasoby z miniaturami, foldery, import), Skrypty (kolorowanie, podpowiedzi, błędy), Konsola, Animacja.
#include "editor.h"

#define GLFW_INCLUDE_NONE
#include <GLFW/glfw3.h>
#include <imgui.h>
#include <imgui_internal.h>
#include <misc/cpp/imgui_stdlib.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <set>

#include "TextEditor.h"

namespace fs = std::filesystem;

namespace vxe {

namespace {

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

// Wiersz właściwości: etykieta po lewej, kontrolka na resztę szerokości (jak w Unity)
void label(const char* t) {
    ImGui::AlignTextToFramePadding();
    ImGui::TextUnformatted(t);
    ImGui::SameLine(136);
    ImGui::SetNextItemWidth(-1);
}

bool vec3Row(const char* name, Json& obj, const char* key, float speed, float def, bool* lock = nullptr) {
    float v[3] = {def, def, def};
    const Json& a = obj[key];
    for (int i = 0; i < 3 && a.isArr(); i++) v[i] = (float)a[(size_t)i].num(def);
    ImGui::PushID(key);
    ImGui::AlignTextToFramePadding();
    ImGui::TextUnformatted(name);
    ImGui::SameLine(136);
    float full = ImGui::GetContentRegionAvail().x - (lock ? 26 : 0);
    float w = (full - 3 * 16 - 8) / 3;
    bool ch = false;
    const ImU32 cols[3] = {IM_COL32(200, 55, 55, 255), IM_COL32(85, 170, 45, 255), IM_COL32(50, 105, 215, 255)};
    const char* ax[3] = {"X", "Y", "Z"};
    float before[3] = {v[0], v[1], v[2]};
    for (int i = 0; i < 3; i++) {
        if (i) ImGui::SameLine(0, 4);
        ImVec2 p = ImGui::GetCursorScreenPos();
        float hgt = ImGui::GetFrameHeight();
        ImGui::GetWindowDrawList()->AddRectFilled(p, ImVec2(p.x + 16, p.y + hgt), cols[i], 3, ImDrawFlags_RoundCornersLeft);
        ImGui::GetWindowDrawList()->AddText(ImVec2(p.x + 4, p.y + (hgt - ImGui::GetFontSize()) * 0.5f), IM_COL32(255, 255, 255, 255), ax[i]);
        ImGui::SetCursorScreenPos(ImVec2(p.x + 16, p.y));
        ImGui::SetNextItemWidth(w);
        ImGui::PushID(i);
        if (ImGui::DragFloat("##v", &v[i], speed, 0, 0, "%.3g")) ch = true;
        if (ImGui::IsItemHovered() && ImGui::IsMouseDoubleClicked(ImGuiMouseButton_Right)) { v[i] = def; ch = true; }
        ImGui::PopID();
    }
    if (lock) {
        ImGui::SameLine(0, 4);
        if (icons::button("lock", *lock ? "magnet" : "empty", *lock, *lock ? "Skala proporcjonalna (wł.)" : "Skala proporcjonalna (wył.)", ImGui::GetFrameHeight())) *lock = !*lock;
        if (ch && *lock) {
            for (int i = 0; i < 3; i++) if (v[i] != before[i] && before[i] != 0) {
                float k = v[i] / before[i];
                for (int j = 0; j < 3; j++) if (j != i) v[j] = before[j] * k;
                break;
            }
        }
    }
    if (ch) {
        Json n = Json::array();
        for (float x : v) n.push((double)std::round(x * 1000) / 1000);
        obj.set(key, n);
    }
    ImGui::PopID();
    return ch;
}

bool colorRow(const char* name, Json& obj, const char* key, const char* def, bool alpha = false) {
    float c[4] = {1, 1, 1, 1};
    if (!parseHex(obj[key].str(def), c)) parseHex(def, c);
    label(name);
    ImGui::PushID(key);
    bool ch = alpha ? ImGui::ColorEdit4("##c", c, ImGuiColorEditFlags_AlphaBar | ImGuiColorEditFlags_AlphaPreviewHalf) : ImGui::ColorEdit3("##c", c);
    ImGui::PopID();
    if (ch) obj.set(key, toHex(c, alpha));
    return ch;
}

bool floatRow(const char* name, Json& obj, const char* key, float def, float speed, float lo, float hi, const char* fmt = "%.3g") {
    float v = (float)obj[key].num(def);
    label(name);
    ImGui::PushID(key);
    bool ch = lo < hi && hi - lo <= 10 && speed < 0.05f ? ImGui::SliderFloat("##f", &v, lo, hi, fmt) : ImGui::DragFloat("##f", &v, speed, lo, hi, fmt);
    ImGui::PopID();
    if (ch) obj.set(key, (double)std::round(v * 1000) / 1000);
    return ch;
}

bool boolRow(const char* name, Json& obj, const char* key, bool def) {
    bool b = obj[key].boolean(def);
    label(name);
    ImGui::PushID(key);
    bool ch = ImGui::Checkbox("##b", &b);
    ImGui::PopID();
    if (ch) obj.set(key, b);
    return ch;
}

bool comboRow(const char* name, Json& obj, const char* key, const char* const* values, const char* const* names, int n, const char* def) {
    std::string cur = obj[key].str(def);
    int idx = 0;
    for (int i = 0; i < n; i++) if (cur == values[i]) idx = i;
    label(name);
    ImGui::PushID(key);
    bool ch = ImGui::Combo("##c", &idx, names, n);
    ImGui::PopID();
    if (ch) obj.set(key, values[idx]);
    return ch;
}

// Nagłówek komponentu z ikoną i przyciskiem usunięcia
bool component(const char* title, const char* icon, bool* remove = nullptr) {
    ImGui::Spacing();
    ImGui::PushStyleColor(ImGuiCol_Header, ImVec4(0.17f, 0.17f, 0.18f, 1));
    ImGui::PushStyleVar(ImGuiStyleVar_FramePadding, ImVec2(6, 5));
    ImVec2 p = ImGui::GetCursorScreenPos();
    bool open = ImGui::CollapsingHeader((std::string("      ") + title + "###" + title).c_str(), ImGuiTreeNodeFlags_DefaultOpen | ImGuiTreeNodeFlags_AllowOverlap);
    ImGui::PopStyleVar();
    ImGui::PopStyleColor();
    icons::draw(icon, p.x + 22, p.y + 3, 20, IM_COL32(190, 200, 215, 255));
    if (remove) {
        ImGui::SameLine(ImGui::GetContentRegionMax().x - 22);
        ImGui::PushID(title);
        if (ImGui::SmallButton("×")) *remove = true;
        if (ImGui::IsItemHovered()) ImGui::SetTooltip("Usuń komponent");
        ImGui::PopID();
    }
    return open;
}

const char* SHAPES[] = {"cube", "sphere", "plane", "cylinder", "cone", "pyramid", "disc", "torus", "capsule"};
const char* SHAPE_NAMES[] = {"Sześcian", "Kula", "Płaszczyzna", "Walec", "Stożek", "Ostrosłup", "Dysk", "Torus", "Kapsuła"};
const char* BODIES[] = {"none", "static", "dynamic", "kinematic"};
const char* BODY_NAMES[] = {"brak", "statyczne", "dynamiczne", "kinematyczne"};
const char* COLLIDERS[] = {"", "box", "sphere", "capsule", "none"};
const char* COLLIDER_NAMES[] = {"automatyczny", "pudełko", "kula", "kapsuła", "bez kolizji"};
const char* PATTERNS[] = {"", "checker", "grid", "noise", "stripes", "bricks", "wood", "tiles"};
const char* PATTERN_NAMES[] = {"(brak)", "szachownica", "siatka", "szum", "paski", "cegły", "drewno", "kafelki"};
const char* LIGHTS[] = {"point", "spot"};
const char* LIGHT_NAMES[] = {"punktowe", "reflektor"};

}  // namespace

// ====================================================================== pole zasobu (miniatura + wybór + upuszczanie)

bool Editor::assetField(const char* name, Json& obj, const char* key, const char* kind) {
    std::string cur = obj[key].str();
    bool ch = false;
    label(name);
    ImGui::PushID(key);
    float h = ImGui::GetFrameHeight();
    if (!cur.empty() && std::string(kind) == "image") {
        AssetItem a{cur, "image", "", false};
        Thumb& t = thumb(a);
        if (t.tex) { ImGui::Image((ImTextureID)(intptr_t)t.tex, ImVec2(h, h)); ImGui::SameLine(0, 4); }
    }
    std::string shown = cur.empty() ? "(brak)" : cur;
    if (ImGui::Button((shown + "##b").c_str(), ImVec2(ImGui::GetContentRegionAvail().x - (cur.empty() ? 0 : h + 4), 0))) ImGui::OpenPopup("wybor");
    if (ImGui::BeginDragDropTarget()) {
        if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ASSET")) {
            std::string s((const char*)pl->Data, pl->DataSize);
            size_t bar = s.find('|');
            if (s.substr(0, bar) == kind) { obj.set(key, s.substr(bar + 1)); ch = true; }
        }
        ImGui::EndDragDropTarget();
    }
    if (!cur.empty()) {
        ImGui::SameLine(0, 4);
        if (ImGui::Button("×", ImVec2(h, 0))) { obj.remove(key); ch = true; }
    }
    if (ImGui::BeginPopup("wybor")) {
        scanAssets();
        if (ImGui::Selectable("(brak)")) { obj.remove(key); ch = true; }
        for (auto& a : assetList) {
            if (a.kind != kind) continue;
            if (ImGui::Selectable(a.name.c_str(), a.name == cur)) { obj.set(key, a.name); ch = true; }
        }
        ImGui::Separator();
        if (ImGui::Selectable("Importuj z dysku…")) {
            std::string p = openFileDialog("Zasoby|*.glb;*.gltf;*.obj;*.png;*.jpg;*.jpeg;*.tga;*.bmp;*.wav;*.mp3;*.ogg;*.flac", false);
            if (!p.empty()) { importFile(p, path.empty()); scanAssets(); for (auto& a : assetList) if (a.name.find(fs::path(p).filename().string()) != std::string::npos) { obj.set(key, a.name); ch = true; } }
        }
        ImGui::EndPopup();
    }
    ImGui::PopID();
    return ch;
}

// ====================================================================== Inspector

void Editor::inspector() {
    if (!ImGui::Begin("Inspector")) { ImGui::End(); return; }
    if (play) { inspectorPlay(); ImGui::End(); return; }
    Json* ep = selEntity();
    if (!ep) {
        ImGui::Spacing();
        ImGui::TextDisabled("Zaznacz obiekt w Hierarchii albo kliknij go w Scenie.");
        ImGui::TextDisabled("Ustawienia nieba, słońca i efektów są w zakładce Świat.");
        ImGui::End();
        return;
    }
    Json& e = *ep;
    bool ch = false, rebuildNeeded = false;
    // ---- nagłówek: widoczność, nazwa, tag, prefab
    bool vis = e["visible"].boolean(true);
    if (ImGui::Checkbox("##vis", &vis)) { e.set("visible", vis); ch = true; }
    if (ImGui::IsItemHovered()) ImGui::SetTooltip("Widoczny");
    ImGui::SameLine();
    std::string name = e["name"].str();
    ImGui::SetNextItemWidth(-1);
    if (ImGui::InputText("##name", &name)) { e.set("name", name); ch = true; }
    std::string tag = e["tag"].str();
    ImGui::AlignTextToFramePadding();
    ImGui::TextDisabled("Tag");
    ImGui::SameLine();
    ImGui::SetNextItemWidth(ImGui::GetContentRegionAvail().x * 0.45f);
    if (ImGui::InputText("##tag", &tag)) { e.set("tag", tag); ch = true; }
    ImGui::SameLine();
    ImGui::TextDisabled("id %d", (int)e["id"].num());
    std::string pf = e["prefab"].str();
    if (!pf.empty()) {
        ImGui::PushStyleColor(ImGuiCol_Text, ImVec4(0.45f, 0.68f, 1, 1));
        ImGui::AlignTextToFramePadding();
        ImGui::Text("Prefab: %s", pf.c_str());
        ImGui::PopStyleColor();
        ImGui::SameLine();
        if (ImGui::SmallButton("Zastosuj zmiany do prefabu")) {
            Json np = project::makePrefab(proj, selected, sceneName);
            proj.ref("prefabs").set(pf, np);
            snapshot();
            status("Prefab „" + pf + "” zaktualizowany");
        }
        ImGui::SameLine();
        if (ImGui::SmallButton("Odłącz")) { e.remove("prefab"); ch = true; }
    }
    // ---- Transformacja
    static bool scaleLock = false;
    if (component("Transformacja", "move")) {
        ch |= vec3Row("Pozycja", e, "pos", 0.05f, 0);
        ch |= vec3Row("Obrót", e, "rot", 0.5f, 0);
        ch |= vec3Row("Skala", e, "scale", 0.01f, 1, &scaleLock);
        int parent = (int)e["parent"].num(0);
        std::string pname = "(brak)";
        auto& list = sceneJson().ref("entities").items();
        for (auto& o : list) if ((int)o["id"].num() == parent) pname = o["name"].str();
        label("Rodzic");
        if (ImGui::BeginCombo("##rodzic", pname.c_str())) {
            if (ImGui::Selectable("(brak)", parent == 0)) { e.remove("parent"); ch = rebuildNeeded = true; }
            for (auto& o : list) {
                int oid = (int)o["id"].num();
                if (oid == selected) continue;
                if (ImGui::Selectable((o["name"].str() + "##p" + std::to_string(oid)).c_str(), oid == parent)) { e.set("parent", oid); ch = rebuildNeeded = true; }
            }
            ImGui::EndCombo();
        }
        if (parent) {
            Json* pe = project::entity(proj, parent, sceneName);
            if (pe && !(*pe)["model"].str().empty()) {
                // przyczepienie do kości modelu rodzica (np. miecz w dłoni)
                std::string bone = e["parent_bone"].str();
                label("Kość rodzica");
                if (ImGui::BeginCombo("##kosc", bone.empty() ? "(cały obiekt)" : bone.c_str())) {
                    if (ImGui::Selectable("(cały obiekt)", bone.empty())) { e.remove("parent_bone"); ch = rebuildNeeded = true; }
                    if (const ModelAsset* m = edit->model(edit->modelIndex((*pe)["model"].str())))
                        for (auto& n : m->nodes) if (ImGui::Selectable(n.name.c_str(), n.name == bone)) { e.set("parent_bone", n.name); ch = rebuildNeeded = true; }
                    ImGui::EndCombo();
                }
            }
        }
    }
    // ---- Wygląd: kształt albo model
    bool isLight = !e["light"].str().empty();
    if (component("Wygląd", e["model"].str().empty() ? "cube" : "model")) {
        if (e["model"].str().empty()) {
            std::string sh = e["shape"].str("cube");
            int idx = 0;
            for (int i = 0; i < 9; i++) if (sh == SHAPES[i]) idx = i;
            label("Kształt");
            if (ImGui::Combo("##ksztalt", &idx, SHAPE_NAMES, 9)) { e.set("shape", SHAPES[idx]); ch = rebuildNeeded = true; }
        }
        if (assetField("Model 3D", e, "model", "model")) { ch = rebuildNeeded = true; if (e["color"].str() == "#e0e0e0") e.set("color", "#ffffff"); }
        if (!e["model"].str().empty()) {
            const ModelAsset* m = edit->model(edit->modelIndex(e["model"].str()));
            if (m && !m->clips.empty()) {
                std::string an = e["animation"].str();
                label("Animacja startowa");
                if (ImGui::BeginCombo("##anim", an.empty() ? "(brak)" : an.c_str())) {
                    if (ImGui::Selectable("(brak)", an.empty())) { e.remove("animation"); ch = true; }
                    for (auto& c : m->clips) if (ImGui::Selectable(c.name.c_str(), c.name == an)) { e.set("animation", c.name); ch = true; }
                    ImGui::EndCombo();
                }
            }
            if (m) ImGui::TextDisabled("%zu węzłów · %zu animacji · %zu szkieletów", m->nodes.size(), m->clips.size(), m->skins.size());
        }
        bool sh = e["shadow"].boolean(true);
        label("Rzuca cień");
        if (ImGui::Checkbox("##cien", &sh)) { e.set("shadow", sh); ch = true; }
    }
    // ---- Materiał
    if (!isLight || vis) if (component("Materiał", "sphere")) {
        ch |= colorRow("Kolor", e, "color", "#e0e0e0", true);
        ch |= assetField("Tekstura", e, "texture", "image");
        ch |= assetField("Mapa normalnych", e, "normal_map", "image");
        if (!e["texture"].str().empty() || !e["normal_map"].str().empty()) ch |= floatRow("Powtórzenia UV", e, "uv_scale", 1, 0.05f, 0.01f, 200);
        ch |= floatRow("Szorstkość", e, "roughness", 0.6f, 0.01f, 0.02f, 1);
        ch |= floatRow("Metaliczność", e, "metal", 0, 0.01f, 0, 1);
        ch |= floatRow("Świecenie", e, "emissive", 0, 0.01f, 0, 5);
        ch |= comboRow("Wzór", e, "pattern", PATTERNS, PATTERN_NAMES, 8, "");
        if (!e["pattern"].str().empty()) {
            ch |= colorRow("Kolor wzoru", e, "pattern_color", "#00000040", true);
            ch |= floatRow("Skala wzoru", e, "pattern_scale", 1, 0.01f, 0.05f, 20);
        }
        ch |= boolRow("Oświetlony", e, "lit", true);
    }
    // ---- Światło
    if (isLight) {
        bool rem = false;
        if (component("Światło", "light", &rem)) {
            ch |= comboRow("Rodzaj", e, "light", LIGHTS, LIGHT_NAMES, 2, "point");
            ch |= colorRow("Kolor światła", e, "light_color", "#fff1d6");
            ch |= floatRow("Natężenie", e, "intensity", 1, 0.02f, 0, 20);
            ch |= floatRow("Zasięg", e, "range", 10, 0.1f, 0.1f, 200);
            if (e["light"].str() == "spot") ch |= floatRow("Kąt stożka", e, "spot_angle", 35, 0.5f, 1, 170, "%.0f°");
        }
        if (rem) { e.remove("light"); e.remove("light_color"); e.remove("intensity"); e.remove("range"); e.remove("spot_angle"); ch = rebuildNeeded = true; }
    }
    // ---- Fizyka
    bool hasPhys = e["body"].str("none") != "none" || e["trigger"].boolean(false);
    if (hasPhys) {
        bool rem = false;
        if (component("Fizyka", "magnet", &rem)) {
            ch |= comboRow("Ciało", e, "body", BODIES, BODY_NAMES, 4, "none");
            ch |= comboRow("Kolider", e, "collider", COLLIDERS, COLLIDER_NAMES, 5, "");
            ch |= boolRow("Wyzwalacz", e, "trigger", false);
            if (ImGui::IsItemHovered()) ImGui::SetTooltip("Bez zderzeń – tylko zdarzenia on_trigger_enter / on_trigger_exit");
            if (e["body"].str() == "dynamic") {
                ch |= floatRow("Masa", e, "mass", 1, 0.05f, 0.01f, 1000);
                ch |= floatRow("Grawitacja ×", e, "gravity", 1, 0.01f, -5, 5);
                ch |= floatRow("Odbicie", e, "bounce", 0, 0.01f, 0, 1);
                ch |= floatRow("Tarcie", e, "friction", 0.85f, 0.01f, 0, 2);
            }
        }
        if (rem) { e.set("body", "none"); e.remove("trigger"); e.remove("collider"); ch = true; }
    }
    // ---- Dźwięk
    if (!e["sound"].str().empty()) {
        bool rem = false;
        if (component("Dźwięk", "sound", &rem)) {
            ch |= assetField("Plik", e, "sound", "sound");
            ch |= floatRow("Głośność", e, "sound_volume", 1, 0.01f, 0, 2);
            ch |= floatRow("Zasięg słyszenia", e, "sound_range", 25, 0.2f, 1, 300);
            ch |= boolRow("W pętli", e, "sound_loop", true);
        }
        if (rem) { e.remove("sound"); e.remove("sound_volume"); e.remove("sound_range"); e.remove("sound_loop"); ch = true; }
    }
    // ---- Zachowanie (skrypt) i pola publiczne
    if (!e["script"].str().empty() || e["props"].size()) {
        bool rem = false;
        if (component("Zachowanie", "script", &rem)) {
            std::string cls = e["script"].str();
            label("Klasa");
            auto classes = behaviourClasses();
            if (ImGui::BeginCombo("##klasa", cls.empty() ? "(brak)" : cls.c_str())) {
                if (ImGui::Selectable("(brak)", cls.empty())) { e.remove("script"); ch = true; }
                for (auto& c : classes) if (ImGui::Selectable(c.c_str(), c == cls)) { e.set("script", c); ch = true; }
                ImGui::EndCombo();
            }
            if (!cls.empty()) {
                if (std::find(classes.begin(), classes.end(), cls) == classes.end()) ImGui::TextColored(ImVec4(1, 0.5f, 0.4f, 1), "Brak klasy %s w skryptach", cls.c_str());
                else if (ImGui::SmallButton("Otwórz skrypt")) {
                    for (auto& [f, c] : proj["scripts"].fields()) if (c.str().find("class " + cls) != std::string::npos) { openScript(f); ImGui::SetWindowFocus("Skrypty"); }
                }
            }
            ImGui::SeparatorText("Pola (widoczne w skrypcie jako self.entity.nazwa)");
            static Json emptyProps = Json::object();
            Json& props = e["props"].isObj() ? e.ref("props") : emptyProps;
            std::string toRemove;
            for (auto& [k, v] : props.fields()) {
                ImGui::PushID(k.c_str());
                label(k.c_str());
                float bw = ImGui::GetFrameHeight();
                ImGui::SetNextItemWidth(ImGui::GetContentRegionAvail().x - bw - 4);
                if (v.isNum()) { float x = (float)v.num(); if (ImGui::DragFloat("##v", &x, 0.05f)) { v = Json((double)x); ch = true; } }
                else if (v.isBool()) { bool b = v.boolean(); if (ImGui::Checkbox("##v", &b)) { v = Json(b); ch = true; } }
                else { std::string s = v.str(); if (ImGui::InputText("##v", &s)) { v = Json(s); ch = true; } }
                ImGui::SameLine(0, 4);
                if (ImGui::Button("×", ImVec2(bw, 0))) toRemove = k;
                ImGui::PopID();
            }
            if (!toRemove.empty()) { props.remove(toRemove); ch = true; }
            static std::string newKey;
            static int newType = 0;
            ImGui::SetNextItemWidth(120);
            ImGui::InputTextWithHint("##nk", "nazwa pola", &newKey);
            ImGui::SameLine();
            ImGui::SetNextItemWidth(90);
            const char* types[] = {"liczba", "napis", "tak/nie"};
            ImGui::Combo("##nt", &newType, types, 3);
            ImGui::SameLine();
            if (ImGui::Button("Dodaj pole") && !newKey.empty()) {
                if (!e["props"].isObj()) e.set("props", Json::object());
                e.ref("props").set(newKey, newType == 0 ? Json(0.0) : newType == 1 ? Json("") : Json(false));
                newKey.clear();
                ch = true;
            }
        }
        if (rem) { e.remove("script"); e.remove("props"); ch = true; }
    }
    // ---- Dodaj komponent
    ImGui::Spacing();
    ImGui::Separator();
    ImGui::Spacing();
    float bw = std::min(260.0f, ImGui::GetContentRegionAvail().x);
    ImGui::SetCursorPosX((ImGui::GetContentRegionAvail().x - bw) * 0.5f + ImGui::GetCursorPosX());
    if (ImGui::Button("Dodaj komponent", ImVec2(bw, 28))) ImGui::OpenPopup("komponent");
    if (ImGui::BeginPopup("komponent")) {
        if (ImGui::MenuItem("Fizyka (ciało dynamiczne)", nullptr, false, !hasPhys)) { e.set("body", "dynamic"); ch = true; }
        if (ImGui::MenuItem("Fizyka (statyczne – ściana, podłoga)", nullptr, false, !hasPhys)) { e.set("body", "static"); ch = true; }
        if (ImGui::MenuItem("Wyzwalacz (strefa zdarzeń)", nullptr, false, !hasPhys)) { e.set("trigger", true); ch = true; }
        if (ImGui::MenuItem("Światło punktowe", nullptr, false, !isLight)) { e.set("light", "point"); e.set("light_color", "#fff1d6"); e.set("intensity", 2.0); e.set("range", 10.0); ch = rebuildNeeded = true; }
        if (ImGui::MenuItem("Reflektor", nullptr, false, !isLight)) { e.set("light", "spot"); e.set("light_color", "#ffffff"); e.set("intensity", 3.0); e.set("range", 15.0); e.set("spot_angle", 40.0); ch = rebuildNeeded = true; }
        if (ImGui::MenuItem("Dźwięk", nullptr, false, e["sound"].str().empty())) {
            scanAssets();
            for (auto& a : assetList) if (a.kind == "sound") { e.set("sound", a.name); break; }
            if (e["sound"].str().empty()) status("Najpierw zaimportuj dźwięk (.wav .mp3 .ogg) – przeciągnij plik na okno");
            ch = true;
        }
        if (ImGui::BeginMenu("Zachowanie (skrypt)")) {
            for (auto& c : behaviourClasses()) if (ImGui::MenuItem(c.c_str())) { e.set("script", c); ch = true; }
            ImGui::Separator();
            if (ImGui::MenuItem("Nowy skrypt zachowania…")) {
                std::string base = e["name"].str("Obiekt"), cls;
                for (char c : base) if (std::isalnum((unsigned char)c)) cls += c;
                if (cls.empty() || std::isdigit((unsigned char)cls[0])) cls = "Zachowanie" + cls;
                cls[0] = (char)std::toupper((unsigned char)cls[0]);
                std::string file = cls;
                for (auto& c : file) c = (char)std::tolower((unsigned char)c);
                file += ".vx";
                if (!proj["scripts"].has(file))
                    proj.ref("scripts").set(file, "class " + cls + "(Behaviour):\n    def start(self):\n        self.speed = 5\n\n    def update(self, dt):\n"
                                                  "        e = self.entity\n        if key(\"left\"):\n            e.x -= self.speed * dt\n        if key(\"right\"):\n            e.x += self.speed * dt\n\n"
                                                  "    def on_collision(self, other):\n        pass\n");
                e.set("script", cls);
                ch = true;
                openScript(file);
                ImGui::SetWindowFocus("Skrypty");
            }
            ImGui::EndMenu();
        }
        if (ImGui::MenuItem("Pole danych")) { e.ref("props"); if (!e["props"].isObj()) e.set("props", Json::object()); e.ref("props").set("wartosc", 0.0); ch = true; }
        ImGui::EndPopup();
    }
    if (ch) {
        if (rebuildNeeded) rebuild(); else applySelected();
        dirty = true;
        setTitle();
    }
    if (!ImGui::IsAnyItemActive()) snapshot();
    ImGui::End();
}

void Editor::inspectorPlay() {
    // tryb Play: podgląd i zmiana stanu obiektu na żywo (po Stop wszystko wraca – jak w Unity)
    ImGui::TextColored(ImVec4(0.45f, 0.75f, 1, 1), "Gra działa – zmiany znikną po zatrzymaniu");
    if (!selected) { ImGui::TextDisabled("Zaznacz obiekt w Hierarchii."); return; }
    Json j = play->entityJson(selected);
    if (j.size() == 0) { ImGui::TextDisabled("Obiekt usunięty."); return; }
    ImGui::Text("%s", j["name"].str().empty() ? "(bez nazwy)" : j["name"].str().c_str());
    bool ch = false;
    Json upd = Json::object();
    if (component("Transformacja", "move")) {
        if (vec3Row("Pozycja", j, "pos", 0.05f, 0)) { upd.set("pos", j["pos"]); ch = true; }
        if (vec3Row("Obrót", j, "rot", 0.5f, 0)) { upd.set("rot", j["rot"]); ch = true; }
        if (vec3Row("Skala", j, "scale", 0.01f, 1)) { upd.set("scale", j["scale"]); ch = true; }
        Json vel = j["vel"];
        ImGui::TextDisabled("Prędkość: %.2f  %.2f  %.2f   na ziemi: %s", vel[0].num(), vel[1].num(), vel[2].num(), j["on_ground"].boolean() ? "tak" : "nie");
    }
    if (j["_clips"].size()) ImGui::TextDisabled("Animacja: %s", j["_anim"].str("(brak)").c_str());
    if (component("Pola obiektu", "script")) {
        for (auto& [k, v] : j.fields()) {
            if (k == "pos" || k == "rot" || k == "scale" || k == "vel" || k == "id" || k[0] == '_' || k == "on_ground") continue;
            ImGui::PushID(k.c_str());
            label(k.c_str());
            if (v.isNum()) { float x = (float)v.num(); if (ImGui::DragFloat("##v", &x, 0.05f)) { upd.set("props", Json::object()); upd.ref("props").set(k, (double)x); ch = true; } }
            else if (v.isBool()) { bool b = v.boolean(); if (ImGui::Checkbox("##v", &b)) { upd.set("props", Json::object()); upd.ref("props").set(k, b); ch = true; } }
            else ImGui::TextUnformatted(v.str().c_str());
            ImGui::PopID();
        }
    }
    if (ch) play->applyEntityJson(selected, upd);
}

// ====================================================================== Świat

void Editor::worldSettings() {
    if (!ImGui::Begin("Świat")) { ImGui::End(); return; }
    Json& env = sceneJson().ref("environment");
    bool ch = false;
    if (component("Niebo i słońce", "light")) {
        ch |= colorRow("Niebo – góra", env, "sky_top", "#4a90d9");
        ch |= colorRow("Niebo – horyzont", env, "sky_bottom", "#cfe6f5");
        ch |= vec3Row("Kierunek słońca", env, "sun", 0.01f, -0.5f);
        ch |= colorRow("Kolor słońca", env, "sun_color", "#fff4e0");
        ch |= floatRow("Moc słońca", env, "sun_power", 1, 0.01f, 0, 4);
        ch |= boolRow("Tarcza słońca", env, "sun_disc", true);
        ch |= colorRow("Światło otoczenia", env, "ambient", "#8fa6c4");
    }
    if (component("Cienie i mgła", "scene")) {
        ch |= boolRow("Cienie", env, "shadows", true);
        ch |= floatRow("Zasięg cieni", env, "shadow_size", 25, 0.2f, 5, 200);
        Json fog = env["fog"];
        if (!fog.isArr() || fog.size() != 3) { fog = Json::array(); fog.push(env["sky_bottom"].str("#cfe6f5")); fog.push(40.0); fog.push(150.0); }
        float c[4];
        parseHex(fog[(size_t)0].str("#cfe6f5"), c);
        label("Kolor mgły");
        if (ImGui::ColorEdit3("##mgla", c)) { fog.at(0) = Json(toHex(c, false)); env.set("fog", fog); ch = true; }
        float fr[2] = {(float)fog[(size_t)1].num(40), (float)fog[(size_t)2].num(150)};
        label("Mgła od–do");
        if (ImGui::DragFloat2("##mglaod", fr, 0.5f, 0, 2000)) { fog.at(1) = Json((double)fr[0]); fog.at(2) = Json((double)fr[1]); env.set("fog", fog); ch = true; }
    }
    if (component("Efekty obrazu", "image")) {
        ch |= floatRow("Ekspozycja", env, "exposure", 1, 0.01f, 0.2f, 3);
        ch |= floatRow("Poświata (bloom)", env, "bloom", 0, 0.01f, 0, 2);
        if (env["bloom"].num(0) > 0) ch |= floatRow("Próg poświaty", env, "bloom_threshold", 0.85f, 0.01f, 0.1f, 1.5f);
        ch |= floatRow("Zacienienie (SSAO)", env, "ssao", 0, 0.01f, 0, 1);
        ch |= floatRow("Winieta", env, "vignette", 0, 0.01f, 0, 1);
    }
    if (component("Fizyka świata", "magnet")) ch |= floatRow("Grawitacja", env, "gravity", 20, 0.1f, 0, 100);
    if (component("Kamera startowa gry", "scene")) {
        if (!env["camera"].isObj()) { Json cj = Json::object(); Json a = Json::array(); a.push(0.0); a.push(6.0); a.push(12.0); Json b = Json::array(); b.push(0.0); b.push(0.0); b.push(0.0); cj.set("pos", a); cj.set("target", b); cj.set("fov", 60.0); env.set("camera", cj); }
        Json& cam = env.ref("camera");
        ch |= vec3Row("Pozycja", cam, "pos", 0.05f, 0);
        ch |= vec3Row("Cel", cam, "target", 0.05f, 0);
        ch |= floatRow("Pole widzenia", cam, "fov", 60, 0.2f, 20, 120, "%.0f°");
        if (ImGui::Button("Ustaw z widoku edytora", ImVec2(-1, 0))) {
            V3 p = camEye, t = pivot();
            Json a = Json::array(); a.push(std::round(p.x * 100) / 100); a.push(std::round(p.y * 100) / 100); a.push(std::round(p.z * 100) / 100);
            Json b = Json::array(); b.push(std::round(t.x * 100) / 100); b.push(std::round(t.y * 100) / 100); b.push(std::round(t.z * 100) / 100);
            cam.set("pos", a); cam.set("target", b);
            ch = true;
        }
    }
    if (component("Projekt", "folder")) {
        std::string pname = proj["name"].str();
        label("Nazwa");
        if (ImGui::InputText("##pname", &pname)) { proj.set("name", pname); dirty = true; setTitle(); }
        float sw = (float)proj["settings"]["screen_width"].num(360);
        label("Szerokość 2D");
        if (ImGui::DragFloat("##sw", &sw, 1, 100, 4000, "%.0f")) { proj.ref("settings").set("screen_width", (double)sw); dirty = true; }
        label("Scena startowa");
        std::string ss = proj["settings"]["start_scene"].str("main");
        if (ImGui::BeginCombo("##ss", ss.c_str())) {
            for (auto& [n, sc] : proj["scenes"].fields()) if (ImGui::Selectable(n.c_str(), n == ss)) { proj.ref("settings").set("start_scene", n); snapshot(); }
            ImGui::EndCombo();
        }
    }
    if (ch && !play) { rebuild(); dirty = true; setTitle(); }
    if (!ImGui::IsAnyItemActive()) snapshot();
    ImGui::End();
}

// ====================================================================== zasoby

void Editor::scanAssets() {
    double now = ImGui::GetTime();
    if (now - assetScanAt < 2.0) return;
    assetScanAt = now;
    assetList.clear();
    std::set<std::string> seen;
    auto add = [&](const std::string& n, const std::string& kind, const std::string& folder, bool emb) {
        if (seen.count(kind + n)) return;
        seen.insert(kind + n);
        assetList.push_back({n, kind, folder, emb});
    };
    for (auto& [n, a] : proj["assets"].fields()) add(n, a["type"].str(project::assetKind(n)), assets::dirOf(n), a["data"].isStr());
    if (!path.empty()) {
        std::error_code ec;
        fs::path root = fs::path(path).parent_path();
        int count = 0;
        for (auto it = fs::recursive_directory_iterator(root, fs::directory_options::skip_permission_denied, ec); it != fs::recursive_directory_iterator() && count < 3000; it.increment(ec)) {
            if (ec) break;
            if (it.depth() > 5) { it.disable_recursion_pending(); continue; }
            if (!it->is_regular_file(ec)) continue;
            count++;
            std::string rel = fs::relative(it->path(), root, ec).generic_string();
            std::string kind = project::assetKind(rel);
            if (kind == "model" || kind == "image" || kind == "sound") add(rel, kind, assets::dirOf(rel), false);
        }
    }
    for (auto& [n, c] : proj["scripts"].fields()) add(n, "script", "#Skrypty", false);
    for (auto& [n, p] : proj["prefabs"].fields()) add(n, "prefab", "#Prefaby", false);
    for (auto& [n, s] : proj["scenes"].fields()) add(n, "scene", "#Sceny", false);
    for (auto& [n, g] : proj["graphs"].fields()) add(n, "graph", "#Grafy", false);
    std::sort(assetList.begin(), assetList.end(), [](const AssetItem& a, const AssetItem& b) { return a.folder != b.folder ? a.folder < b.folder : a.name < b.name; });
}

Thumb& Editor::thumb(const AssetItem& a) {
    Thumb& t = thumbs[a.kind + ":" + a.name];
    static int madeThisFrame = 0;
    static int frameNo = -1;
    if (ImGui::GetFrameCount() != frameNo) { frameNo = ImGui::GetFrameCount(); madeThisFrame = 0; }
    if (!t.tried && madeThisFrame < 2 && (a.kind == "image" || a.kind == "model" || a.kind == "prefab")) {
        t.tried = true;
        madeThisFrame++;
        makeThumb(a.name, a.kind, t);
    }
    return t;
}

void Editor::makeThumb(const std::string& name, const std::string& kind, Thumb& t) {
    if (kind == "image") {
        std::vector<uint8_t> b;
        bool ok = false;
        const Json& a = proj["assets"][name];
        if (a["data"].isStr()) { std::string raw = assets::base64Decode(a["data"].str()); b.assign(raw.begin(), raw.end()); ok = true; }
        else if (auto rd = reader()) ok = rd(name, b);
        TextureData td;
        std::string err;
        if (!ok || !assets::decodeImage(b, td, err)) return;
        // pomniejszenie do 128 px
        int W = td.w, H = td.h;
        while (W > 128 || H > 128) { W = std::max(1, W / 2); H = std::max(1, H / 2); }
        std::vector<uint8_t> px((size_t)W * H * 4);
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) std::memcpy(&px[((size_t)y * W + x) * 4], &td.rgba[((size_t)(y * td.h / H) * td.w + x * td.w / W) * 4], 4);
        glGenTextures(1, &t.tex);
        glBindTexture(GL_TEXTURE_2D, t.tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, W, H, 0, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, td.w <= 64 ? GL_NEAREST : GL_LINEAR);
        t.w = W; t.h = H;
        return;
    }
    // model / prefab: mała scena z obiektem i kamerą dopasowaną do jego granic
    Json tp = project::create("miniatura");
    tp.set("assets", proj["assets"]);
    tp.set("prefabs", proj["prefabs"]);
    Json& env = tp.ref("scenes").ref("main").ref("environment");
    env.set("sky_top", "#3a3f48"); env.set("sky_bottom", "#5a606b"); env.set("ambient", "#9aa6b8"); env.set("sun_disc", false);
    Json fog = Json::array(); fog.push("#5a606b"); fog.push(400.0); fog.push(500.0); env.set("fog", fog);
    Json ents = Json::array();
    if (kind == "model") { Json e = Json::object(); e.set("id", 1); e.set("model", name); e.set("color", "#ffffff"); ents.push(e); }
    else for (auto& e : proj["prefabs"][name]["entities"].items()) ents.push(e);
    tp.ref("scenes").ref("main").set("entities", ents);
    Engine te;
    te.setAssetReader(reader());
    te.loadProject(tp, true);
    Input none;
    te.frame(0, 128, 128, none);
    V3 mn(1e9f, 1e9f, 1e9f), mx(-1e9f, -1e9f, -1e9f);
    for (auto& e : ents.items()) {
        int id = (int)e["id"].num();
        V3 a = te.entityBoundsMin(id), b = te.entityBoundsMax(id);
        mn = {std::min(mn.x, a.x), std::min(mn.y, a.y), std::min(mn.z, a.z)};
        mx = {std::max(mx.x, b.x), std::max(mx.y, b.y), std::max(mx.z, b.z)};
    }
    if (mn.x > mx.x) return;
    V3 c = (mn + mx) * 0.5f;
    float r = std::max(0.01f, (mx - mn).len() * 0.5f);
    float dist = r / std::tan(17.5f * 0.0174533f);
    te.setEditorCamera(c + V3(0.6f, 0.45f, 0.75f).norm() * dist, c, 35);
    te.setEditorOverlay(false);
    te.frame(0, 128, 128, none);
    FrameData fd = te.frameData();
    fd.shadowSize = r * 2;
    fd.shadowCenter = c;
    if (!ensureTarget(thumbRT, 128, 128)) return;
    GLint prev = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &prev);
    glBindFramebuffer(GL_FRAMEBUFFER, thumbRT.fbo);
    std::vector<unsigned char> px(128 * 128 * 4);
    {
        Renderer r2;   // osobny renderer: inne indeksy siatek i tekstur niż w scenie
        bool ok = r2.init().empty();   // init() zostawia przypięty ekran – cel ustawiamy dopiero potem
        glBindFramebuffer(GL_FRAMEBUFFER, thumbRT.fbo);
        if (ok) r2.draw(fd, te.meshes(), te.textures());
        glBindFramebuffer(GL_FRAMEBUFFER, thumbRT.fbo);
        glReadPixels(0, 0, 128, 128, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
    }
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prev);
    glGenTextures(1, &t.tex);
    glBindTexture(GL_TEXTURE_2D, t.tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 128, 128, 0, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    t.w = t.h = 128;
}

void Editor::importFile(const std::string& file, bool embed) {
    if (file.empty()) return;
    std::string err;
    std::string name = project::importAsset(proj, path, file, embed, err);
    if (name.empty()) { status("Import: " + err); return; }
    snapshot();
    assetScanAt = -10;
    thumbs.erase("model:" + name);
    thumbs.erase("image:" + name);
    rebuild();
    status("Zaimportowano " + name + (embed ? " (osadzony w projekcie)" : "") + " – przeciągnij go z Projektu na scenę");
}

void Editor::projectPanel() {
    if (!ImGui::Begin("Projekt")) { ImGui::End(); return; }
    scanAssets();
    // pasek: import, szukanie, rozmiar kafelków
    if (ImGui::Button("Importuj…")) {
        std::string p = openFileDialog("Zasoby|*.glb;*.gltf;*.obj;*.png;*.jpg;*.jpeg;*.tga;*.bmp;*.wav;*.mp3;*.ogg;*.flac;*.vx|Wszystkie|*.*", false);
        if (!p.empty()) dropFiles({p}); else showImport = true;
    }
    if (ImGui::IsItemHovered()) ImGui::SetTooltip("Albo przeciągnij pliki z Eksploratora na okno edytora");
    ImGui::SameLine();
    if (ImGui::Button("+ Skrypt")) ImGui::OpenPopup("nowy_skrypt");
    ImGui::SameLine();
    if (ImGui::Button("+ Graf")) {
        std::string n = "graf" + std::to_string(proj["graphs"].size() + 1);
        Json g = Json::object();
        g.set("nodes", Json::array());
        g.set("links", Json::array());
        proj.ref("graphs").set(n, g);
        graphFile = n;
        snapshot();
        assetScanAt = -10;
        ImGui::SetWindowFocus("Grafy");
    }
    ImGui::SameLine();
    ImGui::SetNextItemWidth(std::max(80.0f, ImGui::GetContentRegionAvail().x - 140));
    ImGui::InputTextWithHint("##szukaj", "Szukaj zasobów…", &assetFilter);
    ImGui::SameLine();
    ImGui::SetNextItemWidth(-1);
    ImGui::SliderFloat("##rozmiar", &tileSize, 56, 140, "");
    if (ImGui::BeginPopup("nowy_skrypt")) {
        static std::string nn = "gracz.vx";
        ImGui::InputText("Plik", &nn);
        if (ImGui::Button("Utwórz") && !nn.empty()) {
            if (assets::ext(nn) != "vx") nn += ".vx";
            std::string cls = fs::path(nn).stem().string();
            if (!cls.empty()) cls[0] = (char)std::toupper((unsigned char)cls[0]);
            proj.ref("scripts").set(nn, "class " + cls + "(Behaviour):\n    def start(self):\n        pass\n\n    def update(self, dt):\n        e = self.entity\n");
            openScript(nn);
            snapshot();
            assetScanAt = -10;
            ImGui::SetWindowFocus("Skrypty");
            ImGui::CloseCurrentPopup();
        }
        ImGui::EndPopup();
    }
    // foldery (lewa kolumna)
    std::set<std::string> folders;
    for (auto& a : assetList) {
        std::string f = a.folder;
        if (!f.empty() && f[0] != '#') { std::string acc; size_t i = 0; while ((i = f.find('/', i)) != std::string::npos) { folders.insert(f.substr(0, i + 1)); i++; } }
        else folders.insert(f);
    }
    ImGui::BeginChild("foldery", ImVec2(170, 0), ImGuiChildFlags_ResizeX | ImGuiChildFlags_Borders);
    auto folderRow = [&](const std::string& id, const std::string& label, const char* icon) {
        ImVec2 p = ImGui::GetCursorScreenPos();
        if (ImGui::Selectable(("      " + label + "##f" + id).c_str(), assetFolder == id)) assetFolder = id;
        icons::draw(icon, p.x, p.y, 18, IM_COL32(220, 190, 110, 255));
    };
    folderRow("", "Wszystko", "folder");
    for (auto& f : folders) if (!f.empty() && f[0] != '#') folderRow(f, f.substr(0, f.size() - 1), "folder");
    ImGui::Separator();
    folderRow("#Skrypty", "Skrypty", "script");
    folderRow("#Grafy", "Grafy", "graph");
    folderRow("#Prefaby", "Prefaby", "prefab");
    folderRow("#Sceny", "Sceny", "scene");
    ImGui::EndChild();
    ImGui::SameLine();
    // kafelki
    ImGui::BeginChild("kafelki", ImVec2(0, 0), ImGuiChildFlags_None);
    float avail = ImGui::GetContentRegionAvail().x;
    int cols = std::max(1, (int)(avail / (tileSize + 12)));
    int col = 0;
    std::string lowFilter = assetFilter;
    for (auto& c : lowFilter) c = (char)std::tolower((unsigned char)c);
    int shown = 0;
    for (auto& a : assetList) {
        if (!assetFolder.empty()) {
            if (assetFolder[0] == '#') { if (a.folder != assetFolder) continue; }
            else if (a.folder.compare(0, assetFolder.size(), assetFolder) != 0) continue;
        }
        if (!lowFilter.empty()) { std::string n = a.name; for (auto& c : n) c = (char)std::tolower((unsigned char)c); if (n.find(lowFilter) == std::string::npos) continue; }
        shown++;
        ImGui::PushID((a.kind + a.name).c_str());
        if (col) ImGui::SameLine(0, 12);
        ImGui::BeginGroup();
        ImVec2 p = ImGui::GetCursorScreenPos();
        bool click = ImGui::InvisibleButton("t", ImVec2(tileSize, tileSize + 34));
        bool hov = ImGui::IsItemHovered();
        ImDrawList* dl = ImGui::GetWindowDrawList();
        dl->AddRectFilled(p, ImVec2(p.x + tileSize, p.y + tileSize), hov ? IM_COL32(60, 64, 72, 255) : IM_COL32(38, 40, 45, 255), 5);
        Thumb& t = thumb(a);
        if (t.tex) {
            float k = std::min((tileSize - 8) / t.w, (tileSize - 8) / t.h);
            float w = t.w * k, h = t.h * k;
            ImVec2 a0(p.x + (tileSize - w) * 0.5f, p.y + (tileSize - h) * 0.5f);
            dl->AddImage((ImTextureID)(intptr_t)t.tex, a0, ImVec2(a0.x + w, a0.y + h), a.kind == "image" ? ImVec2(0, 0) : ImVec2(0, 1), a.kind == "image" ? ImVec2(1, 1) : ImVec2(1, 0));
        } else {
            const char* ic = a.kind == "script" ? "script" : a.kind == "sound" ? "sound" : a.kind == "scene" ? "scene" : a.kind == "graph" ? "graph"
                           : a.kind == "prefab" ? "prefab" : a.kind == "model" ? "model" : a.kind == "image" ? "image" : "folder";
            ImU32 c = a.kind == "script" ? IM_COL32(120, 200, 140, 255) : a.kind == "sound" ? IM_COL32(230, 160, 90, 255) : a.kind == "prefab" ? IM_COL32(110, 170, 255, 255)
                    : a.kind == "graph" ? IM_COL32(200, 140, 255, 255) : IM_COL32(190, 196, 206, 255);
            icons::draw(ic, p.x + tileSize * 0.22f, p.y + tileSize * 0.22f, tileSize * 0.56f, c);
        }
        // pasek rodzaju pod miniaturą
        ImU32 kc = a.kind == "model" ? IM_COL32(90, 160, 240, 255) : a.kind == "image" ? IM_COL32(220, 120, 200, 255) : a.kind == "sound" ? IM_COL32(230, 160, 90, 255)
                 : a.kind == "script" ? IM_COL32(110, 200, 130, 255) : a.kind == "prefab" ? IM_COL32(110, 170, 255, 255) : IM_COL32(150, 150, 160, 255);
        dl->AddRectFilled(ImVec2(p.x, p.y + tileSize - 3), ImVec2(p.x + tileSize, p.y + tileSize), kc);
        if (a.embedded) dl->AddText(ImVec2(p.x + 4, p.y + 2), IM_COL32(255, 255, 255, 160), "w pliku");
        std::string fn = a.name.substr(a.name.find_last_of('/') + 1);
        ImVec2 ts = ImGui::CalcTextSize(fn.c_str());
        if (ts.x > tileSize) { while (fn.size() > 3 && ImGui::CalcTextSize((fn + "…").c_str()).x > tileSize) fn.pop_back(); fn += "…"; ts = ImGui::CalcTextSize(fn.c_str()); }
        dl->AddText(ImVec2(p.x + (tileSize - ts.x) * 0.5f, p.y + tileSize + 4), IM_COL32(220, 222, 228, 255), fn.c_str());
        if (hov) ImGui::SetTooltip("%s\n%s%s", a.name.c_str(), a.kind == "model" ? "Przeciągnij na scenę" : a.kind == "image" ? "Przeciągnij na obiekt (tekstura)"
                                                                         : a.kind == "sound" ? "Przeciągnij na obiekt (dźwięk 3D)" : a.kind == "script" ? "Dwuklik – edytuj, przeciągnij na obiekt – zachowanie"
                                                                         : a.kind == "prefab" ? "Przeciągnij na scenę – kopia prefabu" : a.kind == "scene" ? "Dwuklik – otwórz scenę" : "Dwuklik – otwórz",
                                    a.embedded ? "\n(osadzony w pliku projektu)" : "");
        if (ImGui::BeginDragDropSource()) {
            std::string payload = a.kind + "|" + a.name;
            ImGui::SetDragDropPayload("VX_ASSET", payload.data(), payload.size());
            if (t.tex) ImGui::Image((ImTextureID)(intptr_t)t.tex, ImVec2(48, 48), a.kind == "image" ? ImVec2(0, 0) : ImVec2(0, 1), a.kind == "image" ? ImVec2(1, 1) : ImVec2(1, 0));
            ImGui::TextUnformatted(a.name.c_str());
            ImGui::EndDragDropSource();
        }
        if (hov && ImGui::IsMouseDoubleClicked(ImGuiMouseButton_Left)) {
            if (a.kind == "script") { openScript(a.name); ImGui::SetWindowFocus("Skrypty"); }
            else if (a.kind == "scene") switchScene(a.name);
            else if (a.kind == "graph") { graphFile = a.name; ImGui::SetWindowFocus("Grafy"); }
            else if (a.kind == "model" || a.kind == "prefab") dropAssetOnScene(a.name, a.kind, pivot(), 0);
            else if (a.kind == "image" && selected) dropAssetOnScene(a.name, "image", V3(), selected);
            else if (a.kind == "sound" && play) {}
        }
        (void)click;
        if (ImGui::BeginPopupContextItem("ctx")) {
            if (a.kind == "script") {
                if (ImGui::MenuItem("Edytuj")) { openScript(a.name); ImGui::SetWindowFocus("Skrypty"); }
                if (ImGui::MenuItem("Usuń skrypt", nullptr, false, a.name != "main.vx")) { proj.ref("scripts").remove(a.name); snapshot(); assetScanAt = -10; if (codeFile == a.name) openScript("main.vx"); }
            } else if (a.kind == "prefab") {
                if (ImGui::MenuItem("Wstaw na scenę")) dropAssetOnScene(a.name, "prefab", pivot(), 0);
                if (ImGui::MenuItem("Usuń prefab")) { proj.ref("prefabs").remove(a.name); snapshot(); assetScanAt = -10; }
            } else if (a.kind == "scene") {
                if (ImGui::MenuItem("Otwórz")) switchScene(a.name);
                if (ImGui::MenuItem("Ustaw jako startową")) { proj.ref("settings").set("start_scene", a.name); snapshot(); }
            } else if (a.kind == "graph") {
                if (ImGui::MenuItem("Otwórz")) { graphFile = a.name; ImGui::SetWindowFocus("Grafy"); }
                if (ImGui::MenuItem("Usuń graf")) { proj.ref("graphs").remove(a.name); snapshot(); assetScanAt = -10; }
            } else {
                if (a.kind == "model" && ImGui::MenuItem("Dodaj na scenę")) dropAssetOnScene(a.name, "model", pivot(), 0);
                if (a.kind == "image" && ImGui::MenuItem("Ustaw jako teksturę zaznaczonego", nullptr, false, selected != 0)) dropAssetOnScene(a.name, "image", V3(), selected);
                if (a.kind == "sound" && ImGui::MenuItem("Odsłuchaj")) {
                    std::vector<uint8_t> b;
                    const Json& aj = proj["assets"][a.name];
                    bool ok = false;
                    if (aj["data"].isStr()) { std::string raw = assets::base64Decode(aj["data"].str()); b.assign(raw.begin(), raw.end()); ok = true; }
                    else if (auto rd = reader()) ok = rd(a.name, b);
                    if (ok) {
                        static audio::Mixer preview;
                        static audio::Device dev;
                        static bool opened = false;
                        if (!opened) opened = dev.open(&preview);
                        preview.stopAll();
                        preview.play(std::make_shared<std::vector<uint8_t>>(b), 1, 0, 1, false, false);
                    }
                }
                if (!a.embedded && ImGui::MenuItem("Osadź w pliku projektu")) {
                    std::vector<uint8_t> b;
                    if (auto rd = reader()) if (rd(a.name, b)) {
                        Json aj = Json::object();
                        aj.set("type", a.kind);
                        aj.set("data", assets::base64Encode(b.data(), b.size()));
                        proj.ref("assets").set(a.name, aj);
                        snapshot();
                        assetScanAt = -10;
                    }
                }
                if (proj["assets"].has(a.name) && ImGui::MenuItem("Usuń z listy zasobów projektu")) { proj.ref("assets").remove(a.name); snapshot(); assetScanAt = -10; }
            }
            ImGui::EndPopup();
        }
        ImGui::EndGroup();
        ImGui::PopID();
        if (++col >= cols) col = 0;
    }
    if (!shown) {
        ImGui::TextDisabled("Brak zasobów w tym folderze.");
        ImGui::TextDisabled("Przeciągnij pliki .glb .gltf .obj .png .jpg .wav .mp3 .ogg z Eksploratora na okno edytora.");
        if (path.empty()) ImGui::TextDisabled("Projekt nie jest zapisany – zasoby zostaną osadzone w pliku projektu.");
    }
    ImGui::EndChild();
    ImGui::End();
}

// ====================================================================== Skrypty

void Editor::openScript(const std::string& file, int line) {
    if (!proj["scripts"].has(file) && file != "main.vx") return;
    codeFile = file;
    code->SetText(proj["scripts"][file].str());
    codeError = vx::VM::check(proj["scripts"][file].str());
    codeErrorLine = -1;
    code->ClearMarkers();
    if (!codeError.empty()) {
        size_t p = codeError.find("Linia ");
        if (p != std::string::npos) codeErrorLine = std::atoi(codeError.c_str() + p + 6);
        if (codeErrorLine > 0) code->AddMarker((size_t)codeErrorLine - 1, IM_COL32(200, 40, 40, 255), IM_COL32(160, 30, 30, 90), codeError, codeError);
    }
    if (line > 0) { code->SetCursor(TextEditor::DocPos((size_t)line - 1, 0)); code->ScrollToLine((size_t)line - 1); }
    codeFocus = true;
}

void Editor::scriptPanel() {
    if (!ImGui::Begin("Skrypty")) { ImGui::End(); return; }
    Json& scr = proj.ref("scripts");
    if (!scr.isObj()) scr = Json::object();
    // pliki jako zakładki
    if (ImGui::BeginTabBar("pliki", ImGuiTabBarFlags_FittingPolicyScroll)) {
        for (auto& [name, c] : scr.fields()) {
            ImGuiTabItemFlags fl = 0;
            if (codeFocus && name == codeFile) fl |= ImGuiTabItemFlags_SetSelected;
            if (ImGui::BeginTabItem(name.c_str(), nullptr, fl)) {
                if (name != codeFile && !codeFocus) openScript(name);
                ImGui::EndTabItem();
            }
        }
        if (ImGui::TabItemButton("+", ImGuiTabItemFlags_Trailing)) ImGui::OpenPopup("nowy_plik");
        ImGui::EndTabBar();
    }
    codeFocus = false;
    if (ImGui::BeginPopup("nowy_plik")) {
        static std::string nn = "zachowanie.vx";
        ImGui::InputText("Plik", &nn);
        if (ImGui::Button("Utwórz") && !nn.empty()) {
            if (assets::ext(nn) != "vx") nn += ".vx";
            std::string cls = fs::path(nn).stem().string();
            if (!cls.empty()) cls[0] = (char)std::toupper((unsigned char)cls[0]);
            scr.set(nn, "class " + cls + "(Behaviour):\n    def start(self):\n        pass\n\n    def update(self, dt):\n        e = self.entity\n");
            openScript(nn);
            snapshot();
            assetScanAt = -10;
            ImGui::CloseCurrentPopup();
        }
        ImGui::EndPopup();
    }
    // pasek stanu kodu
    if (codeError.empty()) ImGui::TextColored(ImVec4(0.45f, 0.85f, 0.45f, 1), "Składnia OK");
    else {
        ImGui::TextColored(ImVec4(1, 0.45f, 0.4f, 1), "%s", codeError.c_str());
        if (codeErrorLine > 0) { ImGui::SameLine(); if (ImGui::SmallButton("Pokaż")) { code->SetCursor(TextEditor::DocPos((size_t)codeErrorLine - 1, 0)); code->ScrollToLine((size_t)codeErrorLine - 1); } }
    }
    ImGui::SameLine(ImGui::GetContentRegionAvail().x - 220 + ImGui::GetCursorPosX());
    ImGui::TextDisabled("Ctrl+Spacja – podpowiedzi, Ctrl+F – szukaj");
    // edytor
    size_t before = code->GetUndoIndex();
    ImGuiIO& cio = ImGui::GetIO();
    ImFont* mono = cio.Fonts->Fonts.Size > 1 ? cio.Fonts->Fonts[1] : nullptr;
    if (mono) ImGui::PushFont(mono, 15.0f);
    code->Render("kod");
    if (mono) ImGui::PopFont();
    if (code->GetUndoIndex() != before) {
        std::string t = code->GetText();
        scr.set(codeFile, t);
        codeError = vx::VM::check(t);
        code->ClearMarkers();
        codeErrorLine = -1;
        if (!codeError.empty()) {
            size_t p = codeError.find("Linia ");
            if (p != std::string::npos) codeErrorLine = std::atoi(codeError.c_str() + p + 6);
            if (codeErrorLine > 0) code->AddMarker((size_t)codeErrorLine - 1, IM_COL32(200, 40, 40, 255), IM_COL32(160, 30, 30, 90), codeError, codeError);
        }
        dirty = true;
        setTitle();
        static double lastSnap = 0;
        if (ImGui::GetTime() - lastSnap > 1.5) { snapshot(); lastSnap = ImGui::GetTime(); }
        undoBase = proj.dump();
    }
    ImGui::End();
}

// ====================================================================== Konsola

void Editor::consolePanel() {
    if (!ImGui::Begin("Konsola")) { ImGui::End(); return; }
    static bool onlyErrors = false;
    if (ImGui::SmallButton("Wyczyść")) console.clear();
    ImGui::SameLine();
    ImGui::Checkbox("Tylko błędy", &onlyErrors);
    ImGui::Separator();
    ImGui::BeginChild("log");
    auto line = [&](const std::string& l, bool game) {
        bool err = l.find("Błąd") != std::string::npos || l.find("błąd") != std::string::npos || l.find("Linia ") != std::string::npos || l.rfind("Brak ", 0) == 0;
        if (onlyErrors && !err) return;
        if (err) ImGui::PushStyleColor(ImGuiCol_Text, ImVec4(1, 0.5f, 0.45f, 1));
        else if (game) ImGui::PushStyleColor(ImGuiCol_Text, ImVec4(0.75f, 0.88f, 1, 1));
        ImGui::TextWrapped("%s%s", game ? "[gra] " : "", l.c_str());
        if (err || game) ImGui::PopStyleColor();
        if (err && ImGui::IsItemClicked()) {
            size_t p = l.find("Linia ");
            int ln = p != std::string::npos ? std::atoi(l.c_str() + p + 6) : -1;
            for (auto& [f, c] : proj["scripts"].fields()) if (l.find(f) != std::string::npos) { openScript(f, ln); ImGui::SetWindowFocus("Skrypty"); return; }
            if (ln > 0) { openScript(codeFile, ln); ImGui::SetWindowFocus("Skrypty"); }
        }
    };
    for (auto& l : console) line(l, false);
    if (play) {
        for (auto& l : play->log()) line(l, true);
        if (!play->error().empty()) line("Błąd: " + play->error(), true);
    }
    if (ImGui::GetScrollY() >= ImGui::GetScrollMaxY() - 20) ImGui::SetScrollHereY(1.0f);
    ImGui::EndChild();
    ImGui::End();
}

// ====================================================================== Animacja

void Editor::animationPanel() {
    if (!ImGui::Begin("Animacja")) { ImGui::End(); return; }
    Json* e = selEntity();
    const ModelAsset* m = e && !(*e)["model"].str().empty() ? edit->model(edit->modelIndex((*e)["model"].str())) : nullptr;
    if (!m || m->clips.empty()) {
        ImGui::TextDisabled("Zaznacz obiekt z modelem 3D, który ma animacje (np. modele/lis.glb).");
        ImGui::TextDisabled("W skrypcie: e.play(\"Run\", fade=0.3), e.stop_anim(), e.animations(), e.bone(\"Head\").");
        ImGui::End();
        return;
    }
    if (animClip.empty()) { animClip = (*e)["animation"].str(m->clips[0].name); animT = 0; animPlaying = true; edit->animPreview(selected, animClip, 0, 1); }
    const AnimClip* clip = nullptr;
    for (auto& c : m->clips) if (c.name == animClip) clip = &c;
    if (!clip) { animClip.clear(); ImGui::End(); return; }
    // lista klipów
    ImGui::BeginChild("klipy", ImVec2(200, 0), ImGuiChildFlags_ResizeX | ImGuiChildFlags_Borders);
    for (auto& c : m->clips) {
        char b[160];
        snprintf(b, sizeof b, "%s  (%.2f s)", c.name.c_str(), c.duration);
        if (ImGui::Selectable(b, c.name == animClip)) { animClip = c.name; animT = 0; edit->animPreview(selected, animClip, 0, animPlaying ? 1.0f : 0.0f); }
    }
    ImGui::EndChild();
    ImGui::SameLine();
    ImGui::BeginGroup();
    if (icons::button("animplay", animPlaying ? "pause" : "play", animPlaying, animPlaying ? "Pauza" : "Odtwarzaj", 26)) {
        animPlaying = !animPlaying;
        edit->animPreview(selected, animClip, edit->animTime(selected), animPlaying ? 1.0f : 0.0f);
    }
    ImGui::SameLine();
    if (animPlaying) animT = edit->animTime(selected);
    ImGui::SetNextItemWidth(-1);
    ImGui::SetCursorPosY(ImGui::GetCursorPosY() + 3);
    if (ImGui::SliderFloat("##czas", &animT, 0, std::max(0.01f, clip->duration), "%.2f s")) {
        animPlaying = false;
        edit->animPreview(selected, animClip, animT, 0);
    }
    // oś czasu z klatkami kluczowymi
    ImVec2 p = ImGui::GetCursorScreenPos();
    float W = ImGui::GetContentRegionAvail().x, H = 54;
    ImDrawList* dl = ImGui::GetWindowDrawList();
    dl->AddRectFilled(p, ImVec2(p.x + W, p.y + H), IM_COL32(26, 27, 30, 255), 4);
    std::set<int> keys;
    for (auto& ch : clip->ch) for (float t : ch.times) keys.insert((int)(t / std::max(0.001f, clip->duration) * W));
    for (int k : keys) dl->AddLine(ImVec2(p.x + k, p.y + 30), ImVec2(p.x + k, p.y + H - 6), IM_COL32(110, 170, 255, 120));
    for (int s = 0; s <= (int)clip->duration * 4; s++) {
        float x = p.x + s * 0.25f / std::max(0.001f, clip->duration) * W;
        dl->AddLine(ImVec2(x, p.y), ImVec2(x, p.y + (s % 4 ? 8 : 16)), IM_COL32(150, 150, 160, 200));
        if (s % 4 == 0) { char b[16]; snprintf(b, sizeof b, "%ds", s / 4); dl->AddText(ImVec2(x + 3, p.y + 2), IM_COL32(170, 170, 180, 255), b); }
    }
    float cx = p.x + animT / std::max(0.001f, clip->duration) * W;
    dl->AddLine(ImVec2(cx, p.y), ImVec2(cx, p.y + H), IM_COL32(255, 200, 60, 255), 2);
    ImGui::InvisibleButton("os", ImVec2(W, H));
    if (ImGui::IsItemActive()) {
        animT = std::max(0.0f, std::min(clip->duration, (ImGui::GetIO().MousePos.x - p.x) / W * clip->duration));
        animPlaying = false;
        edit->animPreview(selected, animClip, animT, 0);
    }
    ImGui::TextDisabled("%zu ścieżek · %zu kluczy", clip->ch.size(), keys.size());
    bool isStart = (*e)["animation"].str() == animClip;
    if (ImGui::Checkbox("Odtwarzaj ten klip na starcie gry", &isStart)) {
        if (isStart) e->set("animation", animClip); else e->remove("animation");
        snapshot();
    }
    ImGui::TextDisabled("W skrypcie: self.entity.play(\"%s\", fade=0.25)", animClip.c_str());
    ImGui::EndGroup();
    ImGui::End();
}

}  // namespace vxe
