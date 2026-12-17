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
