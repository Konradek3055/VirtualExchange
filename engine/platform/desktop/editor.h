// Edytor VX Engine (PC) w stylu Unity/Unreal: pasek narzędzi z Play/Pauza/Krok, Hierarchia (sceny, drzewo,
// przeciąganie), widok Sceny (kamera latająca, uchwyty przesuń/obróć/skaluj, siatka, kolidery), widok Gry,
// Inspector z komponentami, przeglądarka Projektu (zasoby z miniaturami, import przeciąganiem plików), edytor
// skryptów z kolorowaniem i podpowiedziami, Konsola, Animacja (podgląd klipów), Grafy (skrypty wizualne).
#pragma once

#include <functional>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <vector>

#include "../../src/app/project.h"
#include "../../src/render/renderer.h"

struct GLFWwindow;
class TextEditor;

namespace vxe {

struct Thumb { unsigned tex = 0; int w = 0, h = 0; bool tried = false; };

struct AssetItem {
    std::string name;      // nazwa zasobu (ścieżka względna) albo plik skryptu / prefab / scena / graf
    std::string kind;      // model, image, sound, script, prefab, scene, graph, other
    std::string folder;    // folder w przeglądarce
    bool embedded = false;
};

class Editor {
public:
    Editor(GLFWwindow* win, std::string path);
    ~Editor();
    /** Jedna klatka interfejsu (wywołać między ImGui::NewFrame a ImGui::Render). */
    void frame(float dt);
    bool wantsQuit() const { return quit; }
    void setTitle();
    /** Domyślny układ okien (pierwsze uruchomienie albo Okno → Przywróć układ). */
    std::function<void(unsigned)> layout;
    void resetLayout() { layoutPending = true; }
    /** Pliki upuszczone na okno (Eksplorator) → import do projektu. */
    void dropFiles(const std::vector<std::string>& files);

private:
    GLFWwindow* win;
    std::string path;
    Json proj;
    std::string sceneName;            // edytowana scena
    bool dirty = false;
    bool quit = false;
    bool layoutPending = false;
    int focusScene = 0;
    std::unique_ptr<Engine> edit;     // scena w edytorze (bez skryptów)
    std::unique_ptr<Engine> play;     // uruchomiona gra
    bool paused = false, stepOnce = false;
    std::unique_ptr<audio::Device> sound;
    Renderer renderer;
    int selected = 0;
    std::string statusMsg;
    float statusTime = 0;
    float fps = 60;
    // historia zmian
    std::vector<std::string> undo, redo;
    std::string undoBase;
    std::vector<std::string> console;
    // widok sceny: kamera latająca (jak w Unity: PPM + WSAD, Alt+LPM orbita, środkowy – przesuwanie)
    struct Target { unsigned fbo = 0, color = 0, depth = 0; int w = 0, h = 0; };
    Target sceneRT, gameRT, thumbRT;
    V3 camEye{8, 7, 12};
    float yaw = 3.75f, pitch = -0.42f, pivotDist = 14;
    float flySpeed = 8;
    int gizmoMode = 1;                // 0 rączka (Q), 1 przesuń (W), 2 obróć (E), 3 skaluj (R)
    bool localSpace = false;
    bool snap = false;
    float snapMove = 0.5f, snapRot = 15, snapScale = 0.1f;
    int gizmoAxis = -1;               // 0..2 oś, 3..5 płaszczyzna (YZ, XZ, XY), 6 całość
    float gizmoAccum[3] = {0, 0, 0};
    Json gizmoStartVal;
    bool showGrid = true, showColliders = true, showStats = false;
    int gameAspect = 0;               // 0 dowolny, 1 16:9, 2 9:16, 3 4:3
    bool gameTicked = false;
    int gameW = 1280, gameH = 720;
    V3 gizmoStartPos;                 // pozycja/obrót/skala na początku przeciągania
    V3 gizmoStartHit;
    float gizmoStartAngle = 0;
    float gizmoStartMouse[2] = {0, 0};
    void tickPlay(float dt, const Input& in);
    // panele
    bool showApi = false, showAbout = false, showImport = false, showNewScene = false;
    std::string importPath;
    bool importEmbed = false;
    std::string newSceneName = "poziom2";
    std::string hierarchyFilter, assetFilter;
    std::string assetFolder = "";     // bieżący folder przeglądarki
    float tileSize = 84;
    int renameId = 0;
    std::string renameBuf;
    std::vector<AssetItem> assetList;
    double assetScanAt = -10;
    std::map<std::string, Thumb> thumbs;
    // skrypty
    std::unique_ptr<TextEditor> code;
    std::string codeFile = "main.vx";
    std::string codeError;
    int codeErrorLine = -1;
    bool codeFocus = false;
    // animacja (podgląd w edytorze)
    std::string animClip;
    float animT = 0;
    bool animPlaying = true;
    // grafy (skrypty wizualne)
    std::string graphFile;
    struct GraphView { float panX = 40, panY = 40, zoom = 1; int dragNode = -1, linkNode = -1, linkPin = -1; bool linkOut = true; int sel = -1; };
    GraphView gview;

    // ---- rdzeń
    void rebuild();
    void snapshot();
    void doUndo();
    void doRedo();
    void startPlay();
    void stopPlay();
    void saveProject(const std::string& p);
    void openProject(const std::string& p);
    void newProject();
    void log(const std::string& s);
    void status(const std::string& s);
    AssetReader reader() const;
    Json& sceneJson();
    Json* selEntity();
    void select(int id);
    void addEntity(Json e, bool atPivot = true);
    void deleteEntity(int id);
    void duplicateEntity(int id);
    void makePrefab(int id);
    void focusSelected();
    void applySelected();
    void switchScene(const std::string& name);
    void openScript(const std::string& file, int line = -1);
    std::vector<std::string> behaviourClasses();

    // ---- okna
    void menuBar();
    void toolbar();
    void hierarchy();
    void inspector();
    void inspectorPlay();
    void worldSettings();
    void sceneView(float dt);
    void gameView(float dt);
    void projectPanel();
    void scriptPanel();
    void consolePanel();
    void animationPanel();
    void graphPanel();
    void dialogs();
    void statusBar();

    // ---- widok sceny
    V3 camFwd() const;
    V3 pivot() const { return camEye + camFwd() * pivotDist; }
    bool ensureTarget(Target& t, int w, int h);
    bool toScreen(V3 p, float& sx, float& sy, float vw, float vh) const;
    void mouseRay(float mx, float my, float vw, float vh, V3& o, V3& d) const;
    bool gizmo(float ox, float oy, float mx, float my, float vw, float vh, bool hovered, bool draw);
    void axisWidget(float ox, float oy, float vw);
    V3 groundAt(float mx, float my, float vw, float vh, float y = 0);

    // ---- zasoby
    void scanAssets();
    Thumb& thumb(const AssetItem& a);
    void makeThumb(const std::string& name, const std::string& kind, Thumb& t);
    void importFile(const std::string& file, bool embed);
    bool assetField(const char* label, Json& obj, const char* key, const char* kind);
    void dropAssetOnScene(const std::string& name, const std::string& kind, V3 at, int targetId);
};

/** Okno wyboru pliku systemu (Windows); gdzie indziej pusty napis = użyj pola tekstowego. */
std::string openFileDialog(const char* filter, bool save, const std::string& def = "");

/** Ikony rysowane wektorowo (bez czcionek z ikonami). */
namespace icons {
void draw(const char* kind, float x, float y, float s, unsigned col);
bool button(const char* id, const char* kind, bool active, const char* tip, float size = 26);
}

}  // namespace vxe
