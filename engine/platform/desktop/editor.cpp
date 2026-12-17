// Edytor VX Engine – rdzeń: okno główne, menu, pasek narzędzi, hierarchia, okna dialogowe, pasek stanu,
// cofanie/ponawianie, Play/Pauza/Krok, sceny, prefaby, ikony wektorowe.
#include "editor.h"

#define GLFW_INCLUDE_NONE
#include <GLFW/glfw3.h>
#include <imgui.h>
#include <imgui_internal.h>
#include <misc/cpp/imgui_stdlib.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>

#include "../../src/core/png.h"
#include "../../src/app/visual.h"
#include "TextEditor.h"

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <commdlg.h>
#endif

namespace fs = std::filesystem;

namespace vxe {

// ====================================================================== okna plików systemu

std::string openFileDialog(const char* filter, bool save, const std::string& def) {
#ifdef _WIN32
    wchar_t buf[2048] = {0};
    if (!def.empty()) {
        int n = MultiByteToWideChar(CP_UTF8, 0, def.c_str(), -1, buf, 2047);
        if (n <= 0) buf[0] = 0;
    }
    // filtr: "Opis|*.a;*.b|Opis2|*.c" → podwójnie zakończony ciąg
    std::wstring wf;
    {
        int n = MultiByteToWideChar(CP_UTF8, 0, filter, -1, nullptr, 0);
        std::wstring tmp(n, 0);
        MultiByteToWideChar(CP_UTF8, 0, filter, -1, tmp.data(), n);
        for (wchar_t c : tmp) wf += c == L'|' ? L'\0' : c;
        wf += L'\0';
    }
    OPENFILENAMEW ofn{};
    ofn.lStructSize = sizeof ofn;
    ofn.hwndOwner = GetActiveWindow();
    ofn.lpstrFilter = wf.c_str();
    ofn.lpstrFile = buf;
    ofn.nMaxFile = 2048;
    ofn.Flags = OFN_NOCHANGEDIR | (save ? OFN_OVERWRITEPROMPT : OFN_FILEMUSTEXIST);
    BOOL ok = save ? GetSaveFileNameW(&ofn) : GetOpenFileNameW(&ofn);
    if (!ok) return "";
    int n = WideCharToMultiByte(CP_UTF8, 0, buf, -1, nullptr, 0, nullptr, nullptr);
    std::string out(n > 0 ? n - 1 : 0, 0);
    WideCharToMultiByte(CP_UTF8, 0, buf, -1, out.data(), n, nullptr, nullptr);
    return out;
#else
    (void)filter; (void)save; (void)def;
    return "";
#endif
}

// ====================================================================== ikony wektorowe

namespace icons {

void draw(const char* k, float x, float y, float s, unsigned col) {
    ImDrawList* d = ImGui::GetWindowDrawList();
    std::string n = k;
    float cx = x + s * 0.5f, cy = y + s * 0.5f, r = s * 0.36f;
    ImU32 c = col;
    if (n == "play") d->AddTriangleFilled(ImVec2(x + s * 0.3f, y + s * 0.2f), ImVec2(x + s * 0.3f, y + s * 0.8f), ImVec2(x + s * 0.8f, cy), c);
    else if (n == "pause") { d->AddRectFilled(ImVec2(x + s * 0.28f, y + s * 0.22f), ImVec2(x + s * 0.43f, y + s * 0.78f), c); d->AddRectFilled(ImVec2(x + s * 0.57f, y + s * 0.22f), ImVec2(x + s * 0.72f, y + s * 0.78f), c); }
    else if (n == "step") { d->AddTriangleFilled(ImVec2(x + s * 0.22f, y + s * 0.22f), ImVec2(x + s * 0.22f, y + s * 0.78f), ImVec2(x + s * 0.62f, cy), c); d->AddRectFilled(ImVec2(x + s * 0.64f, y + s * 0.22f), ImVec2(x + s * 0.76f, y + s * 0.78f), c); }
    else if (n == "stop") d->AddRectFilled(ImVec2(x + s * 0.26f, y + s * 0.26f), ImVec2(x + s * 0.74f, y + s * 0.74f), c, 2);
    else if (n == "hand") {
        for (int i = 0; i < 4; i++) d->AddRectFilled(ImVec2(x + s * (0.25f + i * 0.13f), y + s * (i == 0 ? 0.35f : 0.18f)), ImVec2(x + s * (0.34f + i * 0.13f), y + s * 0.6f), c, 2);
        d->AddRectFilled(ImVec2(x + s * 0.25f, y + s * 0.5f), ImVec2(x + s * 0.73f, y + s * 0.82f), c, 4);
    } else if (n == "move") {
        float a = s * 0.38f, h = s * 0.12f;
        d->AddLine(ImVec2(cx - a, cy), ImVec2(cx + a, cy), c, 2); d->AddLine(ImVec2(cx, cy - a), ImVec2(cx, cy + a), c, 2);
        d->AddTriangleFilled(ImVec2(cx + a + 2, cy), ImVec2(cx + a - h, cy - h), ImVec2(cx + a - h, cy + h), c);
        d->AddTriangleFilled(ImVec2(cx - a - 2, cy), ImVec2(cx - a + h, cy - h), ImVec2(cx - a + h, cy + h), c);
        d->AddTriangleFilled(ImVec2(cx, cy - a - 2), ImVec2(cx - h, cy - a + h), ImVec2(cx + h, cy - a + h), c);
        d->AddTriangleFilled(ImVec2(cx, cy + a + 2), ImVec2(cx - h, cy + a - h), ImVec2(cx + h, cy + a - h), c);
    } else if (n == "rotate") {
        d->PathArcTo(ImVec2(cx, cy), r, 0.6f, 5.6f, 20); d->PathStroke(c, 0, 2.2f);
        ImVec2 e(cx + std::cos(0.6f) * r, cy + std::sin(0.6f) * r);
        d->AddTriangleFilled(ImVec2(e.x + 4, e.y - 1), ImVec2(e.x - 4, e.y - 1), ImVec2(e.x, e.y + 5), c);
    } else if (n == "scale") {
        d->AddRect(ImVec2(x + s * 0.2f, y + s * 0.42f), ImVec2(x + s * 0.58f, y + s * 0.8f), c, 0.0f, 0, 2.0f);
        d->AddLine(ImVec2(x + s * 0.45f, y + s * 0.55f), ImVec2(x + s * 0.8f, y + s * 0.2f), c, 2);
        d->AddTriangleFilled(ImVec2(x + s * 0.82f, y + s * 0.18f), ImVec2(x + s * 0.6f, y + s * 0.22f), ImVec2(x + s * 0.78f, y + s * 0.4f), c);
    } else if (n == "cube" || n == "shape") {
        ImVec2 p[6] = {{cx, cy - r}, {cx + r, cy - r * 0.5f}, {cx + r, cy + r * 0.5f}, {cx, cy + r}, {cx - r, cy + r * 0.5f}, {cx - r, cy - r * 0.5f}};
        d->AddPolyline(p, 6, c, ImDrawFlags_Closed, 1.6f);
        d->AddLine(ImVec2(cx, cy), p[0], c, 1.2f); d->AddLine(ImVec2(cx, cy), p[2], c, 1.2f); d->AddLine(ImVec2(cx, cy), p[4], c, 1.2f);
    } else if (n == "sphere") { d->AddCircle(ImVec2(cx, cy), r, c, 20, 1.6f); d->AddEllipse(ImVec2(cx, cy), ImVec2(r, r * 0.35f), c, 0, 20, 1.2f); }
    else if (n == "plane") { ImVec2 p[4] = {{x + s * 0.1f, y + s * 0.62f}, {x + s * 0.38f, y + s * 0.38f}, {x + s * 0.9f, y + s * 0.38f}, {x + s * 0.62f, y + s * 0.62f}}; d->AddPolyline(p, 4, c, ImDrawFlags_Closed, 1.6f); }
    else if (n == "light" || n == "spot") {
        d->AddCircleFilled(ImVec2(cx, cy - s * 0.05f), r * 0.55f, c);
        for (int i = 0; i < 8; i++) { float a = i * 0.785f; d->AddLine(ImVec2(cx + std::cos(a) * r * 0.8f, cy - s * 0.05f + std::sin(a) * r * 0.8f), ImVec2(cx + std::cos(a) * r * 1.15f, cy - s * 0.05f + std::sin(a) * r * 1.15f), c, 1.4f); }
    } else if (n == "model") {
        d->AddCircleFilled(ImVec2(cx, y + s * 0.26f), s * 0.11f, c);
        d->AddLine(ImVec2(cx, y + s * 0.36f), ImVec2(cx, y + s * 0.62f), c, 2);
        d->AddLine(ImVec2(cx - s * 0.2f, y + s * 0.44f), ImVec2(cx + s * 0.2f, y + s * 0.44f), c, 2);
        d->AddLine(ImVec2(cx, y + s * 0.62f), ImVec2(cx - s * 0.14f, y + s * 0.86f), c, 2);
        d->AddLine(ImVec2(cx, y + s * 0.62f), ImVec2(cx + s * 0.14f, y + s * 0.86f), c, 2);
    } else if (n == "folder") {
        d->AddRectFilled(ImVec2(x + s * 0.1f, y + s * 0.26f), ImVec2(x + s * 0.45f, y + s * 0.4f), c, 2);
        d->AddRectFilled(ImVec2(x + s * 0.1f, y + s * 0.34f), ImVec2(x + s * 0.9f, y + s * 0.8f), c, 3);
    } else if (n == "image") {
        d->AddRect(ImVec2(x + s * 0.14f, y + s * 0.2f), ImVec2(x + s * 0.86f, y + s * 0.8f), c, 2.0f, 0, 1.6f);
        d->AddTriangleFilled(ImVec2(x + s * 0.2f, y + s * 0.74f), ImVec2(x + s * 0.42f, y + s * 0.45f), ImVec2(x + s * 0.62f, y + s * 0.74f), c);
        d->AddCircleFilled(ImVec2(x + s * 0.66f, y + s * 0.36f), s * 0.07f, c);
    } else if (n == "sound") {
        d->AddRectFilled(ImVec2(x + s * 0.18f, y + s * 0.4f), ImVec2(x + s * 0.34f, y + s * 0.6f), c);
        d->AddTriangleFilled(ImVec2(x + s * 0.3f, cy), ImVec2(x + s * 0.52f, y + s * 0.2f), ImVec2(x + s * 0.52f, y + s * 0.8f), c);
        d->PathArcTo(ImVec2(x + s * 0.5f, cy), s * 0.2f, -0.8f, 0.8f, 8); d->PathStroke(c, 0, 1.6f);
        d->PathArcTo(ImVec2(x + s * 0.5f, cy), s * 0.32f, -0.8f, 0.8f, 8); d->PathStroke(c, 0, 1.6f);
    } else if (n == "script") {
        d->AddRect(ImVec2(x + s * 0.2f, y + s * 0.12f), ImVec2(x + s * 0.8f, y + s * 0.88f), c, 2.0f, 0, 1.6f);
        for (int i = 0; i < 4; i++) d->AddLine(ImVec2(x + s * (0.3f + (i % 2) * 0.08f), y + s * (0.3f + i * 0.13f)), ImVec2(x + s * 0.7f, y + s * (0.3f + i * 0.13f)), c, 1.4f);
    } else if (n == "prefab") {
        ImVec2 p[6] = {{cx, cy - r}, {cx + r, cy - r * 0.5f}, {cx + r, cy + r * 0.5f}, {cx, cy + r}, {cx - r, cy + r * 0.5f}, {cx - r, cy - r * 0.5f}};
        d->AddConvexPolyFilled(p, 6, c);
        d->AddLine(ImVec2(cx, cy), p[0], IM_COL32(20, 20, 20, 160), 1.2f); d->AddLine(ImVec2(cx, cy), p[2], IM_COL32(20, 20, 20, 160), 1.2f); d->AddLine(ImVec2(cx, cy), p[4], IM_COL32(20, 20, 20, 160), 1.2f);
    } else if (n == "scene") {
        d->AddRect(ImVec2(x + s * 0.12f, y + s * 0.18f), ImVec2(x + s * 0.88f, y + s * 0.82f), c, 3.0f, 0, 1.6f);
        d->AddTriangleFilled(ImVec2(x + s * 0.18f, y + s * 0.76f), ImVec2(x + s * 0.4f, y + s * 0.46f), ImVec2(x + s * 0.58f, y + s * 0.76f), c);
        d->AddTriangleFilled(ImVec2(x + s * 0.46f, y + s * 0.76f), ImVec2(x + s * 0.64f, y + s * 0.52f), ImVec2(x + s * 0.82f, y + s * 0.76f), c);
    } else if (n == "graph") {
        ImVec2 a(x + s * 0.24f, y + s * 0.3f), b(x + s * 0.76f, y + s * 0.5f), e(x + s * 0.3f, y + s * 0.74f);
        d->AddLine(a, b, c, 1.6f); d->AddLine(e, b, c, 1.6f);
        d->AddRectFilled(ImVec2(a.x - 5, a.y - 4), ImVec2(a.x + 5, a.y + 4), c, 2); d->AddRectFilled(ImVec2(b.x - 5, b.y - 4), ImVec2(b.x + 5, b.y + 4), c, 2);
        d->AddRectFilled(ImVec2(e.x - 5, e.y - 4), ImVec2(e.x + 5, e.y + 4), c, 2);
    } else if (n == "eye" || n == "eye_off") {
        d->AddEllipse(ImVec2(cx, cy), ImVec2(r, r * 0.55f), c, 0, 20, 1.5f);
        d->AddCircleFilled(ImVec2(cx, cy), r * 0.3f, c);
        if (n == "eye_off") d->AddLine(ImVec2(x + s * 0.15f, y + s * 0.85f), ImVec2(x + s * 0.85f, y + s * 0.15f), c, 1.8f);
    } else if (n == "magnet") {
        d->PathArcTo(ImVec2(cx, cy), r * 0.8f, 0, 3.14159f, 12); d->PathStroke(c, 0, s * 0.16f);
        d->AddLine(ImVec2(cx - r * 0.8f, cy), ImVec2(cx - r * 0.8f, cy - r * 0.7f), c, s * 0.16f);
        d->AddLine(ImVec2(cx + r * 0.8f, cy), ImVec2(cx + r * 0.8f, cy - r * 0.7f), c, s * 0.16f);
    } else if (n == "globe" || n == "local") {
        d->AddCircle(ImVec2(cx, cy), r, c, 20, 1.5f);
        if (n == "globe") { d->AddEllipse(ImVec2(cx, cy), ImVec2(r * 0.45f, r), c, 0, 16, 1.2f); d->AddLine(ImVec2(cx - r, cy), ImVec2(cx + r, cy), c, 1.2f); }
        else { d->AddLine(ImVec2(cx, cy), ImVec2(cx + r * 0.7f, cy - r * 0.7f), c, 1.6f); d->AddLine(ImVec2(cx, cy), ImVec2(cx, cy - r), c, 1.6f); d->AddLine(ImVec2(cx, cy), ImVec2(cx - r * 0.8f, cy + r * 0.4f), c, 1.6f); }
    } else if (n == "plus") { d->AddLine(ImVec2(cx - r, cy), ImVec2(cx + r, cy), c, 2); d->AddLine(ImVec2(cx, cy - r), ImVec2(cx, cy + r), c, 2); }
    else if (n == "grid") { for (int i = 0; i < 4; i++) { float t = 0.2f + i * 0.2f; d->AddLine(ImVec2(x + s * t, y + s * 0.2f), ImVec2(x + s * t, y + s * 0.8f), c, 1.2f); d->AddLine(ImVec2(x + s * 0.2f, y + s * t), ImVec2(x + s * 0.8f, y + s * t), c, 1.2f); } }
    else if (n == "empty") d->AddCircle(ImVec2(cx, cy), r * 0.5f, c, 12, 1.4f);
    else d->AddCircleFilled(ImVec2(cx, cy), r * 0.4f, c);
}

bool button(const char* id, const char* kind, bool active, const char* tip, float size) {
    ImVec2 p = ImGui::GetCursorScreenPos();
    bool pressed = ImGui::InvisibleButton(id, ImVec2(size, size));
    bool hov = ImGui::IsItemHovered();
    ImDrawList* d = ImGui::GetWindowDrawList();
    if (active) d->AddRectFilled(p, ImVec2(p.x + size, p.y + size), IM_COL32(0, 112, 224, 255), 4);
    else if (hov) d->AddRectFilled(p, ImVec2(p.x + size, p.y + size), IM_COL32(255, 255, 255, 28), 4);
    draw(kind, p.x + size * 0.12f, p.y + size * 0.12f, size * 0.76f, active ? IM_COL32(255, 255, 255, 255) : IM_COL32(210, 214, 220, 255));
    if (hov && tip && *tip) ImGui::SetTooltip("%s", tip);
    return pressed;
}

}  // namespace icons

// ====================================================================== rdzeń

namespace {

void applyTheme() {
    // Ciemny motyw w duchu Unreal Engine 5 / Unity: grafitowe panele, niebieski akcent, zaokrąglenia
    ImGuiStyle& st = ImGui::GetStyle();
    st.WindowPadding = ImVec2(8, 7);
    st.FramePadding = ImVec2(7, 4);
    st.ItemSpacing = ImVec2(7, 5);
    st.ItemInnerSpacing = ImVec2(5, 4);
    st.IndentSpacing = 16;
    st.ScrollbarSize = 13;
    st.GrabMinSize = 9;
    st.WindowRounding = 4; st.ChildRounding = 4; st.FrameRounding = 3; st.PopupRounding = 4;
    st.ScrollbarRounding = 6; st.GrabRounding = 3; st.TabRounding = 4;
    st.WindowBorderSize = 1; st.FrameBorderSize = 0; st.TabBorderSize = 0;
    st.WindowMenuButtonPosition = ImGuiDir_None;
    st.DockingSeparatorSize = 3;
    ImVec4* c = st.Colors;
    auto g = [](float v, float a = 1) { return ImVec4(v, v, v * 1.04f, a); };
    ImVec4 accent(0.0f, 0.44f, 0.88f, 1), accentHi(0.12f, 0.55f, 0.98f, 1);
    c[ImGuiCol_Text] = ImVec4(0.88f, 0.89f, 0.91f, 1);
    c[ImGuiCol_TextDisabled] = ImVec4(0.50f, 0.52f, 0.55f, 1);
    c[ImGuiCol_WindowBg] = g(0.118f);
    c[ImGuiCol_ChildBg] = g(0.118f, 0);
    c[ImGuiCol_PopupBg] = g(0.095f, 0.98f);
    c[ImGuiCol_Border] = g(0.06f);
    c[ImGuiCol_BorderShadow] = ImVec4(0, 0, 0, 0);
    c[ImGuiCol_FrameBg] = g(0.065f);
    c[ImGuiCol_FrameBgHovered] = g(0.15f);
    c[ImGuiCol_FrameBgActive] = g(0.19f);
    c[ImGuiCol_TitleBg] = g(0.075f);
    c[ImGuiCol_TitleBgActive] = g(0.085f);
    c[ImGuiCol_TitleBgCollapsed] = g(0.075f);
    c[ImGuiCol_MenuBarBg] = g(0.085f);
    c[ImGuiCol_ScrollbarBg] = g(0.09f, 0.6f);
    c[ImGuiCol_ScrollbarGrab] = g(0.26f);
    c[ImGuiCol_ScrollbarGrabHovered] = g(0.33f);
    c[ImGuiCol_ScrollbarGrabActive] = g(0.40f);
    c[ImGuiCol_CheckMark] = accentHi;
    c[ImGuiCol_SliderGrab] = accent;
    c[ImGuiCol_SliderGrabActive] = accentHi;
    c[ImGuiCol_Button] = g(0.2f);
    c[ImGuiCol_ButtonHovered] = g(0.27f);
    c[ImGuiCol_ButtonActive] = accent;
    c[ImGuiCol_Header] = g(0.19f);
    c[ImGuiCol_HeaderHovered] = g(0.24f);
    c[ImGuiCol_HeaderActive] = accent;
    c[ImGuiCol_Separator] = g(0.06f);
    c[ImGuiCol_SeparatorHovered] = accent;
    c[ImGuiCol_SeparatorActive] = accentHi;
    c[ImGuiCol_ResizeGrip] = g(0.2f, 0.4f);
    c[ImGuiCol_ResizeGripHovered] = accent;
    c[ImGuiCol_ResizeGripActive] = accentHi;
    c[ImGuiCol_Tab] = g(0.085f);
    c[ImGuiCol_TabHovered] = g(0.2f);
    c[ImGuiCol_TabSelected] = g(0.118f);
    c[ImGuiCol_TabSelectedOverline] = accent;
    c[ImGuiCol_TabDimmed] = g(0.075f);
    c[ImGuiCol_TabDimmedSelected] = g(0.105f);
    c[ImGuiCol_TabDimmedSelectedOverline] = g(0.3f);
    c[ImGuiCol_DockingPreview] = ImVec4(accent.x, accent.y, accent.z, 0.6f);
    c[ImGuiCol_DockingEmptyBg] = g(0.06f);
    c[ImGuiCol_TableHeaderBg] = g(0.15f);
    c[ImGuiCol_TableBorderStrong] = g(0.06f);
    c[ImGuiCol_TableBorderLight] = g(0.09f);
    c[ImGuiCol_TableRowBgAlt] = g(1, 0.025f);
    c[ImGuiCol_TextSelectedBg] = ImVec4(accent.x, accent.y, accent.z, 0.45f);
    c[ImGuiCol_DragDropTarget] = ImVec4(1, 0.7f, 0.1f, 1);
    c[ImGuiCol_NavCursor] = accent;
    c[ImGuiCol_ModalWindowDimBg] = ImVec4(0, 0, 0, 0.55f);
}

const char* SHAPES[] = {"cube", "sphere", "plane", "cylinder", "cone", "pyramid", "disc", "torus", "capsule"};
const char* SHAPE_NAMES[] = {"Sześcian", "Kula", "Płaszczyzna", "Walec", "Stożek", "Ostrosłup", "Dysk", "Torus", "Kapsuła"};

}  // namespace

Editor::Editor(GLFWwindow* w, std::string p) : win(w), path(std::move(p)) {
    applyTheme();
    std::string err;
    if (!path.empty() && !project::load(path, proj, err)) { log("Błąd: " + err); path.clear(); }
    if (path.empty() && proj.isNull()) proj = project::create("Nowy projekt");
    sceneName = proj["settings"]["start_scene"].str("main");
    std::string r = renderer.init();
    if (!r.empty()) log("Shadery: " + r);
    code = std::make_unique<TextEditor>();
    code->SetLanguage(TextEditor::LookupLanguage("Python"));
    code->SetTabSize(4);
    code->SetInsertSpacesOnTabs(true);
    code->SetShowLineNumbersEnabled(true);
    code->SetLineSpacing(1.15f);
    static TextEditor::AutoCompleteConfig ac;
    ac.triggerDelay = std::chrono::milliseconds(150);
    ac.callback = [](TextEditor::AutoCompleteState& st) {
        // podpowiedzi: słowa kluczowe, funkcje i pola silnika
        static const char* words[] = {
            "def", "class", "return", "if", "elif", "else", "for", "while", "in", "not", "and", "or", "import", "from", "global", "nonlocal",
            "True", "False", "None", "break", "continue", "pass", "lambda", "try", "except", "finally", "raise", "self", "super",
            "start", "update", "draw", "on_collision", "on_trigger_enter", "on_trigger_exit", "on_trigger_stay", "on_scene", "Behaviour", "Vec3",
            "spawn", "spawn_prefab", "find", "with_tag", "entities", "clear_scene", "camera", "camera_follow", "sun", "ambient", "sky", "background",
            "fog", "shadows", "exposure", "sun_disc", "bloom", "vignette", "ambient_occlusion", "emit", "gravity", "raycast", "joint", "unjoint",
            "load_scene", "scene_name", "screen", "width", "height", "rect", "circle", "line", "tri", "poly", "text", "text_width", "sprite",
            "image_size", "pixel_art", "use_pad", "pad", "taps", "touches", "key", "sfx", "tone", "music", "stop_music", "play_sound", "play_music",
            "stop_sound", "sound_playing", "volume", "time", "after", "every", "tween", "cancel", "print", "len", "range", "min", "max", "abs",
            "round", "int", "float", "str", "list", "dict", "math", "random", "uniform", "choice", "randint",
            "entity", "destroy", "look_at", "forward", "right", "distance", "touching", "push", "add", "play", "stop_anim", "animations",
            "anim_time", "anim_done", "bone", "bones", "size", "x", "y", "z", "rx", "ry", "rz", "sx", "sy", "sz", "vx", "vy", "vz", "color",
            "visible", "body", "model", "texture", "normal_map", "uv_scale", "roughness", "metal", "emissive", "pattern", "light",
            "intensity", "range", "spot_angle", "collider", "trigger", "mass", "bounce", "friction", "on_ground", "parent", "parent_bone",
            "name", "tag", "dynamic", "static", "kinematic"};
        for (const char* w : words) {
            std::string s = w;
            if (s.size() > st.searchTerm.size() && s.compare(0, st.searchTerm.size(), st.searchTerm) == 0) st.suggestions.push_back(s);
        }
    };
    ac.triggerOnTyping = true;
    code->SetAutoCompleteConfig(&ac);
    rebuild();
    undoBase = proj.dump();
    openScript(proj["scripts"].has("main.vx") ? "main.vx" : (proj["scripts"].size() ? proj["scripts"].fields()[0].first : "main.vx"));
    setTitle();
    sound = std::make_unique<audio::Device>();
    log("VX Engine gotowy. Scena: PPM + WSAD – latanie, Alt + LPM – obrót wokół, kółko – przybliżenie, F – pokaż zaznaczony, "
        "Q/W/E/R – narzędzia, Ctrl+S – zapis, Ctrl+P – Play.");
}

Editor::~Editor() {
    for (Target* t : {&sceneRT, &gameRT, &thumbRT})
        if (t->fbo) { glDeleteFramebuffers(1, &t->fbo); glDeleteTextures(1, &t->color); glDeleteRenderbuffers(1, &t->depth); }
    for (auto& [k, t] : thumbs) if (t.tex) glDeleteTextures(1, &t.tex);
}

void Editor::log(const std::string& s) {
    console.push_back(s);
    fprintf(stderr, "%s\n", s.c_str());
    if (console.size() > 1000) console.erase(console.begin());
}

void Editor::status(const std::string& s) {
    statusMsg = s;
    statusTime = 4;
    log(s);
}

void Editor::setTitle() {
    std::string t = "VX Engine – " + proj["name"].str("projekt") + " – " + sceneName + (path.empty() ? "" : " (" + fs::path(path).filename().string() + ")") + (dirty ? " *" : "");
    glfwSetWindowTitle(win, t.c_str());
}

AssetReader Editor::reader() const {
    if (path.empty()) return {};
    return project::folderReader(path);
}

Json& Editor::sceneJson() { return project::scene(proj, sceneName); }

Json* Editor::selEntity() { return project::entity(proj, selected, sceneName); }

void Editor::select(int id) {
    selected = id;
    if (edit) edit->setSelected(id);
    if (play) play->setSelected(id);
    animClip.clear();
}

void Editor::rebuild() {
    edit = std::make_unique<Engine>();
    edit->setAssetReader(reader());
    edit->setEditorOverlay(true);
    std::string e = edit->loadProject(proj, true, sceneName);
    if (!e.empty()) log("Scena: " + e);
    for (auto& l : edit->log()) log(l);
    edit->setSelected(selected);
}

void Editor::snapshot() {
    std::string now = proj.dump();
    if (now == undoBase) return;
    undo.push_back(undoBase);
    if (undo.size() > 200) undo.erase(undo.begin());
    redo.clear();
    undoBase = now;
    dirty = true;
    setTitle();
}

void Editor::doUndo() {
    if (undo.empty() || play) return;
    redo.push_back(proj.dump());
    proj = Json::parse(undo.back());
    undo.pop_back();
    undoBase = proj.dump();
    if (!proj["scenes"].has(sceneName)) sceneName = proj["settings"]["start_scene"].str("main");
    rebuild();
    openScript(codeFile);
    status("Cofnięto");
}

void Editor::doRedo() {
    if (redo.empty() || play) return;
    undo.push_back(proj.dump());
    proj = Json::parse(redo.back());
    redo.pop_back();
    undoBase = proj.dump();
    rebuild();
    openScript(codeFile);
    status("Ponowiono");
}

void Editor::saveProject(const std::string& p) {
    std::string err;
    if (project::save(p, proj, err)) {
        bool moved = p != path;
        path = p;
        dirty = false;
        status("Zapisano " + fs::path(p).filename().string());
        setTitle();
        if (moved) { rebuild(); assetScanAt = -10; }
    } else status("Błąd zapisu: " + err);
}

void Editor::openProject(const std::string& p) {
    Json np;
    std::string err;
    if (!project::load(p, np, err)) { status("Błąd: " + err); return; }
    stopPlay();
    proj = np;
    path = p;
    sceneName = proj["settings"]["start_scene"].str("main");
    selected = 0;
    undo.clear(); redo.clear();
    undoBase = proj.dump();
    dirty = false;
    for (auto& [k, t] : thumbs) if (t.tex) glDeleteTextures(1, &t.tex);
    thumbs.clear();
    assetScanAt = -10;
    openScript(proj["scripts"].has("main.vx") ? "main.vx" : (proj["scripts"].size() ? proj["scripts"].fields()[0].first : "main.vx"));
    rebuild();
    setTitle();
    status("Otwarto " + fs::path(p).filename().string());
}

void Editor::newProject() {
    stopPlay();
    proj = project::create("Nowy projekt");
    path.clear();
    sceneName = "main";
    selected = 0;
    undo.clear(); redo.clear();
    undoBase = proj.dump();
    dirty = false;
    assetScanAt = -10;
    openScript("main.vx");
    rebuild();
    setTitle();
}

void Editor::startPlay() {
    if (play) return;
    for (auto& [name, err] : project::check(proj).fields())
        if (!err.str().empty()) { status("Błąd w " + name + ": " + err.str()); openScript(name); return; }
    play = std::make_unique<Engine>();
    play->setTouchUi(false);
    play->setAssetReader(reader());
    std::string e = play->loadProject(proj, false, sceneName);
    if (!e.empty()) log("Błąd: " + e);
    sound->open(&play->mixer());
    paused = false;
    status("▶ Gra uruchomiona (Esc albo Ctrl+P – stop)");
    ImGui::SetWindowFocus("Gra");
}

void Editor::stopPlay() {
    if (!play) return;
    sound->close();
    play.reset();
    paused = false;
    status("■ Zatrzymano – scena wróciła do stanu z edytora");
    ImGui::SetWindowFocus("Scena");
}

void Editor::addEntity(Json e, bool atPivot) {
    if (play) return;
    if (atPivot) {
        V3 p = pivot();
        float y = e["shape"].str() == "plane" ? 0.0f : (float)e["pos"][1].num(1);
        Json pos = Json::array();
        pos.push(std::round(p.x * 2) / 2); pos.push(y); pos.push(std::round(p.z * 2) / 2);
        e.set("pos", pos);
    }
    int id = (int)e["id"].num();
    sceneJson().ref("entities").push(e);
    edit->addEntityJson(e);
    select(id);
    snapshot();
}

void Editor::deleteEntity(int id) {
    if (play || !id) return;
    auto& list = sceneJson().ref("entities").items();
    // razem z dziećmi
    std::vector<int> ids{id};
    for (size_t k = 0; k < ids.size(); k++) for (auto& e : list) if ((int)e["parent"].num(0) == ids[k]) ids.push_back((int)e["id"].num());
    list.erase(std::remove_if(list.begin(), list.end(), [&](const Json& e) { return std::find(ids.begin(), ids.end(), (int)e["id"].num()) != ids.end(); }), list.end());
    for (int i : ids) edit->removeEntity(i);
    if (std::find(ids.begin(), ids.end(), selected) != ids.end()) select(0);
    snapshot();
}

void Editor::duplicateEntity(int id) {
    if (play) return;
    Json pf = project::makePrefab(proj, id, sceneName);
    if (!pf.isObj()) return;
    Json* src = project::entity(proj, id, sceneName);
    proj.ref("prefabs").set("__kopia", pf);
    const Json& p = (*src)["pos"];
    Json added = project::instancePrefab(proj, "__kopia", V3((float)p[0].num() + 1, (float)p[1].num(), (float)p[2].num()), sceneName);
    proj.ref("prefabs").remove("__kopia");
    if (proj["prefabs"].size() == 0) proj.remove("prefabs");
    if (added.size()) {
        int nid = (int)added[0].num();
        if (Json* ne = project::entity(proj, nid, sceneName)) {
            ne->remove("prefab");
            ne->set("name", (*src)["name"].str() + " (kopia)");
            if (src->has("parent")) ne->set("parent", (*src)["parent"]);
        }
        rebuild();
        select(nid);
        snapshot();
    }
}

void Editor::makePrefab(int id) {
    Json pf = project::makePrefab(proj, id, sceneName);
    if (!pf.isObj()) return;
    std::string n = pf["entities"][0]["name"].str("Prefab");
    proj.ref("prefabs").set(n, pf);
    if (Json* e = project::entity(proj, id, sceneName)) e->set("prefab", n);
    snapshot();
    assetScanAt = -10;
    status("Utworzono prefab „" + n + "” (Projekt → Prefaby, w skrypcie: spawn_prefab(\"" + n + "\", x, y, z))");
}

void Editor::focusSelected() {
    Json* e = selEntity();
    if (!e) return;
    const Json& p = (*e)["pos"];
    V3 c((float)p[0].num(), (float)p[1].num(), (float)p[2].num());
    float s = std::max({(float)(*e)["scale"][0].num(1), (float)(*e)["scale"][1].num(1), (float)(*e)["scale"][2].num(1)});
    if (!(*e)["model"].str().empty()) s = std::max(s * 60.0f, 2.0f) > 50 ? 4 : std::max(2.0f, s);
    pivotDist = std::max(3.0f, s * 3.0f);
    camEye = c - camFwd() * pivotDist;
}

void Editor::applySelected() {
    if (Json* e = selEntity()) {
        if (play) return;
        edit->applyEntityJson(selected, *e);
        dirty = true;
    }
}

void Editor::switchScene(const std::string& name) {
    if (!proj["scenes"].has(name) || play) return;
    sceneName = name;
    select(0);
    rebuild();
    setTitle();
    status("Scena: " + name);
}

std::vector<std::string> Editor::behaviourClasses() {
    std::vector<std::string> out;
    for (auto& [file, codeJ] : proj["scripts"].fields()) {
        const std::string& s = codeJ.str();
        size_t i = 0;
        while ((i = s.find("class ", i)) != std::string::npos) {
            if (i > 0 && s[i - 1] != '\n') { i += 6; continue; }
            size_t j = i + 6, k = j;
            while (k < s.size() && (std::isalnum((unsigned char)s[k]) || s[k] == '_')) k++;
            if (k > j) out.push_back(s.substr(j, k - j));
            i = k;
        }
    }
    for (auto& [name, g] : proj["graphs"].fields()) out.push_back(visual::className(name));
    return out;
}

void Editor::dropFiles(const std::vector<std::string>& files) {
    for (auto& f : files) {
        std::string ext = assets::ext(f);
        if (ext == "vxp") { openProject(f); return; }
        if (ext == "vx") {
            std::ifstream in(f, std::ios::binary);
            std::string src((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
            std::string n = fs::path(f).filename().string();
            proj.ref("scripts").set(n, src);
            snapshot();
            openScript(n);
            status("Dodano skrypt " + n);
            continue;
        }
        importFile(f, path.empty());
    }
}

// ====================================================================== główna klatka

static void defaultDock(ImGuiID dock) {
    ImGui::DockBuilderRemoveNode(dock);
    ImGui::DockBuilderAddNode(dock, ImGuiDockNodeFlags_DockSpace);
    ImGui::DockBuilderSetNodeSize(dock, ImGui::GetMainViewport()->WorkSize);
    ImGuiID left, right, bottom, center = dock;
    ImGui::DockBuilderSplitNode(center, ImGuiDir_Left, 0.17f, &left, &center);
    ImGui::DockBuilderSplitNode(center, ImGuiDir_Right, 0.25f, &right, &center);
    ImGui::DockBuilderSplitNode(center, ImGuiDir_Down, 0.30f, &bottom, &center);
    ImGui::DockBuilderDockWindow("Hierarchia", left);
    ImGui::DockBuilderDockWindow("Inspector", right);
    ImGui::DockBuilderDockWindow("Świat", right);
    ImGui::DockBuilderDockWindow("Projekt", bottom);
    ImGui::DockBuilderDockWindow("Konsola", bottom);
    ImGui::DockBuilderDockWindow("Animacja", bottom);
    ImGui::DockBuilderDockWindow("Scena", center);
    ImGui::DockBuilderDockWindow("Gra", center);
    ImGui::DockBuilderDockWindow("Skrypty", center);
    ImGui::DockBuilderDockWindow("Grafy", center);
    ImGui::DockBuilderFinish(dock);
}

void Editor::frame(float dt) {
    fps = fps * 0.95f + (dt > 0 ? 1.0f / dt : 60) * 0.05f;
    if (statusTime > 0) statusTime -= dt;
    ImGuiIO& io = ImGui::GetIO();
    menuBar();
    toolbar();
    statusBar();
    ImGuiID dock = ImGui::DockSpaceOverViewport(0, ImGui::GetMainViewport());
    if (layoutPending || layout) {
        defaultDock(dock);
        layoutPending = false;
        layout = nullptr;
        focusScene = 3;
    }
    // skróty globalne
    if (!io.WantTextInput) {
        if (ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiKey_S)) { if (path.empty()) { std::string p = openFileDialog("Projekt VX|*.vxp", true, "projekt.vxp"); if (!p.empty()) saveProject(p); } else saveProject(path); }
        if (ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiKey_Z)) doUndo();
        if (ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiKey_Y) || ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiMod_Shift | ImGuiKey_Z)) doRedo();
        if (ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiKey_D) && selected) duplicateEntity(selected);
        if (ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiKey_O)) { std::string p = openFileDialog("Projekt VX|*.vxp|Skrypt VX|*.vx", false); if (!p.empty()) openProject(p); }
    }
    if (ImGui::IsKeyChordPressed(ImGuiMod_Ctrl | ImGuiKey_P) || ImGui::IsKeyPressed(ImGuiKey_F5, false)) { if (play) stopPlay(); else startPlay(); }
    if (play && ImGui::IsKeyPressed(ImGuiKey_Escape, false)) stopPlay();
    hierarchy();
    inspector();
    worldSettings();
    projectPanel();
    consolePanel();
    animationPanel();
    gameTicked = false;
    sceneView(dt);
    gameView(dt);
    scriptPanel();
    graphPanel();
    dialogs();
    if (focusScene > 0 && --focusScene == 0) { ImGui::SetWindowFocus("Scena"); ImGui::SetWindowFocus("Projekt"); ImGui::SetWindowFocus("Inspector"); ImGui::SetWindowFocus("Scena"); }
}

// ====================================================================== menu i pasek narzędzi

void Editor::menuBar() {
    if (!ImGui::BeginMainMenuBar()) return;
    if (ImGui::BeginMenu("Plik")) {
        if (ImGui::MenuItem("Nowy projekt", "Ctrl+N")) newProject();
        if (ImGui::MenuItem("Otwórz projekt…", "Ctrl+O")) {
            std::string p = openFileDialog("Projekt VX|*.vxp|Skrypt VX|*.vx", false);
            if (!p.empty()) openProject(p);
            else { importPath = path; showImport = false; ImGui::OpenPopup("open_text"); }
        }
        if (ImGui::BeginMenu("Przykłady")) {
            std::error_code ec;
            for (auto& f : fs::directory_iterator("examples", ec)) {
                std::string ex = assets::ext(f.path().string());
                if ((ex == "vxp" || ex == "vx") && ImGui::MenuItem(f.path().filename().string().c_str())) openProject(fs::absolute(f.path(), ec).string());
            }
            ImGui::EndMenu();
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Zapisz", "Ctrl+S")) {
            if (path.empty()) { std::string p = openFileDialog("Projekt VX|*.vxp", true, "projekt.vxp"); if (!p.empty()) saveProject(p); else saveProject((fs::current_path() / "projekt.vxp").string()); }
            else saveProject(path);
        }
        if (ImGui::MenuItem("Zapisz jako…")) {
            std::string p = openFileDialog("Projekt VX|*.vxp", true, path.empty() ? "projekt.vxp" : path);
            if (!p.empty()) { if (assets::ext(p) != "vxp") p += ".vxp"; saveProject(p); }
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Importuj zasób…")) {
            std::string p = openFileDialog("Zasoby|*.glb;*.gltf;*.obj;*.png;*.jpg;*.jpeg;*.tga;*.bmp;*.wav;*.mp3;*.ogg;*.flac;*.vx|Wszystkie|*.*", false);
            if (!p.empty()) dropFiles({p}); else showImport = true;
        }
        if (ImGui::MenuItem("Zrzut sceny (PNG)", "F12")) {
            std::vector<uint8_t> px((size_t)sceneRT.w * sceneRT.h * 4);
            glBindFramebuffer(GL_FRAMEBUFFER, sceneRT.fbo);
            glReadPixels(0, 0, sceneRT.w, sceneRT.h, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            std::string n = "zrzut_" + std::to_string(std::time(nullptr)) + ".png";
            if (writePng(n, sceneRT.w, sceneRT.h, px.data(), true)) status("Zapisano " + n);
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Wyjście", "Alt+F4")) quit = true;
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Edycja")) {
        if (ImGui::MenuItem("Cofnij", "Ctrl+Z", false, !undo.empty() && !play)) doUndo();
        if (ImGui::MenuItem("Ponów", "Ctrl+Y", false, !redo.empty() && !play)) doRedo();
        ImGui::Separator();
        if (ImGui::MenuItem("Duplikuj", "Ctrl+D", false, selected && !play)) duplicateEntity(selected);
        if (ImGui::MenuItem("Usuń", "Delete", false, selected && !play)) deleteEntity(selected);
        if (ImGui::MenuItem("Utwórz prefab z zaznaczonego", nullptr, false, selected && !play)) makePrefab(selected);
        ImGui::Separator();
        ImGui::MenuItem("Przyciąganie do siatki", nullptr, &snap);
        ImGui::DragFloat("Krok przesuwania", &snapMove, 0.05f, 0.05f, 10);
        ImGui::DragFloat("Krok obrotu (°)", &snapRot, 1, 1, 90);
        ImGui::DragFloat("Krok skali", &snapScale, 0.01f, 0.01f, 2);
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Obiekt")) {
        if (ImGui::MenuItem("Pusty obiekt")) { Json e = project::newEntity(proj, "cube"); e.set("name", "Pusty " + std::to_string((int)e["id"].num())); e.set("visible", false); addEntity(e); }
        if (ImGui::BeginMenu("Obiekt 3D")) {
            for (int i = 0; i < 9; i++) if (ImGui::MenuItem(SHAPE_NAMES[i])) { Json e = project::newEntity(proj, SHAPES[i]); e.set("name", std::string(SHAPE_NAMES[i]) + " " + std::to_string((int)e["id"].num())); addEntity(e); }
            ImGui::EndMenu();
        }
        if (ImGui::BeginMenu("Światło")) {
            for (int k = 0; k < 2; k++) if (ImGui::MenuItem(k ? "Reflektor" : "Światło punktowe")) {
                Json e = project::newEntity(proj, "sphere");
                e.set("name", std::string(k ? "Reflektor " : "Światło ") + std::to_string((int)e["id"].num()));
                e.set("light", k ? "spot" : "point"); e.set("visible", false); e.set("shadow", false);
                e.set("light_color", "#fff1d6"); e.set("intensity", 2.0); e.set("range", 10.0);
                Json pos = Json::array(); pos.push(0.0); pos.push(3.0); pos.push(0.0); e.set("pos", pos);
                if (k) { Json rot = Json::array(); rot.push(60.0); rot.push(0.0); rot.push(0.0); e.set("rot", rot); e.set("spot_angle", 40.0); }
                addEntity(e);
                const Json& pp = sceneJson()["entities"].items().back()["pos"];
                Json np = pp; Json* le = selEntity(); if (le) { Json q = Json::array(); q.push(np[0].num()); q.push(3.0); q.push(np[2].num()); le->set("pos", q); applySelected(); }
            }
            ImGui::EndMenu();
        }
        if (ImGui::BeginMenu("Model z projektu")) {
            scanAssets();
            bool any = false;
            for (auto& a : assetList) if (a.kind == "model") { any = true; if (ImGui::MenuItem(a.name.c_str())) dropAssetOnScene(a.name, "model", pivot(), 0); }
            if (!any) ImGui::TextDisabled("Brak modeli – zaimportuj .glb/.gltf/.obj (przeciągnij plik na okno)");
            ImGui::EndMenu();
        }
        if (ImGui::BeginMenu("Prefab")) {
            bool any = false;
            for (auto& [n, p] : proj["prefabs"].fields()) { any = true; if (ImGui::MenuItem(n.c_str())) dropAssetOnScene(n, "prefab", pivot(), 0); }
            if (!any) ImGui::TextDisabled("Brak prefabów (Edycja → Utwórz prefab)");
            ImGui::EndMenu();
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Pokaż zaznaczony", "F", false, selected != 0)) focusSelected();
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Scena")) {
        for (auto& [n, sc] : proj["scenes"].fields()) {
            bool cur = n == sceneName;
            std::string label = n + (n == proj["settings"]["start_scene"].str("main") ? "  (startowa)" : "");
            if (ImGui::MenuItem(label.c_str(), nullptr, cur, !play)) switchScene(n);
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Nowa scena…", nullptr, false, !play)) showNewScene = true;
        if (ImGui::MenuItem("Ustaw jako startową", nullptr, false, !play)) { proj.ref("settings").set("start_scene", sceneName); snapshot(); }
        if (ImGui::MenuItem("Usuń bieżącą scenę", nullptr, false, !play && proj["scenes"].size() > 1)) {
            proj.ref("scenes").remove(sceneName);
            if (proj["settings"]["start_scene"].str() == sceneName) proj.ref("settings").set("start_scene", proj["scenes"].fields()[0].first);
            snapshot();
            switchScene(proj["scenes"].fields()[0].first);
        }
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Gra")) {
        if (!play && ImGui::MenuItem("Uruchom", "Ctrl+P / F5")) startPlay();
        if (play && ImGui::MenuItem("Zatrzymaj", "Ctrl+P / Esc")) stopPlay();
        if (play && ImGui::MenuItem(paused ? "Wznów" : "Pauza")) paused = !paused;
        ImGui::Separator();
        if (ImGui::MenuItem("Sprawdź skrypty")) {
            int errs = 0;
            for (auto& [n, e] : project::check(proj).fields()) if (!e.str().empty()) { errs++; log(n + ": " + e.str()); }
            status(errs ? std::to_string(errs) + " plik(i) z błędami – szczegóły w Konsoli" : "Wszystkie skrypty bez błędów składni");
        }
        ImGui::MenuItem("Polecenia API (dla AI)", nullptr, &showApi);
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Okno")) {
        for (const char* w : {"Scena", "Gra", "Hierarchia", "Inspector", "Świat", "Projekt", "Konsola", "Skrypty", "Animacja", "Grafy"})
            if (ImGui::MenuItem(w)) ImGui::SetWindowFocus(w);
        ImGui::Separator();
        if (ImGui::MenuItem("Przywróć układ okien")) resetLayout();
        ImGui::MenuItem("Statystyki renderowania", nullptr, &showStats);
        ImGui::EndMenu();
    }
    if (ImGui::BeginMenu("Pomoc")) {
        if (ImGui::MenuItem("Skróty i sterowanie")) showAbout = true;
        ImGui::EndMenu();
    }
    ImGui::EndMainMenuBar();
}

void Editor::toolbar() {
    ImGuiViewport* vp = ImGui::GetMainViewport();
    ImGuiWindowFlags fl = ImGuiWindowFlags_NoScrollbar | ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoDecoration;
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(8, 5));
    ImGui::PushStyleColor(ImGuiCol_WindowBg, play ? ImVec4(0.10f, 0.15f, 0.22f, 1) : ImVec4(0.085f, 0.085f, 0.09f, 1));
    if (ImGui::BeginViewportSideBar("##narzedzia", vp, ImGuiDir_Up, 38, fl)) {
        ImGui::PopStyleColor();
        const char* kinds[] = {"hand", "move", "rotate", "scale"};
        const char* tips[] = {"Rączka – przesuwanie widoku (Q)", "Przesuń (W)", "Obróć (E)", "Skaluj (R)"};
        for (int i = 0; i < 4; i++) {
            if (i) ImGui::SameLine(0, 2);
            if (icons::button(kinds[i], kinds[i], gizmoMode == i, tips[i])) gizmoMode = i;
        }
        ImGui::SameLine(0, 12);
        if (icons::button("space", localSpace ? "local" : "globe", false, localSpace ? "Osie obiektu (lokalne) – kliknij: świat" : "Osie świata – kliknij: lokalne")) localSpace = !localSpace;
        ImGui::SameLine(0, 2);
        if (icons::button("snap", "magnet", snap, "Przyciąganie (Ctrl w trakcie przeciągania też przyciąga)")) snap = !snap;
        ImGui::SameLine(0, 2);
        if (icons::button("gridbtn", "grid", showGrid, "Siatka podłogi")) showGrid = !showGrid;
        // Play / Pauza / Krok na środku
        float cx = ImGui::GetWindowWidth() * 0.5f - 46;
        ImGui::SameLine(cx);
        if (icons::button("play", play ? "stop" : "play", play != nullptr, play ? "Zatrzymaj (Ctrl+P)" : "Uruchom grę (Ctrl+P)", 28)) { if (play) stopPlay(); else startPlay(); }
        ImGui::SameLine(0, 4);
        if (icons::button("pause", "pause", paused, "Pauza", 28) && play) paused = !paused;
        ImGui::SameLine(0, 4);
        if (icons::button("step", "step", false, "Jedna klatka", 28) && play) { paused = true; stepOnce = true; }
        // po prawej: scena i projekt
        std::string info = proj["name"].str("projekt") + "  ·  scena: " + sceneName;
        float tw = ImGui::CalcTextSize(info.c_str()).x;
        ImGui::SameLine(ImGui::GetWindowWidth() - tw - 16);
        ImGui::SetCursorPosY(ImGui::GetCursorPosY() + 5);
        ImGui::TextDisabled("%s", info.c_str());
        ImGui::End();
    } else ImGui::PopStyleColor();
    ImGui::PopStyleVar();
}

void Editor::statusBar() {
    ImGuiWindowFlags fl = ImGuiWindowFlags_NoScrollbar | ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoDecoration;
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(10, 3));
    ImGui::PushStyleColor(ImGuiCol_WindowBg, ImVec4(0.07f, 0.07f, 0.075f, 1));
    if (ImGui::BeginViewportSideBar("##stan", ImGui::GetMainViewport(), ImGuiDir_Down, 24, fl)) {
        ImGui::PopStyleColor();
        if (statusTime > 0) ImGui::TextUnformatted(statusMsg.c_str());
        else ImGui::TextDisabled("%s", dirty ? "Niezapisane zmiany (Ctrl+S)" : "Gotowe");
        Engine* e = play ? play.get() : edit.get();
        char buf[160];
        snprintf(buf, sizeof buf, "%s  |  obiekty: %zu  |  rysowania: %d  |  trójkąty: %dk  |  %.0f FPS", play ? (paused ? "PAUZA" : "GRA") : "EDYCJA",
                 e ? e->entityCount() : 0, renderer.drawCalls(), renderer.triangles() / 1000, fps);
        ImGui::SameLine(ImGui::GetWindowWidth() - ImGui::CalcTextSize(buf).x - 14);
        ImGui::TextDisabled("%s", buf);
        ImGui::End();
    } else ImGui::PopStyleColor();
    ImGui::PopStyleVar();
}

// ====================================================================== hierarchia

void Editor::hierarchy() {
    if (!ImGui::Begin("Hierarchia")) { ImGui::End(); return; }
    if (play) {
        // obiekty gry na żywo (także utworzone przez spawn())
        ImGui::TextColored(ImVec4(0.45f, 0.75f, 1, 1), "Gra działa – obiekty na żywo");
        Json list = play->listEntities();
        ImGui::SetNextItemWidth(-1);
        ImGui::InputTextWithHint("##szukaj", "Szukaj…", &hierarchyFilter);
        ImGui::BeginChild("lista");
        for (auto& e : list.items()) {
            std::string n = e["name"].str();
            if (n.empty()) n = "(" + e["shape"].str() + ")";
            if (!hierarchyFilter.empty() && n.find(hierarchyFilter) == std::string::npos) continue;
            int id = (int)e["id"].num();
            ImVec2 p = ImGui::GetCursorScreenPos();
            icons::draw(e["kind"].str() == "light" ? "light" : e["kind"].str() == "model" ? "model" : "cube", p.x, p.y + 1, 16, IM_COL32(150, 180, 220, 255));
            ImGui::SetCursorScreenPos(ImVec2(p.x + 20, p.y));
            if (ImGui::Selectable((n + "##" + std::to_string(id)).c_str(), id == selected)) select(id);
        }
        ImGui::EndChild();
        ImGui::End();
        return;
    }
    // nagłówek sceny + dodawanie
    if (icons::button("dodaj", "plus", false, "Dodaj obiekt", 22)) ImGui::OpenPopup("dodaj");
    ImGui::SameLine();
    ImGui::SetNextItemWidth(-1);
    ImGui::InputTextWithHint("##szukaj", "Szukaj…", &hierarchyFilter);
    if (ImGui::BeginPopup("dodaj")) {
        if (ImGui::MenuItem("Pusty obiekt")) { Json e = project::newEntity(proj, "cube"); e.set("name", "Pusty " + std::to_string((int)e["id"].num())); e.set("visible", false); addEntity(e); }
        for (int i = 0; i < 9; i++) if (ImGui::MenuItem(SHAPE_NAMES[i])) { Json e = project::newEntity(proj, SHAPES[i]); e.set("name", std::string(SHAPE_NAMES[i]) + " " + std::to_string((int)e["id"].num())); addEntity(e); }
        ImGui::Separator();
        if (ImGui::MenuItem("Światło punktowe")) {
            Json e = project::newEntity(proj, "sphere"); e.set("name", "Światło " + std::to_string((int)e["id"].num()));
            e.set("light", "point"); e.set("visible", false); e.set("shadow", false); e.set("light_color", "#fff1d6"); e.set("intensity", 2.0); e.set("range", 10.0);
            addEntity(e);
        }
        ImGui::EndPopup();
    }
    // scena jako korzeń (upuść tu obiekt = bez rodzica)
    ImGui::PushStyleColor(ImGuiCol_Header, ImVec4(0.16f, 0.16f, 0.17f, 1));
    bool sceneOpen = ImGui::CollapsingHeader(("Scena: " + sceneName + "###scena").c_str(), ImGuiTreeNodeFlags_DefaultOpen);
    ImGui::PopStyleColor();
    if (ImGui::BeginDragDropTarget()) {
        if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ENT")) {
            int id = *(const int*)pl->Data;
            if (Json* e = project::entity(proj, id, sceneName)) { e->remove("parent"); e->remove("parent_bone"); rebuild(); snapshot(); }
        }
        ImGui::EndDragDropTarget();
    }
    if (!sceneOpen) { ImGui::End(); return; }
    ImGui::BeginChild("drzewo");
    auto& list = sceneJson().ref("entities").items();
    int dropOn = -1, dragged = -1;
    std::function<void(int, int)> node = [&](int parent, int depth) {
        for (size_t i = 0; i < list.size(); i++) {
            Json& e = list[i];
            if ((int)e["parent"].num(0) != parent) continue;
            int id = (int)e["id"].num();
            std::string name = e["name"].str("obiekt");
            bool match = hierarchyFilter.empty();
            if (!match) { std::string a = name, b = hierarchyFilter; for (auto& c : a) c = (char)std::tolower((unsigned char)c); for (auto& c : b) c = (char)std::tolower((unsigned char)c); match = a.find(b) != std::string::npos; }
            bool hasChildren = false;
            for (auto& c : list) if ((int)c["parent"].num(0) == id) hasChildren = true;
            if (!match && !hasChildren) continue;
            ImGui::PushID(id);
            ImGuiTreeNodeFlags fl = ImGuiTreeNodeFlags_OpenOnArrow | ImGuiTreeNodeFlags_SpanFullWidth | ImGuiTreeNodeFlags_DefaultOpen | ImGuiTreeNodeFlags_FramePadding;
            if (!hasChildren) fl |= ImGuiTreeNodeFlags_Leaf;
            if (id == selected) fl |= ImGuiTreeNodeFlags_Selected;
            ImGui::PushStyleVar(ImGuiStyleVar_FramePadding, ImVec2(4, 2));
            bool open;
            if (renameId == id) {
                open = ImGui::TreeNodeEx("##n", fl, "%s", "");
                ImGui::SameLine();
                ImGui::SetKeyboardFocusHere();
                ImGui::SetNextItemWidth(-30);
                if (ImGui::InputText("##ren", &renameBuf, ImGuiInputTextFlags_EnterReturnsTrue | ImGuiInputTextFlags_AutoSelectAll)) {
                    e.set("name", renameBuf); renameId = 0; applySelected(); snapshot();
                }
                if (ImGui::IsItemDeactivated() && renameId == id) renameId = 0;
            } else {
                ImVec2 rowPos = ImGui::GetCursorScreenPos();
                open = ImGui::TreeNodeEx("##n", fl, "      %s", name.c_str());
                // ikona typu
                bool vis = e["visible"].boolean(true);
                const char* kind = !e["light"].str().empty() ? "light" : !e["model"].str().empty() ? "model" : !e["prefab"].str().empty() ? "prefab"
                                   : e["shape"].str() == "sphere" ? "sphere" : e["shape"].str() == "plane" ? "plane" : (vis ? "cube" : "empty");
                ImU32 col = !e["prefab"].str().empty() ? IM_COL32(110, 170, 255, 255) : !e["light"].str().empty() ? IM_COL32(255, 210, 90, 255) : IM_COL32(170, 178, 190, 255);
                float ix = rowPos.x + ImGui::GetTreeNodeToLabelSpacing() + depth * 0.0f;
                icons::draw(kind, ix - 2, rowPos.y + 1, 18, col);
                if (!e["script"].str().empty()) { ImGui::SameLine(); ImGui::TextDisabled("%s", e["script"].str().c_str()); }
            }
            ImGui::PopStyleVar();
            if (ImGui::IsItemClicked(ImGuiMouseButton_Left) && !ImGui::IsItemToggledOpen()) select(id);
            if (ImGui::IsItemHovered() && ImGui::IsMouseDoubleClicked(ImGuiMouseButton_Left)) { select(id); focusSelected(); }
            if (ImGui::BeginDragDropSource()) {
                ImGui::SetDragDropPayload("VX_ENT", &id, sizeof id);
                ImGui::Text("%s", name.c_str());
                ImGui::EndDragDropSource();
            }
            if (ImGui::BeginDragDropTarget()) {
                if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ENT")) { dragged = *(const int*)pl->Data; dropOn = id; }
                if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ASSET")) {
                    std::string s((const char*)pl->Data, pl->DataSize);
                    size_t bar = s.find('|');
                    dropAssetOnScene(s.substr(bar + 1), s.substr(0, bar), V3(), id);
                }
                ImGui::EndDragDropTarget();
            }
            if (ImGui::BeginPopupContextItem("ctx")) {
                select(id);
                if (ImGui::MenuItem("Zmień nazwę", "F2")) { renameId = id; renameBuf = name; }
                if (ImGui::MenuItem("Duplikuj", "Ctrl+D")) duplicateEntity(id);
                if (ImGui::MenuItem("Usuń", "Delete")) { ImGui::EndPopup(); ImGui::PopID(); deleteEntity(id); return; }
                ImGui::Separator();
                if (ImGui::MenuItem("Utwórz prefab")) makePrefab(id);
                if (ImGui::MenuItem("Odłącz od rodzica", nullptr, false, e["parent"].num(0) != 0)) { e.remove("parent"); rebuild(); snapshot(); }
                if (ImGui::MenuItem("Pokaż w scenie", "F")) focusSelected();
                ImGui::EndPopup();
            }
            // przełącznik widoczności (oko) po prawej
            {
                bool vis = e["visible"].boolean(true);
                float x = ImGui::GetWindowContentRegionMax().x + ImGui::GetWindowPos().x - 22;
                ImVec2 save = ImGui::GetCursorScreenPos();
                ImGui::SameLine();
                ImGui::SetCursorScreenPos(ImVec2(x, ImGui::GetItemRectMin().y));
                if (icons::button("oko", vis ? "eye" : "eye_off", false, vis ? "Ukryj" : "Pokaż", 18)) { e.set("visible", !vis); select(id); applySelected(); snapshot(); }
                ImGui::SetCursorScreenPos(save);
            }
            if (open) { node(id, depth + 1); ImGui::TreePop(); }
            ImGui::PopID();
        }
    };
    node(0, 0);
    // puste miejsce: odznacz
    ImGui::InvisibleButton("##puste", ImVec2(-1, std::max(40.0f, ImGui::GetContentRegionAvail().y)));
    if (ImGui::IsItemClicked()) select(0);
    if (ImGui::BeginDragDropTarget()) {
        if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ENT")) { dragged = *(const int*)pl->Data; dropOn = 0; }
        if (const ImGuiPayload* pl = ImGui::AcceptDragDropPayload("VX_ASSET")) {
            std::string s((const char*)pl->Data, pl->DataSize);
            size_t bar = s.find('|');
            dropAssetOnScene(s.substr(bar + 1), s.substr(0, bar), pivot(), 0);
        }
        ImGui::EndDragDropTarget();
    }
    ImGui::EndChild();
    if (dragged > 0 && dropOn >= 0 && dragged != dropOn) {
        // przeciągnięcie na obiekt = zostaje dzieckiem (bez pętli)
        bool loop = false;
        for (int p = dropOn; p && !loop;) {
            if (p == dragged) loop = true;
            Json* pe = project::entity(proj, p, sceneName);
            p = pe ? (int)(*pe)["parent"].num(0) : 0;
        }
        if (!loop) if (Json* e = project::entity(proj, dragged, sceneName)) {
            if (dropOn) e->set("parent", dropOn); else e->remove("parent");
            rebuild();
            snapshot();
        }
    }
    if (ImGui::IsWindowFocused(ImGuiFocusedFlags_RootAndChildWindows) && !ImGui::GetIO().WantTextInput) {
        if (ImGui::IsKeyPressed(ImGuiKey_Delete) && selected) deleteEntity(selected);
        if (ImGui::IsKeyPressed(ImGuiKey_F2) && selected) if (Json* e = selEntity()) { renameId = selected; renameBuf = (*e)["name"].str(); }
        if (ImGui::IsKeyPressed(ImGuiKey_F) && selected) focusSelected();
    }
    ImGui::End();
}

// ====================================================================== okna dialogowe

void Editor::dialogs() {
    if (ImGui::BeginPopupModal("open_text", nullptr, ImGuiWindowFlags_AlwaysAutoResize)) {
        ImGui::TextUnformatted("Ścieżka projektu (.vxp) albo skryptu (.vx):");
        ImGui::SetNextItemWidth(520);
        ImGui::InputText("##p", &importPath);
        if (ImGui::Button("Otwórz", ImVec2(120, 0))) { openProject(importPath); ImGui::CloseCurrentPopup(); }
        ImGui::SameLine();
        if (ImGui::Button("Anuluj", ImVec2(120, 0))) ImGui::CloseCurrentPopup();
        ImGui::EndPopup();
    }
    if (showImport) { ImGui::OpenPopup("Importuj zasób"); showImport = false; }
    if (ImGui::BeginPopupModal("Importuj zasób", nullptr, ImGuiWindowFlags_AlwaysAutoResize)) {
        ImGui::TextUnformatted("Plik modelu (.glb .gltf .obj), obrazu (.png .jpg) albo dźwięku (.wav .mp3 .ogg):");
        ImGui::TextDisabled("Najprościej: przeciągnij pliki z Eksploratora na okno edytora.");
        ImGui::SetNextItemWidth(520);
        ImGui::InputText("##p", &importPath);
        ImGui::Checkbox("Osadź w pliku projektu (jeden plik .vxp – wygodne na telefon i do wysyłki)", &importEmbed);
        if (ImGui::Button("Importuj", ImVec2(120, 0))) { importFile(importPath, importEmbed); ImGui::CloseCurrentPopup(); }
        ImGui::SameLine();
        if (ImGui::Button("Anuluj", ImVec2(120, 0))) ImGui::CloseCurrentPopup();
        ImGui::EndPopup();
    }
    if (showNewScene) { ImGui::OpenPopup("Nowa scena"); showNewScene = false; }
    if (ImGui::BeginPopupModal("Nowa scena", nullptr, ImGuiWindowFlags_AlwaysAutoResize)) {
        ImGui::InputText("Nazwa", &newSceneName);
        static bool copyEnv = true;
        ImGui::Checkbox("Skopiuj ustawienia świata z bieżącej sceny", &copyEnv);
        if (ImGui::Button("Utwórz", ImVec2(120, 0)) && !newSceneName.empty() && !proj["scenes"].has(newSceneName)) {
            Json sc = Json::object();
            sc.set("environment", copyEnv ? sceneJson()["environment"] : project::create("x")["scenes"]["main"]["environment"]);
            sc.set("entities", Json::array());
            proj.ref("scenes").set(newSceneName, sc);
            snapshot();
            switchScene(newSceneName);
            ImGui::CloseCurrentPopup();
        }
        ImGui::SameLine();
        if (ImGui::Button("Anuluj", ImVec2(120, 0))) ImGui::CloseCurrentPopup();
        ImGui::EndPopup();
    }
    if (showApi) {
        ImGui::SetNextWindowSize(ImVec2(640, 460), ImGuiCond_FirstUseEver);
        if (ImGui::Begin("Polecenia API (dla AI)", &showApi)) {
            ImGui::TextWrapped("Ten sam silnik uruchomiony jako  vxengine --api projekt.vxp  czyta polecenia JSON (jedno na linię) i odpowiada JSON-em. "
                               "Tak model AI może tworzyć, zmieniać, testować i uruchamiać gry bez okna.");
            ImGui::Separator();
            const char* ex[] = {
                R"({"cmd":"list"})", R"({"cmd":"add","entity":{"shape":"sphere","pos":[0,2,0],"color":"#ff8800","body":"dynamic"}})",
                R"({"cmd":"add","entity":{"model":"modele/lis.glb","animation":"Run","scale":[0.02,0.02,0.02]}})",
                R"({"cmd":"import_asset","file":"C:/modele/rycerz.glb"})", R"({"cmd":"set","id":3,"entity":{"texture":"tekstury/cegly.png"}})",
                R"({"cmd":"set_script","file":"main.vx","code":"def update(dt):\n    pass\n"})", R"({"cmd":"make_prefab","id":3,"name":"Wróg"})",
                R"({"cmd":"add_scene","name":"poziom2"})", R"({"cmd":"check"})", R"({"cmd":"run","frames":300,"keys":["right"],"screenshot":"test.png"})",
                R"({"cmd":"save","path":"gra.vxp"})"};
            for (const char* e : ex) ImGui::TextUnformatted(e);
        }
        ImGui::End();
    }
    if (showAbout) {
        ImGui::SetNextWindowSize(ImVec2(560, 420), ImGuiCond_FirstUseEver);
        if (ImGui::Begin("Skróty i sterowanie", &showAbout)) {
            const char* rows[][2] = {{"PPM + ruch myszy", "rozglądanie się (kamera latająca)"}, {"PPM + W S A D / Q E", "latanie (Shift – szybciej)"},
                                     {"Alt + LPM", "obrót wokół punktu"}, {"Środkowy przycisk", "przesuwanie widoku"}, {"Kółko", "przybliżanie"},
                                     {"F / dwuklik w Hierarchii", "pokaż zaznaczony obiekt"}, {"Q W E R", "rączka / przesuń / obróć / skaluj"},
                                     {"Ctrl (w trakcie przeciągania)", "przyciąganie do siatki"}, {"Ctrl+D / Delete / F2", "duplikuj / usuń / zmień nazwę"},
                                     {"Ctrl+Z / Ctrl+Y", "cofnij / ponów"}, {"Ctrl+S / Ctrl+O", "zapisz / otwórz"}, {"Ctrl+P / F5", "Play / Stop"},
                                     {"Przeciągnij plik na okno", "import modelu, tekstury, dźwięku, skryptu"},
                                     {"Przeciągnij zasób na obiekt", "tekstura / model / zachowanie dla obiektu"}};
            if (ImGui::BeginTable("skroty", 2, ImGuiTableFlags_RowBg | ImGuiTableFlags_BordersInnerV)) {
                for (auto& r : rows) { ImGui::TableNextRow(); ImGui::TableNextColumn(); ImGui::TextUnformatted(r[0]); ImGui::TableNextColumn(); ImGui::TextDisabled("%s", r[1]); }
                ImGui::EndTable();
            }
        }
        ImGui::End();
    }
}

}  // namespace vxe
