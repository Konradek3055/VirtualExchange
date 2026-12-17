// Składnia w stylu Verse (Unreal/UEFN) → VX. Tłumaczenie linia po linii (numery linii w błędach się zgadzają):
//   Nazwa : typ = wartość        var Nazwa : typ = wartość        Nazwa := wartość        set Nazwa = / +=
//   Funkcja(X : float, Y : int) : void =          if (warunek):      else if (w):      else:
//   for (I := 0..9):   for (E : Lista):           loop:              block:
//   gracz := class(Behaviour):   Self.Pole        "Punkty: {Wynik}"  true/false  Print(...)
#include <regex>
#include <sstream>

#include "ast.h"
#include "vx.h"

namespace vx {

namespace {

std::string trim(const std::string& s) {
    size_t a = s.find_first_not_of(" \t"), b = s.find_last_not_of(" \t\r");
    return a == std::string::npos ? "" : s.substr(a, b - a + 1);
}

// Usuwa adnotacje typów z listy parametrów: "X : float, Y : int = 3" → "X, Y = 3"
std::string stripParamTypes(const std::string& ps) {
    std::string out, cur;
    int depth = 0;
    auto flush = [&]() {
        std::string t = trim(cur);
        if (!t.empty()) {
            size_t eq = t.find('=');
            std::string head = eq == std::string::npos ? t : t.substr(0, eq), tail = eq == std::string::npos ? "" : t.substr(eq);
            size_t colon = head.find(':');
            if (colon != std::string::npos) head = trim(head.substr(0, colon));
            if (!out.empty()) out += ", ";
            out += trim(head) + (tail.empty() ? "" : " " + tail);
        }
        cur.clear();
    };
    for (char c : ps) {
        if (c == '(' || c == '[' || c == '{') depth++;
        if (c == ')' || c == ']' || c == '}') depth--;
        if (c == ',' && depth == 0) { flush(); continue; }
        cur += c;
    }
    flush();
    return out;
}

// Zamiana napisów "…{X}…" na f-napisy i true/false/Self poza napisami
std::string fixTokens(const std::string& line) {
    std::string out;
    size_t i = 0;
    while (i < line.size()) {
        char c = line[i];
        if (c == '"') {
            size_t j = i + 1;
            while (j < line.size() && line[j] != '"') { if (line[j] == '\\') j++; j++; }
            std::string lit = line.substr(i, j - i + 1);
            if (lit.find('{') != std::string::npos) out += "f";
            out += lit;
            i = j + 1;
            continue;
        }
        if (c == '#') { out += line.substr(i); break; }
        if (std::isalpha((unsigned char)c) || c == '_') {
            size_t j = i;
            while (j < line.size() && (std::isalnum((unsigned char)line[j]) || line[j] == '_')) j++;
            std::string w = line.substr(i, j - i);
            if (w == "true") w = "True";
            else if (w == "false") w = "False";
            else if (w == "Self") w = "self";
            else if (w == "Print") w = "print";
            else if (w == "false?") w = "False";
            out += w;
            i = j;
            continue;
        }
        out += c;
        i++;
    }
    return out;
}

}  // namespace

std::string verseToVx(const std::string& src) {
    std::istringstream in(src);
    std::string line;
    std::ostringstream out;
    // stos klas: wcięcie ciała klasy – metody w klasie dostają parametr self
    std::vector<int> classIndent;
    bool inBlockComment = false;
    static const std::regex reFunc(R"(^([A-Za-z_]\w*)\s*(<[^>]*>)?\s*\((.*)\)\s*(<[^>]*>\s*)*(:\s*[\w\[\]?<>]+\s*)?=\s*$)");
    static const std::regex reClass(R"(^([A-Za-z_]\w*)\s*(<[^>]*>)?\s*:=\s*class\s*(<[^>]*>)?\s*(\((.*)\))?\s*:\s*$)");
    static const std::regex reDecl(R"(^(var\s+)?([A-Za-z_][\w.]*)\s*:\s*[\w\[\]?<>]+\s*=\s*(.*)$)");
    static const std::regex reDeclNoVal(R"(^(var\s+)?([A-Za-z_]\w*)\s*:\s*([\w\[\]?<>]+)\s*$)");
    static const std::regex reWalrus(R"(^([A-Za-z_][\w.]*)\s*:=\s*(.*)$)");
    static const std::regex reSet(R"(^set\s+(.*)$)");
    static const std::regex reIf(R"(^(else\s+)?if\s*\((.*)\)\s*:?\s*$)");
    static const std::regex reForRange(R"(^for\s*\(\s*([A-Za-z_]\w*)\s*:=\s*(.+?)\.\.(.+?)\s*\)\s*:?\s*$)");
    static const std::regex reForIn(R"(^for\s*\(\s*([A-Za-z_]\w*)\s*:\s*(.+)\)\s*:?\s*$)");
    static const std::regex reForPair(R"(^for\s*\(\s*([A-Za-z_]\w*)\s*->\s*([A-Za-z_]\w*)\s*:\s*(.+)\)\s*:?\s*$)");
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        // komentarze blokowe <# … #>
        if (inBlockComment) { if (line.find("#>") != std::string::npos) inBlockComment = false; out << "\n"; continue; }
        size_t bc = line.find("<#");
        if (bc != std::string::npos) {
            size_t e = line.find("#>", bc);
            if (e == std::string::npos) { inBlockComment = true; line = line.substr(0, bc); }
            else line = line.substr(0, bc) + line.substr(e + 2);
        }
        size_t ind = line.find_first_not_of(" \t");
        if (ind == std::string::npos) { out << "\n"; continue; }
        std::string pad = line.substr(0, ind), body = trim(line.substr(ind));
        while (!classIndent.empty() && (int)ind <= classIndent.back() - 1) classIndent.pop_back();
        if (body.rfind("using", 0) == 0 && body.find('{') != std::string::npos) { out << "\n"; continue; }
        if (body[0] == '#') { out << line << "\n"; continue; }
        std::smatch m;
        std::string r;
        if (std::regex_match(body, m, reClass)) {
            r = "class " + m[1].str() + (m[5].matched && !trim(m[5].str()).empty() ? "(" + trim(m[5].str()) + ")" : "") + ":";
            classIndent.push_back((int)ind + 1);
        } else if (std::regex_match(body, m, reFunc) && body.find(":=") == std::string::npos) {
            std::string params = stripParamTypes(m[3].str());
            bool method = !classIndent.empty() && (int)ind >= classIndent.back();
            if (method) params = params.empty() ? "self" : "self, " + params;
            std::string name = m[1].str();
            r = "def " + name + "(" + params + "):";
        } else if (std::regex_match(body, m, reIf)) {
            r = (m[1].matched ? "elif " : "if ") + m[2].str() + ":";
        } else if (body == "else" || body == "else:") {
            r = "else:";
        } else if (std::regex_match(body, m, reForPair)) {
            r = "for " + m[1].str() + ", " + m[2].str() + " in enumerate(" + m[3].str() + "):";
        } else if (std::regex_match(body, m, reForRange)) {
            r = "for " + m[1].str() + " in range(" + m[2].str() + ", (" + m[3].str() + ") + 1):";
        } else if (std::regex_match(body, m, reForIn)) {
            r = "for " + m[1].str() + " in " + m[2].str() + ":";
        } else if (body == "loop:" || body == "loop") {
            r = "while True:";
        } else if (body == "block:" || body == "block") {
            r = "if True:";
        } else if (std::regex_match(body, m, reSet)) {
            r = m[1].str();
        } else if (std::regex_match(body, m, reDecl)) {
            r = m[2].str() + " = " + m[3].str();
        } else if (std::regex_match(body, m, reDeclNoVal)) {
            std::string t = m[3].str();
            std::string def = t == "int" || t == "float" ? "0" : t == "logic" ? "False" : t == "string" ? "\"\"" : t[0] == '[' ? "[]" : "None";
            r = m[2].str() + " = " + def;
        } else if (std::regex_match(body, m, reWalrus)) {
            r = m[1].str() + " = " + m[2].str();
        } else {
            r = body;
        }
        // array{1, 2} → [1, 2];  map{} → {}
        static const std::regex reArr(R"(\barray\s*\{([^{}]*)\})"), reMap(R"(\bmap\s*\{\s*\})");
        r = std::regex_replace(r, reArr, "[$1]");
        r = std::regex_replace(r, reMap, "{}");
        out << pad << fixTokens(r) << "\n";
    }
    return out.str();
}

void applyCScoping(Block& b);

Block parseVerse(const std::string& src) {
    Block b = parseVx(verseToVx(src));
    applyCScoping(b);
    return b;
}

/** Wykrywa składnię: pierwsza linia "#lang c" / "#lang verse" / "#lang vx" albo heurystyka. */
int detectLang(const std::string& src) {
    std::istringstream in(src);
    std::string line;
    int semicolons = 0, braces = 0, verse = 0, lines = 0;
    while (std::getline(in, line) && lines < 200) {
        std::string t = trim(line);
        if (t.empty()) continue;
        if (lines == 0) {
            if (t.rfind("#lang", 0) == 0 || t.rfind("// lang", 0) == 0) {
                if (t.find("verse") != std::string::npos) return 2;
                if (t.find(" c") != std::string::npos || t.find("cpp") != std::string::npos || t.find("cs") != std::string::npos || t.find("js") != std::string::npos) return 1;
                return 0;
            }
        }
        lines++;
        if (t.rfind("//", 0) == 0 || t[0] == '#') continue;
        if (t.back() == ';') semicolons++;
        if (t.back() == '{' || t == "}") braces++;
        if (t.find(":=") != std::string::npos || std::regex_search(t, std::regex(R"(\)\s*:\s*\w+\s*=$)")) || t.rfind("set ", 0) == 0) verse++;
    }
    if (braces >= 2 || semicolons >= 3) return 1;
    if (verse >= 1) return 2;
    return 0;
}

}  // namespace vx
