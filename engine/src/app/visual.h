// Skrypty wizualne VX: graf węzłów (PC – jak Blueprinty) albo bloki (telefon – jak Scratch). Ten sam format
// w projekcie: project.graphs[nazwa] = {"nodes":[{id,type,x,y,params}], "links":[{from,out,to,in}]}.
// Graf kompiluje się do zwykłej klasy zachowania VX „Graf_<nazwa>” – działa jak skrypt pisany ręcznie.
#pragma once

#include <string>
#include <vector>

#include "../core/json.h"

namespace vxe {
namespace visual {

enum class PinType { Exec, Number, Bool, Text, Object, Any };

struct Pin { std::string name; PinType type; std::string param; };   // param: nazwa parametru węzła dla wartości domyślnej
struct Param { std::string key, label, kind, def; };                // kind: number, text, bool, key, choice:a|b|c, asset:model|image|sound|prefab|scene

struct NodeDef {
    std::string type, title, category, help;   // category: event, action, flow, data
    bool execIn = false;
    std::vector<std::string> execOuts;
    std::vector<Pin> ins, outs;
    std::vector<Param> params;
};

const std::vector<NodeDef>& nodeDefs();
const NodeDef* def(const std::string& type);
/** Definicje węzłów jako JSON (dla edytora bloków na Androidzie). */
Json defsJson();
/** Nazwa klasy dla grafu. */
std::string className(const std::string& graphName);
/** Kod VX klasy zachowania z grafu; błędy (np. pętla danych) trafiają do err. */
std::string compile(const std::string& graphName, const Json& graph, std::string& err);

}  // namespace visual
}  // namespace vxe
