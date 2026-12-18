#include "project.h"
#include "visual.h"

#include <filesystem>
#include <fstream>
#include <iterator>
#include <sstream>
#include <unordered_map>

#include "../core/png.h"

namespace vxe {

namespace project {

Json create(const std::string& name) {
    Json p = Json::parse(R"({"format":"vx-project","version":1,"name":"","settings":{"start_scene":"main","screen_width":360},
      "scenes":{"main":{"environment":{"sky_top":"#4a90d9","sky_bottom":"#cfe6f5","sun":[-0.5,-1,-0.35],"sun_color":"#fff4e0","sun_power":1,
      "ambient":"#8fa6c4","fog":["#cfe6f5",40,150],"shadows":true,"shadow_size":25,"camera":{"pos":[0,6,12],"target":[0,0,0],"fov":60}},
      "entities":[{"id":1,"name":"Podłoga","shape":"plane","pos":[0,0,0],"rot":[0,0,0],"scale":[30,1,30],"color":"#7fa86a","pattern":"noise",
      "pattern_color":"#2e4d2266","pattern_scale":0.5,"body":"static"}]}},
      "scripts":{"main.vx":"def start():\n    pass\n\ndef update(dt):\n    pass\n\ndef draw():\n    pass\n"},"assets":{}})");
    p.set("name", name);
    return p;
}

Json& scene(Json& proj, const std::string& name) {
    std::string sn = name.empty() ? proj["settings"]["start_scene"].str("main") : name;
    return proj.ref("scenes").ref(sn);
}

Json* entity(Json& proj, int id, const std::string& sceneName) {
    for (auto& e : scene(proj, sceneName).ref("entities").items()) if ((int)e["id"].num() == id) return &e;
    return nullptr;
}

int nextId(const Json& proj) {
    int m = 0;
    for (auto& [sn, sc] : proj["scenes"].fields()) for (auto& e : sc["entities"].items()) m = std::max(m, (int)e["id"].num());
    return m + 1;
}

Json newEntity(Json& proj, const std::string& shape) {
    Json e = Json::object();
    int id = nextId(proj);
    e.set("id", id);
    std::string nm = shape;
    if (!nm.empty()) nm[0] = (char)std::toupper((unsigned char)nm[0]);
    e.set("name", nm + " " + std::to_string(id));
    e.set("shape", shape);
    Json pos = Json::array(); pos.push(0.0); pos.push(shape == "plane" ? 0.0 : 1.0); pos.push(0.0);
    e.set("pos", pos);
    Json rot = Json::array(); rot.push(0.0); rot.push(0.0); rot.push(0.0);
    e.set("rot", rot);
    Json sc = Json::array();
    double s = shape == "plane" ? 10 : 1;
    sc.push(s); sc.push(1.0); sc.push(s);
    e.set("scale", sc);
    e.set("color", "#e0e0e0");
    e.set("body", shape == "plane" ? "static" : "none");
    return e;
}

bool load(const std::string& path, Json& out, std::string& err) {
    std::ifstream f(path, std::ios::binary);
    if (!f) { err = "Nie można otworzyć " + path; return false; }
    std::stringstream ss;
    ss << f.rdbuf();
    std::string src = ss.str();
    try {
        if (path.size() > 3 && path.substr(path.size() - 3) == ".vx") {
            // sam skrypt → projekt z jednym plikiem main.vx i pustą sceną
            out = create("Skrypt");
            scene(out).ref("entities") = Json::array();
            out.ref("scripts").set("main.vx", src);
            return true;
        }
        out = Json::parse(src);
        if (out["format"].str() != "vx-project") { err = "To nie jest projekt VX"; return false; }
        return true;
    } catch (std::exception& e) {
        err = e.what();
        return false;
    }
}

bool save(const std::string& path, const Json& proj, std::string& err) {
    std::ofstream f(path, std::ios::binary);
    if (!f) { err = "Nie można zapisać " + path; return false; }
    f << proj.dump(2) << "\n";
    return true;
}

Json check(const Json& proj) {
    Json out = Json::object();
    for (auto& [name, code] : proj["scripts"].fields()) out.set(name, vx::VM::check(code.str()));
    for (auto& [name, g] : proj["graphs"].fields()) {
        std::string err, code = visual::compile(name, g, err);
        out.set("graf " + name, err.empty() ? vx::VM::check(code) : err);
    }
    return out;
}

Json makePrefab(Json& proj, int id, const std::string& sceneName) {
    Json* root = entity(proj, id, sceneName);
    if (!root) return Json();
    // korzeń + wszystkie dzieci (rekurencyjnie), pozycja korzenia względem prefabu = 0
    std::vector<int> ids{id};
    auto& list = scene(proj, sceneName).ref("entities").items();
    for (size_t k = 0; k < ids.size(); k++)
        for (auto& e : list) if ((int)e["parent"].num(0) == ids[k]) ids.push_back((int)e["id"].num());
    Json pf = Json::object(), ents = Json::array();
    for (int i : ids) {
        Json e = *entity(proj, i, sceneName);
        if (i == id) { e.remove("parent"); Json z = Json::array(); z.push(0.0); z.push(0.0); z.push(0.0); e.set("pos", z); }
        ents.push(e);
    }
    pf.set("entities", ents);
    return pf;
}

Json instancePrefab(Json& proj, const std::string& name, V3 at, const std::string& sceneName) {
    const Json& pf = proj["prefabs"][name];
    Json added = Json::array();
    if (!pf.isObj()) return added;
    int next = nextId(proj);
    std::unordered_map<int, int> remap;
    for (auto& e : pf["entities"].items()) remap[(int)e["id"].num()] = next++;
    for (auto& src : pf["entities"].items()) {
        Json e = src;
        e.set("id", remap[(int)src["id"].num()]);
        if (src.has("parent") && remap.count((int)src["parent"].num())) e.set("parent", remap[(int)src["parent"].num()]);
        else {
            Json p = Json::array(); p.push(at.x); p.push(at.y); p.push(at.z);
            e.set("pos", p);
            e.set("prefab", name);
        }
        scene(proj, sceneName).ref("entities").push(e);
        added.push(e["id"]);
    }
    return added;
}

AssetReader folderReader(const std::string& projectPath) {
    std::string dir = assets::dirOf(projectPath);
    return [dir](const std::string& n, std::vector<uint8_t>& out) {
        std::ifstream in(dir + n, std::ios::binary);
        if (!in) return false;
        out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
        return true;
    };
}

std::string assetKind(const std::string& name) {
    std::string e = assets::ext(name);
    if (e == "glb" || e == "gltf" || e == "obj") return "model";
    if (e == "png" || e == "jpg" || e == "jpeg" || e == "tga" || e == "bmp" || e == "gif") return "image";
    if (e == "wav" || e == "mp3" || e == "ogg" || e == "flac") return "sound";
    if (e == "vx") return "script";
    return "other";
}

std::string importAsset(Json& proj, const std::string& projectPath, const std::string& file, bool embed, std::string& err) {
    namespace fs = std::filesystem;
    std::error_code ec;
    fs::path src(file);
    std::ifstream in(file, std::ios::binary);
    if (!in) { err = "Nie można otworzyć " + file; return ""; }
    std::vector<uint8_t> bytes((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    std::string kind = assetKind(file);
    std::string folder = kind == "model" ? "modele/" : kind == "image" ? "tekstury/" : kind == "sound" ? "dzwieki/" : "zasoby/";
    std::string name = folder + src.filename().string();
    Json a = Json::object();
    a.set("type", kind);
    if (embed || projectPath.empty()) {
        if (bytes.size() > 24 * 1024 * 1024) { err = "Plik za duży do osadzenia (ponad 24 MB) – zapisz projekt i dodaj jako plik"; return ""; }
        a.set("data", assets::base64Encode(bytes.data(), bytes.size()));
    } else {
        fs::path dst = fs::path(assets::dirOf(projectPath)) / name;
        fs::create_directories(dst.parent_path(), ec);
        if (fs::absolute(src, ec) != fs::absolute(dst, ec)) fs::copy_file(src, dst, fs::copy_options::overwrite_existing, ec);
        if (ec) { err = "Kopiowanie: " + ec.message(); return ""; }
        // model .gltf: pliki .bin i tekstury z tego samego folderu
        if (assets::ext(file) == "gltf") {
            for (auto& f : fs::directory_iterator(src.parent_path(), ec)) {
                std::string e2 = assets::ext(f.path().string());
                if (e2 == "bin" || assetKind(f.path().string()) == "image")
                    fs::copy_file(f.path(), dst.parent_path() / f.path().filename(), fs::copy_options::overwrite_existing, ec);
            }
        }
        if (assets::ext(file) == "obj") {
            for (auto& f : fs::directory_iterator(src.parent_path(), ec)) {
                std::string e2 = assets::ext(f.path().string());
                if (e2 == "mtl" || assetKind(f.path().string()) == "image")
                    fs::copy_file(f.path(), dst.parent_path() / f.path().filename(), fs::copy_options::overwrite_existing, ec);
            }
        }
    }
    proj.ref("assets").set(name, a);
    return name;
}

}  // namespace project

static Json ok() { Json r = Json::object(); r.set("ok", true); return r; }
static Json fail(const std::string& e) { Json r = Json::object(); r.set("ok", false); r.set("error", e); return r; }

Json Api::handle(const Json& c) {
    std::string cmd = c["cmd"].str();
    try {
        if (cmd == "help") {
            Json r = ok();
            r.set("commands", "new{name} open{path} save{path?} get_project set_project{project} list add{entity} set{id,entity} remove{id} "
                              "env{environment} set_script{file,code} get_script{file} delete_script{file} check run{frames,keys,screenshot,width,height} "
                              "screenshot{path,edit,width,height} assets import_asset{file,embed} add_asset{name,data_base64} remove_asset{name} "
                              "scenes add_scene{name} set_start_scene{name} prefabs make_prefab{id,name} delete_prefab{name} "
                              "graph_nodes set_graph{name,graph} get_graph{name}");
            return r;
        }
        if (cmd == "new") { proj = project::create(c["name"].str("Nowy projekt")); path.clear(); return ok(); }
        if (cmd == "open") {
            std::string err;
            if (!project::load(c["path"].str(), proj, err)) return fail(err);
            path = c["path"].str();
            return ok();
        }
        if (cmd == "save") {
            std::string p = c["path"].str(path);
            if (p.empty()) return fail("Podaj path");
            std::string err;
            if (!project::save(p, proj, err)) return fail(err);
            path = p;
            return ok();
        }
        if (cmd == "get_project") { Json r = ok(); r.set("project", proj); return r; }
        if (cmd == "set_project") {
            if (c["project"]["format"].str() != "vx-project") return fail("project: brak format=vx-project");
            proj = c["project"];
            return ok();
        }
        if (cmd == "list") {
            Json r = ok(), list = Json::array();
            for (auto& e : project::scene(proj)["entities"].items()) {
                Json x = Json::object();
                x.set("id", e["id"]); x.set("name", e["name"]); x.set("shape", e["shape"]); x.set("pos", e["pos"]); x.set("script", e["script"]);
                list.push(x);
            }
            r.set("entities", list);
            return r;
        }
        if (cmd == "add") {
            Json e = project::newEntity(proj, c["entity"]["shape"].str("cube"));
            for (auto& [k, v] : c["entity"].fields()) if (k != "id") e.set(k, v);
            int id = (int)e["id"].num();
            project::scene(proj).ref("entities").push(e);
            Json r = ok(); r.set("id", id); return r;
        }
        if (cmd == "set") {
            Json* e = project::entity(proj, (int)c["id"].num());
            if (!e) return fail("Nie ma obiektu o id " + std::to_string((int)c["id"].num()));
            for (auto& [k, v] : c["entity"].fields()) if (k != "id") e->set(k, v);
            return ok();
        }
        if (cmd == "remove") {
            auto& list = project::scene(proj).ref("entities").items();
            int id = (int)c["id"].num();
            for (size_t i = 0; i < list.size(); i++) if ((int)list[i]["id"].num() == id) { list.erase(list.begin() + i); return ok(); }
            return fail("Nie ma takiego obiektu");
        }
        if (cmd == "env") {
            Json& env = project::scene(proj).ref("environment");
            for (auto& [k, v] : c["environment"].fields()) env.set(k, v);
            return ok();
        }
        if (cmd == "set_script") {
            std::string f = c["file"].str();
            if (f.empty()) return fail("Podaj file (np. main.vx)");
            proj.ref("scripts").set(f, c["code"].str());
            Json r = ok();
            std::string err = vx::VM::check(c["code"].str());
            if (!err.empty()) r.set("syntax_error", err);
            return r;
        }
        if (cmd == "assets") {
            Json r = ok(), list = Json::array();
            for (auto& [n, a] : proj["assets"].fields()) {
                Json x = Json::object();
                x.set("name", n); x.set("type", a["type"].str(project::assetKind(n))); x.set("embedded", a["data"].isStr());
                list.push(x);
            }
            r.set("assets", list);
            return r;
        }
        if (cmd == "import_asset") {
            std::string err, name = project::importAsset(proj, path, c["file"].str(), c["embed"].boolean(path.empty()), err);
            if (name.empty()) return fail(err);
            Json r = ok(); r.set("name", name); return r;
        }
        if (cmd == "add_asset") {
            std::string n = c["name"].str();
            if (!assets::safeName(n)) return fail("Zła nazwa zasobu (względna, bez ..)");
            Json a = Json::object();
            a.set("type", project::assetKind(n));
            a.set("data", c["data_base64"].str());
            proj.ref("assets").set(n, a);
            return ok();
        }
        if (cmd == "remove_asset") { proj.ref("assets").remove(c["name"].str()); return ok(); }
        if (cmd == "scenes") {
            Json r = ok(), list = Json::array();
            for (auto& [n, sc] : proj["scenes"].fields()) list.push(n);
            r.set("scenes", list);
            r.set("start_scene", proj["settings"]["start_scene"].str("main"));
            return r;
        }
        if (cmd == "add_scene") {
            std::string n = c["name"].str();
            if (n.empty() || proj["scenes"].has(n)) return fail("Podaj nową nazwę sceny");
            Json sc = project::scene(proj);   // kopia środowiska bieżącej sceny, bez obiektów
            sc.set("entities", Json::array());
            proj.ref("scenes").set(n, sc);
            return ok();
        }
        if (cmd == "set_start_scene") {
            if (!proj["scenes"].has(c["name"].str())) return fail("Nie ma takiej sceny");
            proj.ref("settings").set("start_scene", c["name"].str());
            return ok();
        }
        if (cmd == "prefabs") {
            Json r = ok(), list = Json::array();
            for (auto& [n, p] : proj["prefabs"].fields()) list.push(n);
            r.set("prefabs", list);
            return r;
        }
        if (cmd == "make_prefab") {
            Json pf = project::makePrefab(proj, (int)c["id"].num());
            if (!pf.isObj()) return fail("Nie ma obiektu o id " + std::to_string((int)c["id"].num()));
            std::string n = c["name"].str(pf["entities"][0]["name"].str("Prefab"));
            proj.ref("prefabs").set(n, pf);
            Json r = ok(); r.set("name", n); return r;
        }
        if (cmd == "delete_prefab") { proj.ref("prefabs").remove(c["name"].str()); return ok(); }
        if (cmd == "graph_nodes") { Json r = ok(); r.set("nodes", visual::defsJson()); return r; }
        if (cmd == "set_graph") {
            if (!c["graph"].isObj()) return fail("Podaj graph: {nodes:[...], links:[...]}");
            proj.ref("graphs").set(c["name"].str("graf"), c["graph"]);
            std::string err, code = visual::compile(c["name"].str("graf"), c["graph"], err);
            Json r = err.empty() ? ok() : fail(err);
            r.set("class", visual::className(c["name"].str("graf")));
            r.set("code", code);
            return r;
        }
        if (cmd == "get_graph") { Json r = ok(); r.set("graph", proj["graphs"][c["name"].str()]); return r; }
        if (cmd == "get_script") { Json r = ok(); r.set("code", proj["scripts"][c["file"].str()]); return r; }
        if (cmd == "delete_script") { proj.ref("scripts").remove(c["file"].str()); return ok(); }
        if (cmd == "check") { Json r = ok(); r.set("scripts", project::check(proj)); return r; }
        if (cmd == "run" || cmd == "screenshot") {
            int w = (int)c["width"].num(720), h = (int)c["height"].num(1280);
            int frames = (int)c["frames"].num(cmd == "run" ? 120 : 1);
            bool edit = c["edit"].boolean(false);
            Engine eng;
            eng.setTouchUi(c["touch_ui"].boolean(false));
            if (!path.empty()) eng.setAssetReader(project::folderReader(path));
            std::string err = eng.loadProject(proj, edit);
            std::vector<uint8_t> px;
            for (int i = 0; i < frames && err.empty(); i++) {
                Input in;
                // wejście sterujące: {"keys": ["right","space"]} na cały test albo {"timeline":[{"from":0,"to":30,"keys":[...]}]}
                for (auto& k : c["keys"].items()) in.keysDown.push_back(k.str());
                for (auto& t : c["timeline"].items())
                    if (i >= t["from"].num() && i < t["to"].num(1e9)) for (auto& k : t["keys"].items()) in.keysDown.push_back(k.str());
                eng.frame(1.0f / 60, w, h, in);
                if (!eng.error().empty()) err = eng.error();
            }
            Json r = Json::object();
            r.set("ok", err.empty());
            if (!err.empty()) r.set("error", err);
            Json log = Json::array();
            for (auto& l : eng.log()) log.push(l);
            r.set("log", log);
            r.set("entities", (double)eng.entityCount());
            std::string shot = c["screenshot"].str(c["path"].str());
            if (!shot.empty() && render) {
                px = render(eng, w, h);
                if (!px.empty() && writePng(shot, w, h, px.data(), true)) r.set("screenshot", shot);
            }
            return r;
        }
        return fail("Nieznane polecenie '" + cmd + "' (spróbuj {\"cmd\":\"help\"})");
    } catch (std::exception& e) {
        return fail(e.what());
    }
}

}  // namespace vxe
