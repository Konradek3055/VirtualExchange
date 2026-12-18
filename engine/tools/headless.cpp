// Uruchamia grę VX bez okna (EGL + OpenGL ES 3 programowo) i zapisuje klatki jako PPM.
// Użycie: headless gra.vx wynik_prefix [klatki=120] [szer=720] [wys=1280] [co_ile_zapis=60]
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>

#include <cmath>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <sstream>
#include <vector>

#include "../src/engine/engine.h"
#include "../src/render/renderer.h"

int main(int argc, char** argv) {
    if (argc < 3) { fprintf(stderr, "headless gra.vx prefix [klatki] [w] [h] [co]\n"); return 2; }
    int frames = argc > 3 ? atoi(argv[3]) : 120, W = argc > 4 ? atoi(argv[4]) : 720, H = argc > 5 ? atoi(argv[5]) : 1280, every = argc > 6 ? atoi(argv[6]) : 60;
    EGLDisplay dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (!eglInitialize(dpy, nullptr, nullptr)) { fprintf(stderr, "EGL init\n"); return 1; }
    EGLint cfgAttr[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_NONE};
    EGLConfig cfg; EGLint n;
    eglChooseConfig(dpy, cfgAttr, &cfg, 1, &n);
    if (n < 1) { fprintf(stderr, "EGL config\n"); return 1; }
    EGLint pb[] = {EGL_WIDTH, W, EGL_HEIGHT, H, EGL_NONE};
    EGLSurface surf = eglCreatePbufferSurface(dpy, cfg, pb);
    eglBindAPI(EGL_OPENGL_ES_API);
    EGLint ctxAttr[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT, ctxAttr);
    if (!eglMakeCurrent(dpy, surf, surf, ctx)) { fprintf(stderr, "EGL current\n"); return 1; }

    std::ifstream f(argv[1]);
    std::stringstream ss; ss << f.rdbuf();
    vxe::Engine eng;
    std::string src = ss.str();
    // zasoby projektu: pliki obok projektu
    std::string dir = argv[1];
    size_t sl = dir.find_last_of('/');
    dir = sl == std::string::npos ? "" : dir.substr(0, sl + 1);
    eng.setAssetReader([dir](const std::string& n, std::vector<uint8_t>& out) {
        std::ifstream in(dir + n, std::ios::binary);
        if (!in) return false;
        out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
        return true;
    });
    bool edit = argc > 7 && std::string(argv[7]) == "edit";
    bool fuzz = argc > 7 && std::string(argv[7]) == "fuzz";
    std::string err;
    if (!src.empty() && src[0] == '{') {
        try { err = eng.loadProject(vxe::Json::parse(src), edit); } catch (std::exception& e) { err = e.what(); }
        if (edit) eng.setSelected(2);
    } else err = eng.load(src);
    if (!err.empty()) fprintf(stderr, "Błąd: %s\n", err.c_str());
    vxe::Renderer r;
    std::string rerr = r.init();
    if (!rerr.empty()) { fprintf(stderr, "Shader: %s\n", rerr.c_str()); return 1; }
    std::vector<unsigned char> px(W * H * 4);
    for (int i = 1; i <= frames; i++) {
        vxe::Input in;
        if (fuzz) {
            // „Tester”: zmienia kierunki co ~1,5 s, skacze/strzela i dotyka różnych miejsc ekranu (szablony gier ze studia)
            static const char* dirs[] = {"right", "right", "left", "up", "down", "right"};
            in.keysDown.push_back(dirs[(i / 90) % 6]);
            if (i % 40 < 6) in.keysDown.push_back("space");
            if (i % 23 == 0) {
                float fx = (float)((i * 37) % 100) / 100.0f, fy = (float)((i * 61) % 100) / 100.0f;
                in.touches.push_back({1, W * (0.1f + 0.8f * fx), H * (0.15f + 0.8f * fy), true});
            }
        } else {
            // Symulowany gracz: trzyma „w prawo”, co sekundę skacze, czasem dotyka ekranu
            in.keysDown.push_back("right");
            if (i % 60 < 8) in.keysDown.push_back("space");
            if (i % 90 == 45) in.touches.push_back({1, W * 0.5f, H * 0.4f, true});
        }
        eng.frame(1.0f / 60, W, H, in);
        r.draw(eng.frameData(), eng.meshes(), eng.textures());
        if (i % every == 0 || i == frames) {
            glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, px.data());
            char name[512]; snprintf(name, sizeof name, "%s_%04d.ppm", argv[2], i);
            FILE* o = fopen(name, "wb");
            fprintf(o, "P6\n%d %d\n255\n", W, H);
            for (int y = H - 1; y >= 0; y--) for (int x = 0; x < W; x++) fwrite(&px[(y * W + x) * 4], 1, 3, o);
            fclose(o);
        }
    }
    for (auto& l : eng.log()) printf("log: %s\n", l.c_str());
    if (!eng.error().empty()) printf("BŁĄD: %s\n", eng.error().c_str());
    printf("obiekty: %zu\n", eng.entityCount());
    GLenum ge = glGetError();
    if (ge) printf("GL error %x\n", ge);
    return eng.error().empty() ? 0 : 1;
}
