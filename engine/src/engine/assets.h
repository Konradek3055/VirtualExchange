// Zasoby projektu: obrazy (PNG/JPG/TGA/BMP), modele 3D (glTF 2.0 / GLB, OBJ + MTL) z materiałami, szkieletami
// i animacjami. Pliki czyta funkcja platformy albo dane osadzone w projekcie (base64), nigdy spoza projektu.
#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "../core/vmath.h"

namespace vxe {

struct MeshData;
struct Material;

struct TextureData {
    std::string name;
    int w = 0, h = 0;
    std::vector<uint8_t> rgba;
    int version = 1;
    bool srgb = true;      // kolor (sRGB) czy dane (normalne, szorstkość)
    bool nearest = false;  // piksel-art: bez wygładzania
};

struct ModelNode {
    std::string name;
    int parent = -1;
    V3 t;
    Quat r;
    V3 s{1, 1, 1};
    int group = -1;  // siatki węzła (indeks w ModelAsset::groups)
    int skin = -1;
};

struct ModelPrim { int mesh; int mat; };
struct ModelSkin { std::vector<int> joints; std::vector<M4> invBind; };
struct AnimChannel { int node; int path; int interp; std::vector<float> times, values; };  // path: 0 T, 1 R, 2 S; interp: 0 liniowa, 1 skok, 2 sześcienna
struct AnimClip { std::string name; float duration = 0; std::vector<AnimChannel> ch; };

struct ModelAsset {
    std::string name;
    std::vector<ModelNode> nodes;
    std::vector<std::vector<ModelPrim>> groups;
    std::vector<int> materials;      // indeksy materiałów w Engine
    std::vector<ModelSkin> skins;
    std::vector<AnimClip> clips;
    V3 bmin{-0.5f, -0.5f, -0.5f}, bmax{0.5f, 0.5f, 0.5f};  // granice w pozie spoczynkowej
};

using AssetReader = std::function<bool(const std::string& name, std::vector<uint8_t>& out)>;

namespace assets {

/** Bezpieczna nazwa zasobu: względna, bez "..", bez dysku – projekt nie może czytać plików systemu. */
bool safeName(const std::string& name);
std::string dirOf(const std::string& name);
std::string ext(const std::string& name);
std::string base64Decode(const std::string& s);
std::string base64Encode(const uint8_t* d, size_t n);

bool decodeImage(const std::vector<uint8_t>& bytes, TextureData& out, std::string& err);

/** Wynik importu: siatki, materiały i tekstury trafiają do list silnika (callbacki zwracają indeksy). */
struct Sink {
    std::function<int(MeshData&&)> addMesh;
    std::function<int(const Material&)> addMaterial;
    std::function<int(const std::string& name, bool srgb)> texture;           // tekstura z pliku (z cache)
    std::function<int(const std::string& key, TextureData&&)> addTexture;      // tekstura osadzona w modelu
};

bool loadGltf(const std::string& name, const std::vector<uint8_t>& bytes, const AssetReader& read, Sink& sink, ModelAsset& out, std::string& err);
bool loadObj(const std::string& name, const std::vector<uint8_t>& bytes, const AssetReader& read, Sink& sink, ModelAsset& out, std::string& err);

/** Próbkowanie klipu: lokalne T/R/S węzłów (tablice o rozmiarze nodes, wcześniej wypełnione pozą spoczynkową). */
void sampleClip(const AnimClip& c, float t, std::vector<V3>& T, std::vector<Quat>& R, std::vector<V3>& S);

}  // namespace assets
}  // namespace vxe
