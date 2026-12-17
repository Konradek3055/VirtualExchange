// Renderer: niebo proceduralne, oświetlenie PBR-podobne (GGX), mapa cieni ze słońca (PCF), mgła,
// wzory proceduralne materiałów, cząsteczki, mapowanie tonów ACES + gamma, 2D z atlasem czcionki.
#include "renderer.h"

#include <cmath>
#include <cstring>

#include "font_atlas.h"

namespace vxe {

namespace {

const char* COMMON = R"(
vec3 toLinear(vec3 c) { return pow(max(c, vec3(0.0)), vec3(2.2)); }
vec3 aces(vec3 x) { return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0); }
vec3 toScreen(vec3 c) { return pow(aces(c), vec3(1.0 / 2.2)); }
)";

const char* VS3 = R"(
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNrm;
uniform mat4 uMVP;
uniform mat4 uModel;
uniform mat3 uNormalM;
out vec3 vN;
out vec3 vW;
out vec3 vL;
out vec3 vLN;
void main() {
    vW = (uModel * vec4(aPos, 1.0)).xyz;
    vN = uNormalM * aNrm;
    // współrzędne lokalne w skali obiektu: wzór „przykleja się” do obiektu i nie pływa przy ruchu
    vec3 sc = vec3(length(uModel[0].xyz), length(uModel[1].xyz), length(uModel[2].xyz));
    vL = aPos * sc;
    vLN = aNrm;
    gl_Position = uMVP * vec4(aPos, 1.0);
}
)";

const char* FS3 = R"(
in vec3 vN;
in vec3 vW;
in vec3 vL;
in vec3 vLN;
uniform vec4 uColor;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uAmbient;
uniform vec3 uSkyTop;
uniform vec3 uSkyBottom;
uniform vec3 uFogColor;
uniform vec3 uCamPos;
uniform vec2 uFog;
uniform float uEmissive;
uniform int uLit;
uniform vec2 uMat;          // szorstkość, metaliczność
uniform int uPattern;
uniform vec4 uPatColor;
uniform float uPatScale;
uniform mediump sampler2DShadow uShadow;
uniform mat4 uLightVP;
uniform int uShadowOn;
uniform float uExposure;
uniform int uParticle;
out vec4 frag;

float hash(vec3 p) { p = fract(p * 0.3183099 + 0.1); p *= 17.0; return fract(p.x * p.y * p.z * (p.x + p.y + p.z)); }
float noise(vec3 x) {
    vec3 i = floor(x); vec3 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash(i), hash(i + vec3(1,0,0)), f.x), mix(hash(i + vec3(0,1,0)), hash(i + vec3(1,1,0)), f.x), f.y),
               mix(mix(hash(i + vec3(0,0,1)), hash(i + vec3(1,0,1)), f.x), mix(hash(i + vec3(0,1,1)), hash(i + vec3(1,1,1)), f.x), f.y), f.z);
}
float fbm(vec3 p) { float s = 0.0, a = 0.5; for (int i = 0; i < 4; i++) { s += a * noise(p); p *= 2.03; a *= 0.5; } return s; }

float patternMask(vec3 p, vec3 n) {
    vec3 an = abs(n);
    // rzut na płaszczyznę najbardziej prostopadłą do normalnej
    vec2 uv = an.y > an.x && an.y > an.z ? p.xz : (an.x > an.z ? p.zy : p.xy);
    uv *= uPatScale;
    if (uPattern == 1) { vec2 c = floor(uv); return mod(c.x + c.y, 2.0); }
    if (uPattern == 2) { vec2 g = abs(fract(uv) - 0.5); return smoothstep(0.46, 0.48, max(g.x, g.y)); }
    if (uPattern == 3) return fbm(p * uPatScale * 2.0);
    if (uPattern == 4) return step(0.5, fract(uv.x));
    if (uPattern == 5) { vec2 b = uv * vec2(1.0, 2.0); b.x += step(1.0, mod(b.y, 2.0)) * 0.5; vec2 g = fract(b); return step(0.92, max(g.x, g.y * 1.0)); }
    if (uPattern == 6) { float r = length(p.xz * uPatScale * 3.0) + fbm(p * 4.0) * 2.0; return smoothstep(0.3, 0.7, fract(r)) * 0.8 + fbm(p * vec3(1.0, 12.0, 1.0)) * 0.2; }
    if (uPattern == 7) { vec2 g = abs(fract(uv) - 0.5); return smoothstep(0.40, 0.46, max(g.x, g.y)) * 0.8 + hash(floor(vec3(uv, 0.0))) * 0.2; }
    return 0.0;
}

float shadowAt(vec3 w, vec3 n) {
    if (uShadowOn == 0) return 1.0;
    vec4 lp = uLightVP * vec4(w + n * 0.04, 1.0);
    vec3 p = lp.xyz / lp.w * 0.5 + 0.5;
    if (p.x < 0.0 || p.x > 1.0 || p.y < 0.0 || p.y > 1.0 || p.z > 1.0) return 1.0;
    float s = 0.0;
    float t = 1.0 / 2048.0;
    for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) s += texture(uShadow, vec3(p.xy + vec2(x, y) * t * 1.5, p.z - 0.0015));
    float edge = smoothstep(0.85, 1.0, max(abs(p.x - 0.5), abs(p.y - 0.5)) * 2.0);
    return mix(s / 9.0, 1.0, edge);
}

void main() {
    vec3 base = toLinear(uColor.rgb);
    vec3 n = normalize(vN);
    if (!gl_FrontFacing) n = -n;
    if (uPattern > 0) {
        float m = patternMask(vL, normalize(vLN));
        base = mix(base, toLinear(uPatColor.rgb), clamp(m, 0.0, 1.0) * uPatColor.a);
    }
    vec3 col;
    if (uLit == 1) {
        vec3 L = normalize(-uSunDir);
        vec3 V = normalize(uCamPos - vW);
        vec3 H = normalize(L + V);
        float NdL = max(dot(n, L), 0.0), NdV = max(dot(n, V), 0.001), NdH = max(dot(n, H), 0.0);
        float rough = clamp(uMat.x, 0.04, 1.0), a = rough * rough, a2 = a * a;
        float d = NdH * NdH * (a2 - 1.0) + 1.0;
        float D = a2 / (3.14159 * d * d);
        float k = (rough + 1.0) * (rough + 1.0) / 8.0;
        float G = (NdL / (NdL * (1.0 - k) + k)) * (NdV / (NdV * (1.0 - k) + k));
        vec3 F0 = mix(vec3(0.04), base, uMat.y);
        vec3 F = F0 + (1.0 - F0) * pow(1.0 - max(dot(H, V), 0.0), 5.0);
        vec3 spec = D * G * F / max(4.0 * NdL * NdV, 0.001);
        vec3 kd = (1.0 - F) * (1.0 - uMat.y);
        float sh = shadowAt(vW, n);
        vec3 sun = toLinear(uSunColor) * 3.0;
        vec3 direct = (kd * base / 3.14159 + spec) * sun * NdL * sh;
        // światło otoczenia z nieba (półkule) i odbicia
        vec3 skyUp = toLinear(uSkyTop), amb = toLinear(uAmbient);
        amb = mix(vec3(dot(amb, vec3(0.3, 0.5, 0.2))), amb, 0.45);
        vec3 hemi = mix(amb * 0.35, mix(amb, skyUp, 0.25) * 0.75, n.y * 0.5 + 0.5);
        float ao = 0.75 + 0.25 * clamp(n.y * 0.5 + 0.5, 0.0, 1.0);
        vec3 refl = mix(toLinear(uSkyBottom), skyUp, clamp(reflect(-V, n).y * 0.5 + 0.5, 0.0, 1.0));
        vec3 ambient = (kd * base * hemi + F * refl * (1.0 - rough) * 0.5) * ao;
        col = direct + ambient;
    } else col = base;
    col += base * uEmissive * 2.0;
    float dist = length(uCamPos - vW);
    float fog = clamp((dist - uFog.x) / max(uFog.y - uFog.x, 0.001), 0.0, 1.0);
    col = mix(col, toLinear(uFogColor), fog * fog * (3.0 - 2.0 * fog));
    float alpha = uColor.a;
    if (uParticle == 1) { float r = length(vN.xy); alpha *= smoothstep(1.0, 0.2, r); }
    frag = vec4(toScreen(col * uExposure), alpha);
}
)";

const char* VS_DEPTH = R"(
layout(location=0) in vec3 aPos;
uniform mat4 uMVP;
void main() { gl_Position = uMVP * vec4(aPos, 1.0); }
)";

const char* FS_DEPTH = R"(
out vec4 frag;
void main() { frag = vec4(1.0); }
)";

const char* VS_SKY = R"(
out vec2 vNdc;
void main() {
    vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
    vNdc = p;
    gl_Position = vec4(p, 0.9999, 1.0);
}
)";

const char* FS_SKY = R"(
in vec2 vNdc;
uniform mat4 uInvVP;
uniform vec3 uSkyTop;
uniform vec3 uSkyBottom;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform int uSunDisc;
uniform float uExposure;
out vec4 frag;
void main() {
    vec4 a = uInvVP * vec4(vNdc, -1.0, 1.0), b = uInvVP * vec4(vNdc, 1.0, 1.0);
    vec3 dir = normalize(b.xyz / b.w - a.xyz / a.w);
    float h = dir.y;
    vec3 top = toLinear(uSkyTop), hor = toLinear(uSkyBottom);
    vec3 col = mix(hor, top, pow(clamp(h, 0.0, 1.0), 0.55));
    col = mix(col, hor * 0.55, clamp(-h * 3.0, 0.0, 1.0));
    float s = max(dot(dir, normalize(-uSunDir)), 0.0);
    vec3 sun = toLinear(uSunColor);
    col += sun * pow(s, 8.0) * 0.25 + sun * pow(s, 64.0) * 0.4;
    if (uSunDisc == 1) col += sun * smoothstep(0.9993, 0.9997, s) * 8.0;
    frag = vec4(toScreen(col * uExposure), 1.0);
}
)";

const char* VS2 = R"(
layout(location=0) in vec2 aPos;
layout(location=1) in vec2 aUV;
layout(location=2) in vec4 aCol;
uniform mat4 uMVP;
out vec2 vUV;
out vec4 vCol;
void main() { vUV = aUV; vCol = aCol; gl_Position = uMVP * vec4(aPos, 0.0, 1.0); }
)";

const char* FS2 = R"(
in vec2 vUV;
in vec4 vCol;
uniform sampler2D uTex;
out vec4 frag;
void main() {
    float a = texture(uTex, vUV).r;
    frag = vec4(vCol.rgb, vCol.a * a);
}
)";

GLuint shader(GLenum type, const std::string& src, std::string& err) {
    GLuint s = glCreateShader(type);
    std::string full = std::string(VXE_GLSL_HEADER) + COMMON + src;
    const char* p = full.c_str();
    glShaderSource(s, 1, &p, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) { char log[2048]; glGetShaderInfoLog(s, sizeof log, nullptr, log); err += log; }
    return s;
}

GLuint program(const char* vs, const char* fs, std::string& err) {
    GLuint p = glCreateProgram();
    GLuint a = shader(GL_VERTEX_SHADER, vs, err), b = shader(GL_FRAGMENT_SHADER, fs, err);
    glAttachShader(p, a); glAttachShader(p, b);
    glLinkProgram(p);
    GLint ok = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) { char log[2048]; glGetProgramInfoLog(p, sizeof log, nullptr, log); err += log; }
    glDeleteShader(a); glDeleteShader(b);
    return p;
}

const char* U3NAMES[] = {"uMVP", "uModel", "uNormalM", "uColor", "uSunDir", "uSunColor", "uAmbient", "uSkyTop", "uSkyBottom", "uFogColor",
                         "uCamPos", "uFog", "uEmissive", "uLit", "uMat", "uPattern", "uPatColor", "uPatScale", "uShadow", "uLightVP",
                         "uShadowOn", "uExposure", "uParticle"};
enum { U_MVP, U_MODEL, U_NORM, U_COLOR, U_SUNDIR, U_SUNCOL, U_AMB, U_SKY, U_SKYB, U_FOGCOL, U_CAM, U_FOG, U_EMIS, U_LIT, U_MAT, U_PAT,
       U_PATCOL, U_PATSCALE, U_SHADOW, U_LIGHTVP, U_SHADOWON, U_EXPO, U_PART, U_COUNT };

constexpr int SHADOW_RES = 2048;

}  // namespace

std::string Renderer::init() {
    std::string err;
    prog3d = program(VS3, FS3, err);
    prog2d = program(VS2, FS2, err);
    progDepth = program(VS_DEPTH, FS_DEPTH, err);
    progSky = program(VS_SKY, FS_SKY, err);
    if (!err.empty()) return err;
    for (int i = 0; i < U_COUNT; i++) u3[i] = glGetUniformLocation(prog3d, U3NAMES[i]);
    u2mvp = glGetUniformLocation(prog2d, "uMVP");
    u2tex = glGetUniformLocation(prog2d, "uTex");
    uDepthMvp = glGetUniformLocation(progDepth, "uMVP");
    // Atlas czcionki + biały piksel w rogu (dla kształtów bez tekstury)
    std::vector<uint8_t> px(font::atlas, font::atlas + font::ATLAS_W * font::ATLAS_H);
    for (int y = font::ATLAS_H - 3; y < font::ATLAS_H; y++) for (int x = font::ATLAS_W - 3; x < font::ATLAS_W; x++) px[y * font::ATLAS_W + x] = 255;
    glGenTextures(1, &atlas);
    glBindTexture(GL_TEXTURE_2D, atlas);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, font::ATLAS_W, font::ATLAS_H, 0, GL_RED, GL_UNSIGNED_BYTE, px.data());
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glGenVertexArrays(1, &vao2d);
    glGenBuffers(1, &vbo2d);
    glBindVertexArray(vao2d);
    glBindBuffer(GL_ARRAY_BUFFER, vbo2d);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(V2), (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(V2), (void*)(2 * sizeof(float)));
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(V2), (void*)(4 * sizeof(float)));
    glGenVertexArrays(1, &vaoEmpty);
    // Cząsteczki: dynamiczna siatka (pozycja + normalna) rysowana programem 3D
    glGenVertexArrays(1, &vaoPart);
    glGenBuffers(1, &vboPart);
    glBindVertexArray(vaoPart);
    glBindBuffer(GL_ARRAY_BUFFER, vboPart);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 6 * sizeof(float), (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, 6 * sizeof(float), (void*)(3 * sizeof(float)));
    glBindVertexArray(0);
    // Mapa cieni
    glGenTextures(1, &shadowTex);
    glBindTexture(GL_TEXTURE_2D, shadowTex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, SHADOW_RES, SHADOW_RES, 0, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_FUNC, GL_LEQUAL);
    glGenFramebuffers(1, &shadowFbo);
    glBindFramebuffer(GL_FRAMEBUFFER, shadowFbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, shadowTex, 0);
    GLenum none = GL_NONE;
    glDrawBuffers(1, &none);
    glReadBuffer(GL_NONE);
    shadowOk = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindVertexArray(0);
    ready = true;
    return "";
}

void Renderer::lost() {
    gpu.clear();
    ready = false;
}

Renderer::GpuMesh& Renderer::upload(size_t i, MeshData& md) {
    if (gpu.size() <= i) gpu.resize(i + 1);
    GpuMesh& g = gpu[i];
    if (g.vao && g.version == md.version) return g;
    if (!g.vao) { glGenVertexArrays(1, &g.vao); glGenBuffers(1, &g.vbo); glGenBuffers(1, &g.ibo); }
    glBindVertexArray(g.vao);
    glBindBuffer(GL_ARRAY_BUFFER, g.vbo);
    glBufferData(GL_ARRAY_BUFFER, md.verts.size() * sizeof(float), md.verts.data(), GL_STATIC_DRAW);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, g.ibo);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, md.idx.size() * sizeof(uint32_t), md.idx.data(), GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 6 * sizeof(float), (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, 6 * sizeof(float), (void*)(3 * sizeof(float)));
    glBindVertexArray(0);
    g.count = (GLsizei)md.idx.size();
    g.version = md.version;
    return g;
}

void Renderer::drawMesh(GpuMesh& m) {
    glBindVertexArray(m.vao);
    glDrawElements(GL_TRIANGLES, m.count, GL_UNSIGNED_INT, nullptr);
}

static void normalMatrix(const M4& m, float out[9]) {
    // odwrotność transponowana górnej 3×3 (poprawne normalne przy niejednorodnej skali)
    float a = m.m[0], b = m.m[4], c = m.m[8], d = m.m[1], e = m.m[5], f = m.m[9], g = m.m[2], h = m.m[6], i = m.m[10];
    float A = e * i - f * h, B = -(d * i - f * g), C = d * h - e * g;
    float det = a * A + b * B + c * C;
    if (std::fabs(det) < 1e-12f) det = 1e-12f;
    float inv = 1.0f / det;
    // kolumnowo: (M^-1)^T
    out[0] = A * inv; out[1] = B * inv; out[2] = C * inv;
    out[3] = -(b * i - c * h) * inv; out[4] = (a * i - c * g) * inv; out[5] = -(a * h - b * g) * inv;
    out[6] = (b * f - c * e) * inv; out[7] = -(a * f - c * d) * inv; out[8] = (a * e - b * d) * inv;
}

static M4 inverse(const M4& M) {
    const float* m = M.m;
    M4 r{};
    float* inv = r.m;
    inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15] + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10];
    inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15] - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10];
    inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15] + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9];
    inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14] - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9];
    inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15] - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10];
    inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15] + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10];
    inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15] - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9];
    inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14] + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9];
    inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15] + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6];
    inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15] - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6];
    inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15] + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5];
    inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14] - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5];
    inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11] - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6];
    inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11] + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6];
    inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11] - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5];
    inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10] + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5];
    float det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12];
    if (std::fabs(det) < 1e-20f) return M4::identity();
    for (int i = 0; i < 16; i++) inv[i] /= det;
    return r;
}

void Renderer::draw(const FrameData& fd, std::vector<MeshData>& meshes) {
    if (!ready) { if (!init().empty()) return; }
    GLint screenFbo = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &screenFbo);
    M4 ortho = M4::ortho(0, fd.virtW, fd.virtH, 0, -1, 1);
    auto draw2d = [&](const std::vector<V2>& v) {
        if (v.empty()) return;
        glUseProgram(prog2d);
        glUniformMatrix4fv(u2mvp, 1, GL_FALSE, ortho.m);
        glUniform1i(u2tex, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, atlas);
        glBindVertexArray(vao2d);
        glBindBuffer(GL_ARRAY_BUFFER, vbo2d);
        glBufferData(GL_ARRAY_BUFFER, v.size() * sizeof(V2), v.data(), GL_STREAM_DRAW);
        glDrawArrays(GL_TRIANGLES, 0, (GLsizei)v.size());
        glBindVertexArray(0);
    };

    // ---- 1. mapa cieni (głębia z punktu widzenia słońca)
    M4 lightVP = M4::identity();
    bool shadows = fd.has3D && fd.shadowMap && shadowOk;
    if (shadows) {
        V3 L = fd.sunDir.norm();
        float S = fd.shadowSize;
        M4 lv = M4::lookAt(fd.shadowCenter - L * 80.0f, fd.shadowCenter, V3(0, 1, 0));
        // przyciąganie środka do siatki tekseli – cienie nie migoczą przy ruchu kamery
        float texel = 2 * S / SHADOW_RES;
        lv.m[12] = std::floor(lv.m[12] / texel) * texel;
        lv.m[13] = std::floor(lv.m[13] / texel) * texel;
        lightVP = M4::ortho(-S, S, -S, S, 1, 200) * lv;
        glBindFramebuffer(GL_FRAMEBUFFER, shadowFbo);
        glViewport(0, 0, SHADOW_RES, SHADOW_RES);
        glClear(GL_DEPTH_BUFFER_BIT);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(GL_TRUE);
        glDisable(GL_BLEND);
        glEnable(GL_POLYGON_OFFSET_FILL);
        glPolygonOffset(2.0f, 4.0f);
        glUseProgram(progDepth);
        for (auto& it : fd.items) {
            if (!it.castShadow || it.color.a < 0.5f || it.mesh < 0 || (size_t)it.mesh >= meshes.size()) continue;
            M4 mvp = lightVP * it.model;
            glUniformMatrix4fv(uDepthMvp, 1, GL_FALSE, mvp.m);
            drawMesh(upload((size_t)it.mesh, meshes[it.mesh]));
        }
        glDisable(GL_POLYGON_OFFSET_FILL);
        glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)screenFbo);
    }

    // ---- 2. ekran
    glViewport(0, 0, fd.width, fd.height);
    glClearColor(fd.skyBottom.r, fd.skyBottom.g, fd.skyBottom.b, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    glDisable(GL_CULL_FACE);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    M4 vp = fd.proj * fd.view;
    if (fd.has3D) {
        // Niebo proceduralne
        glDisable(GL_DEPTH_TEST);
        glUseProgram(progSky);
        M4 inv = inverse(vp);
        glUniformMatrix4fv(glGetUniformLocation(progSky, "uInvVP"), 1, GL_FALSE, inv.m);
        glUniform3f(glGetUniformLocation(progSky, "uSkyTop"), fd.skyTop.r, fd.skyTop.g, fd.skyTop.b);
        glUniform3f(glGetUniformLocation(progSky, "uSkyBottom"), fd.skyBottom.r, fd.skyBottom.g, fd.skyBottom.b);
        glUniform3f(glGetUniformLocation(progSky, "uSunDir"), fd.sunDir.x, fd.sunDir.y, fd.sunDir.z);
        glUniform3f(glGetUniformLocation(progSky, "uSunColor"), fd.sunColor.r, fd.sunColor.g, fd.sunColor.b);
        glUniform1i(glGetUniformLocation(progSky, "uSunDisc"), fd.sunDisc ? 1 : 0);
        glUniform1f(glGetUniformLocation(progSky, "uExposure"), fd.exposure);
        glBindVertexArray(vaoEmpty);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
    } else {
        float u = (font::ATLAS_W - 1.5f) / font::ATLAS_W, vv = (font::ATLAS_H - 1.5f) / font::ATLAS_H;
        uint32_t t = packColor(fd.skyTop), b = packColor(fd.skyBottom);
        draw2d({{0, 0, u, vv, t}, {fd.virtW, 0, u, vv, t}, {fd.virtW, fd.virtH, u, vv, b},
                {0, 0, u, vv, t}, {fd.virtW, fd.virtH, u, vv, b}, {0, fd.virtH, u, vv, b}});
    }
    if (fd.has3D) {
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glDepthMask(GL_TRUE);
        glUseProgram(prog3d);
        glUniform3f(u3[U_SUNDIR], fd.sunDir.x, fd.sunDir.y, fd.sunDir.z);
        glUniform3f(u3[U_SUNCOL], fd.sunColor.r, fd.sunColor.g, fd.sunColor.b);
        glUniform3f(u3[U_AMB], fd.ambient.r, fd.ambient.g, fd.ambient.b);
        glUniform3f(u3[U_SKY], fd.skyTop.r, fd.skyTop.g, fd.skyTop.b);
        glUniform3f(u3[U_SKYB], fd.skyBottom.r, fd.skyBottom.g, fd.skyBottom.b);
        glUniform3f(u3[U_FOGCOL], fd.fogColor.r, fd.fogColor.g, fd.fogColor.b);
        glUniform3f(u3[U_CAM], fd.camPos.x, fd.camPos.y, fd.camPos.z);
        glUniform2f(u3[U_FOG], fd.fogNear, fd.fogFar);
        glUniform1f(u3[U_EXPO], fd.exposure);
        glUniform1i(u3[U_PART], 0);
        glUniformMatrix4fv(u3[U_LIGHTVP], 1, GL_FALSE, lightVP.m);
        glUniform1i(u3[U_SHADOWON], shadows ? 1 : 0);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, shadowTex);
        glUniform1i(u3[U_SHADOW], 1);
        glActiveTexture(GL_TEXTURE0);
        auto item = [&](const Item3D& it) {
            if (it.mesh < 0 || (size_t)it.mesh >= meshes.size()) return;
            M4 mvp = vp * it.model;
            float nm[9];
            normalMatrix(it.model, nm);
            glUniformMatrix4fv(u3[U_MVP], 1, GL_FALSE, mvp.m);
            glUniformMatrix4fv(u3[U_MODEL], 1, GL_FALSE, it.model.m);
            glUniformMatrix3fv(u3[U_NORM], 1, GL_FALSE, nm);
            glUniform4f(u3[U_COLOR], it.color.r, it.color.g, it.color.b, it.color.a);
            glUniform1f(u3[U_EMIS], it.emissive);
            glUniform1i(u3[U_LIT], it.lit ? 1 : 0);
            glUniform2f(u3[U_MAT], it.mat.rough, it.mat.metal);
            glUniform1i(u3[U_PAT], it.mat.pattern);
            glUniform4f(u3[U_PATCOL], it.mat.patColor.r, it.mat.patColor.g, it.mat.patColor.b, it.mat.patColor.a);
            glUniform1f(u3[U_PATSCALE], it.mat.patScale);
            drawMesh(upload((size_t)it.mesh, meshes[it.mesh]));
        };
        glDisable(GL_BLEND);
        for (auto& it : fd.items) if (it.color.a >= 0.999f) item(it);
        glEnable(GL_BLEND);
        glDepthMask(GL_FALSE);
        if (!shadows) {
            glEnable(GL_POLYGON_OFFSET_FILL);
            glPolygonOffset(-1, -1);
            for (auto& it : fd.shadows) item(it);
            glDisable(GL_POLYGON_OFFSET_FILL);
        }
        for (auto& it : fd.items) if (it.color.a < 0.999f) item(it);
        // Cząsteczki: kwadraty zwrócone do kamery, świecące, mieszanie addytywne
        if (!fd.particles.empty()) {
            V3 right(fd.view.m[0], fd.view.m[4], fd.view.m[8]), up(fd.view.m[1], fd.view.m[5], fd.view.m[9]);
            size_t n = fd.particles.size() / 8;
            std::vector<float> verts;
            verts.reserve(n * 36);
            std::vector<uint32_t> cols;
            glBlendFunc(GL_SRC_ALPHA, GL_ONE);
            M4 id = M4::identity();
            float nm[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
            glUniformMatrix4fv(u3[U_MVP], 1, GL_FALSE, vp.m);
            glUniformMatrix4fv(u3[U_MODEL], 1, GL_FALSE, id.m);
            glUniformMatrix3fv(u3[U_NORM], 1, GL_FALSE, nm);
            glUniform1i(u3[U_LIT], 0);
            glUniform1i(u3[U_PAT], 0);
            glUniform1f(u3[U_EMIS], 0.5f);
            glUniform1i(u3[U_PART], 1);
            glBindVertexArray(vaoPart);
            glBindBuffer(GL_ARRAY_BUFFER, vboPart);
            for (size_t i = 0; i < n; i++) {
                const float* p = &fd.particles[i * 8];
                V3 c(p[0], p[1], p[2]);
                float s = p[3] * 0.5f;
                V3 a = c - right * s - up * s, b = c + right * s - up * s, d = c + right * s + up * s, e = c - right * s + up * s;
                // „normalna” niesie współrzędne narożnika – shader robi z kwadratu miękkie koło
                float q[36] = {a.x, a.y, a.z, -1, -1, 0, b.x, b.y, b.z, 1, -1, 0, d.x, d.y, d.z, 1, 1, 0,
                               a.x, a.y, a.z, -1, -1, 0, d.x, d.y, d.z, 1, 1, 0, e.x, e.y, e.z, -1, 1, 0};
                glUniform4f(u3[U_COLOR], p[4], p[5], p[6], p[7]);
                glBufferData(GL_ARRAY_BUFFER, sizeof q, q, GL_STREAM_DRAW);
                glDrawArrays(GL_TRIANGLES, 0, 6);
            }
            glBindVertexArray(0);
            glUniform1i(u3[U_PART], 0);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        }
        glDepthMask(GL_TRUE);
        glDisable(GL_DEPTH_TEST);
    }
    draw2d(fd.tris2d);
}

}  // namespace vxe
