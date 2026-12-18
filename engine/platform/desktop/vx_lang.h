// Język VX dla edytora kodu: kolorowanie (słowa kluczowe, API silnika, klasy) i podpowiedzi zależne od kontekstu
// (po „e.” – metody i pola obiektu, po „math.” – funkcje matematyczne, po „self.” – pola klasy z pliku).
#pragma once

#include <regex>
#include <set>
#include <string>
#include <vector>

#include "TextEditor.h"

namespace vxe {
namespace vxlang {

struct Item { const char* name; const char* sig; };

inline const std::vector<Item>& keywords() {
    static std::vector<Item> v = {{"def", "def nazwa(...):"}, {"class", "class Nazwa(Behaviour):"}, {"if", ""}, {"elif", ""}, {"else", ""}, {"while", ""},
        {"for", "for x in ...:"}, {"in", ""}, {"return", ""}, {"break", ""}, {"continue", ""}, {"pass", ""}, {"and", ""}, {"or", ""}, {"not", ""},
        {"is", ""}, {"None", ""}, {"True", ""}, {"False", ""}, {"global", ""}, {"nonlocal", ""}, {"import", "import math / random / engine"},
        {"from", ""}, {"as", ""}, {"lambda", "lambda x: ..."}, {"del", ""}, {"try", ""}, {"except", ""}, {"finally", ""}, {"raise", ""}};
    return v;
}

inline const std::vector<Item>& globals() {
    static std::vector<Item> v = {
        {"start", "def start():  – raz na początku"}, {"update", "def update(dt):  – co klatkę"}, {"draw", "def draw():  – rysowanie 2D"},
        {"spawn", "spawn(shape|\"model.glb\", x, y, z, size=, color=, body=, …)"}, {"spawn_prefab", "spawn_prefab(nazwa, x, y, z)"},
        {"find", "find(nazwa) → obiekt"}, {"with_tag", "with_tag(tag) → lista"}, {"entities", "entities() → lista"}, {"clear_scene", "clear_scene()"},
        {"camera", "camera(x, y, z, tx, ty, tz, fov=)"}, {"camera_follow", "camera_follow(obj, distance=8, height=4)"},
        {"sun", "sun(dx, dy, dz, color=, power=)"}, {"ambient", "ambient(kolor)"}, {"sky", "sky(góra, horyzont)"}, {"background", "background(kolor)"},
        {"fog", "fog(kolor, od, do)"}, {"shadows", "shadows(True, size=25)"}, {"exposure", "exposure(1.0)"}, {"sun_disc", "sun_disc(True)"},
        {"bloom", "bloom(siła, próg)"}, {"vignette", "vignette(siła)"}, {"ambient_occlusion", "ambient_occlusion(siła)"},
        {"emit", "emit(x, y, z, count=, color=, speed=, life=)"}, {"gravity", "gravity(20)"}, {"raycast", "raycast(x,y,z, dx,dy,dz, max) → trafienie"},
        {"joint", "joint(a, b, length=, stiffness=)"}, {"unjoint", "unjoint(a)"}, {"load_scene", "load_scene(nazwa)"}, {"scene_name", "scene_name()"},
        {"screen", "screen(szerokość)"}, {"width", "width()"}, {"height", "height()"}, {"rect", "rect(x, y, w, h, kolor)"},
        {"circle", "circle(x, y, r, kolor)"}, {"line", "line(x1, y1, x2, y2, kolor, grubość)"}, {"tri", "tri(x1,y1,x2,y2,x3,y3,kolor)"},
        {"poly", "poly(punkty, kolor)"}, {"text", "text(napis, x, y, rozmiar, kolor)"}, {"text_width", "text_width(napis, rozmiar)"},
        {"sprite", "sprite(obraz, x, y, w, h, cols=, frame=, flip=)"}, {"image_size", "image_size(obraz) → (w, h)"}, {"pixel_art", "pixel_art(obraz)"},
        {"use_pad", "use_pad(True)"}, {"pad", "pad() → (x, y)"}, {"taps", "taps() → lista"}, {"touches", "touches() → lista"},
        {"key", "key(\"left\") → True/False"}, {"sfx", "sfx(\"jump\")"}, {"tone", "tone(hz, sekundy)"}, {"music", "music(seed, quality)"},
        {"stop_music", "stop_music()"}, {"play_sound", "play_sound(plik, volume=, loop=, pitch=) → id"}, {"play_music", "play_music(plik, volume=)"},
        {"stop_sound", "stop_sound(id)"}, {"sound_playing", "sound_playing(id)"}, {"volume", "volume(0.9)"}, {"time", "time() → sekundy"},
        {"after", "after(sekundy, funkcja)"}, {"every", "every(sekundy, funkcja)"}, {"tween", "tween(obj, pole, do, czas)"}, {"cancel", "cancel(id)"},
        {"print", "print(...)"}, {"len", "len(x)"}, {"range", "range(n)"}, {"min", "min(a, b)"}, {"max", "max(a, b)"}, {"abs", "abs(x)"},
        {"round", "round(x)"}, {"int", "int(x)"}, {"float", "float(x)"}, {"str", "str(x)"}, {"list", "list()"}, {"dict", "dict()"},
        {"set", "set() / {a, b} – zbiór"}, {"sorted", "sorted(x, key=, reverse=)"}, {"enumerate", "enumerate(x)"}, {"zip", "zip(a, b)"},
        {"isinstance", "isinstance(x, Klasa)"}, {"clamp", "clamp(x, min, max)"}, {"lerp", "lerp(a, b, t)"},
        {"on", "on(\"zdarzenie\", funkcja)  albo  @on(\"zdarzenie\")"}, {"send", "send(\"zdarzenie\", *args) → ile odbiorców"},
        {"off", "off(\"zdarzenie\", funkcja=None)"},
        {"Error", "class MojBlad(Error):  /  except Error as e: e.message"}, {"ValueError", "ValueError(komunikat)"},
        {"TypeError", "TypeError(komunikat)"}, {"KeyError", "KeyError(komunikat)"}, {"IndexError", "IndexError(komunikat)"},
        {"ZeroDivisionError", "dzielenie przez zero"}, {"AttributeError", "brak atrybutu"},
        {"Behaviour", "class X(Behaviour): – zachowanie obiektu"}, {"Vec3", "Vec3(x, y, z)"}, {"self", ""}, {"math", "import math"}, {"random", "import random"}};
    return v;
}

inline const std::vector<Item>& members() {
    static std::vector<Item> v = {
        {"x", "pozycja"}, {"y", "pozycja"}, {"z", "pozycja"}, {"rx", "obrót °"}, {"ry", "obrót °"}, {"rz", "obrót °"}, {"sx", "skala"}, {"sy", "skala"},
        {"sz", "skala"}, {"vx", "prędkość"}, {"vy", "prędkość"}, {"vz", "prędkość"}, {"color", "kolor"}, {"visible", "widoczny"}, {"body", "none/static/dynamic/kinematic"},
        {"model", "\"plik.glb\""}, {"texture", "\"obraz.png\""}, {"normal_map", "\"obraz_n.png\""}, {"uv_scale", "powtórzenia tekstury"},
        {"roughness", "0–1"}, {"metal", "0–1"}, {"emissive", "świecenie"}, {"pattern", "wzór"}, {"light", "point/spot"}, {"intensity", "natężenie"},
        {"range", "zasięg światła"}, {"spot_angle", "kąt reflektora"}, {"collider", "box/sphere/capsule/none"}, {"trigger", "strefa"}, {"mass", "masa"},
        {"bounce", "odbicie"}, {"friction", "tarcie"}, {"gravity", "mnożnik grawitacji"}, {"on_ground", "stoi na ziemi"}, {"parent", "rodzic"},
        {"parent_bone", "kość rodzica"}, {"name", "nazwa"}, {"tag", "tag"}, {"anim", "bieżąca animacja"},
        {"destroy", "destroy()"}, {"look_at", "look_at(obj albo x, y, z)"}, {"forward", "forward() → (x, y, z)"}, {"right", "right() → (x, y, z)"},
        {"distance", "distance(obj) → liczba"}, {"touching", "touching(obj) → True/False"}, {"push", "push(vx, vy, vz)"}, {"add", "add(Zachowanie())"},
        {"play", "play(\"Run\", fade=0.25, speed=1, loop=True)"}, {"stop_anim", "stop_anim()"}, {"animations", "animations() → lista"},
        {"anim_time", "anim_time()"}, {"anim_done", "anim_done()"}, {"bone", "bone(\"Head\") → (x, y, z)"}, {"bones", "bones() → lista"},
        {"size", "size() → (w, h, d)"}, {"play_sound", "play_sound(plik, volume=, loop=, range=)"}};
    return v;
}

inline const std::vector<Item>& mathItems() {
    static std::vector<Item> v = {{"sin", "sin(x)"}, {"cos", "cos(x)"}, {"tan", "tan(x)"}, {"atan2", "atan2(y, x)"}, {"sqrt", "sqrt(x)"},
        {"pi", "π"}, {"floor", "floor(x)"}, {"ceil", "ceil(x)"}, {"radians", "radians(°)"}, {"degrees", "degrees(rad)"}, {"hypot", "hypot(x, y)"},
        {"pow", "pow(x, y)"}, {"exp", "exp(x)"}, {"log", "log(x)"}, {"asin", "asin(x)"}, {"acos", "acos(x)"}, {"atan", "atan(x)"}};
    return v;
}

inline const std::vector<Item>& randomItems() {
    static std::vector<Item> v = {{"random", "random() → 0–1"}, {"uniform", "uniform(a, b)"}, {"randint", "randint(a, b)"}, {"choice", "choice(lista)"},
        {"shuffle", "shuffle(lista)"}, {"seed", "seed(n)"}};
    return v;
}

inline TextEditor::Language* definition() {
    static bool init = false;
    static TextEditor::Language lang;
    if (!init) {
        const TextEditor::Language* py = TextEditor::LookupLanguage("Python");
        if (py) lang = *py;
        lang.name = "VX";
        lang.extensions = {".vx"};
        lang.keywords.clear();
        for (auto& k : keywords()) lang.keywords.insert(k.name);
        lang.declarations = {"Behaviour", "Vec3", "self"};
        lang.identifiers.clear();
        for (auto& g : globals()) lang.identifiers.insert(g.name);
        init = true;
    }
    return &lang;
}

/** Podpowiedzi: kontekst z tekstu linii przed szukanym słowem. */
inline void complete(TextEditor::AutoCompleteState& st, TextEditor* ed) {
    st.suggestions.clear();
    st.labels.clear();
    std::string line = ed->GetLineText(st.searchTermStart.line);
    // indeks glifu → bajty (UTF-8): liczymy znaki do początku słowa
    size_t bytes = 0, glyph = 0;
    while (bytes < line.size() && glyph < st.searchTermStart.index) {
        unsigned char c = (unsigned char)line[bytes];
        bytes += c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
        glyph++;
    }
    std::string before = line.substr(0, std::min(bytes, line.size()));
    const std::string& term = st.searchTerm;
    auto starts = [&](const std::string& s) { return s.size() >= term.size() && s.compare(0, term.size(), term) == 0 && s != term; };
    auto addList = [&](const std::vector<Item>& items) {
        for (auto& i : items) if (starts(i.name)) { st.suggestions.push_back(i.name); st.labels.push_back(std::string(i.name) + (i.sig[0] ? "   " + std::string(i.sig) : "")); }
    };
    if (!before.empty() && before.back() == '.') {
        // obiekt przed kropką
        size_t k = before.size() - 1;
        while (k > 0 && (std::isalnum((unsigned char)before[k - 1]) || before[k - 1] == '_' || before[k - 1] == '.')) k--;
        std::string obj = before.substr(k, before.size() - 1 - k);
        if (obj == "math") addList(mathItems());
        else if (obj == "random") addList(randomItems());
        else if (obj == "self") {
            // pola przypisane w pliku: self.cos = ...
            std::set<std::string> fields{"entity"};
            std::string all = ed->GetText();
            std::regex re("self\\.([A-Za-z_][A-Za-z0-9_]*)\\s*=");
            for (auto it = std::sregex_iterator(all.begin(), all.end(), re); it != std::sregex_iterator(); ++it) fields.insert((*it)[1]);
            std::regex mre("def ([A-Za-z_][A-Za-z0-9_]*)\\(self");
            for (auto it = std::sregex_iterator(all.begin(), all.end(), mre); it != std::sregex_iterator(); ++it) fields.insert((*it)[1]);
            for (auto& f : fields) if (starts(f)) { st.suggestions.push_back(f); st.labels.push_back(f == "entity" ? "entity   obiekt, do którego przypięto zachowanie" : f); }
        } else addList(members());
        return;
    }
    addList(keywords());
    addList(globals());
    // nazwy z bieżącego pliku: funkcje, klasy, zmienne globalne
    std::set<std::string> local;
    std::string all = ed->GetText();
    std::regex re("(?:def|class)\\s+([A-Za-z_][A-Za-z0-9_]*)");
    for (auto it = std::sregex_iterator(all.begin(), all.end(), re); it != std::sregex_iterator(); ++it) local.insert((*it)[1]);
    // zmienne globalne: nazwa = ... na początku linii
    size_t pos = 0;
    while (pos < all.size()) {
        size_t e = all.find('\n', pos);
        if (e == std::string::npos) e = all.size();
        size_t j = pos;
        while (j < e && (std::isalnum((unsigned char)all[j]) || all[j] == '_')) j++;
        size_t q = j;
        while (q < e && all[q] == ' ') q++;
        if (j > pos && q < e && all[q] == '=' && (q + 1 >= e || all[q + 1] != '=') && !std::isdigit((unsigned char)all[pos])) local.insert(all.substr(pos, j - pos));
        pos = e + 1;
    }
    for (auto& n : local) {
        bool dup = false;
        for (auto& s : st.suggestions) if (s == n) dup = true;
        if (!dup && starts(n)) { st.suggestions.push_back(n); st.labels.push_back(n + "   (w tym pliku)"); }
    }
}

}  // namespace vxlang
}  // namespace vxe
