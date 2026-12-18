// VirtualExchange Engine – silnik gier 2D/3D sterowany skryptami VX.
//
// Warstwy: Engine (scena, fizyka, skrypty, wejście, dźwięk – bez grafiki) → FrameData (co narysować)
// → Renderer (OpenGL ES 3 / OpenGL 3.3). Platforma (Android, PC, tryb bez okna) podaje czas, ekran i dotyk.
#pragma once

#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

#include "../audio/audio.h"
#include "../core/json.h"
#include "../core/vmath.h"
#include "../vx/vx.h"
#include "assets.h"

namespace vxe {

enum Mesh : int { MESH_CUBE, MESH_SPHERE, MESH_PLANE, MESH_CYLINDER, MESH_CONE, MESH_PYRAMID, MESH_DISC, MESH_TORUS, MESH_CAPSULE, MESH_BUILTIN_COUNT };

struct MeshData {
    std::vector<float> verts;       // x y z nx ny nz u v
    std::vector<float> skin;        // skórowanie: 4 indeksy kości + 4 wagi na wierzchołek (puste = brak)
    std::vector<uint32_t> idx;
    int version = 1;
    V3 bmin{-0.5f, -0.5f, -0.5f}, bmax{0.5f, 0.5f, 0.5f};
};

MeshData buildMesh(int kind);

/** Materiał PBR: kolor, szorstkość, metaliczność, tekstury (kolor, normalne, metal/szorstkość, świecenie, AO),
 *  przezroczystość i wzory proceduralne (liczone w shaderze, bez tekstur). */
struct Material {
    Color base{1, 1, 1, 1};
    float rough = 0.6f, metal = 0.0f;
    int pattern = 0;               // 0 brak, 1 szachownica, 2 siatka, 3 szum, 4 paski, 5 cegły, 6 drewno, 7 kafelki
    Color patColor{0, 0, 0, 0.25f};
    float patScale = 1;
    int texAlbedo = -1, texNormal = -1, texMR = -1, texEmissive = -1, texOcc = -1;
    Color emissive{0, 0, 0, 1};
    float normalScale = 1;
    float uvScale[2] = {1, 1};
    int alpha = 0;                 // 0 nieprzezroczysty, 1 wycinany (cutoff), 2 mieszany
    float cutoff = 0.5f;
    bool doubleSided = true, unlit = false;
};

struct Item3D {
    int mesh; M4 model; Color color; float emissive = 0; bool lit = true; Material mat{}; bool castShadow = true;
    int boneOffset = -1, boneCount = 0;    // skórowanie: macierze kości w FrameData::bones
    float depth = 0;                       // odległość od kamery (sortowanie przezroczystych)
    bool selected = false;                 // obrys zaznaczenia (edytor)
};

/** Światło punktowe albo reflektor (stożek). */
struct Light { V3 pos, dir{0, -1, 0}; Color color{1, 1, 1, 1}; float intensity = 1, range = 10, inner = 0, outer = -1; int type = 0; };

/** Wsad 2D: trójkąty od start do start+count z jedną teksturą (-1 = atlas czcionki/kształty). */
struct Batch2D { int tex; uint32_t start, count; };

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
    std::vector<Batch2D> batches2d;         // tekstury dla kolejnych odcinków tris2d
    std::vector<float> bones;               // macierze kości (16 liczb na kość) dla wszystkich skórowanych obiektów
    std::vector<Light> lights;
    float bloom = 0.0f, bloomThreshold = 0.85f;
    float vignette = 0.0f;
    float ssao = 0.0f;                      // przybliżone zacienienie otoczenia (siła 0–1)
    bool grid = false;                      // siatka podłogi (widok sceny w edytorze)
    std::vector<std::pair<V3, V3>> lines;   // linie pomocnicze (edytor: kolidery, światła)
    std::vector<Color> lineColors;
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
    std::vector<TextureData>& textures() { return texList; }
    /** Funkcja czytająca pliki zasobów projektu (PC: folder projektu, Android: pliki gry). */
    void setAssetReader(AssetReader r) { reader = std::move(r); }
    /** Zasoby osadzone w projekcie (base64 z project.assets) – czytane przed plikami. */
    bool readAsset(const std::string& name, std::vector<uint8_t>& out);
    int modelIndex(const std::string& name);
    int textureIndex(const std::string& name, bool srgb = true);
    const ModelAsset* model(int i) const { return i >= 0 && i < (int)models.size() ? &models[i] : nullptr; }
    audio::Mixer& mixer() { return mix; }
    /** Widok sceny w edytorze: siatka, ikony świateł, obrysy koliderów. */
    void setEditorOverlay(bool on) { overlay = on; }
    /** Stan obiektu na żywo (Inspector w trybie Play): pola jak w projekcie. */
    Json entityJson(int id);
    /** Lista obiektów sceny na żywo: [{id, name, parent, kind}] (hierarchia w trybie Play, także obiekty z spawn()). */
    Json listEntities();
    /** Podgląd animacji w edytorze: klip, czas (s), prędkość (0 = stoi). */
    void animPreview(int id, const std::string& clip, float time, float speed);
    float animTime(int id);
    /** Macierz świata obiektu (po ostatniej klatce) – uchwyty edytora dla obiektów z rodzicem. */
    bool entityWorld(int id, M4& out);
    V3 entityBoundsMin(int id);
    V3 entityBoundsMax(int id);
    /** Materiał z indeksu (import modeli). */
    std::vector<Material>& materials() { return matList; }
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
    std::vector<TextureData> texList;
    std::vector<Material> matList;
    std::vector<ModelAsset> models;
    std::unordered_map<std::string, int> modelByName, texByName;
    std::unordered_map<std::string, std::string> embedded;   // nazwa → bajty (zasoby osadzone w projekcie)
    std::unordered_map<std::string, std::shared_ptr<const std::vector<uint8_t>>> soundCache;
    AssetReader reader;
    audio::Mixer mix;
    bool overlay = false;
    struct Joint { Entity* a; Entity* b; float length, stiffness; };
    std::vector<Joint> joints;
    std::shared_ptr<const std::vector<uint8_t>> soundBytes(const std::string& name);
    struct Positional { int id; Entity* e; float vol, range; };
    std::vector<Positional> positional;     // dźwięki przypięte do obiektów (głośność i panorama z położenia)
    void updatePositional();
    int musicId = 0;
    Json project;                           // wczytany projekt (sceny, prefaby) – dla load_scene / spawn_prefab
    std::string sceneName, pendingScene;
    vx::Value instantiate(const Json& prefab, V3 at);
    int nextRuntimeId = 1000000;
    void animate(Entity* e, float dt);
    void emitAudio(const std::string& ev);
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
    void loadSceneNow(const std::string& name);
    void startSounds(const Json& entities);
    Entity* findById(int id);
    void attachScript(Entity* e, const std::string& cls);

public:
    // ---- rysowanie 2D (używane przez wiązania)
    void rect(float x, float y, float w, float h, uint32_t c);
    void tri(float x1, float y1, float x2, float y2, float x3, float y3, uint32_t c);
    void circle(float x, float y, float r, uint32_t c, int seg = 32);
    void line(float x1, float y1, float x2, float y2, float w, uint32_t c);
    float text(const std::string& s, float x, float y, float size, uint32_t c, int align);
    float textWidth(const std::string& s, float size);
    void sprite(int tex, float x, float y, float w, float h, float rot, uint32_t c, float u0, float v0, float u1, float v1);
private:
    void use2DTex(int tex);
};

/** Obiekt sceny (dane silnika; skrypt widzi go jako obiekt klasy Entity). */
struct Entity {
    vx::ObjInst* inst = nullptr;
    int mesh = MESH_CUBE;
    // model 3D (glTF/OBJ) i animacja szkieletowa
    int model = -1;
    std::string modelName, texName, normalName;
    int tex = -1, normalTex = -1;
    float uvScale = 1;
    struct Track { int clip = -1; float time = 0, speed = 1; bool loop = true; float weight = 1; };
    Track anim, prevAnim;             // bieżący klip i poprzedni (przenikanie)
    float fade = 0, fadeLen = 0;
    std::vector<M4> nodeWorld;        // macierze węzłów modelu (przestrzeń modelu)
    bool animDirty = true;
    int boneNode = -1;                // przyczepienie do kości rodzica (parent_bone)
    std::string boneName;
    // światło
    int light = 0;                    // 0 brak, 1 punktowe, 2 reflektor
    Color lightColor;
    float intensity = 1, range = 10, spotAngle = 35;
    // fizyka
    int collider = 0;                 // 0 pudełko (obrócone), 1 kula, 2 kapsuła, 3 brak
    bool trigger = false;
    float mass = 1;
    std::vector<Entity*> triggerNow, triggerPrev;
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
    V3 halfExt() const;               // połówki wymiarów pudełka (z modelem: granice modelu × skala)
    V3 center() const;                // środek kolidera w świecie
    V3 lmin{-0.5f, -0.5f, -0.5f}, lmax{0.5f, 0.5f, 0.5f};   // granice lokalne (siatka albo model)
};

uint32_t packColor(Color c);

}  // namespace vxe
