// Renderer OpenGL ES 3.0 (Android, tryb bez okna) / OpenGL 3.3 core (PC) – ten sam kod, inne nagłówki.
#pragma once

#include <string>
#include <vector>

#include "../engine/engine.h"
#include "gl.h"

namespace vxe {

class Renderer {
public:
    /** Wywołać z aktywnym kontekstem GL. Zwraca pusty napis albo błąd kompilacji shaderów. */
    std::string init();
    void draw(const FrameData& fd, std::vector<MeshData>& meshes);
    /** Po utracie kontekstu (Android) – zasoby trzeba utworzyć od nowa. */
    void lost();

private:
    struct GpuMesh { GLuint vao = 0, vbo = 0, ibo = 0; GLsizei count = 0; int version = 0; };
    std::vector<GpuMesh> gpu;
    GLuint prog3d = 0, prog2d = 0, progDepth = 0, progSky = 0, atlas = 0, vao2d = 0, vbo2d = 0, vaoEmpty = 0, vaoPart = 0, vboPart = 0;
    GLuint shadowTex = 0, shadowFbo = 0;
    bool shadowOk = false;
    GLint u3[32]{};
    GLint u2mvp = -1, u2tex = -1, uDepthMvp = -1;
    bool ready = false;
    void drawMesh(GpuMesh& m);
    GpuMesh& upload(size_t i, MeshData& md);
};

}  // namespace vxe
