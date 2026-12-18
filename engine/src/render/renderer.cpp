// Renderer: niebo proceduralne, PBR (GGX) z teksturami i mapami normalnych, mapa cieni słońca (PCF), światła punktowe
// i reflektory, skórowanie na GPU (macierze kości w teksturze), mgła, wzory proceduralne, cząsteczki, obrys
// zaznaczenia, siatka edytora, bloom + SSAO + winieta, mapowanie tonów ACES + gamma, 2D z atlasem czcionki i sprite'ami.
#include "renderer.h"

#include <algorithm>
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
layout(location=2) in vec2 aUV;
layout(location=3) in vec4 aJoints;
layout(location=4) in vec4 aWeights;
uniform mat4 uVP;
uniform mat4 uModel;
uniform mat3 uNormalM;
uniform highp sampler2D uBones;
uniform int uSkinned;
uniform int uBoneOff;
uniform float uOutline;
uniform vec2 uUVScale;
out vec3 vN;
out vec3 vW;
out vec3 vL;
out vec3 vLN;
out vec2 vUV;
mat4 bone(int i) {
    int b = (uBoneOff + i) * 4;
    return mat4(texelFetch(uBones, ivec2(b % 1024, b / 1024), 0), texelFetch(uBones, ivec2((b + 1) % 1024, (b + 1) / 1024), 0),
                texelFetch(uBones, ivec2((b + 2) % 1024, (b + 2) / 1024), 0), texelFetch(uBones, ivec2((b + 3) % 1024, (b + 3) / 1024), 0));
}
void main() {
    vec4 p = vec4(aPos, 1.0);
    vec3 n = aNrm;
    if (uSkinned == 1) {
        mat4 s = bone(int(aJoints.x)) * aWeights.x + bone(int(aJoints.y)) * aWeights.y + bone(int(aJoints.z)) * aWeights.z + bone(int(aJoints.w)) * aWeights.w;
        p = s * p;
        n = mat3(s) * n;
    }
    vW = (uModel * p).xyz;
    vN = uNormalM * n;
    if (uOutline > 0.0) vW += normalize(vN) * uOutline;
    // współrzędne lokalne w skali obiektu: wzór „przykleja się” do obiektu i nie pływa przy ruchu
    vec3 sc = vec3(length(uModel[0].xyz), length(uModel[1].xyz), length(uModel[2].xyz));
    vL = p.xyz * sc;
    vLN = n;
    vUV = aUV * uUVScale;
    gl_Position = uVP * vec4(vW, 1.0);
}
)";

const char* FS3 = R"(
in vec3 vN;
in vec3 vW;
in vec3 vL;
in vec3 vLN;
in vec2 vUV;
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
uniform sampler2D uAlbedoTex;
uniform sampler2D uNormalTex;
uniform sampler2D uMRTex;
uniform sampler2D uEmisTex;
uniform sampler2D uOccTex;
uniform int uTexFlags;      // 1 kolor, 2 normalne, 4 metal/szorstkość, 8 świecenie, 16 AO
uniform vec3 uEmisColor;
uniform float uNormalScale;
uniform int uAlphaMode;
uniform float uCutoff;
uniform vec3 uLPos[8];
uniform vec3 uLDir[8];
uniform vec3 uLCol[8];
uniform vec4 uLPar[8];      // zasięg, cos wewnętrzny, cos zewnętrzny, typ (0 punkt, 1 reflektor)
uniform int uLCount;
uniform int uFlatOn;
uniform vec3 uFlat;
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

// mapa normalnych bez stycznych w siatce: rama z pochodnych ekranowych
vec3 perturb(vec3 N, vec3 p, vec2 uv, vec3 tn) {
    vec3 dp1 = dFdx(p), dp2 = dFdy(p);
    vec2 duv1 = dFdx(uv), duv2 = dFdy(uv);
    vec3 dp2perp = cross(dp2, N), dp1perp = cross(N, dp1);
    vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
    vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;
    float m = max(dot(T, T), dot(B, B));
    if (m < 1e-20) return N;
    float inv = inversesqrt(m);
    return normalize(mat3(T * inv, B * inv, N) * tn);
}

vec3 brdf(vec3 n, vec3 V, vec3 L, vec3 base, float rough, float metal, vec3 radiance) {
    vec3 H = normalize(L + V);
    float NdL = max(dot(n, L), 0.0), NdV = max(dot(n, V), 0.001), NdH = max(dot(n, H), 0.0);
    float a = rough * rough, a2 = a * a;
    float d = NdH * NdH * (a2 - 1.0) + 1.0;
    float D = a2 / (3.14159 * d * d);
    float k = (rough + 1.0) * (rough + 1.0) / 8.0;
    float G = (NdL / (NdL * (1.0 - k) + k)) * (NdV / (NdV * (1.0 - k) + k));
    vec3 F0 = mix(vec3(0.04), base, metal);
    vec3 F = F0 + (1.0 - F0) * pow(1.0 - max(dot(H, V), 0.0), 5.0);
    vec3 spec = D * G * F / max(4.0 * NdL * NdV, 0.001);
    vec3 kd = (1.0 - F) * (1.0 - metal);
    return (kd * base / 3.14159 + spec) * radiance * NdL;
}

void main() {
    if (uFlatOn == 1) { frag = vec4(uFlat, 1.0); return; }
    vec4 albedo = uColor;
    if ((uTexFlags & 1) != 0) { vec4 t = texture(uAlbedoTex, vUV); albedo = vec4(toLinear(albedo.rgb) * pow(t.rgb, vec3(2.2)), albedo.a * t.a); }
    else albedo.rgb = toLinear(albedo.rgb);
    if (uAlphaMode == 1 && albedo.a < uCutoff) discard;
    vec3 base = albedo.rgb;
    vec3 n = normalize(vN);
    if (!gl_FrontFacing) n = -n;
    if ((uTexFlags & 2) != 0) {
        vec3 tn = texture(uNormalTex, vUV).xyz * 2.0 - 1.0;
        tn.xy *= uNormalScale;
        n = perturb(n, vW, vUV, normalize(tn));
    }
    if (uPattern > 0) {
        float m = patternMask(vL, normalize(vLN));
        base = mix(base, toLinear(uPatColor.rgb), clamp(m, 0.0, 1.0) * uPatColor.a);
    }
    float rough = uMat.x, metal = uMat.y, occ = 1.0;
    if ((uTexFlags & 4) != 0) { vec4 mr = texture(uMRTex, vUV); rough *= mr.g; metal *= mr.b; }
    if ((uTexFlags & 16) != 0) occ = texture(uOccTex, vUV).r;
    rough = clamp(rough, 0.04, 1.0);
    vec3 col;
    if (uLit == 1) {
        vec3 V = normalize(uCamPos - vW);
        float sh = shadowAt(vW, n);
        vec3 direct = brdf(n, V, normalize(-uSunDir), base, rough, metal, toLinear(uSunColor) * 3.0 * sh);
        for (int i = 0; i < 8; i++) {
            if (i >= uLCount) break;
            vec3 d = uLPos[i] - vW;
            float dist = length(d);
            vec3 L = d / max(dist, 1e-4);
            float x = dist / uLPar[i].x;
            float att = clamp(1.0 - x * x * x * x, 0.0, 1.0);
            att = att * att / (dist * dist * 0.25 + 1.0);
            if (uLPar[i].w > 0.5) att *= smoothstep(uLPar[i].z, uLPar[i].y, dot(-L, uLDir[i]));
            if (att > 0.0) direct += brdf(n, V, L, base, rough, metal, uLCol[i] * att * 4.0);
        }
        // światło otoczenia z nieba (półkule) i odbicia
        vec3 skyUp = toLinear(uSkyTop), amb = toLinear(uAmbient);
        amb = mix(vec3(dot(amb, vec3(0.3, 0.5, 0.2))), amb, 0.45);
        vec3 hemi = mix(amb * 0.35, mix(amb, skyUp, 0.25) * 0.75, n.y * 0.5 + 0.5);
        float ao = (0.75 + 0.25 * clamp(n.y * 0.5 + 0.5, 0.0, 1.0)) * occ;
        vec3 F0 = mix(vec3(0.04), base, metal);
        float NdV = max(dot(n, V), 0.0);
        vec3 F = F0 + (max(vec3(1.0 - rough), F0) - F0) * pow(1.0 - NdV, 5.0);
        vec3 refl = mix(toLinear(uSkyBottom), skyUp, clamp(reflect(-V, n).y * 0.5 + 0.5, 0.0, 1.0));
        vec3 kd = (1.0 - F) * (1.0 - metal);
        vec3 ambient = (kd * base * hemi + F * refl * (1.0 - rough * 0.7) * 0.6) * ao;
        col = direct + ambient;
    } else col = base;
    col += base * uEmissive * 2.0;
    vec3 emis = uEmisColor;
    if ((uTexFlags & 8) != 0) emis *= pow(texture(uEmisTex, vUV).rgb, vec3(2.2));
    col += emis * 2.0;
    float dist = length(uCamPos - vW);
    float fog = clamp((dist - uFog.x) / max(uFog.y - uFog.x, 0.001), 0.0, 1.0);
    col = mix(col, toLinear(uFogColor), fog * fog * (3.0 - 2.0 * fog));
    float alpha = albedo.a;
    if (uAlphaMode == 1) alpha = 1.0;
    if (uParticle == 1) { float r = length(vN.xy); alpha *= smoothstep(1.0, 0.2, r); }
    frag = vec4(toScreen(col * uExposure), alpha);
}
)";

const char* VS_DEPTH = R"(
layout(location=0) in vec3 aPos;
layout(location=3) in vec4 aJoints;
layout(location=4) in vec4 aWeights;
uniform mat4 uMVP;
uniform highp sampler2D uBones;
uniform int uSkinned;
uniform int uBoneOff;
mat4 bone(int i) {
    int b = (uBoneOff + i) * 4;
    return mat4(texelFetch(uBones, ivec2(b % 1024, b / 1024), 0), texelFetch(uBones, ivec2((b + 1) % 1024, (b + 1) / 1024), 0),
                texelFetch(uBones, ivec2((b + 2) % 1024, (b + 2) / 1024), 0), texelFetch(uBones, ivec2((b + 3) % 1024, (b + 3) / 1024), 0));
}
void main() {
    vec4 p = vec4(aPos, 1.0);
    if (uSkinned == 1) p = (bone(int(aJoints.x)) * aWeights.x + bone(int(aJoints.y)) * aWeights.y + bone(int(aJoints.z)) * aWeights.z + bone(int(aJoints.w)) * aWeights.w) * p;
    gl_Position = uMVP * p;
}
)";

const char* FS_DEPTH = R"(
out vec4 frag;
void main() { frag = vec4(1.0); }
)";

const char* VS_FULL = R"(
out vec2 vNdc;
out vec2 vUV;
void main() {
    vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
    vNdc = p;
    vUV = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.9999, 1.0);
}
)";

const char* FS_SKY = R"(
in vec2 vNdc;
in vec2 vUV;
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

// Bloom: jasne fragmenty (próg) w 1/4 rozdzielczości
const char* FS_BRIGHT = R"(
in vec2 vUV;
uniform sampler2D uTex;
uniform vec2 uTexel;
uniform float uThreshold;
out vec4 frag;
void main() {
    vec3 c = vec3(0.0);
    c += texture(uTex, vUV + uTexel * vec2(-1.0, -1.0)).rgb;
    c += texture(uTex, vUV + uTexel * vec2(1.0, -1.0)).rgb;
    c += texture(uTex, vUV + uTexel * vec2(-1.0, 1.0)).rgb;
    c += texture(uTex, vUV + uTexel * vec2(1.0, 1.0)).rgb;
    c *= 0.25;
    float l = max(c.r, max(c.g, c.b));
    frag = vec4(c * smoothstep(uThreshold, uThreshold + 0.25, l), 1.0);
}
)";

const char* FS_BLUR = R"(
in vec2 vUV;
uniform sampler2D uTex;
uniform vec2 uDir;
out vec4 frag;
void main() {
    vec3 c = texture(uTex, vUV).rgb * 0.227;
    c += (texture(uTex, vUV + uDir * 1.385).rgb + texture(uTex, vUV - uDir * 1.385).rgb) * 0.316;
    c += (texture(uTex, vUV + uDir * 3.231).rgb + texture(uTex, vUV - uDir * 3.231).rgb) * 0.070;
    frag = vec4(c, 1.0);
}
)";

const char* FS_POST = R"(
in vec2 vUV;
uniform sampler2D uScene;
uniform sampler2D uBloom;
uniform highp sampler2D uDepth;
uniform float uBloomK;
uniform float uVignette;
uniform float uAO;
uniform vec2 uTexel;
uniform float uProjY;
out vec4 frag;
float lin(float d) { float z = d * 2.0 - 1.0; return 2.0 * 0.1 * 500.0 / (500.0 + 0.1 - z * (500.0 - 0.1)); }
void main() {
    vec3 c = texture(uScene, vUV).rgb;
    if (uAO > 0.0) {
        float d0 = texture(uDepth, vUV).r;
        if (d0 < 0.99999) {
            float z0 = lin(d0);
            float rad = clamp(0.6 * uProjY / z0 * 0.5, 2.0 * uTexel.y, 0.08);
            float occ = 0.0;
            float jit = fract(sin(dot(vUV, vec2(12.9898, 78.233))) * 43758.5453) * 6.283;
            for (int i = 0; i < 12; i++) {
                float a = float(i) * 2.39996 + jit;
                float r = rad * (float(i) + 1.0) / 12.0;
                vec2 o = vec2(cos(a), sin(a)) * r * vec2(uTexel.x / uTexel.y, 1.0);
                float z = lin(texture(uDepth, vUV + o).r);
                float diff = z0 - z;
                occ += step(0.03 * z0, diff) * (1.0 - smoothstep(0.3, 1.5, diff));
            }
            c *= 1.0 - uAO * 0.7 * occ / 12.0;
        }
    }
    c += texture(uBloom, vUV).rgb * uBloomK;
    if (uVignette > 0.0) { vec2 q = vUV - 0.5; c *= 1.0 - uVignette * smoothstep(0.25, 0.75, dot(q, q) * 2.0); }
    frag = vec4(c, 1.0);
}
)";

const char* VS_LINE = R"(
layout(location=0) in vec3 aPos;
layout(location=1) in vec4 aCol;
uniform mat4 uVP;
uniform vec3 uCam;
uniform float uFade;
out vec4 vCol;
void main() {
    vCol = aCol;
    if (uFade > 0.0) vCol.a *= 1.0 - smoothstep(uFade * 0.4, uFade, length(aPos - uCam));
    gl_Position = uVP * vec4(aPos, 1.0);
}
)";

const char* FS_LINE = R"(
in vec4 vCol;
out vec4 frag;
void main() { frag = vCol; }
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
uniform int uMode;
out vec4 frag;
void main() {
    if (uMode == 1) { frag = texture(uTex, vUV) * vCol; return; }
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

const char* U3NAMES[] = {"uVP", "uModel", "uNormalM", "uColor", "uSunDir", "uSunColor", "uAmbient", "uSkyTop", "uSkyBottom", "uFogColor",
                         "uCamPos", "uFog", "uEmissive", "uLit", "uMat", "uPattern", "uPatColor", "uPatScale", "uShadow", "uLightVP",
                         "uShadowOn", "uExposure", "uParticle", "uBones", "uSkinned", "uBoneOff", "uOutline", "uUVScale", "uAlbedoTex",
                         "uNormalTex", "uMRTex", "uEmisTex", "uOccTex", "uTexFlags", "uEmisColor", "uNormalScale", "uAlphaMode", "uCutoff",
                         "uLPos", "uLDir", "uLCol", "uLPar", "uLCount", "uFlatOn", "uFlat"};
enum { U_VP, U_MODEL, U_NORM, U_COLOR, U_SUNDIR, U_SUNCOL, U_AMB, U_SKY, U_SKYB, U_FOGCOL, U_CAM, U_FOG, U_EMIS, U_LIT, U_MAT, U_PAT,
       U_PATCOL, U_PATSCALE, U_SHADOW, U_LIGHTVP, U_SHADOWON, U_EXPO, U_PART, U_BONES, U_SKINNED, U_BONEOFF, U_OUTLINE, U_UVSCALE,
       U_ALBEDO, U_NORMALTEX, U_MRTEX, U_EMISTEX, U_OCCTEX, U_TEXFLAGS, U_EMISCOL, U_NSCALE, U_ALPHAMODE, U_CUTOFF, U_LPOS, U_LDIR,
       U_LCOL, U_LPAR, U_LCOUNT, U_FLATON, U_FLAT, U_COUNT };

constexpr int SHADOW_RES = 2048;
constexpr int BONE_W = 1024;   // tekseli w wierszu tekstury kości (256 kości)

void fullscreen(GLuint vao) { glBindVertexArray(vao); glDrawArrays(GL_TRIANGLES, 0, 3); glBindVertexArray(0); }

}  // namespace

std::string Renderer::init() {
    std::string err;
    GLint prevFbo = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &prevFbo);   // init nie może zmienić celu rysowania
    prog3d = program(VS3, FS3, err);
    prog2d = program(VS2, FS2, err);
    progDepth = program(VS_DEPTH, FS_DEPTH, err);
    progSky = program(VS_FULL, FS_SKY, err);
    progLine = program(VS_LINE, FS_LINE, err);
    progPost = program(VS_FULL, FS_POST, err);
    progBright = program(VS_FULL, FS_BRIGHT, err);
    progBlur = program(VS_FULL, FS_BLUR, err);
    if (!err.empty()) return err;
    for (int i = 0; i < U_COUNT; i++) u3[i] = glGetUniformLocation(prog3d, U3NAMES[i]);
    u2mvp = glGetUniformLocation(prog2d, "uMVP");
    u2tex = glGetUniformLocation(prog2d, "uTex");
    u2mode = glGetUniformLocation(prog2d, "uMode");
    uDepthMvp = glGetUniformLocation(progDepth, "uMVP");
    uDepthBones = glGetUniformLocation(progDepth, "uBones");
    uDepthBoneOff = glGetUniformLocation(progDepth, "uBoneOff");
    uDepthSkinned = glGetUniformLocation(progDepth, "uSkinned");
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
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    // biała tekstura zastępcza i tekstura kości
    uint32_t white = 0xffffffff;
    glGenTextures(1, &whiteTex);
    glBindTexture(GL_TEXTURE_2D, whiteTex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, &white);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glGenTextures(1, &boneTex);
    glBindTexture(GL_TEXTURE_2D, boneTex);
    std::vector<float> ident(16 * 4, 0.0f);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 16, 1, 0, GL_RGBA, GL_FLOAT, ident.data());
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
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
    glVertexAttrib4f(2, 0, 0, 0, 0);
    glVertexAttrib4f(3, 0, 0, 0, 0);
    glVertexAttrib4f(4, 0, 0, 0, 0);
    // Linie (siatka, kolidery, ikony świateł)
    glGenVertexArrays(1, &vaoLine);
    glGenBuffers(1, &vboLine);
    glBindVertexArray(vaoLine);
    glBindBuffer(GL_ARRAY_BUFFER, vboLine);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 7 * sizeof(float), (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, 7 * sizeof(float), (void*)(3 * sizeof(float)));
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
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)prevFbo);
    glBindVertexArray(0);
    GLint ms = 0;
    glGetIntegerv(GL_MAX_SAMPLES, &ms);
    samples = std::min(4, (int)ms);
    postW = postH = 0;
    ready = true;
    return "";
}

void Renderer::lost() {
    gpu.clear();
    gtex.clear();
    msFbo = sceneFbo = 0;
    blurFbo[0] = blurFbo[1] = 0;
    postW = postH = 0;
    ready = false;
}

bool Renderer::ensurePost(int w, int h) {
    if (w == postW && h == postH) return postOk;
    if (!msFbo) {
        glGenFramebuffers(1, &msFbo); glGenRenderbuffers(1, &msColor); glGenRenderbuffers(1, &msDepth);
        glGenFramebuffers(1, &sceneFbo); glGenTextures(1, &sceneTex); glGenTextures(1, &sceneDepth);
        glGenFramebuffers(2, blurFbo); glGenTextures(2, blurTex);
    }
    postW = w; postH = h;
    auto tex = [](GLuint t, GLint fmt, int tw, int th, GLenum f, GLenum type, bool lin) {
        glBindTexture(GL_TEXTURE_2D, t);
        glTexImage2D(GL_TEXTURE_2D, 0, fmt, tw, th, 0, f, type, nullptr);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, lin ? GL_LINEAR : GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, lin ? GL_LINEAR : GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    };
    tex(sceneTex, GL_RGBA8, w, h, GL_RGBA, GL_UNSIGNED_BYTE, true);
    tex(sceneDepth, GL_DEPTH_COMPONENT24, w, h, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT, false);
    glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, sceneTex, 0);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, sceneDepth, 0);
    postOk = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (samples > 1) {
        glBindRenderbuffer(GL_RENDERBUFFER, msColor);
        glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, GL_RGBA8, w, h);
        glBindRenderbuffer(GL_RENDERBUFFER, msDepth);
        glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, GL_DEPTH_COMPONENT24, w, h);
        glBindFramebuffer(GL_FRAMEBUFFER, msFbo);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, msColor);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, msDepth);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) samples = 0;
    }
    int bw = std::max(1, w / 4), bh = std::max(1, h / 4);
    for (int i = 0; i < 2; i++) {
        tex(blurTex[i], GL_RGBA8, bw, bh, GL_RGBA, GL_UNSIGNED_BYTE, true);
        glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[i]);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, blurTex[i], 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) postOk = false;
    }
    return postOk;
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
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 8 * sizeof(float), (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, 8 * sizeof(float), (void*)(3 * sizeof(float)));
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, 8 * sizeof(float), (void*)(6 * sizeof(float)));
    g.skinned = !md.skin.empty() && md.skin.size() / 8 == md.verts.size() / 8;
    if (g.skinned) {
        if (!g.skinVbo) glGenBuffers(1, &g.skinVbo);
        glBindBuffer(GL_ARRAY_BUFFER, g.skinVbo);
        glBufferData(GL_ARRAY_BUFFER, md.skin.size() * sizeof(float), md.skin.data(), GL_STATIC_DRAW);
        glEnableVertexAttribArray(3);
        glVertexAttribPointer(3, 4, GL_FLOAT, GL_FALSE, 8 * sizeof(float), (void*)0);
        glEnableVertexAttribArray(4);
        glVertexAttribPointer(4, 4, GL_FLOAT, GL_FALSE, 8 * sizeof(float), (void*)(4 * sizeof(float)));
    } else {
        glDisableVertexAttribArray(3);
        glDisableVertexAttribArray(4);
    }
    glBindVertexArray(0);
    g.count = (GLsizei)md.idx.size();
    g.version = md.version;
    return g;
}

GLuint Renderer::texture(int i, std::vector<TextureData>& t) {
    if (i < 0 || i >= (int)t.size() || t[i].rgba.empty()) return 0;
    if ((int)gtex.size() <= i) gtex.resize(i + 1);
    GpuTex& g = gtex[i];
    TextureData& td = t[i];
    if (g.id && g.version == td.version) return g.id;
    if (!g.id) glGenTextures(1, &g.id);
    glBindTexture(GL_TEXTURE_2D, g.id);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, td.w, td.h, 0, GL_RGBA, GL_UNSIGNED_BYTE, td.rgba.data());
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    if (td.nearest) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    } else {
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    }
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
    g.version = td.version;
    return g.id;
}

void Renderer::drawMesh(GpuMesh& m) {
    glBindVertexArray(m.vao);
    glDrawElements(GL_TRIANGLES, m.count, GL_UNSIGNED_INT, nullptr);
    calls++;
    tris += m.count / 3;
}

static void normalMatrix(const M4& m, float out[9]) {
    // odwrotność transponowana górnej 3×3 (poprawne normalne przy niejednorodnej skali)
    float a = m.m[0], b = m.m[4], c = m.m[8], d = m.m[1], e = m.m[5], f = m.m[9], g = m.m[2], h = m.m[6], i = m.m[10];
    float A = e * i - f * h, B = -(d * i - f * g), C = d * h - e * g;
    float det = a * A + b * B + c * C;
    if (std::fabs(det) < 1e-12f) det = 1e-12f;
    float inv = 1.0f / det;
    out[0] = A * inv; out[1] = B * inv; out[2] = C * inv;
    out[3] = -(b * i - c * h) * inv; out[4] = (a * i - c * g) * inv; out[5] = -(a * h - b * g) * inv;
    out[6] = (b * f - c * e) * inv; out[7] = -(a * f - c * d) * inv; out[8] = (a * e - b * d) * inv;
}

void Renderer::draw(const FrameData& fd, std::vector<MeshData>& meshes, std::vector<TextureData>& textures) {
    if (!ready) { if (!init().empty()) return; }
    calls = tris = 0;
    GLint screenFbo = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &screenFbo);
    M4 ortho = M4::ortho(0, fd.virtW, fd.virtH, 0, -1, 1);

    // ---- kości wszystkich skórowanych obiektów w jednej teksturze
    if (!fd.bones.empty()) {
        size_t texels = fd.bones.size() / 4;
        int rows = (int)((texels + BONE_W - 1) / BONE_W);
        std::vector<float> buf((size_t)BONE_W * rows * 4, 0.0f);
        std::memcpy(buf.data(), fd.bones.data(), fd.bones.size() * sizeof(float));
        glBindTexture(GL_TEXTURE_2D, boneTex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, BONE_W, rows, 0, GL_RGBA, GL_FLOAT, buf.data());
    }
    glActiveTexture(GL_TEXTURE7);
    glBindTexture(GL_TEXTURE_2D, boneTex);
    glActiveTexture(GL_TEXTURE0);

    // ---- 1. mapa cieni (głębia z punktu widzenia słońca)
    M4 lightVP = M4::identity();
    bool shadows = fd.has3D && fd.shadowMap && shadowOk;
    if (shadows) {
        V3 L = fd.sunDir.norm();
        float S = fd.shadowSize;
        M4 lv = M4::lookAt(fd.shadowCenter - L * 80.0f, fd.shadowCenter, V3(0, 1, 0));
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
        glUniform1i(uDepthBones, 7);
        for (auto& it : fd.items) {
            if (!it.castShadow || it.color.a < 0.5f || it.mat.alpha == 2 || it.mesh < 0 || (size_t)it.mesh >= meshes.size()) continue;
            M4 mvp = lightVP * it.model;
            glUniformMatrix4fv(uDepthMvp, 1, GL_FALSE, mvp.m);
            GpuMesh& g = upload((size_t)it.mesh, meshes[it.mesh]);
            glUniform1i(uDepthSkinned, g.skinned && it.boneOffset >= 0 ? 1 : 0);
            glUniform1i(uDepthBoneOff, std::max(0, it.boneOffset));
            drawMesh(g);
        }
        glDisable(GL_POLYGON_OFFSET_FILL);
    }

    // ---- 2. cel rysowania: ekran albo bufor efektów obrazu (MSAA)
    bool post = fd.has3D && (fd.bloom > 0 || fd.ssao > 0 || fd.vignette > 0) && ensurePost(fd.width, fd.height);
    GLuint target = (GLuint)screenFbo;
    if (post) target = samples > 1 ? msFbo : sceneFbo;
    glBindFramebuffer(GL_FRAMEBUFFER, target);
    glViewport(0, 0, fd.width, fd.height);
    glClearColor(fd.skyBottom.r, fd.skyBottom.g, fd.skyBottom.b, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    glDisable(GL_CULL_FACE);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    M4 vp = fd.proj * fd.view;
    auto draw2d = [&](const std::vector<V2>& v, const std::vector<Batch2D>& batches) {
        if (v.empty()) return;
        glUseProgram(prog2d);
        glUniformMatrix4fv(u2mvp, 1, GL_FALSE, ortho.m);
        glUniform1i(u2tex, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindVertexArray(vao2d);
        glBindBuffer(GL_ARRAY_BUFFER, vbo2d);
        glBufferData(GL_ARRAY_BUFFER, v.size() * sizeof(V2), v.data(), GL_STREAM_DRAW);
        auto run = [&](int tex, size_t start, size_t count) {
            if (!count) return;
            GLuint id = tex >= 0 ? texture(tex, textures) : 0;
            glBindTexture(GL_TEXTURE_2D, id ? id : atlas);
            glUniform1i(u2mode, id ? 1 : 0);
            glDrawArrays(GL_TRIANGLES, (GLint)start, (GLsizei)count);
            calls++;
        };
        if (batches.empty()) run(-1, 0, v.size());
        else for (size_t i = 0; i < batches.size(); i++) {
            size_t s = batches[i].start, e = i + 1 < batches.size() ? batches[i + 1].start : v.size();
            if (e > s) run(batches[i].tex, s, e - s);
        }
        glBindVertexArray(0);
    };
    if (fd.has3D) {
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
        fullscreen(vaoEmpty);
    } else {
        float u = (font::ATLAS_W - 1.5f) / font::ATLAS_W, vv = (font::ATLAS_H - 1.5f) / font::ATLAS_H;
        uint32_t t = packColor(fd.skyTop), b = packColor(fd.skyBottom);
        draw2d({{0, 0, u, vv, t}, {fd.virtW, 0, u, vv, t}, {fd.virtW, fd.virtH, u, vv, b},
                {0, 0, u, vv, t}, {fd.virtW, fd.virtH, u, vv, b}, {0, fd.virtH, u, vv, b}}, {});
    }
    if (fd.has3D) {
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glDepthMask(GL_TRUE);
        glUseProgram(prog3d);
        glUniformMatrix4fv(u3[U_VP], 1, GL_FALSE, vp.m);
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
        glUniform1i(u3[U_FLATON], 0);
        glUniform1f(u3[U_OUTLINE], 0);
        glUniformMatrix4fv(u3[U_LIGHTVP], 1, GL_FALSE, lightVP.m);
        glUniform1i(u3[U_SHADOWON], shadows ? 1 : 0);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, shadowTex);
        glUniform1i(u3[U_SHADOW], 1);
        glUniform1i(u3[U_BONES], 7);
        glUniform1i(u3[U_ALBEDO], 2);
        glUniform1i(u3[U_NORMALTEX], 3);
        glUniform1i(u3[U_MRTEX], 4);
        glUniform1i(u3[U_EMISTEX], 5);
        glUniform1i(u3[U_OCCTEX], 6);
        for (int u = 2; u <= 6; u++) { glActiveTexture(GL_TEXTURE0 + u); glBindTexture(GL_TEXTURE_2D, whiteTex); }
        glActiveTexture(GL_TEXTURE0);
        // światła: do 8 najbliższych obiektowi (wybór na obiekt)
        std::vector<int> order;
        auto setLights = [&](V3 at, float radius) {
            order.clear();
            for (size_t i = 0; i < fd.lights.size(); i++) {
                float d = (fd.lights[i].pos - at).len() - radius;
                if (d < fd.lights[i].range) order.push_back((int)i);
            }
            if (order.size() > 8) {
                std::partial_sort(order.begin(), order.begin() + 8, order.end(), [&](int a, int b) {
                    return (fd.lights[a].pos - at).len() / fd.lights[a].range < (fd.lights[b].pos - at).len() / fd.lights[b].range;
                });
                order.resize(8);
            }
            float P[24], D[24], C[24], R[32];
            for (size_t k = 0; k < order.size(); k++) {
                const Light& L = fd.lights[order[k]];
                P[k * 3] = L.pos.x; P[k * 3 + 1] = L.pos.y; P[k * 3 + 2] = L.pos.z;
                D[k * 3] = L.dir.x; D[k * 3 + 1] = L.dir.y; D[k * 3 + 2] = L.dir.z;
                C[k * 3] = L.color.r * L.intensity; C[k * 3 + 1] = L.color.g * L.intensity; C[k * 3 + 2] = L.color.b * L.intensity;
                R[k * 4] = L.range; R[k * 4 + 1] = L.inner; R[k * 4 + 2] = L.outer; R[k * 4 + 3] = (float)L.type;
            }
            glUniform1i(u3[U_LCOUNT], (int)order.size());
            if (!order.empty()) {
                glUniform3fv(u3[U_LPOS], (GLsizei)order.size(), P);
                glUniform3fv(u3[U_LDIR], (GLsizei)order.size(), D);
                glUniform3fv(u3[U_LCOL], (GLsizei)order.size(), C);
                glUniform4fv(u3[U_LPAR], (GLsizei)order.size(), R);
            }
        };
        int lastLightsFor = -2;
        auto item = [&](const Item3D& it, int idx) {
            if (it.mesh < 0 || (size_t)it.mesh >= meshes.size()) return;
            MeshData& md = meshes[it.mesh];
            float nm[9];
            normalMatrix(it.model, nm);
            glUniformMatrix4fv(u3[U_MODEL], 1, GL_FALSE, it.model.m);
            glUniformMatrix3fv(u3[U_NORM], 1, GL_FALSE, nm);
            glUniform4f(u3[U_COLOR], it.color.r, it.color.g, it.color.b, it.color.a);
            glUniform1f(u3[U_EMIS], it.emissive);
            glUniform1i(u3[U_LIT], it.lit && !it.mat.unlit ? 1 : 0);
            glUniform2f(u3[U_MAT], it.mat.rough, it.mat.metal);
            glUniform1i(u3[U_PAT], it.mat.pattern);
            glUniform4f(u3[U_PATCOL], it.mat.patColor.r, it.mat.patColor.g, it.mat.patColor.b, it.mat.patColor.a);
            glUniform1f(u3[U_PATSCALE], it.mat.patScale);
            glUniform2f(u3[U_UVSCALE], it.mat.uvScale[0], it.mat.uvScale[1]);
            glUniform3f(u3[U_EMISCOL], it.mat.emissive.r, it.mat.emissive.g, it.mat.emissive.b);
            glUniform1f(u3[U_NSCALE], it.mat.normalScale);
            glUniform1i(u3[U_ALPHAMODE], it.mat.alpha);
            glUniform1f(u3[U_CUTOFF], it.mat.cutoff);
            int flags = 0;
            int texIdx[5] = {it.mat.texAlbedo, it.mat.texNormal, it.mat.texMR, it.mat.texEmissive, it.mat.texOcc};
            for (int k = 0; k < 5; k++) {
                GLuint id = texture(texIdx[k], textures);
                glActiveTexture(GL_TEXTURE2 + k);
                glBindTexture(GL_TEXTURE_2D, id ? id : whiteTex);
                if (id) flags |= 1 << k;
            }
            glActiveTexture(GL_TEXTURE0);
            glUniform1i(u3[U_TEXFLAGS], flags);
            if (idx != lastLightsFor) {
                V3 c = it.model.point((md.bmin + md.bmax) * 0.5f);
                float r = (md.bmax - md.bmin).len() * 0.5f * std::max(it.model.dir(V3(1, 0, 0)).len(), std::max(it.model.dir(V3(0, 1, 0)).len(), it.model.dir(V3(0, 0, 1)).len()));
                setLights(c, r);
                lastLightsFor = idx;
            }
            GpuMesh& g = upload((size_t)it.mesh, md);
            glUniform1i(u3[U_SKINNED], g.skinned && it.boneOffset >= 0 ? 1 : 0);
            glUniform1i(u3[U_BONEOFF], std::max(0, it.boneOffset));
            drawMesh(g);
        };
        auto transparent = [](const Item3D& it) { return it.color.a < 0.999f || it.mat.alpha == 2; };
        glDisable(GL_BLEND);
        for (size_t i = 0; i < fd.items.size(); i++) if (!transparent(fd.items[i]) && !fd.items[i].selected) item(fd.items[i], (int)i);
        // Zaznaczone: obrys (powiększona sylwetka bez zapisu głębi), potem sam obiekt
        for (size_t i = 0; i < fd.items.size(); i++) {
            const Item3D& it = fd.items[i];
            if (!it.selected) continue;
            float dist = (V3(it.model.m[12], it.model.m[13], it.model.m[14]) - fd.camPos).len();
            glDepthMask(GL_FALSE);
            glUniform1i(u3[U_FLATON], 1);
            glUniform3f(u3[U_FLAT], 1.0f, 0.55f, 0.1f);
            glUniform1f(u3[U_OUTLINE], std::max(0.01f, dist * 0.006f));
            item(it, (int)i);
            glUniform1i(u3[U_FLATON], 0);
            glUniform1f(u3[U_OUTLINE], 0);
            glDepthMask(GL_TRUE);
            if (!transparent(it)) item(it, (int)i);
        }
        glEnable(GL_BLEND);
        glDepthMask(GL_FALSE);
        if (!shadows) {
            glEnable(GL_POLYGON_OFFSET_FILL);
            glPolygonOffset(-1, -1);
            for (auto& it : fd.shadows) item(it, -1);
            lastLightsFor = -2;
            glDisable(GL_POLYGON_OFFSET_FILL);
        }
        for (size_t i = 0; i < fd.items.size(); i++) if (transparent(fd.items[i])) item(fd.items[i], (int)i);
        // Cząsteczki: kwadraty zwrócone do kamery, świecące, mieszanie addytywne
        if (!fd.particles.empty()) {
            V3 right(fd.view.m[0], fd.view.m[4], fd.view.m[8]), up(fd.view.m[1], fd.view.m[5], fd.view.m[9]);
            size_t n = fd.particles.size() / 8;
            glBlendFunc(GL_SRC_ALPHA, GL_ONE);
            M4 id = M4::identity();
            float nm[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
            glUniformMatrix4fv(u3[U_MODEL], 1, GL_FALSE, id.m);
            glUniformMatrix3fv(u3[U_NORM], 1, GL_FALSE, nm);
            glUniform1i(u3[U_LIT], 0);
            glUniform1i(u3[U_PAT], 0);
            glUniform1i(u3[U_TEXFLAGS], 0);
            glUniform1i(u3[U_SKINNED], 0);
            glUniform1i(u3[U_ALPHAMODE], 0);
            glUniform3f(u3[U_EMISCOL], 0, 0, 0);
            glUniform2f(u3[U_UVSCALE], 1, 1);
            glUniform1f(u3[U_EMIS], 0.5f);
            glUniform1i(u3[U_PART], 1);
            glBindVertexArray(vaoPart);
            glBindBuffer(GL_ARRAY_BUFFER, vboPart);
            for (size_t i = 0; i < n; i++) {
                const float* p = &fd.particles[i * 8];
                V3 c(p[0], p[1], p[2]);
                float s = p[3] * 0.5f;
                V3 a = c - right * s - up * s, b = c + right * s - up * s, d = c + right * s + up * s, e = c - right * s + up * s;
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
        // Linie edytora: siatka podłogi, osie, kolidery, światła
        if (fd.grid || !fd.lines.empty()) {
            std::vector<float> lv;
            auto add = [&](V3 a, V3 b, Color c) { lv.insert(lv.end(), {a.x, a.y, a.z, c.r, c.g, c.b, c.a, b.x, b.y, b.z, c.r, c.g, c.b, c.a}); };
            float fade = 0;
            if (fd.grid) {
                float h = std::max(2.0f, std::fabs(fd.camPos.y));
                float step = h > 60 ? 10.0f : 1.0f;
                int n = 60;
                float cx = std::round(fd.camPos.x / step) * step, cz = std::round(fd.camPos.z / step) * step;
                fade = std::max(30.0f, h * 4);
                for (int i = -n; i <= n; i++) {
                    float x = cx + i * step, z = cz + i * step;
                    bool major = std::fmod(std::fabs(x), step * 10) < 0.01f;
                    bool majorZ = std::fmod(std::fabs(z), step * 10) < 0.01f;
                    Color cx_ = std::fabs(x) < 0.001f ? Color{0.25f, 0.45f, 1, 0.9f} : Color{1, 1, 1, major ? 0.22f : 0.09f};
                    Color cz_ = std::fabs(z) < 0.001f ? Color{1, 0.3f, 0.3f, 0.9f} : Color{1, 1, 1, majorZ ? 0.22f : 0.09f};
                    add(V3(x, 0.001f, cz - n * step), V3(x, 0.001f, cz + n * step), cx_);
                    add(V3(cx - n * step, 0.001f, z), V3(cx + n * step, 0.001f, z), cz_);
                }
            }
            size_t gridVerts = lv.size() / 7;
            for (size_t i = 0; i < fd.lines.size(); i++) add(fd.lines[i].first, fd.lines[i].second, i < fd.lineColors.size() ? fd.lineColors[i] : Color{1, 1, 1, 1});
            glUseProgram(progLine);
            glUniformMatrix4fv(glGetUniformLocation(progLine, "uVP"), 1, GL_FALSE, vp.m);
            glUniform3f(glGetUniformLocation(progLine, "uCam"), fd.camPos.x, fd.camPos.y, fd.camPos.z);
            glBindVertexArray(vaoLine);
            glBindBuffer(GL_ARRAY_BUFFER, vboLine);
            glBufferData(GL_ARRAY_BUFFER, lv.size() * sizeof(float), lv.data(), GL_STREAM_DRAW);
            glUniform1f(glGetUniformLocation(progLine, "uFade"), fade);
            if (gridVerts) glDrawArrays(GL_LINES, 0, (GLsizei)gridVerts);
            glUniform1f(glGetUniformLocation(progLine, "uFade"), 0);
            glDisable(GL_DEPTH_TEST);   // kolidery i ikony widać przez ściany
            if (lv.size() / 7 > gridVerts) glDrawArrays(GL_LINES, (GLint)gridVerts, (GLsizei)(lv.size() / 7 - gridVerts));
            glEnable(GL_DEPTH_TEST);
            glBindVertexArray(0);
        }
        glDepthMask(GL_TRUE);
        glDisable(GL_DEPTH_TEST);
    }
    // ---- 3. efekty obrazu
    if (post) {
        if (samples > 1) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, msFbo);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, sceneFbo);
            glBlitFramebuffer(0, 0, fd.width, fd.height, 0, 0, fd.width, fd.height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            glBlitFramebuffer(0, 0, fd.width, fd.height, 0, 0, fd.width, fd.height, GL_DEPTH_BUFFER_BIT, GL_NEAREST);
        }
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        int bw = std::max(1, fd.width / 4), bh = std::max(1, fd.height / 4);
        if (fd.bloom > 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[0]);
            glViewport(0, 0, bw, bh);
            glUseProgram(progBright);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, sceneTex);
            glUniform1i(glGetUniformLocation(progBright, "uTex"), 0);
            glUniform2f(glGetUniformLocation(progBright, "uTexel"), 1.0f / fd.width, 1.0f / fd.height);
            glUniform1f(glGetUniformLocation(progBright, "uThreshold"), fd.bloomThreshold);
            fullscreen(vaoEmpty);
            glUseProgram(progBlur);
            glUniform1i(glGetUniformLocation(progBlur, "uTex"), 0);
            for (int pass = 0; pass < 3; pass++) {
                glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[1]);
                glBindTexture(GL_TEXTURE_2D, blurTex[0]);
                glUniform2f(glGetUniformLocation(progBlur, "uDir"), (1.0f + pass) / bw, 0);
                fullscreen(vaoEmpty);
                glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[0]);
                glBindTexture(GL_TEXTURE_2D, blurTex[1]);
                glUniform2f(glGetUniformLocation(progBlur, "uDir"), 0, (1.0f + pass) / bh);
                fullscreen(vaoEmpty);
            }
        } else {
            glBindFramebuffer(GL_FRAMEBUFFER, blurFbo[0]);
            glViewport(0, 0, bw, bh);
            glClearColor(0, 0, 0, 1);
            glClear(GL_COLOR_BUFFER_BIT);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)screenFbo);
        glViewport(0, 0, fd.width, fd.height);
        glUseProgram(progPost);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, sceneTex);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, blurTex[0]);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, sceneDepth);
        glUniform1i(glGetUniformLocation(progPost, "uScene"), 0);
        glUniform1i(glGetUniformLocation(progPost, "uBloom"), 1);
        glUniform1i(glGetUniformLocation(progPost, "uDepth"), 2);
        glUniform1f(glGetUniformLocation(progPost, "uBloomK"), fd.bloom);
        glUniform1f(glGetUniformLocation(progPost, "uVignette"), fd.vignette);
        glUniform1f(glGetUniformLocation(progPost, "uAO"), fd.ssao);
        glUniform2f(glGetUniformLocation(progPost, "uTexel"), 1.0f / fd.width, 1.0f / fd.height);
        glUniform1f(glGetUniformLocation(progPost, "uProjY"), fd.proj.m[5]);
        fullscreen(vaoEmpty);
        glActiveTexture(GL_TEXTURE0);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    }
    draw2d(fd.tris2d, fd.batches2d);
}

}  // namespace vxe
