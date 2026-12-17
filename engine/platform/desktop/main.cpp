// VX Engine na PC – jedna aplikacja, kilka trybów:
//   vxengine [projekt.vxp]                 edytor (hierarchia, Inspector, skrypty, podgląd 2D/3D, Play/Stop)
//   vxengine --play projekt.vxp|gra.vx     sama gra w oknie (F11 pełny ekran, Esc wyjście)
//   vxengine --test projekt.vxp [--frames 300] [--shot test.png] [--keys right,space]
//                                          uruchamia bez pokazywania okna, wypisuje JSON (błędy, log, zrzut)
//   vxengine --api [projekt.vxp]           polecenia JSON na wejściu (jedno na linię) – dla AI i narzędzi
#define GLFW_INCLUDE_NONE
#include <GLFW/glfw3.h>
#include <imgui.h>
#include <imgui_impl_glfw.h>
#include <imgui_impl_opengl3.h>
#include <imgui_internal.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <iostream>
#include <string>
#include <vector>

#include "../../src/app/project.h"
#include "../../src/core/png.h"
#include "../../src/render/renderer.h"
#include "editor.h"

namespace fs = std::filesystem;
using namespace vxe;

static GLFWwindow* makeWindow(int w, int h, bool visible, const char* title) {
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
    glfwWindowHint(GLFW_SAMPLES, 4);
    glfwWindowHint(GLFW_VISIBLE, visible ? GLFW_TRUE : GLFW_FALSE);
    GLFWwindow* win = glfwCreateWindow(w, h, title, nullptr, nullptr);
    if (!win) return nullptr;
    glfwMakeContextCurrent(win);
    if (!vxglLoad([](const char* n) { return (void*)glfwGetProcAddress(n); })) return nullptr;
    return win;
}

/** Render klatki silnika do bufora poza ekranem (zrzuty w trybie --test i --api). */
static std::vector<uint8_t> offscreen(Renderer& r, Engine& eng, int w, int h) {
    GLuint fbo, tex, rb;
    glGenFramebuffers(1, &fbo); glGenTextures(1, &tex); glGenRenderbuffers(1, &rb);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glBindRenderbuffer(GL_RENDERBUFFER, rb);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, w, h);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, rb);
    r.draw(eng.frameData(), eng.meshes(), eng.textures());
    std::vector<uint8_t> px((size_t)w * h * 4);
    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &fbo);
    glDeleteTextures(1, &tex);
    return px;
}

static std::string keyName(int k) {
    switch (k) {
        case GLFW_KEY_LEFT: return "left"; case GLFW_KEY_RIGHT: return "right"; case GLFW_KEY_UP: return "up"; case GLFW_KEY_DOWN: return "down";
        case GLFW_KEY_SPACE: return "space"; case GLFW_KEY_ENTER: return "enter"; case GLFW_KEY_LEFT_SHIFT: return "shift";
        default:
            if (k >= GLFW_KEY_A && k <= GLFW_KEY_Z) return std::string(1, (char)('a' + (k - GLFW_KEY_A)));
            if (k >= GLFW_KEY_0 && k <= GLFW_KEY_9) return std::string(1, (char)('0' + (k - GLFW_KEY_0)));
            return "";
    }
}

static std::vector<int> g_pressed;

static int runPlay(const std::string& path) {
    Json proj;
    std::string err;
    if (!project::load(path, proj, err)) { fprintf(stderr, "%s\n", err.c_str()); return 1; }
    GLFWwindow* win = makeWindow(1280, 720, true, ("VX Engine – " + proj["name"].str("gra")).c_str());
    if (!win) { fprintf(stderr, "Brak OpenGL 3.3\n"); return 1; }
    glfwSwapInterval(1);
    glEnable(GL_MULTISAMPLE);
    Renderer r;
    std::string rerr = r.init();
    if (!rerr.empty()) { fprintf(stderr, "Shadery: %s\n", rerr.c_str()); return 1; }
    Engine eng;
    eng.setTouchUi(false);
    eng.setAssetReader(project::folderReader(path));
    audio::Device snd;
    snd.open(&eng.mixer());
    std::string e = eng.loadProject(proj, false);
    if (!e.empty()) fprintf(stderr, "%s\n", e.c_str());
    glfwSetKeyCallback(win, [](GLFWwindow*, int key, int, int action, int) {
        if (action == GLFW_PRESS) g_pressed.push_back(key);
        if (action == GLFW_RELEASE) g_pressed.erase(std::remove(g_pressed.begin(), g_pressed.end(), key), g_pressed.end());
    });
    auto last = std::chrono::steady_clock::now();
    bool full = false;
    int wx = 100, wy = 100, ww = 1280, wh = 720;
    std::vector<int> prev;
    size_t shown = 0;
    while (!glfwWindowShouldClose(win)) {
        glfwPollEvents();
        auto now = std::chrono::steady_clock::now();
        float dt = std::chrono::duration<float>(now - last).count();
        last = now;
        auto just = [&](int k) { return std::count(g_pressed.begin(), g_pressed.end(), k) && !std::count(prev.begin(), prev.end(), k); };
        if (just(GLFW_KEY_ESCAPE)) break;
        if (just(GLFW_KEY_F11)) {
            full = !full;
            if (full) {
                glfwGetWindowPos(win, &wx, &wy); glfwGetWindowSize(win, &ww, &wh);
                GLFWmonitor* m = glfwGetPrimaryMonitor();
                const GLFWvidmode* md = glfwGetVideoMode(m);
                glfwSetWindowMonitor(win, m, 0, 0, md->width, md->height, md->refreshRate);
            } else glfwSetWindowMonitor(win, nullptr, wx, wy, ww, wh, 0);
        }
        Input in;
        for (int k : g_pressed) { std::string n = keyName(k); if (!n.empty()) in.keysDown.push_back(n); }
        int fbw, fbh, winw, winh;
        glfwGetFramebufferSize(win, &fbw, &fbh);
        glfwGetWindowSize(win, &winw, &winh);
        if (glfwGetMouseButton(win, GLFW_MOUSE_BUTTON_LEFT) == GLFW_PRESS) {
            double mx, my;
            glfwGetCursorPos(win, &mx, &my);
            in.touches.push_back({0, (float)(mx * fbw / std::max(1, winw)), (float)(my * fbh / std::max(1, winh)), true});
        }
        GLFWgamepadstate gp;
        if (glfwGetGamepadState(GLFW_JOYSTICK_1, &gp)) {
            in.stickX = std::fabs(gp.axes[GLFW_GAMEPAD_AXIS_LEFT_X]) > 0.15f ? gp.axes[GLFW_GAMEPAD_AXIS_LEFT_X] : 0;
            in.stickY = std::fabs(gp.axes[GLFW_GAMEPAD_AXIS_LEFT_Y]) > 0.15f ? gp.axes[GLFW_GAMEPAD_AXIS_LEFT_Y] : 0;
            in.a = gp.buttons[GLFW_GAMEPAD_BUTTON_A];
            in.b = gp.buttons[GLFW_GAMEPAD_BUTTON_B];
        }
        if (fbw > 0 && fbh > 0) { eng.frame(dt, fbw, fbh, in); r.draw(eng.frameData(), eng.meshes(), eng.textures()); }
        for (; shown < eng.log().size(); shown++) printf("%s\n", eng.log()[shown].c_str());
        eng.takeAudio();
        glfwSwapBuffers(win);
        prev = g_pressed;
    }
    return 0;
}

static int runApi(const std::string& path, const std::vector<std::string>& args) {
    GLFWwindow* win = makeWindow(64, 64, false, "VX Engine API");
    Renderer r;
    bool gl = win && r.init().empty();
    Api api([&](Engine& eng, int w, int h) { return gl ? offscreen(r, eng, w, h) : std::vector<uint8_t>{}; });
    if (!path.empty()) {
        Json c = Json::object();
        c.set("cmd", "open");
        c.set("path", path);
        Json res = api.handle(c);
        if (!res["ok"].boolean()) std::cout << res.dump() << std::endl;
    }
    if (!args.empty()) {
        // --test: jedno polecenie „run” z argumentów
        Json c = Json::object();
        c.set("cmd", "run");
        for (size_t i = 0; i + 1 < args.size(); i += 2) {
            if (args[i] == "--frames") c.set("frames", std::stod(args[i + 1]));
            else if (args[i] == "--shot") c.set("screenshot", args[i + 1]);
            else if (args[i] == "--keys") {
                Json k = Json::array();
                std::string cur;
                for (char ch : args[i + 1] + ",") { if (ch == ',') { if (!cur.empty()) k.push(cur); cur.clear(); } else cur += ch; }
                c.set("keys", k);
            }
        }
        Json res = api.handle(c);
        std::cout << res.dump(2) << std::endl;
        return res["ok"].boolean() ? 0 : 1;
    }
    std::string line;
    while (std::getline(std::cin, line)) {
        if (line.empty()) continue;
        Json res;
        try { res = api.handle(Json::parse(line)); }
        catch (std::exception& e) { res = Json::object(); res.set("ok", false); res.set("error", e.what()); }
        std::cout << res.dump() << std::endl;
    }
    return 0;
}

static void defaultLayout(ImGuiID dock) {
    ImGui::DockBuilderRemoveNode(dock);
    ImGui::DockBuilderAddNode(dock, ImGuiDockNodeFlags_DockSpace);
    ImGui::DockBuilderSetNodeSize(dock, ImGui::GetMainViewport()->Size);
    ImGuiID left, right, bottom, center = dock;
    ImGui::DockBuilderSplitNode(center, ImGuiDir_Left, 0.17f, &left, &center);
    ImGui::DockBuilderSplitNode(center, ImGuiDir_Right, 0.26f, &right, &center);
    ImGui::DockBuilderSplitNode(center, ImGuiDir_Down, 0.34f, &bottom, &center);
    ImGui::DockBuilderDockWindow("Hierarchia", left);
    ImGui::DockBuilderDockWindow("Inspector", right);
    ImGui::DockBuilderDockWindow("Świat", right);
    ImGui::DockBuilderDockWindow("Skrypty", bottom);
    ImGui::DockBuilderDockWindow("Konsola", bottom);
    ImGui::DockBuilderDockWindow("###Podgląd", center);
    ImGui::DockBuilderFinish(dock);
}

static int runEditor(const std::string& path) {
    GLFWwindow* win = makeWindow(1600, 900, true, "VX Engine");
    if (!win) { fprintf(stderr, "Brak OpenGL 3.3\n"); return 1; }
    glfwSwapInterval(1);
    glfwMaximizeWindow(win);
    IMGUI_CHECKVERSION();
    ImGui::CreateContext();
    ImGuiIO& io = ImGui::GetIO();
    io.ConfigFlags |= ImGuiConfigFlags_DockingEnable | ImGuiConfigFlags_NavEnableKeyboard;
    io.IniFilename = "vxengine_layout.ini";
    bool firstRun = !fs::exists(io.IniFilename);
    // Czcionka systemowa z polskimi znakami
    static const ImWchar ranges[] = {0x0020, 0x00FF, 0x0100, 0x017F, 0x2000, 0x22FF, 0x25A0, 0x25FF, 0};
    for (const char* f : {"C:\\Windows\\Fonts\\segoeui.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"})
        if (fs::exists(f)) { io.Fonts->AddFontFromFileTTF(f, 17.0f, nullptr, ranges); break; }
    ImGui::StyleColorsDark();
    ImGuiStyle& st = ImGui::GetStyle();
    st.WindowRounding = 6; st.FrameRounding = 4; st.TabRounding = 4; st.GrabRounding = 4;
    st.Colors[ImGuiCol_WindowBg] = ImVec4(0.09f, 0.10f, 0.12f, 1);
    st.Colors[ImGuiCol_TitleBgActive] = ImVec4(0.12f, 0.22f, 0.38f, 1);
    ImGui_ImplGlfw_InitForOpenGL(win, true);
    ImGui_ImplOpenGL3_Init("#version 330 core");
    glEnable(GL_MULTISAMPLE);
    {
        Editor ed(win, path);
        if (firstRun) ed.layout = [](unsigned id) { defaultLayout(id); };
        auto last = std::chrono::steady_clock::now();
        while (!glfwWindowShouldClose(win) && !ed.wantsQuit()) {
            glfwPollEvents();
            auto now = std::chrono::steady_clock::now();
            float dt = std::chrono::duration<float>(now - last).count();
            last = now;
            ImGui_ImplOpenGL3_NewFrame();
            ImGui_ImplGlfw_NewFrame();
            ImGui::NewFrame();
            ed.frame(dt);
            ImGui::Render();
            int w, h;
            glfwGetFramebufferSize(win, &w, &h);
            glViewport(0, 0, w, h);
            glClearColor(0.06f, 0.07f, 0.08f, 1);
            glClear(GL_COLOR_BUFFER_BIT);
            ImGui_ImplOpenGL3_RenderDrawData(ImGui::GetDrawData());
            glfwSwapBuffers(win);
        }
    }
    ImGui_ImplOpenGL3_Shutdown();
    ImGui_ImplGlfw_Shutdown();
    ImGui::DestroyContext();
    return 0;
}

int main(int argc, char** argv) {
    std::error_code ec;
    fs::path exeDir = fs::absolute(argv[0], ec).parent_path();
    std::vector<std::string> args(argv + 1, argv + argc);
    std::string mode = "edit", path;
    std::vector<std::string> extra;
    for (size_t i = 0; i < args.size(); i++) {
        const std::string& a = args[i];
        if (a == "--play" || a == "--api" || a == "--test") mode = a.substr(2);
        else if (a == "--frames" || a == "--shot" || a == "--keys") { if (i + 1 < args.size()) { extra.push_back(a); extra.push_back(args[++i]); } }
        else if (path.empty()) path = fs::absolute(a, ec).string();
    }
    // Uruchomienie z Eksploratora: katalog roboczy = folder programu (examples/, układ okien)
    if (mode == "edit" || mode == "play") if (!exeDir.empty()) fs::current_path(exeDir, ec);
    if (!glfwInit()) { fprintf(stderr, "GLFW nie wystartował\n"); return 1; }
    int rc;
    if (mode == "play") rc = path.empty() ? 1 : runPlay(path);
    else if (mode == "api") rc = runApi(path, {});
    else if (mode == "test") { if (extra.empty()) extra = {"--frames", "120"}; rc = runApi(path, extra); }
    else {
        if (path.empty() && fs::exists("examples/demo_projekt.vxp")) path = fs::absolute("examples/demo_projekt.vxp", ec).string();
        rc = runEditor(path);
    }
    glfwTerminate();
    return rc;
}
