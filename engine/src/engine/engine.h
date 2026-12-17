// VirtualExchange Engine – silnik gier 2D/3D sterowany skryptami VX.
//
// Warstwy: Engine (scena, fizyka, skrypty, wejście, dźwięk – bez grafiki) → FrameData (co narysować)
// → Renderer (OpenGL ES 3 / OpenGL 3.3). Platforma (Android, PC, tryb bez okna) podaje czas, ekran i dotyk.
#pragma once

#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

#include "../core/json.h"
#include "../core/vmath.h"
#include "../vx/vx.h"

namespace vxe {

enum Mesh : int { MESH_CUBE, MESH_SPHERE, MESH_PLANE, MESH_CYLINDER, MESH_CONE, MESH_PYRAMID, MESH_DISC, MESH_TORUS, MESH_CAPSULE, MESH_BUILTIN_COUNT };

struct MeshData {
    std::vector<float> verts;       // x y z nx ny nz
    std::vector<uint32_t> idx;
    int version = 1;
    V3 bmin{-0.5f, -0.5f, -0.5f}, bmax{0.5f, 0.5f, 0.5f};
};

MeshData buildMesh(int kind);

/** Materiał: kolor, połysk, metaliczność, wzór proceduralny (bez tekstur – liczony w shaderze). */
struct Material {
    float rough = 0.6f, metal = 0.0f;
    int pattern = 0;               // 0 brak, 1 szachownica, 2 siatka, 3 szum, 4 paski, 5 cegły, 6 drewno, 7 kafelki
    Color patColor{0, 0, 0, 0.25f};
    float patScale = 1;
};

struct Item3D { int mesh; M4 model; Color color; float emissive = 0; bool lit = true; Material mat{}; bool castShadow = true; };

struct V2 { float x, y, u, v; uint32_t rgba; };

/** Wszystko, czego renderer potrzebuje do narysowania klatki. */
struct FrameData {
    int width = 1, height = 1;              // piksele
    float virtW = 360, virtH = 640;         // jednostki 2D skryptu
    Color skyTop{0.35f, 0.55f, 0.85f}, skyBottom{0.75f, 0.85f, 0.95f};
    bool has3D = false;
    M4 view, proj;
    V3 camPos;
    V3 sunDir{-0.4f, -1.0f, -0.3f};
    Color sunColor{1, 0.97f, 0.9f};
    Color ambient{0.35f, 0.38f, 0.45f};
    Color fogColor{0.75f, 0.85f, 0.95f};
    float fogNear = 40, fogFar = 160;
    std::vector<Item3D> items;
    std::vector<Item3D> shadows;            // „plamy” cieni (gdy brak mapy cieni)
    bool shadowMap = true;                  // prawdziwe cienie od słońca
    V3 shadowCenter;
    float shadowSize = 25;
    bool sunDisc = true;
    float exposure = 1.0f;
    std::vector<float> particles;           // x y z rozmiar r g b a (kwadraty zwrócone do kamery)
    std::vector<V2> tris2d;                 // trójkąty 2D (współrzędne wirtualne, y w dół)
};

struct Touch { int id; float x, y; bool down; };

struct Input {
    std::vector<Touch> touches;             // piksele
    std::vector<std::string> keysDown;      // klawiatura (PC): "left", "space", "w"...
    float stickX = 0, stickY = 0;           // pad sprzętowy
    bool a = false, b = false;
};

struct Entity;

class Engine {
public:
    Engine();
    ~Engine();

    /** Ładuje skrypt gry (język VX). Zwraca pusty napis albo błąd. */
    std::string load(const std::string& source);
    /**
     * Ładuje projekt (format project.vxp – patrz docs/FORMAT.md): ustawienia świata, obiekty sceny, skrypty.
     * editMode: tryb edytora – skrypty nie są wykonywane, fizyka stoi, kamera należy do edytora.
     */
    std::string loadProject(const Json& project, bool editMode = false, const std::string& scene = "");
    /** Ustawia pola obiektu z jego opisu JSON (edytor: Inspector). */
    void applyEntityJson(int id, const Json& e);
    void addEntityJson(const Json& e);
    void removeEntity(int id);
    /** Promień z piksela ekranu → id obiektu (0 = nic). */
    int pick(float px, float py);
    void setEditorCamera(V3 pos, V3 target, float fovDeg) { camPos = pos; camTarget = target; fov = fovDeg; scene3D = true; follow = nullptr; }
    void setSelected(int id) { selectedId = id; }
    bool isEditMode() const { return editMode; }
    /** Ekran dotykowy: wirtualny pad z use_pad() jest rysowany i obsługiwany (PC: klawiatura/pad sprzętowy). */
    void setTouchUi(bool on) { touchUi = on; }
    /** Jedna klatka: dt w sekundach, rozmiar ekranu w pikselach. */
    void frame(float dt, int width, int height, const Input& in);
    const FrameData& frameData() const { return fd; }
    const std::string& error() const { return err; }
    const std::vector<std::string>& log() const { return logLines; }
    /** Zdarzenia dźwiękowe od ostatniego odczytu (np. "sfx:jump", "tone:440:0.2:square", "music:123:0.8"). */
    std::vector<std::string> takeAudio();
    std::vector<MeshData>& meshes() { return meshList; }
    size_t entityCount() const { return ents.size(); }
    vx::VM& vm() { return *vmp; }

private:
    friend struct Bind;
    std::unique_ptr<vx::VM> vmp;
    FrameData fd;
    std::string err;
    std::vector<std::string> logLines;
    std::vector<std::string> audio;
    std::vector<MeshData> meshList;
    std::vector<std::unique_ptr<Entity>> ents;
    vx::ObjClass* entityClass = nullptr;
    bool started = false;
    bool editMode = false;
    bool touchUi = true;
    int selectedId = 0;
    void applyEnvironment(const Json& env);
    vx::Value callNative(const char* name, std::vector<vx::Value> args, std::vector<std::pair<std::string, vx::Value>> kw = {});
    vx::Value jsonToValue(const Json& j);
    double time = 0;
    long frameNo = 0;
    float dt = 0;

    // kamera i świat
    V3 camPos{0, 4, 10}, camTarget{0, 0, 0};
    float fov = 60;
    Entity* follow = nullptr;
    float followDist = 8, followHeight = 4, followSmooth = 6;
    bool camFollowRot = true;
    float gravity = 20;
    bool scene3D = false;

    struct Particle { V3 pos, vel; float life, maxLife, size0, size1, grav, drag; Color c0, c1; };
    std::vector<Particle> parts;
    bool shadowsOn = true;
    float shadowSize = 25;

    // 2D
    float virtW = 360;
    bool padOn = false;
    int padButtons = 2;
    struct PadState { bool left, right, up, down, a, b; float sx, sy; } pad{};
    std::vector<std::pair<float, float>> tapsNow;
    std::vector<std::pair<float, float>> touchesNow;
    std::vector<int> prevTouchIds;
    Input input;

    void bind();
    void sync();
    void physics(float dt);
    void build3D();
    void updatePad();
    void drawPad();
    void callHook(const char* name, std::vector<vx::Value> args);
    void scriptError(const std::string& e);
    void destroyMarked();

public:
    // ---- rysowanie 2D (używane przez wiązania)
    void rect(float x, float y, float w, float h, uint32_t c);
    void tri(float x1, float y1, float x2, float y2, float x3, float y3, uint32_t c);
    void circle(float x, float y, float r, uint32_t c, int seg = 32);
    void line(float x1, float y1, float x2, float y2, float w, uint32_t c);
    float text(const std::string& s, float x, float y, float size, uint32_t c, int align);
    float textWidth(const std::string& s, float size);
};

/** Obiekt sceny (dane silnika; skrypt widzi go jako obiekt klasy Entity). */
struct Entity {
    vx::ObjInst* inst = nullptr;
    int mesh = MESH_CUBE;
    V3 pos, rot, scale{1, 1, 1}, vel;
    Color color;
    float emissive = 0;
    bool visible = true, shadow = true, lit = true;
    Material mat;
    int body = 0;                // 0 brak, 1 dynamiczne, 2 statyczne, 3 kinematyczne
    float grav = 1, bounce = 0, friction = 0.85f;
    bool onGround = false;
    bool dead = false;
    Entity* parent = nullptr;
    M4 world;
    std::vector<Entity*> contacts;
    V3 aabbMin() const;
    V3 aabbMax() const;
};

uint32_t packColor(Color c);

}  // namespace vxe
