// VX Engine na PC (Windows/Linux): okno GLFW + OpenGL 3.3, klawiatura, mysz jako dotyk.
//
//   vxengine.exe [gra.vx]       – bez argumentu: przykłady z folderu examples/ (klawisze 1–9)
//   F5 – przeładuj skrypt (po zapisaniu w edytorze), F11 – pełny ekran, F12 – zrzut ekranu, Esc – wyjście
#include <GLFW/glfw3.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <ctime>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <vector>

#include "../../src/engine/engine.h"
#include "../../src/render/renderer.h"

namespace fs = std::filesystem;

static std::string readFile(const fs::path& p) {
    std::ifstream f(p, std::ios::binary);
    std::stringstream ss;
    ss << f.rdbuf();
    return ss.str();
}

static std::string keyName(int k) {
    switch (k) {
        case GLFW_KEY_LEFT: return "left"; case GLFW_KEY_RIGHT: return "right"; case GLFW_KEY_UP: return "up"; case GLFW_KEY_DOWN: return "down";
        case GLFW_KEY_SPACE: return "space"; case GLFW_KEY_ENTER: return "enter"; case GLFW_KEY_LEFT_SHIFT: return "shift";
        case GLFW_KEY_ESCAPE: return "escape"; case GLFW_KEY_TAB: return "tab";
        default:
            if (k >= GLFW_KEY_A && k <= GLFW_KEY_Z) return std::string(1, (char)('a' + (k - GLFW_KEY_A)));
            if (k >= GLFW_KEY_0 && k <= GLFW_KEY_9) return std::string(1, (char)('0' + (k - GLFW_KEY_0)));
            return "";
    }
}

int main(int argc, char** argv) {
    std::vector<fs::path> games;
    if (argc > 1) games.push_back(argv[1]);
    else {
        fs::path dir = fs::path(argv[0]).parent_path() / "examples";
        if (!fs::exists(dir)) dir = "examples";
        if (fs::exists(dir)) for (auto& e : fs::directory_iterator(dir)) if (e.path().extension() == ".vx") games.push_back(e.path());
        std::sort(games.begin(), games.end());
    }
    if (games.empty()) { fprintf(stderr, "Podaj plik gry: vxengine gra.vx\n"); return 1; }

    if (!glfwInit()) { fprintf(stderr, "GLFW nie wystartował\n"); return 1; }
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
    glfwWindowHint(GLFW_SAMPLES, 4);
    GLFWwindow* win = glfwCreateWindow(1280, 720, "VX Engine", nullptr, nullptr);
    if (!win) { fprintf(stderr, "Brak OpenGL 3.3\n"); return 1; }
    glfwMakeContextCurrent(win);
    glfwSwapInterval(1);
    if (!vxglLoad([](const char* n) { return (void*)glfwGetProcAddress(n); })) { fprintf(stderr, "Brak funkcji OpenGL 3.3\n"); return 1; }
    glEnable(GL_MULTISAMPLE);

    size_t current = 0;
    std::unique_ptr<vxe::Engine> eng;
    vxe::Renderer renderer;
    std::string rerr = renderer.init();
    if (!rerr.empty()) { fprintf(stderr, "Shadery: %s\n", rerr.c_str()); return 1; }
    fs::file_time_type stamp;
    auto load = [&](size_t i) {
        current = i;
        eng = std::make_unique<vxe::Engine>();
        std::string err = eng->load(readFile(games[i]));
        std::error_code ec;
        stamp = fs::last_write_time(games[i], ec);
        std::string title = "VX Engine – " + games[i].filename().string();
        glfwSetWindowTitle(win, title.c_str());
        printf("▶ %s%s\n", games[i].string().c_str(), err.empty() ? "" : ("\n  " + err).c_str());
    };
    load(0);

    std::vector<std::string> keys;
    static std::vector<int> pressed;
    glfwSetKeyCallback(win, [](GLFWwindow*, int key, int, int action, int) {
        if (action == GLFW_PRESS) pressed.push_back(key);
        if (action == GLFW_RELEASE) pressed.erase(std::remove(pressed.begin(), pressed.end(), key), pressed.end());
    });
    bool fullscreen = false;
    int wx = 100, wy = 100, ww = 1280, wh = 720;
    auto last = std::chrono::steady_clock::now();
    double fpsT = 0;
    int fpsN = 0;
    size_t logShown = 0;
    while (!glfwWindowShouldClose(win)) {
        glfwPollEvents();
        auto now = std::chrono::steady_clock::now();
        float dt = std::chrono::duration<float>(now - last).count();
        last = now;
        static std::vector<int> prev;
        auto justPressed = [&](int k) { return std::count(pressed.begin(), pressed.end(), k) && !std::count(prev.begin(), prev.end(), k); };
        if (justPressed(GLFW_KEY_ESCAPE)) break;
        if (justPressed(GLFW_KEY_F5)) load(current);
        for (int d = 1; d <= 9 && d <= (int)games.size(); d++) if (justPressed(GLFW_KEY_0 + d) && std::count(pressed.begin(), pressed.end(), GLFW_KEY_LEFT_CONTROL)) load(d - 1);
        if (justPressed(GLFW_KEY_F11)) {
            fullscreen = !fullscreen;
            if (fullscreen) {
                glfwGetWindowPos(win, &wx, &wy); glfwGetWindowSize(win, &ww, &wh);
                GLFWmonitor* m = glfwGetPrimaryMonitor();
                const GLFWvidmode* mode = glfwGetVideoMode(m);
                glfwSetWindowMonitor(win, m, 0, 0, mode->width, mode->height, mode->refreshRate);
            } else glfwSetWindowMonitor(win, nullptr, wx, wy, ww, wh, 0);
        }
        // Automatyczne przeładowanie po zapisaniu pliku w edytorze
        std::error_code ec;
        auto st = fs::last_write_time(games[current], ec);
        if (!ec && st != stamp) load(current);

        vxe::Input in;
        for (int k : pressed) { std::string n = keyName(k); if (!n.empty()) in.keysDown.push_back(n); }
        int fbw, fbh, winw, winh;
        glfwGetFramebufferSize(win, &fbw, &fbh);
        glfwGetWindowSize(win, &winw, &winh);
        if (glfwGetMouseButton(win, GLFW_MOUSE_BUTTON_LEFT) == GLFW_PRESS) {
            double mx, my;
            glfwGetCursorPos(win, &mx, &my);
            float sx = winw > 0 ? (float)fbw / winw : 1, sy = winh > 0 ? (float)fbh / winh : 1;
            in.touches.push_back({0, (float)mx * sx, (float)my * sy, true});
        }
        // Pad sprzętowy (Xbox/PlayStation)
        GLFWgamepadstate gp;
        if (glfwGetGamepadState(GLFW_JOYSTICK_1, &gp)) {
            in.stickX = gp.axes[GLFW_GAMEPAD_AXIS_LEFT_X];
            in.stickY = gp.axes[GLFW_GAMEPAD_AXIS_LEFT_Y];
            if (std::fabs(in.stickX) < 0.15f) in.stickX = 0;
            if (std::fabs(in.stickY) < 0.15f) in.stickY = 0;
            in.a = gp.buttons[GLFW_GAMEPAD_BUTTON_A];
            in.b = gp.buttons[GLFW_GAMEPAD_BUTTON_B];
        }
        if (fbw > 0 && fbh > 0) {
            eng->frame(dt, fbw, fbh, in);
            renderer.draw(eng->frameData(), eng->meshes());
        }
        if (justPressed(GLFW_KEY_F12) && fbw > 0) {
            std::vector<unsigned char> px((size_t)fbw * fbh * 4);
            glReadPixels(0, 0, fbw, fbh, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
            std::string name = "zrzut_" + std::to_string(std::time(nullptr)) + ".ppm";
            FILE* o = fopen(name.c_str(), "wb");
            if (o) {
                fprintf(o, "P6\n%d %d\n255\n", fbw, fbh);
                for (int y = fbh - 1; y >= 0; y--) for (int x = 0; x < fbw; x++) fwrite(&px[((size_t)y * fbw + x) * 4], 1, 3, o);
                fclose(o);
                printf("Zapisano %s\n", name.c_str());
            }
        }
        auto& lg = eng->log();
        if (lg.size() < logShown) logShown = 0;
        for (; logShown < lg.size(); logShown++) printf("%s\n", lg[logShown].c_str());
        glfwSwapBuffers(win);
        eng->takeAudio();
        prev = pressed;
        fpsT += dt; fpsN++;
        if (fpsT > 1) {
            std::string t = "VX Engine – " + games[current].filename().string() + " – " + std::to_string(fpsN) + " FPS, obiekty: " + std::to_string(eng->entityCount());
            glfwSetWindowTitle(win, t.c_str());
            fpsT = 0; fpsN = 0;
        }
    }
    glfwTerminate();
    return 0;
}
