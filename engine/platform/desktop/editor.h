// Edytor VX Engine (PC): hierarchia, Inspector, środowisko sceny, skrypty, podgląd 2D/3D, Play/Stop, konsola.
#pragma once

#include <functional>
#include <memory>
#include <string>
#include <vector>

#include "../../src/app/project.h"
#include "../../src/render/renderer.h"

struct GLFWwindow;

namespace vxe {

class Editor {
public:
    Editor(GLFWwindow* win, std::string path);
    ~Editor();
    /** Jedna klatka interfejsu (wywołać między ImGui::NewFrame a ImGui::Render). */
    void frame(float dt);
    bool wantsQuit() const { return quit; }
    void setTitle();
    /** Domyślny układ okien (pierwsze uruchomienie). */
    std::function<void(unsigned)> layout;

private:
    GLFWwindow* win;
    std::string path;
    Json proj;
    bool dirty = false;
    bool quit = false;
    std::unique_ptr<Engine> edit;      // podgląd sceny (bez skryptów)
    std::unique_ptr<Engine> play;      // uruchomiona gra
    Renderer renderer;
    int selected = 0;
    std::string currentScript = "main.vx";
    std::string scriptBuffer;
    std::string scriptError;
    std::vector<std::string> console;
    std::vector<std::string> undo, redo;
    std::string undoBase;
    // podgląd
    unsigned fbo = 0, colorTex = 0, depthRb = 0;
    int vpW = 0, vpH = 0;
    float yaw = 0.6f, pitch = 0.45f, dist = 16;
    V3 orbit{0, 0, 0};
    bool dragging = false;
    int gizmoMode = 0;          // 0 przesuń (W), 1 obróć (E), 2 skaluj (R)
    int gizmoAxis = -1;         // oś przeciągana teraz
    bool gizmo(float ox, float oy, float mx, float my, bool hovered, bool draw);
    bool toScreen(V3 p, float& sx, float& sy) const;
    float dragPlaneY = 0;
    V3 dragOffset;
    std::string openPath, saveAsPath;
    bool showOpen = false, showSaveAs = false, showApi = false;

    void rebuild();
    void snapshot();
    void doUndo();
    void doRedo();
    void startPlay();
    void stopPlay();
    void saveProject(const std::string& p);
    void openProject(const std::string& p);
    void log(const std::string& s);
    void ensureTarget(int w, int h);
    V3 camPos() const;
    bool groundPoint(float mx, float my, float planeY, V3& out);

    void menuBar();
    void hierarchy();
    void inspector();
    void environment();
    void scripts();
    void viewport(float dt);
    void consolePanel();
    void dialogs();
    void applySelected();
};

}  // namespace vxe
