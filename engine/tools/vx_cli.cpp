// vx – samodzielny interpreter języka VX (bez silnika gier).
//
//   vx                     konsola interaktywna (REPL)
//   vx program.vx [arg…]   uruchamia program; argumenty w liście `args`
//   vx --check program.vx  sprawdza składnię bez uruchamiania
//   vx --version
//
// To ten sam język i ta sama VM co w VX Engine, z tymi samymi zabezpieczeniami (brak dostępu do plików, sieci i systemu).
// Limity są większe niż w grze (program w konsoli może liczyć dłużej), ale nadal obowiązują.
#include <chrono>
#include <cstdlib>
#include <csignal>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>

#include "../src/vx/vx.h"

#ifdef _WIN32
#define NOMINMAX
#include <windows.h>
#endif

using namespace vx;

static const char* VERSION = "VX 1.0 (C++20, VM kodu bajtowego)";

static void setupConsole() {
#ifdef _WIN32
    SetConsoleOutputCP(CP_UTF8);
    SetConsoleCP(CP_UTF8);
#endif
}

static bool readFile(const std::string& path, std::string& out);

// `import name` loads name.vx (dots = subfolders) from the program's folder, then from each folder in VX_PATH.
static void setupImports(VM& vm, const std::string& baseDir) {
    std::vector<std::string> dirs{baseDir.empty() ? "." : baseDir};
    if (const char* env = std::getenv("VX_PATH")) {
        std::string e = env, cur;
#ifdef _WIN32
        const char sep = ';';
#else
        const char sep = ':';
#endif
        for (char c : e) { if (c == sep) { if (!cur.empty()) dirs.push_back(cur); cur.clear(); } else cur += c; }
        if (!cur.empty()) dirs.push_back(cur);
    }
    vm.sysPath = dirs;
    vm.moduleLoader = [dirs](const std::string& name, std::string& src, std::string& path) {
        std::string rel = name;
        for (char& c : rel) if (c == '.') c = '/';
        for (auto& d : dirs) {
            for (std::string cand : {d + "/" + rel + ".vx", d + "/" + rel + "/init.vx"}) {
                if (readFile(cand, src)) { path = cand; return true; }
            }
        }
        return false;
    };
}

static void configure(VM& vm, const std::vector<std::string>& args) {
    vm.limits.instructionsPerRun = 50'000'000'000LL;   // ok. kilka minut liczenia na jedno uruchomienie
    vm.limits.maxDepth = 1000;
    vm.limits.maxObjects = 50'000'000;
    vm.limits.maxCollection = 50'000'000;
    vm.limits.maxString = 256u << 20;
    vm.limits.maxPoolBytes = (size_t)4 << 30;
    vm.print = [](const std::string& s) { fwrite(s.data(), 1, s.size(), stdout); fputc('\n', stdout); fflush(stdout); };
    // print z end= i sep=
    vm.defineNative("print", [](VM& vm, int argc, Value* a, const KwArgs* kw) {
        std::string sep = " ", end = "\n";
        if (kw) for (auto& [k, v] : *kw) {
            if (k->s == "sep") sep = vm.toStr(v);
            else if (k->s == "end") end = vm.toStr(v);
            else vm.fail("TypeError", "print() got an unexpected keyword argument '" + k->s + "'");
        }
        std::string out;
        for (int i = 0; i < argc; i++) { if (i) out += sep; out += vm.toStr(a[i]); }
        out += end;
        fwrite(out.data(), 1, out.size(), stdout);
        fflush(stdout);
        return Value::nil();
    });
    vm.defineNative("input", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc > 0) { std::string p = vm.toStr(a[0]); fwrite(p.data(), 1, p.size(), stdout); fflush(stdout); }
        std::string line;
        if (!std::getline(std::cin, line)) vm.fail("RuntimeError", "input(): end of input");
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.size() > vm.limits.maxString) vm.error("input(): line too long");
        return vm.strv(line);
    });
    vm.defineNative("exit", [](VM& vm, int argc, Value* a, const KwArgs*) -> Value {
        fflush(stdout);
        std::exit(argc > 0 ? (int)vm.intArg(a[0], "exit") : 0);
    });
    // czas: w grze to czas gry (ustawia silnik), w konsoli – prawdziwy zegar
    ObjDict* tm = vm.module("time");
    static const auto t0 = std::chrono::steady_clock::now();
    tm->set(vm.strv("perf_counter"), Value::obj(vm.alloc<ObjNative>("perf_counter", [](VM&, int, Value*, const KwArgs*) {
        return Value::num(std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count());
    })));
    tm->set(vm.strv("time"), Value::obj(vm.alloc<ObjNative>("time", [](VM&, int, Value*, const KwArgs*) {
        return Value::num(std::chrono::duration<double>(std::chrono::system_clock::now().time_since_epoch()).count());
    })));
    vm.installStandard(args);   // the vx program is the `standard` profile: fs, os, socket, http
    vm.printErr = [](const std::string& s) { fflush(stdout); fwrite(s.data(), 1, s.size(), stderr); fputc('\n', stderr); fflush(stderr); };
    ObjList* l = vm.list();
    for (auto& s : args) l->v.push_back(vm.strv(s));
    vm.setGlobal("args", Value::obj(l));
}

static bool readFile(const std::string& path, std::string& out) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return false;
    std::stringstream ss;
    ss << f.rdbuf();
    out = ss.str();
    if (out.size() >= 3 && (unsigned char)out[0] == 0xEF && (unsigned char)out[1] == 0xBB && (unsigned char)out[2] == 0xBF) out.erase(0, 3);
    return true;
}

static int repl() {
    VM vm;
    configure(vm, {});
    setupImports(vm, ".");
    printf("%s – console. Type VX code; an empty line ends a block (def/if/for…). exit() quits.\n", VERSION);
    std::string line;
    while (true) {
        printf(">>> ");
        fflush(stdout);
        if (!std::getline(std::cin, line)) { printf("\n"); return 0; }
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.find_first_not_of(" \t") == std::string::npos) continue;
        std::string code = line;
        // blok wieloliniowy: linia kończy się ':' albo są otwarte nawiasy
        auto needsMore = [](const std::string& c) {
            std::string t = c;
            while (!t.empty() && (t.back() == ' ' || t.back() == '\t')) t.pop_back();
            int depth = 0;
            for (char ch : c) { if (ch == '(' || ch == '[' || ch == '{') depth++; if (ch == ')' || ch == ']' || ch == '}') depth--; }
            return (!t.empty() && t.back() == ':') || depth > 0;
        };
        if (needsMore(line)) {
            while (true) {
                printf("... ");
                fflush(stdout);
                std::string more;
                if (!std::getline(std::cin, more)) break;
                if (!more.empty() && more.back() == '\r') more.pop_back();
                if (more.find_first_not_of(" \t") == std::string::npos) break;
                code += "\n" + more;
            }
        }
        try {
            // samo wyrażenie → wypisz wynik (jak w konsoli Pythona)
            std::string probe = "__wynik_repl = (" + code + ")\n";
            if (code.find('\n') == std::string::npos && VM::check(probe).empty()) {
                vm.run(probe + "if __wynik_repl is not None: print(repr(__wynik_repl))", "konsola");
            } else vm.run(code, "konsola");
        } catch (VxError& e) {
            printf("Error: %s\n", e.full().c_str());
        } catch (std::exception& e) {
            printf("Error: %s\n", e.what());
        }
    }
}

int main(int argc, char** argv) {
    setupConsole();
    if (argc < 2) return repl();
    std::string a1 = argv[1];
    if (a1 == "--version" || a1 == "-v") { printf("%s\n", VERSION); return 0; }
    if (a1 == "--help" || a1 == "-h") {
        printf("%s\n\n  vx                     interactive console\n  vx program.vx [arg…]   run a program (arguments in `args`)\n"
               "  vx --check program.vx  check syntax only\n  vx --version\n", VERSION);
        return 0;
    }
    bool checkOnly = a1 == "--check";
    std::string path = checkOnly ? (argc > 2 ? argv[2] : "") : a1;
    std::string src;
    if (path.empty() || !readFile(path, src)) { fprintf(stderr, "vx: cannot open file '%s'\n", path.c_str()); return 2; }
    if (checkOnly) {
        std::string err = VM::check(src);
        if (err.empty()) { printf("%s: syntax OK\n", path.c_str()); return 0; }
        fprintf(stderr, "%s: %s\n", path.c_str(), err.c_str());
        return 1;
    }
    std::vector<std::string> args;
    for (int i = 2; i < argc; i++) args.push_back(argv[i]);
    VM vm;
    configure(vm, args);
    vm.sysArgv.push_back(path);
    for (auto& a : args) vm.sysArgv.push_back(a);
    size_t slash = path.find_last_of("/\\");
    setupImports(vm, slash == std::string::npos ? "." : path.substr(0, slash));
    try {
        vm.run(src, path);
        vm.emitText("", false, true);
        vm.emitText("", true, true);
    } catch (VxError& e) {
        vm.emitText("", false, true);
        vm.emitText("", true, true);
        fflush(stdout);
        if (e.kind == "SystemExit") {            // sys.exit(code): number → exit status, text → stderr and status 1
            std::string m = e.what();
            auto pos = m.find("SystemExit");
            if (pos != std::string::npos) m = m.substr(pos + 10);
            while (!m.empty() && (m[0] == ':' || m[0] == ' ')) m.erase(0, 1);
            if (m.empty() || m == "None") return 0;
            char* end = nullptr;
            long code = std::strtol(m.c_str(), &end, 10);
            if (end && *end == 0) return (int)code;
            fprintf(stderr, "%s\n", m.c_str());
            return 1;
        }
        fprintf(stderr, "%s: %s\n", path.c_str(), e.full().c_str());
        return 1;
    } catch (std::exception& e) {
        fflush(stdout);
        fprintf(stderr, "%s: error: %s\n", path.c_str(), e.what());
        return 1;
    }
    return 0;
}
