// Import zasobów: obrazy (stb_image), glTF 2.0 / GLB (cgltf) ze skórowaniem i animacjami, OBJ + MTL.
#include "assets.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>
#include <sstream>

#include "engine.h"

#define STB_IMAGE_IMPLEMENTATION
#define STBI_NO_STDIO
#define STBI_NO_HDR
#define STBI_NO_PIC
#define STBI_NO_PNM
#define STBI_MAX_DIMENSIONS 8192
#include "../../third_party/stb_image.h"

#define CGLTF_IMPLEMENTATION
#include "../../third_party/cgltf.h"

namespace vxe {
namespace assets {

bool safeName(const std::string& n) {
    if (n.empty() || n.size() > 400) return false;
    if (n[0] == '/' || n[0] == '\\' || n.find(':') != std::string::npos) return false;
    std::string p = n;
    std::replace(p.begin(), p.end(), '\\', '/');
    size_t i = 0;
    while (i <= p.size()) {
        size_t j = p.find('/', i);
        if (j == std::string::npos) j = p.size();
        std::string part = p.substr(i, j - i);
        if (part == "..") return false;
        i = j + 1;
    }
    return true;
}

std::string dirOf(const std::string& n) {
    size_t k = n.find_last_of("/\\");
    return k == std::string::npos ? "" : n.substr(0, k + 1);
}

std::string ext(const std::string& n) {
    size_t k = n.find_last_of('.');
    std::string e = k == std::string::npos ? "" : n.substr(k + 1);
    for (auto& c : e) c = (char)std::tolower((unsigned char)c);
    return e;
}

static const char* B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

std::string base64Decode(const std::string& s) {
    int T[256];
    for (int& t : T) t = -1;
    for (int i = 0; i < 64; i++) T[(unsigned char)B64[i]] = i;
    T[(unsigned char)'-'] = 62; T[(unsigned char)'_'] = 63;
    std::string out;
    out.reserve(s.size() * 3 / 4);
    int val = 0, bits = -8;
    for (unsigned char c : s) {
        if (T[c] < 0) continue;
        val = (val << 6) + T[c];
        bits += 6;
        if (bits >= 0) { out.push_back(char((val >> bits) & 0xFF)); bits -= 8; }
    }
    return out;
}

std::string base64Encode(const uint8_t* d, size_t n) {
    std::string out;
    out.reserve((n + 2) / 3 * 4);
    for (size_t i = 0; i < n; i += 3) {
        uint32_t v = d[i] << 16 | (i + 1 < n ? d[i + 1] << 8 : 0) | (i + 2 < n ? d[i + 2] : 0);
        out += B64[(v >> 18) & 63];
        out += B64[(v >> 12) & 63];
        out += i + 1 < n ? B64[(v >> 6) & 63] : '=';
        out += i + 2 < n ? B64[v & 63] : '=';
    }
    return out;
}

bool decodeImage(const std::vector<uint8_t>& bytes, TextureData& out, std::string& err) {
    int w, h, n;
    unsigned char* px = stbi_load_from_memory(bytes.data(), (int)bytes.size(), &w, &h, &n, 4);
    if (!px) { err = std::string("nie da się odczytać obrazu: ") + stbi_failure_reason(); return false; }
    // Zbyt duże tekstury zmniejszamy (telefony): najdłuższy bok ≤ 4096
    int maxSide = 4096;
    if (w > maxSide || h > maxSide) {
        int nw = w, nh = h;
        while (nw > maxSide || nh > maxSide) { nw /= 2; nh /= 2; }
        std::vector<uint8_t> small((size_t)nw * nh * 4);
        for (int y = 0; y < nh; y++)
            for (int x = 0; x < nw; x++) {
                int sx = x * w / nw, sy = y * h / nh;
                std::memcpy(&small[((size_t)y * nw + x) * 4], &px[((size_t)sy * w + sx) * 4], 4);
            }
        out.rgba = std::move(small);
        w = nw; h = nh;
    } else out.rgba.assign(px, px + (size_t)w * h * 4);
    stbi_image_free(px);
    out.w = w; out.h = h;
    return true;
}

// ====================================================================== glTF

namespace {

struct ReadCtx { const AssetReader* read; std::string dir; std::vector<std::vector<uint8_t>> keep; };

cgltf_result fileRead(const cgltf_memory_options*, const cgltf_file_options* fo, const char* path, cgltf_size* size, void** data) {
    auto* c = (ReadCtx*)fo->user_data;
    std::string name = c->dir + path;
    if (!safeName(name)) return cgltf_result_file_not_found;
    std::vector<uint8_t> b;
    if (!(*c->read)(name, b)) return cgltf_result_file_not_found;
    void* p = std::malloc(b.size() ? b.size() : 1);
    if (!b.empty()) std::memcpy(p, b.data(), b.size());
    *size = b.size();
    *data = p;
    return cgltf_result_success;
}

void fileRelease(const cgltf_memory_options*, const cgltf_file_options*, void* data, cgltf_size) { std::free(data); }

std::string uriDecode(const char* u) {
    std::string s;
    for (const char* p = u; *p; p++) {
        if (*p == '%' && p[1] && p[2]) { s += (char)std::stoi(std::string(p + 1, 2), nullptr, 16); p += 2; }
        else s += *p;
    }
    return s;
}

}  // namespace

bool loadGltf(const std::string& name, const std::vector<uint8_t>& bytes, const AssetReader& read, Sink& sink, ModelAsset& out, std::string& err) {
    ReadCtx ctx{&read, dirOf(name), {}};
    cgltf_options opt{};
    opt.file.read = fileRead;
    opt.file.release = fileRelease;
    opt.file.user_data = &ctx;
    cgltf_data* data = nullptr;
    if (cgltf_parse(&opt, bytes.data(), bytes.size(), &data) != cgltf_result_success) { err = "zły plik glTF"; return false; }
    struct Free { cgltf_data* d; ~Free() { cgltf_free(d); } } freeGuard{data};
    if (cgltf_load_buffers(&opt, data, name.c_str()) != cgltf_result_success) { err = "brak danych (.bin) modelu glTF"; return false; }
    if (cgltf_validate(data) != cgltf_result_success) { err = "model glTF ma błędy"; return false; }

    out.name = name;
    // ---- tekstury (obrazy) w kolejności indeksów; tworzone przy pierwszym użyciu jako kolor albo dane
    std::map<std::pair<const cgltf_image*, bool>, int> texCache;
    auto tex = [&](const cgltf_texture_view& tv, bool srgb) -> int {
        if (!tv.texture || !tv.texture->image) return -1;
        const cgltf_image* img = tv.texture->image;
        auto key = std::make_pair(img, srgb);
        auto it = texCache.find(key);
        if (it != texCache.end()) return it->second;
        int idx = -1;
        if (img->buffer_view) {
            const uint8_t* p = cgltf_buffer_view_data(img->buffer_view);
            std::vector<uint8_t> b(p, p + img->buffer_view->size);
            TextureData td;
            std::string e;
            if (decodeImage(b, td, e)) {
                td.srgb = srgb;
                td.name = name + "#" + std::to_string(img - data->images) + (srgb ? "" : "L");
                idx = sink.addTexture(td.name, std::move(td));
            }
        } else if (img->uri) {
            std::string u = img->uri;
            if (u.rfind("data:", 0) == 0) {
                size_t c = u.find(',');
                std::string raw = base64Decode(u.substr(c + 1));
                TextureData td;
                std::string e;
                if (decodeImage(std::vector<uint8_t>(raw.begin(), raw.end()), td, e)) {
                    td.srgb = srgb;
                    td.name = name + "#" + std::to_string(img - data->images) + (srgb ? "" : "L");
                    idx = sink.addTexture(td.name, std::move(td));
                }
            } else idx = sink.texture(ctx.dir + uriDecode(u.c_str()), srgb);
        }
        if (idx >= 0 && tv.texture->sampler && tv.texture->sampler->mag_filter == 9728) { /* NEAREST – zostawiamy domyślne */ }
        texCache[key] = idx;
        return idx;
    };

    // ---- materiały
    std::map<const cgltf_material*, int> matIdx;
    Material defMat;
    defMat.rough = 0.7f;
    int defaultMat = -1;
    for (size_t i = 0; i < data->materials_count; i++) {
        const cgltf_material& m = data->materials[i];
        Material mt;
        if (m.has_pbr_metallic_roughness) {
            auto& pb = m.pbr_metallic_roughness;
            mt.base = {pb.base_color_factor[0], pb.base_color_factor[1], pb.base_color_factor[2], pb.base_color_factor[3]};
            mt.metal = pb.metallic_factor;
            mt.rough = pb.roughness_factor;
            mt.texAlbedo = tex(pb.base_color_texture, true);
            mt.texMR = tex(pb.metallic_roughness_texture, false);
        } else if (m.has_pbr_specular_glossiness) {
            auto& sg = m.pbr_specular_glossiness;
            mt.base = {sg.diffuse_factor[0], sg.diffuse_factor[1], sg.diffuse_factor[2], sg.diffuse_factor[3]};
            mt.rough = 1 - sg.glossiness_factor;
            mt.texAlbedo = tex(sg.diffuse_texture, true);
        }
        mt.texNormal = tex(m.normal_texture, false);
        mt.normalScale = m.normal_texture.texture ? m.normal_texture.scale : 1;
        mt.texEmissive = tex(m.emissive_texture, true);
        mt.texOcc = tex(m.occlusion_texture, false);
        mt.emissive = {m.emissive_factor[0], m.emissive_factor[1], m.emissive_factor[2], 1};
        if (m.has_emissive_strength) { mt.emissive.r *= m.emissive_strength.emissive_strength; mt.emissive.g *= m.emissive_strength.emissive_strength; mt.emissive.b *= m.emissive_strength.emissive_strength; }
        mt.alpha = m.alpha_mode == cgltf_alpha_mode_blend ? 2 : m.alpha_mode == cgltf_alpha_mode_mask ? 1 : 0;
        mt.cutoff = m.alpha_cutoff;
        mt.doubleSided = m.double_sided;
        mt.unlit = m.unlit;
        matIdx[&m] = sink.addMaterial(mt);
    }

    // ---- siatki
    out.groups.resize(data->meshes_count);
    bool anyBounds = false;
    V3 bmin(1e30f, 1e30f, 1e30f), bmax(-1e30f, -1e30f, -1e30f);
    for (size_t mi = 0; mi < data->meshes_count; mi++) {
        const cgltf_mesh& mesh = data->meshes[mi];
        for (size_t pi = 0; pi < mesh.primitives_count; pi++) {
            const cgltf_primitive& p = mesh.primitives[pi];
            if (p.type != cgltf_primitive_type_triangles) continue;
            const cgltf_accessor *pos = nullptr, *nrm = nullptr, *uv = nullptr, *joints = nullptr, *weights = nullptr;
            for (size_t a = 0; a < p.attributes_count; a++) {
                auto& at = p.attributes[a];
                if (at.type == cgltf_attribute_type_position) pos = at.data;
                else if (at.type == cgltf_attribute_type_normal) nrm = at.data;
                else if (at.type == cgltf_attribute_type_texcoord && at.index == 0) uv = at.data;
                else if (at.type == cgltf_attribute_type_joints && at.index == 0) joints = at.data;
                else if (at.type == cgltf_attribute_type_weights && at.index == 0) weights = at.data;
            }
            if (!pos) continue;
            size_t n = pos->count;
            if (n > 2'000'000) { err = "siatka za duża (ponad 2 mln wierzchołków)"; return false; }
            MeshData md;
            md.verts.assign(n * 8, 0.0f);
            for (size_t v = 0; v < n; v++) {
                float f[4] = {0, 0, 0, 0};
                cgltf_accessor_read_float(pos, v, f, 3);
                md.verts[v * 8 + 0] = f[0]; md.verts[v * 8 + 1] = f[1]; md.verts[v * 8 + 2] = f[2];
                bmin = {std::min(bmin.x, f[0]), std::min(bmin.y, f[1]), std::min(bmin.z, f[2])};
                bmax = {std::max(bmax.x, f[0]), std::max(bmax.y, f[1]), std::max(bmax.z, f[2])};
                if (nrm) { cgltf_accessor_read_float(nrm, v, f, 3); md.verts[v * 8 + 3] = f[0]; md.verts[v * 8 + 4] = f[1]; md.verts[v * 8 + 5] = f[2]; }
                if (uv) { cgltf_accessor_read_float(uv, v, f, 2); md.verts[v * 8 + 6] = f[0]; md.verts[v * 8 + 7] = f[1]; }
            }
            anyBounds = true;
            if (p.indices) {
                md.idx.resize(p.indices->count);
                for (size_t i = 0; i < p.indices->count; i++) md.idx[i] = (uint32_t)cgltf_accessor_read_index(p.indices, i);
            } else {
                md.idx.resize(n);
                for (size_t i = 0; i < n; i++) md.idx[i] = (uint32_t)i;
            }
            if (!nrm) {
                // normalne z trójkątów
                for (size_t i = 0; i + 2 < md.idx.size(); i += 3) {
                    uint32_t a = md.idx[i], b = md.idx[i + 1], c = md.idx[i + 2];
                    if (a >= n || b >= n || c >= n) continue;
                    V3 A(md.verts[a * 8], md.verts[a * 8 + 1], md.verts[a * 8 + 2]), B(md.verts[b * 8], md.verts[b * 8 + 1], md.verts[b * 8 + 2]),
                        C(md.verts[c * 8], md.verts[c * 8 + 1], md.verts[c * 8 + 2]);
                    V3 fn = (B - A).cross(C - A);
                    for (uint32_t k : {a, b, c}) { md.verts[k * 8 + 3] += fn.x; md.verts[k * 8 + 4] += fn.y; md.verts[k * 8 + 5] += fn.z; }
                }
                for (size_t v = 0; v < n; v++) {
                    V3 nn = V3(md.verts[v * 8 + 3], md.verts[v * 8 + 4], md.verts[v * 8 + 5]).norm();
                    md.verts[v * 8 + 3] = nn.x; md.verts[v * 8 + 4] = nn.y; md.verts[v * 8 + 5] = nn.z;
                }
            }
            for (uint32_t& i : md.idx) if (i >= n) i = 0;
            if (joints && weights) {
                md.skin.assign(n * 8, 0.0f);
                for (size_t v = 0; v < n; v++) {
                    cgltf_uint j[4] = {0, 0, 0, 0};
                    float w[4] = {0, 0, 0, 0};
                    cgltf_accessor_read_uint(joints, v, j, 4);
                    cgltf_accessor_read_float(weights, v, w, 4);
                    float s = w[0] + w[1] + w[2] + w[3];
                    if (s <= 1e-6f) { w[0] = 1; s = 1; }
                    for (int k = 0; k < 4; k++) { md.skin[v * 8 + k] = (float)j[k]; md.skin[v * 8 + 4 + k] = w[k] / s; }
                }
            }
            md.bmin = bmin; md.bmax = bmax;
            int mat = p.material ? matIdx[p.material] : (defaultMat < 0 ? (defaultMat = sink.addMaterial(defMat)) : defaultMat);
            out.groups[mi].push_back({sink.addMesh(std::move(md)), mat});
        }
    }

    // ---- węzły
    out.nodes.resize(data->nodes_count);
    for (size_t i = 0; i < data->nodes_count; i++) {
        const cgltf_node& n = data->nodes[i];
        ModelNode& o = out.nodes[i];
        o.name = n.name ? n.name : ("node" + std::to_string(i));
        o.parent = n.parent ? (int)(n.parent - data->nodes) : -1;
        if (n.has_matrix) {
            // rozkład macierzy na T, R, S
            const float* m = n.matrix;
            o.t = {m[12], m[13], m[14]};
            V3 c0(m[0], m[1], m[2]), c1(m[4], m[5], m[6]), c2(m[8], m[9], m[10]);
            o.s = {c0.len(), c1.len(), c2.len()};
            c0 = c0 * (1 / std::max(o.s.x, 1e-8f)); c1 = c1 * (1 / std::max(o.s.y, 1e-8f)); c2 = c2 * (1 / std::max(o.s.z, 1e-8f));
            float tr = c0.x + c1.y + c2.z;
            Quat q;
            if (tr > 0) { float s = std::sqrt(tr + 1) * 2; q = {(c1.z - c2.y) / s, (c2.x - c0.z) / s, (c0.y - c1.x) / s, 0.25f * s}; }
            else if (c0.x > c1.y && c0.x > c2.z) { float s = std::sqrt(1 + c0.x - c1.y - c2.z) * 2; q = {0.25f * s, (c1.x + c0.y) / s, (c2.x + c0.z) / s, (c1.z - c2.y) / s}; }
            else if (c1.y > c2.z) { float s = std::sqrt(1 + c1.y - c0.x - c2.z) * 2; q = {(c1.x + c0.y) / s, 0.25f * s, (c2.y + c1.z) / s, (c2.x - c0.z) / s}; }
            else { float s = std::sqrt(1 + c2.z - c0.x - c1.y) * 2; q = {(c2.x + c0.z) / s, (c2.y + c1.z) / s, 0.25f * s, (c0.y - c1.x) / s}; }
            o.r = q.norm();
        } else {
            if (n.has_translation) o.t = {n.translation[0], n.translation[1], n.translation[2]};
            if (n.has_rotation) o.r = Quat(n.rotation[0], n.rotation[1], n.rotation[2], n.rotation[3]).norm();
            if (n.has_scale) o.s = {n.scale[0], n.scale[1], n.scale[2]};
        }
        o.group = n.mesh ? (int)(n.mesh - data->meshes) : -1;
        o.skin = n.skin ? (int)(n.skin - data->skins) : -1;
    }

    // ---- szkielety
    for (size_t i = 0; i < data->skins_count; i++) {
        const cgltf_skin& s = data->skins[i];
        ModelSkin sk;
        for (size_t j = 0; j < s.joints_count; j++) {
            sk.joints.push_back((int)(s.joints[j] - data->nodes));
            M4 m = M4::identity();
            if (s.inverse_bind_matrices) cgltf_accessor_read_float(s.inverse_bind_matrices, j, m.m, 16);
            sk.invBind.push_back(m);
        }
        out.skins.push_back(std::move(sk));
    }

    // ---- animacje
    for (size_t i = 0; i < data->animations_count; i++) {
        const cgltf_animation& a = data->animations[i];
        AnimClip clip;
        clip.name = a.name ? a.name : ("anim" + std::to_string(i));
        for (size_t c = 0; c < a.channels_count; c++) {
            const cgltf_animation_channel& ch = a.channels[c];
            if (!ch.target_node || !ch.sampler) continue;
            int path = ch.target_path == cgltf_animation_path_type_translation ? 0 : ch.target_path == cgltf_animation_path_type_rotation ? 1
                     : ch.target_path == cgltf_animation_path_type_scale ? 2 : -1;
            if (path < 0) continue;
            AnimChannel o;
            o.node = (int)(ch.target_node - data->nodes);
            o.path = path;
            o.interp = ch.sampler->interpolation == cgltf_interpolation_type_step ? 1 : ch.sampler->interpolation == cgltf_interpolation_type_cubic_spline ? 2 : 0;
            const cgltf_accessor* in = ch.sampler->input;
            const cgltf_accessor* ov = ch.sampler->output;
            o.times.resize(in->count);
            for (size_t k = 0; k < in->count; k++) cgltf_accessor_read_float(in, k, &o.times[k], 1);
            int comps = path == 1 ? 4 : 3;
            o.values.resize(ov->count * comps);
            for (size_t k = 0; k < ov->count; k++) cgltf_accessor_read_float(ov, k, &o.values[k * comps], comps);
            if (!o.times.empty()) clip.duration = std::max(clip.duration, o.times.back());
            clip.ch.push_back(std::move(o));
        }
        out.clips.push_back(std::move(clip));
    }
    if (anyBounds) { out.bmin = bmin; out.bmax = bmax; }
    // Granice w przestrzeni modelu (z transformacjami węzłów) – liczone dla siatek nieskórowanych
    {
        std::vector<M4> g(out.nodes.size());
        bool any = false;
        V3 mn(1e30f, 1e30f, 1e30f), mx(-1e30f, -1e30f, -1e30f);
        for (size_t i = 0; i < out.nodes.size(); i++) {
            M4 m = trs(out.nodes[i].t, out.nodes[i].r, out.nodes[i].s);
            g[i] = out.nodes[i].parent >= 0 && out.nodes[i].parent < (int)i ? g[out.nodes[i].parent] * m : m;
        }
        // rodzice mogą stać za dziećmi – druga iteracja do skutku
        for (int pass = 0; pass < 8; pass++)
            for (size_t i = 0; i < out.nodes.size(); i++) {
                M4 m = trs(out.nodes[i].t, out.nodes[i].r, out.nodes[i].s);
                g[i] = out.nodes[i].parent >= 0 ? g[out.nodes[i].parent] * m : m;
            }
        for (size_t i = 0; i < out.nodes.size(); i++) {
            const ModelNode& n = out.nodes[i];
            if (n.group < 0) continue;
            const cgltf_mesh& mesh = data->meshes[n.group];
            for (size_t pi = 0; pi < mesh.primitives_count; pi++)
                for (size_t a = 0; a < mesh.primitives[pi].attributes_count; a++) {
                    auto& at = mesh.primitives[pi].attributes[a];
                    if (at.type != cgltf_attribute_type_position || !at.data->has_min || !at.data->has_max) continue;
                    // skórowane siatki leżą w przestrzeni szkieletu – transformacji węzła się nie stosuje
                    M4 m = n.skin >= 0 ? M4::identity() : g[i];
                    for (int c = 0; c < 8; c++) {
                        V3 p(c & 1 ? at.data->max[0] : at.data->min[0], c & 2 ? at.data->max[1] : at.data->min[1], c & 4 ? at.data->max[2] : at.data->min[2]);
                        if (n.skin >= 0 && !out.skins.empty()) {
                            // skórowana: przybliżenie pozą spoczynkową pierwszej kości
                            const ModelSkin& sk = out.skins[n.skin];
                            if (!sk.joints.empty()) p = (g[sk.joints[0]] * sk.invBind[0]).point(p);
                        } else p = m.point(p);
                        mn = {std::min(mn.x, p.x), std::min(mn.y, p.y), std::min(mn.z, p.z)};
                        mx = {std::max(mx.x, p.x), std::max(mx.y, p.y), std::max(mx.z, p.z)};
                        any = true;
                    }
                }
        }
        if (any) { out.bmin = mn; out.bmax = mx; }
    }
    return true;
}

// ====================================================================== OBJ + MTL

bool loadObj(const std::string& name, const std::vector<uint8_t>& bytes, const AssetReader& read, Sink& sink, ModelAsset& out, std::string& err) {
    std::string text(bytes.begin(), bytes.end());
    std::vector<V3> P, N;
    std::vector<std::pair<float, float>> T;
    std::map<std::string, int> mats;   // nazwa → indeks materiału w silniku
    std::string dir = dirOf(name);
    auto loadMtl = [&](const std::string& file) {
        std::vector<uint8_t> b;
        if (!safeName(dir + file) || !read(dir + file, b)) return;
        std::istringstream in(std::string(b.begin(), b.end()));
        std::string line, cur;
        Material m;
        auto flush = [&]() { if (!cur.empty()) mats[cur] = sink.addMaterial(m); };
        while (std::getline(in, line)) {
            std::istringstream ls(line);
            std::string k;
            ls >> k;
            if (k == "newmtl") { flush(); m = Material(); m.rough = 0.7f; ls >> cur; }
            else if (k == "Kd") ls >> m.base.r >> m.base.g >> m.base.b;
            else if (k == "d") ls >> m.base.a;
            else if (k == "Ke") ls >> m.emissive.r >> m.emissive.g >> m.emissive.b;
            else if (k == "Ns") { float ns; ls >> ns; m.rough = std::max(0.05f, std::min(1.0f, 1.0f - std::sqrt(ns / 1000.0f))); }
            else if (k == "map_Kd" || k == "map_Bump" || k == "bump" || k == "norm") {
                std::string f, rest;
                std::getline(ls, rest);
                // ostatni wyraz to nazwa pliku (pomijamy opcje -bm itp.)
                std::istringstream rs(rest);
                while (rs >> rest) f = rest;
                if (f.empty()) continue;
                if (k == "map_Kd") m.texAlbedo = sink.texture(dir + f, true);
                else m.texNormal = sink.texture(dir + f, false);
            }
        }
        flush();
    };
    struct Key { int p, t, n; bool operator<(const Key& o) const { return p != o.p ? p < o.p : t != o.t ? t < o.t : n < o.n; } };
    struct Part { MeshData md; std::map<Key, uint32_t> map; int mat = -1; };
    std::vector<Part> parts(1);
    int defaultMat = -1;
    auto part = [&]() -> Part& { return parts.back(); };
    std::istringstream in(text);
    std::string line;
    V3 bmin(1e30f, 1e30f, 1e30f), bmax(-1e30f, -1e30f, -1e30f);
    size_t faces = 0;
    while (std::getline(in, line)) {
        if (line.empty() || line[0] == '#') continue;
        std::istringstream ls(line);
        std::string k;
        ls >> k;
        if (k == "v") { V3 p; ls >> p.x >> p.y >> p.z; P.push_back(p); bmin = {std::min(bmin.x, p.x), std::min(bmin.y, p.y), std::min(bmin.z, p.z)}; bmax = {std::max(bmax.x, p.x), std::max(bmax.y, p.y), std::max(bmax.z, p.z)}; }
        else if (k == "vn") { V3 n; ls >> n.x >> n.y >> n.z; N.push_back(n); }
        else if (k == "vt") { float u = 0, v = 0; ls >> u >> v; T.push_back({u, v}); }
        else if (k == "mtllib") { std::string f; std::getline(ls, f); f.erase(0, f.find_first_not_of(' ')); while (!f.empty() && (f.back() == '\r' || f.back() == ' ')) f.pop_back(); loadMtl(f); }
        else if (k == "usemtl") {
            std::string m; ls >> m;
            if (!part().md.idx.empty()) parts.emplace_back();
            part().mat = mats.count(m) ? mats[m] : -1;
        } else if (k == "f") {
            std::vector<uint32_t> poly;
            std::string tok;
            while (ls >> tok) {
                int vi = 0, ti = 0, ni = 0;
                std::sscanf(tok.c_str(), "%d/%d/%d", &vi, &ti, &ni);
                if (tok.find("//") != std::string::npos) { std::sscanf(tok.c_str(), "%d//%d", &vi, &ni); ti = 0; }
                auto fix = [](int i, size_t n) { return i < 0 ? (int)n + i : i - 1; };
                Key key{fix(vi, P.size()), ti ? fix(ti, T.size()) : -1, ni ? fix(ni, N.size()) : -1};
                if (key.p < 0 || key.p >= (int)P.size()) continue;
                Part& pt = part();
                auto it = pt.map.find(key);
                uint32_t id;
                if (it != pt.map.end()) id = it->second;
                else {
                    V3 p = P[key.p];
                    V3 n = key.n >= 0 && key.n < (int)N.size() ? N[key.n] : V3(0, 0, 0);
                    auto t = key.t >= 0 && key.t < (int)T.size() ? T[key.t] : std::make_pair(0.0f, 0.0f);
                    id = (uint32_t)(pt.md.verts.size() / 8);
                    pt.md.verts.insert(pt.md.verts.end(), {p.x, p.y, p.z, n.x, n.y, n.z, t.first, 1 - t.second});
                    pt.map[key] = id;
                }
                poly.push_back(id);
            }
            for (size_t i = 1; i + 1 < poly.size(); i++) part().md.idx.insert(part().md.idx.end(), {poly[0], poly[i], poly[i + 1]});
            if (++faces > 3'000'000) { err = "model OBJ za duży"; return false; }
        }
    }
    if (P.empty()) { err = "pusty plik OBJ"; return false; }
    out.name = name;
    out.groups.emplace_back();
    for (auto& pt : parts) {
        if (pt.md.idx.empty()) continue;
        MeshData& md = pt.md;
        // brakujące normalne → z trójkątów
        size_t n = md.verts.size() / 8;
        bool missing = false;
        for (size_t v = 0; v < n && !missing; v++) if (md.verts[v * 8 + 3] == 0 && md.verts[v * 8 + 4] == 0 && md.verts[v * 8 + 5] == 0) missing = true;
        if (missing) {
            for (size_t i = 0; i + 2 < md.idx.size(); i += 3) {
                uint32_t a = md.idx[i], b = md.idx[i + 1], c = md.idx[i + 2];
                V3 A(md.verts[a * 8], md.verts[a * 8 + 1], md.verts[a * 8 + 2]), B(md.verts[b * 8], md.verts[b * 8 + 1], md.verts[b * 8 + 2]),
                    C(md.verts[c * 8], md.verts[c * 8 + 1], md.verts[c * 8 + 2]);
                V3 fn = (B - A).cross(C - A);
                for (uint32_t kk : {a, b, c}) { md.verts[kk * 8 + 3] += fn.x; md.verts[kk * 8 + 4] += fn.y; md.verts[kk * 8 + 5] += fn.z; }
            }
            for (size_t v = 0; v < n; v++) {
                V3 nn = V3(md.verts[v * 8 + 3], md.verts[v * 8 + 4], md.verts[v * 8 + 5]).norm();
                md.verts[v * 8 + 3] = nn.x; md.verts[v * 8 + 4] = nn.y; md.verts[v * 8 + 5] = nn.z;
            }
        }
        md.bmin = bmin; md.bmax = bmax;
        int mat = pt.mat >= 0 ? pt.mat : (defaultMat < 0 ? (defaultMat = sink.addMaterial(Material())) : defaultMat);
        out.groups[0].push_back({sink.addMesh(std::move(md)), mat});
    }
    ModelNode root;
    root.name = "root";
    root.group = 0;
    out.nodes.push_back(root);
    out.bmin = bmin; out.bmax = bmax;
    return true;
}

// ====================================================================== animacje

void sampleClip(const AnimClip& c, float t, std::vector<V3>& T, std::vector<Quat>& R, std::vector<V3>& S) {
    for (const AnimChannel& ch : c.ch) {
        if (ch.node < 0 || ch.node >= (int)T.size() || ch.times.empty()) continue;
        int comps = ch.path == 1 ? 4 : 3;
        size_t n = ch.times.size();
        // klucz: dla sześciennej (in-tangent, value, out-tangent)
        auto val = [&](size_t k, float* o) {
            size_t base = ch.interp == 2 ? (k * 3 + 1) * comps : k * comps;
            for (int i = 0; i < comps; i++) o[i] = base + i < ch.values.size() ? ch.values[base + i] : 0;
        };
        float a[4], b[4], r[4];
        size_t k1 = std::upper_bound(ch.times.begin(), ch.times.end(), t) - ch.times.begin();
        if (k1 == 0) val(0, r);
        else if (k1 >= n) val(n - 1, r);
        else {
            size_t k0 = k1 - 1;
            float t0 = ch.times[k0], t1 = ch.times[k1];
            float u = t1 > t0 ? (t - t0) / (t1 - t0) : 0;
            val(k0, a); val(k1, b);
            if (ch.interp == 1) std::memcpy(r, a, sizeof a);
            else if (ch.interp == 2) {
                float dt = t1 - t0, u2 = u * u, u3 = u2 * u;
                for (int i = 0; i < comps; i++) {
                    float m0 = ch.values[(k0 * 3 + 2) * comps + i] * dt, m1 = ch.values[(k1 * 3) * comps + i] * dt;
                    r[i] = (2 * u3 - 3 * u2 + 1) * a[i] + (u3 - 2 * u2 + u) * m0 + (-2 * u3 + 3 * u2) * b[i] + (u3 - u2) * m1;
                }
            } else if (ch.path == 1) {
                Quat q = Quat::slerp(Quat(a[0], a[1], a[2], a[3]), Quat(b[0], b[1], b[2], b[3]), u);
                r[0] = q.x; r[1] = q.y; r[2] = q.z; r[3] = q.w;
            } else for (int i = 0; i < comps; i++) r[i] = a[i] + (b[i] - a[i]) * u;
        }
        if (ch.path == 0) T[ch.node] = {r[0], r[1], r[2]};
        else if (ch.path == 1) R[ch.node] = Quat(r[0], r[1], r[2], r[3]).norm();
        else S[ch.node] = {r[0], r[1], r[2]};
    }
}

}  // namespace assets
}  // namespace vxe
