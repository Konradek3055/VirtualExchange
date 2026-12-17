// Projekt VX: operacje na dokumencie .vxp (wspólne dla edytora, API dla AI i Androida) + API poleceń JSON.
#pragma once

#include <functional>
#include <string>
#include <vector>

#include "../core/json.h"
#include "../engine/engine.h"

namespace vxe {

namespace project {
Json create(const std::string& name);
Json& scene(Json& proj, const std::string& name = "");
Json* entity(Json& proj, int id, const std::string& sceneName = "");
int nextId(const Json& proj);
Json newEntity(Json& proj, const std::string& shape);
bool load(const std::string& path, Json& out, std::string& err);
bool save(const std::string& path, const Json& proj, std::string& err);
/** Sprawdza składnię wszystkich skryptów: {plik: błąd} (puste = OK). */
Json check(const Json& proj);
/** Prefab z obiektu i jego dzieci: {"entities":[...]} (korzeń w punkcie 0,0,0). */
Json makePrefab(Json& proj, int id, const std::string& sceneName = "");
/** Wstawia prefab do sceny w punkcie at; zwraca listę nowych id (pierwsze = korzeń). */
Json instancePrefab(Json& proj, const std::string& name, V3 at, const std::string& sceneName = "");
/** Czytnik zasobów: pliki względem folderu projektu (projectPath = ścieżka pliku .vxp). */
AssetReader folderReader(const std::string& projectPath);
/** Dodaje plik do projektu: kopiuje do folderu projektu (assets/...) albo osadza w JSON (embed=true). Zwraca nazwę zasobu. */
std::string importAsset(Json& proj, const std::string& projectPath, const std::string& file, bool embed, std::string& err);
/** Rodzaj zasobu po rozszerzeniu: model, image, sound, script, other. */
std::string assetKind(const std::string& name);
}  // namespace project

/**
 * API dla AI i narzędzi: jedno polecenie JSON → jedna odpowiedź JSON.
 * Przykład: {"cmd":"add","entity":{"shape":"cube","pos":[0,1,0]}} → {"ok":true,"id":3}
 */
class Api {
public:
    using Render = std::function<std::vector<uint8_t>(Engine&, int w, int h)>;
    explicit Api(Render r) : render(std::move(r)) {}
    Json handle(const Json& cmd);
    Json proj = project::create("Nowy projekt");
    std::string path;

private:
    Render render;
};

}  // namespace vxe
