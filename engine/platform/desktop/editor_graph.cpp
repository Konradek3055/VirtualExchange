// Edytor VX Engine – skrypty wizualne (graf węzłów jak Blueprinty): zdarzenia, akcje, warunki i dane łączone
// przewodami. Graf kompiluje się do klasy zachowania Graf_<nazwa>, którą przypina się do obiektu.
#include "editor.h"

#include <imgui.h>
#include <imgui_internal.h>
#include <misc/cpp/imgui_stdlib.h>

#include <algorithm>
#include <cmath>

#include "../../src/app/visual.h"

namespace vxe {

namespace {

constexpr float NODE_W = 210, HEAD_H = 26, ROW_H = 22, PARAM_H = 25;

ImU32 catColor(const std::string& c) {
    if (c == "event") return IM_COL32(170, 50, 50, 255);
    if (c == "action") return IM_COL32(40, 95, 170, 255);
    return IM_COL32(45, 125, 75, 255);
}

ImU32 pinColor(visual::PinType t) {
    switch (t) {
        case visual::PinType::Exec: return IM_COL32(240, 240, 240, 255);
        case visual::PinType::Number: return IM_COL32(120, 220, 120, 255);
        case visual::PinType::Bool: return IM_COL32(220, 60, 60, 255);
        case visual::PinType::Text: return IM_COL32(240, 100, 220, 255);
        case visual::PinType::Object: return IM_COL32(70, 170, 255, 255);
        default: return IM_COL32(180, 180, 190, 255);
    }
}

struct PinRect { int node, pin; bool out; visual::PinType type; ImVec2 pos; };

}  // namespace

void Editor::graphPanel() {
    if (!ImGui::Begin("Grafy")) { ImGui::End(); return; }
    Json& graphs = proj.ref("graphs");
    if (!graphs.isObj()) graphs = Json::object();
    if (graphFile.empty() || !graphs.has(graphFile)) graphFile = graphs.size() ? graphs.fields()[0].first : "";
    // ---- pasek
    ImGui::SetNextItemWidth(180);
    if (ImGui::BeginCombo("##graf", graphFile.empty() ? "(brak grafów)" : graphFile.c_str())) {
        for (auto& [n, g] : graphs.fields()) if (ImGui::Selectable(n.c_str(), n == graphFile)) graphFile = n;
        ImGui::EndCombo();
    }
    ImGui::SameLine();
    if (ImGui::Button("+ Nowy graf")) {
        std::string n = "graf" + std::to_string(graphs.size() + 1);
        Json g = Json::object();
        Json nodes = Json::array();
        // na start: zdarzenie „Co klatkę” połączone z „Obróć” – od razu widać, jak to działa
        Json a = Json::object(); a.set("id", 1); a.set("type", "on_update"); a.set("x", 40.0); a.set("y", 60.0); a.set("params", Json::object());
        Json b = Json::object(); b.set("id", 2); b.set("type", "rotate"); b.set("x", 320.0); b.set("y", 60.0); b.set("params", Json::object());
        nodes.push(a); nodes.push(b);
        Json links = Json::array();
        Json l = Json::object(); l.set("from", 1); l.set("out", 0); l.set("to", 2); l.set("in", 0); links.push(l);
        g.set("nodes", nodes); g.set("links", links);
        graphs.set(n, g);
        graphFile = n;
        snapshot();
        assetScanAt = -10;
    }
    if (graphFile.empty()) {
        ImGui::TextDisabled("Graf to skrypt bez pisania kodu: zdarzenia (Na start, Co klatkę, Gdy klawisz…) łączysz z akcjami.");
        ImGui::TextDisabled("Kliknij „+ Nowy graf”, a potem przypnij go do obiektu.");
        ImGui::End();
        return;
    }
    Json& g = graphs.ref(graphFile);
    Json& nodes = g.ref("nodes");
    Json& links = g.ref("links");
    if (!nodes.isArr()) nodes = Json::array();
    if (!links.isArr()) links = Json::array();
    std::string cls = visual::className(graphFile);
    ImGui::SameLine();
    if (ImGui::Button("Przypnij do zaznaczonego", ImVec2(0, 0)) && selected && !play) {
        if (Json* e = selEntity()) { e->set("script", cls); applySelected(); snapshot(); status(cls + " → " + (*e)["name"].str()); }
    }
    ImGui::SameLine();
    static bool showCode = false;
    ImGui::Checkbox("Kod VX", &showCode);
    ImGui::SameLine();
    std::string err, code = visual::compile(graphFile, g, err);
    std::string syntax = err.empty() ? vx::VM::check(code) : err;
    if (syntax.empty()) ImGui::TextColored(ImVec4(0.45f, 0.85f, 0.45f, 1), "Klasa %s gotowa", cls.c_str());
    else ImGui::TextColored(ImVec4(1, 0.45f, 0.4f, 1), "%s", syntax.c_str());
    bool changed = false;

    if (showCode) {
        ImGui::BeginChild("kod", ImVec2(380, 0), ImGuiChildFlags_ResizeX | ImGuiChildFlags_Borders);
        ImGui::TextUnformatted(code.c_str());
        ImGui::EndChild();
        ImGui::SameLine();
    }
    // ---- płótno
    ImGui::BeginChild("plotno", ImVec2(0, 0), ImGuiChildFlags_Borders, ImGuiWindowFlags_NoScrollbar | ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoScrollWithMouse);
    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 c0 = ImGui::GetCursorScreenPos(), size = ImGui::GetContentRegionAvail();
    ImVec2 origin(c0.x + gview.panX, c0.y + gview.panY);
    ImGuiIO& io = ImGui::GetIO();
    dl->AddRectFilled(c0, ImVec2(c0.x + size.x, c0.y + size.y), IM_COL32(24, 25, 28, 255));
    for (float x = std::fmod(gview.panX, 24.0f); x < size.x; x += 24) dl->AddLine(ImVec2(c0.x + x, c0.y), ImVec2(c0.x + x, c0.y + size.y), IM_COL32(255, 255, 255, (int)(std::fmod(std::fabs(x - gview.panX), 120.0f) < 1 ? 16 : 7)));
    for (float y = std::fmod(gview.panY, 24.0f); y < size.y; y += 24) dl->AddLine(ImVec2(c0.x, c0.y + y), ImVec2(c0.x + size.x, c0.y + y), IM_COL32(255, 255, 255, (int)(std::fmod(std::fabs(y - gview.panY), 120.0f) < 1 ? 16 : 7)));
    bool canvasHovered = ImGui::IsWindowHovered();
    // przesuwanie płótna
    if (canvasHovered && (ImGui::IsMouseDragging(ImGuiMouseButton_Right, 2) || ImGui::IsMouseDragging(ImGuiMouseButton_Middle, 0))) {
        gview.panX += io.MouseDelta.x;
        gview.panY += io.MouseDelta.y;
    }
    dl->ChannelsSplit(2);
    std::vector<PinRect> pins;
    int nextId = 1;
    for (auto& n : nodes.items()) nextId = std::max(nextId, (int)n["id"].num() + 1);
    int deleteNode = -1;
    bool nodeHovered = false;
    // ---- węzły
    for (auto& n : nodes.items()) {
        const visual::NodeDef* d = visual::def(n["type"].str());
        if (!d) continue;
        int id = (int)n["id"].num();
        ImGui::PushID(id);
        ImVec2 p(origin.x + (float)n["x"].num(), origin.y + (float)n["y"].num());
        int left = (d->execIn ? 1 : 0) + (int)d->ins.size(), right = (int)d->execOuts.size() + (int)d->outs.size();
        int rows = std::max(left, right);
        // parametry bez podłączonego wejścia pokazujemy jako pola
        std::vector<const visual::Param*> shownParams;
        for (auto& pr : d->params) {
            bool hidden = false;
            for (size_t i = 0; i < d->ins.size(); i++) {
                if (d->ins[i].param != pr.key) continue;
                int pin = (int)i + (d->execIn ? 1 : 0);
                for (auto& l : links.items()) if ((int)l["to"].num() == id && (int)l["in"].num() == pin) hidden = true;
            }
            if (!hidden) shownParams.push_back(&pr);
        }
        float h = HEAD_H + rows * ROW_H + shownParams.size() * PARAM_H + 8;
        dl->ChannelsSetCurrent(1);
        bool sel = gview.sel == id;
        dl->AddRectFilled(ImVec2(p.x + 3, p.y + 4), ImVec2(p.x + NODE_W + 3, p.y + h + 4), IM_COL32(0, 0, 0, 90), 7);
        dl->AddRectFilled(p, ImVec2(p.x + NODE_W, p.y + h), IM_COL32(38, 40, 46, 245), 7);
        dl->AddRectFilled(p, ImVec2(p.x + NODE_W, p.y + HEAD_H), catColor(d->category), 7, ImDrawFlags_RoundCornersTop);
        dl->AddRect(p, ImVec2(p.x + NODE_W, p.y + h), sel ? IM_COL32(255, 180, 40, 255) : IM_COL32(0, 0, 0, 160), 7.0f, 0, sel ? 2.5f : 1.0f);
        dl->AddText(ImVec2(p.x + 10, p.y + 5), IM_COL32(255, 255, 255, 255), d->title.c_str());
        // nagłówek: przeciąganie i zaznaczenie
        ImGui::SetCursorScreenPos(p);
        ImGui::InvisibleButton("head", ImVec2(NODE_W, HEAD_H));
        if (ImGui::IsItemHovered()) { nodeHovered = true; if (!d->help.empty()) ImGui::SetTooltip("%s", d->help.c_str()); }
        if (ImGui::IsItemActivated()) gview.sel = id;
        if (ImGui::IsItemActive() && ImGui::IsMouseDragging(ImGuiMouseButton_Left, 1)) {
            n.set("x", n["x"].num() + io.MouseDelta.x);
            n.set("y", n["y"].num() + io.MouseDelta.y);
            gview.dragNode = id;
        }
        if (ImGui::IsItemDeactivated() && gview.dragNode == id) { gview.dragNode = -1; changed = true; }
        if (ImGui::BeginPopupContextItem("ctx")) {
            if (ImGui::MenuItem("Usuń węzeł")) deleteNode = id;
            if (ImGui::MenuItem("Duplikuj")) {
                Json c = n;
                c.set("id", nextId++);
                c.set("x", n["x"].num() + 30); c.set("y", n["y"].num() + 30);
                nodes.push(c);
                changed = true;
                ImGui::EndPopup();
                ImGui::PopID();
                break;
            }
            ImGui::EndPopup();
        }
        // piny
        auto pinAt = [&](bool out, int row) { return ImVec2(out ? p.x + NODE_W : p.x, p.y + HEAD_H + row * ROW_H + ROW_H * 0.5f); };
        int row = 0;
        if (d->execIn) { pins.push_back({id, 0, false, visual::PinType::Exec, pinAt(false, row)}); row++; }
        for (size_t i = 0; i < d->ins.size(); i++, row++) {
            ImVec2 pp = pinAt(false, row);
            pins.push_back({id, (int)i + (d->execIn ? 1 : 0), false, d->ins[i].type, pp});
            dl->AddText(ImVec2(pp.x + 12, pp.y - 8), IM_COL32(210, 212, 220, 255), d->ins[i].name.c_str());
        }
        row = 0;
        for (size_t i = 0; i < d->execOuts.size(); i++, row++) {
            ImVec2 pp = pinAt(true, row);
            pins.push_back({id, (int)i, true, visual::PinType::Exec, pp});
            if (d->execOuts.size() > 1 || d->category != "event") { ImVec2 ts = ImGui::CalcTextSize(d->execOuts[i].c_str()); dl->AddText(ImVec2(pp.x - 12 - ts.x, pp.y - 8), IM_COL32(210, 212, 220, 255), d->execOuts[i].c_str()); }
        }
        for (size_t i = 0; i < d->outs.size(); i++, row++) {
            ImVec2 pp = pinAt(true, row);
            pins.push_back({id, (int)(i + d->execOuts.size()), true, d->outs[i].type, pp});
            ImVec2 ts = ImGui::CalcTextSize(d->outs[i].name.c_str());
            dl->AddText(ImVec2(pp.x - 12 - ts.x, pp.y - 8), IM_COL32(210, 212, 220, 255), d->outs[i].name.c_str());
        }
        // pola parametrów
        float py = p.y + HEAD_H + rows * ROW_H + 4;
        Json& params = n.ref("params");
        if (!params.isObj()) params = Json::object();
        for (const visual::Param* pr : shownParams) {
            ImGui::SetCursorScreenPos(ImVec2(p.x + 8, py));
            ImGui::PushID(pr->key.c_str());
            float lw = 0;
            if (!pr->label.empty()) { dl->AddText(ImVec2(p.x + 8, py + 3), IM_COL32(170, 175, 185, 255), pr->label.c_str()); lw = 86; }
            ImGui::SetCursorScreenPos(ImVec2(p.x + 8 + lw, py));
            ImGui::SetNextItemWidth(NODE_W - 16 - lw);
            if (pr->kind == "number") {
                float v = params[pr->key].isNum() ? (float)params[pr->key].num() : (float)std::atof(pr->def.c_str());
                if (ImGui::DragFloat("##v", &v, 0.05f, 0, 0, "%.3g")) { params.set(pr->key, (double)v); changed = true; }
            } else if (pr->kind == "bool") {
                bool b = params[pr->key].isBool() ? params[pr->key].boolean() : pr->def == "true";
                if (ImGui::Checkbox("##v", &b)) { params.set(pr->key, b); changed = true; }
            } else if (pr->kind.rfind("choice:", 0) == 0) {
                std::vector<std::string> opts;
                std::string s = pr->kind.substr(7);
                size_t i = 0;
                while (true) { size_t j = s.find('|', i); opts.push_back(s.substr(i, j - i)); if (j == std::string::npos) break; i = j + 1; }
                std::string cur = params[pr->key].str(pr->def);
                if (ImGui::BeginCombo("##v", cur.c_str())) {
                    for (auto& o : opts) if (ImGui::Selectable(o.c_str(), o == cur)) { params.set(pr->key, o); changed = true; }
                    ImGui::EndCombo();
                }
            } else if (pr->kind.rfind("asset:", 0) == 0) {
                std::string kind = pr->kind.substr(6);
                std::string cur = params[pr->key].str(pr->def);
                if (ImGui::BeginCombo("##v", cur.empty() ? "(wybierz)" : cur.c_str())) {
                    scanAssets();
                    for (auto& a : assetList) if (a.kind == kind && ImGui::Selectable(a.name.c_str(), a.name == cur)) { params.set(pr->key, a.name); changed = true; }
                    ImGui::EndCombo();
                }
            } else if (pr->kind == "key") {
                static const char* keys[] = {"left", "right", "up", "down", "space", "enter", "shift", "a", "d", "w", "s", "e", "q", "f", "r", "1", "2", "3"};
                std::string cur = params[pr->key].str(pr->def);
                if (ImGui::BeginCombo("##v", cur.c_str())) {
                    for (const char* k : keys) if (ImGui::Selectable(k, cur == k)) { params.set(pr->key, k); changed = true; }
                    ImGui::EndCombo();
                }
            } else {
                std::string v = params[pr->key].str(pr->def);
                if (ImGui::InputText("##v", &v)) { params.set(pr->key, v); changed = true; }
            }
            if (ImGui::IsItemHovered()) nodeHovered = true;
            ImGui::PopID();
            py += PARAM_H;
        }
        ImGui::PopID();
    }
    // ---- rysowanie pinów i przewodów
    auto findPin = [&](int node, int pin, bool out) -> const PinRect* {
        for (auto& r : pins) if (r.node == node && r.pin == pin && r.out == out) return &r;
        return nullptr;
    };
    dl->ChannelsSetCurrent(0);
    for (auto& l : links.items()) {
        const PinRect* a = findPin((int)l["from"].num(), (int)l["out"].num(), true);
        const PinRect* b = findPin((int)l["to"].num(), (int)l["in"].num(), false);
        if (!a || !b) continue;
        float dx = std::max(40.0f, std::fabs(b->pos.x - a->pos.x) * 0.5f);
        dl->AddBezierCubic(a->pos, ImVec2(a->pos.x + dx, a->pos.y), ImVec2(b->pos.x - dx, b->pos.y), b->pos, pinColor(a->type), a->type == visual::PinType::Exec ? 3.0f : 2.2f);
    }
    dl->ChannelsSetCurrent(1);
    const PinRect* hoverPin = nullptr;
    for (auto& r : pins) {
        bool hov = std::hypot(io.MousePos.x - r.pos.x, io.MousePos.y - r.pos.y) < 9;
        if (hov) hoverPin = &r;
        bool connected = false;
        for (auto& l : links.items())
            if ((r.out && (int)l["from"].num() == r.node && (int)l["out"].num() == r.pin) || (!r.out && (int)l["to"].num() == r.node && (int)l["in"].num() == r.pin)) connected = true;
        ImU32 col = pinColor(r.type);
        if (r.type == visual::PinType::Exec) {
            ImVec2 q[5] = {{r.pos.x - 5, r.pos.y - 6}, {r.pos.x + 1, r.pos.y - 6}, {r.pos.x + 6, r.pos.y}, {r.pos.x + 1, r.pos.y + 6}, {r.pos.x - 5, r.pos.y + 6}};
            if (connected) dl->AddConvexPolyFilled(q, 5, col); else dl->AddPolyline(q, 5, col, ImDrawFlags_Closed, 1.6f);
        } else {
            if (connected) dl->AddCircleFilled(r.pos, 5, col); else dl->AddCircle(r.pos, 5, col, 12, 1.8f);
        }
        if (hov) dl->AddCircle(r.pos, 8, IM_COL32(255, 255, 255, 120), 12, 1.5f);
    }
    dl->ChannelsMerge();
    // ---- tworzenie połączeń
    static bool pendingAdd = false;
    static ImVec2 addAt;
    static int pendNode = -1, pendPin = -1;
    static bool pendOut = true;
    static visual::PinType pendType = visual::PinType::Exec;
    if (hoverPin && ImGui::IsMouseClicked(ImGuiMouseButton_Left)) {
        if (io.KeyAlt) {
            // Alt + klik – odłącz pin
            auto& L = links.items();
            L.erase(std::remove_if(L.begin(), L.end(), [&](const Json& l) {
                return hoverPin->out ? ((int)l["from"].num() == hoverPin->node && (int)l["out"].num() == hoverPin->pin)
                                     : ((int)l["to"].num() == hoverPin->node && (int)l["in"].num() == hoverPin->pin);
            }), L.end());
            changed = true;
        } else { gview.linkNode = hoverPin->node; gview.linkPin = hoverPin->pin; gview.linkOut = hoverPin->out; pendType = hoverPin->type; }
    }
    auto connect = [&](int fn, int fo, int tn, int ti, visual::PinType ft) {
        auto& L = links.items();
        // wejście danych ma jedno źródło; wyjście wykonania prowadzi do jednego miejsca
        L.erase(std::remove_if(L.begin(), L.end(), [&](const Json& l) {
            if (ft == visual::PinType::Exec) return (int)l["from"].num() == fn && (int)l["out"].num() == fo;
            return (int)l["to"].num() == tn && (int)l["in"].num() == ti;
        }), L.end());
        Json l = Json::object();
        l.set("from", fn); l.set("out", fo); l.set("to", tn); l.set("in", ti);
        links.push(l);
        changed = true;
    };
    if (gview.linkNode >= 0) {
        const PinRect* a = findPin(gview.linkNode, gview.linkPin, gview.linkOut);
        if (a) {
            ImVec2 m = io.MousePos;
            float dx = std::max(40.0f, std::fabs(m.x - a->pos.x) * 0.5f);
            if (gview.linkOut) dl->AddBezierCubic(a->pos, ImVec2(a->pos.x + dx, a->pos.y), ImVec2(m.x - dx, m.y), m, pinColor(a->type), 2.5f);
            else dl->AddBezierCubic(m, ImVec2(m.x + dx, m.y), ImVec2(a->pos.x - dx, a->pos.y), a->pos, pinColor(a->type), 2.5f);
        }
        if (!ImGui::IsMouseDown(ImGuiMouseButton_Left)) {
            if (hoverPin && hoverPin->out != gview.linkOut && hoverPin->node != gview.linkNode) {
                bool execA = pendType == visual::PinType::Exec, execB = hoverPin->type == visual::PinType::Exec;
                if (execA == execB) {
                    if (gview.linkOut) connect(gview.linkNode, gview.linkPin, hoverPin->node, hoverPin->pin, pendType);
                    else connect(hoverPin->node, hoverPin->pin, gview.linkNode, gview.linkPin, pendType);
                }
            } else if (!hoverPin && canvasHovered) {
                // puszczone na pustym miejscu – menu nowego węzła, który od razu się podłączy
                pendingAdd = true;
                addAt = io.MousePos;
                pendNode = gview.linkNode; pendPin = gview.linkPin; pendOut = gview.linkOut;
                ImGui::OpenPopup("nowy_wezel");
            }
            gview.linkNode = -1;
        }
    }
    if (canvasHovered && !nodeHovered && !hoverPin && ImGui::IsMouseReleased(ImGuiMouseButton_Right) && ImGui::GetMouseDragDelta(ImGuiMouseButton_Right).x == 0 &&
        ImGui::GetMouseDragDelta(ImGuiMouseButton_Right).y == 0) {
        pendingAdd = true;
        addAt = io.MousePos;
        pendNode = -1;
        ImGui::OpenPopup("nowy_wezel");
    }
    if (canvasHovered && !nodeHovered && !hoverPin && ImGui::IsMouseClicked(ImGuiMouseButton_Left)) gview.sel = -1;
    if (ImGui::IsWindowFocused() && !io.WantTextInput && gview.sel >= 0 && (ImGui::IsKeyPressed(ImGuiKey_Delete) || ImGui::IsKeyPressed(ImGuiKey_Backspace))) deleteNode = gview.sel;
    if (ImGui::BeginPopup("nowy_wezel")) {
        static std::string filter;
        if (ImGui::IsWindowAppearing()) { filter.clear(); ImGui::SetKeyboardFocusHere(); }
        ImGui::SetNextItemWidth(220);
        ImGui::InputTextWithHint("##f", "Szukaj węzła…", &filter);
        const char* cats[][2] = {{"event", "Zdarzenia"}, {"action", "Akcje"}, {"data", "Dane"}};
        for (auto& c : cats) {
            ImGui::SeparatorText(c[1]);
            for (auto& d : visual::nodeDefs()) {
                if (d.category != c[0]) continue;
                if (!filter.empty()) {
                    std::string a = d.title, b = filter;
                    for (auto& ch : a) ch = (char)std::tolower((unsigned char)ch);
                    for (auto& ch : b) ch = (char)std::tolower((unsigned char)ch);
                    if (a.find(b) == std::string::npos) continue;
                }
                // przy podłączaniu: tylko węzły z pasującym pinem
                if (pendNode >= 0) {
                    bool exec = pendType == visual::PinType::Exec;
                    bool fits = pendOut ? (exec ? d.execIn : !d.ins.empty()) : (exec ? !d.execOuts.empty() : !d.outs.empty());
                    if (!fits) continue;
                }
                if (ImGui::MenuItem(d.title.c_str())) {
                    Json n = Json::object();
                    int id = nextId++;
                    n.set("id", id); n.set("type", d.type);
                    n.set("x", (double)(addAt.x - origin.x)); n.set("y", (double)(addAt.y - origin.y));
                    n.set("params", Json::object());
                    nodes.push(n);
                    if (pendNode >= 0) {
                        bool exec = pendType == visual::PinType::Exec;
                        if (pendOut) connect(pendNode, pendPin, id, exec ? 0 : (d.execIn ? 1 : 0), pendType);
                        else connect(id, exec ? 0 : (int)d.execOuts.size(), pendNode, pendPin, pendType);
                    }
                    gview.sel = id;
                    changed = true;
                    pendingAdd = false;
                }
                if (ImGui::IsItemHovered() && !d.help.empty()) ImGui::SetTooltip("%s", d.help.c_str());
            }
        }
        ImGui::EndPopup();
    }
    if (deleteNode >= 0) {
        auto& N = nodes.items();
        N.erase(std::remove_if(N.begin(), N.end(), [&](const Json& n) { return (int)n["id"].num() == deleteNode; }), N.end());
        auto& L = links.items();
        L.erase(std::remove_if(L.begin(), L.end(), [&](const Json& l) { return (int)l["from"].num() == deleteNode || (int)l["to"].num() == deleteNode; }), L.end());
        gview.sel = -1;
        changed = true;
    }
    if (nodes.size() == 0) dl->AddText(ImVec2(c0.x + 20, c0.y + 20), IM_COL32(160, 160, 170, 255), "Prawy przycisk myszy – dodaj węzeł. Przeciągnij z pinu do pinu – połącz. Alt + klik pinu – odłącz.");
    ImGui::EndChild();
    if (changed && !play) { dirty = true; setTitle(); if (!ImGui::IsAnyItemActive()) snapshot(); }
    ImGui::End();
}

}  // namespace vxe
