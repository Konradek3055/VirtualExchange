// Mikser dźwięku VX. Pliki dekoduje miniaudio (WAV, MP3, FLAC) i stb_vorbis (OGG) – strumieniowo, bez
// rozpakowywania całych utworów do pamięci. Syntezator 8-bit to wierny port games/Synth.kt + Music (Rhythm.kt).
#ifdef _WIN32
#define NOMINMAX
#define WIN32_LEAN_AND_MEAN
#endif
#include "audio.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#define STB_VORBIS_HEADER_ONLY
#include "../../third_party/stb_vorbis.c"
#define MA_NO_ENCODING
#define MA_NO_GENERATION
#define MA_NO_RESOURCE_MANAGER
#define MA_NO_NODE_GRAPH
#define MA_NO_ENGINE
#ifdef VXE_NO_AUDIO_DEVICE
#define MA_NO_DEVICE_IO
#endif
#define MINIAUDIO_IMPLEMENTATION
#include "../../third_party/miniaudio.h"
#undef STB_VORBIS_HEADER_ONLY
#include "../../third_party/stb_vorbis.c"
#undef L
#undef C
#undef R

namespace vxe {
namespace audio {

struct Voice {
    int id = 0;
    std::shared_ptr<const std::vector<uint8_t>> bytes;
    ma_decoder dec{};
    bool ok = false;
    float vol = 1, pan = 0, pitch = 1;
    float curL = -1, curR = -1;     // wygładzanie głośności (bez trzasków przy ruchu)
    bool loop = false, music = false, done = false;
    double frac = 0;
    float prev[2] = {0, 0}, next[2] = {0, 0};
    bool primed = false;
    double srcRate = RATE;
    ~Voice() { if (ok) ma_decoder_uninit(&dec); }
    bool readFrame(float* f) {
        ma_uint64 got = 0;
        if (ma_decoder_read_pcm_frames(&dec, f, 1, &got) != MA_SUCCESS || got == 0) {
            if (!loop) return false;
            ma_decoder_seek_to_pcm_frame(&dec, 0);
            if (ma_decoder_read_pcm_frames(&dec, f, 1, &got) != MA_SUCCESS || got == 0) return false;
        }
        return true;
    }
};

// ---------------------------------------------------------------- generator muzyki (Rhythm.kt: class Music)

namespace {

struct Rng {
    uint64_t s;
    explicit Rng(int64_t seed) { s = ((uint64_t)seed ^ 0x5DEECE66DULL) | 1ULL; }
    uint64_t nextLong() { s ^= s << 13; s ^= s >> 7; s ^= s << 17; return s; }
    float f() { return (float)(nextLong() >> 40) / (float)(1ULL << 24); }
    int i(int n) { return n <= 0 ? 0 : (int)((nextLong() >> 33) % (uint64_t)n); }
    bool chance(float p) { return f() < p; }
};

}  // namespace

Mixer::Mixer() = default;
Mixer::~Mixer() = default;

void Mixer::event(const std::string& e) {
    std::lock_guard<std::mutex> g(mu);
    auto parts = [&]() {
        std::vector<std::string> p;
        size_t i = 0;
        while (true) { size_t j = e.find(':', i); p.push_back(e.substr(i, j == std::string::npos ? std::string::npos : j - i)); if (j == std::string::npos) break; i = j + 1; }
        return p;
    }();
    auto numAt = [&](size_t i, double d) { if (i >= parts.size()) return d; try { return std::stod(parts[i]); } catch (...) { return d; } };
    const std::string& kind = parts[0];
    auto push = [&](Beep b) { beeps.push_back(b); if (beeps.size() > 8) beeps.erase(beeps.begin()); };
    if (kind == "tone") {
        double f = std::max(20.0, std::min(8000.0, numAt(1, 440))), s = std::max(0.01, std::min(3.0, numAt(2, 0.2)));
        push({f, f, std::max(1, (int)(s * RATE)), 0});
    } else if (kind == "sfx") {
        std::string n = parts.size() > 1 ? parts[1] : "";
        if (n == "jump") push({300, 700, RATE / 8, 0});
        else if (n == "coin" || n == "match") push({988, 1319, RATE / 10, 0});
        else if (n == "combo" || n == "power" || n == "level") push({523, 1046, RATE / 4, 1});
        else if (n == "hit" || n == "lose") push({220, 80, RATE / 4, 2});
        else if (n == "boom" || n == "bump" || n == "hit2") push({140, 40, RATE / 6, 2});
        else if (n == "win") push({523, 1568, RATE / 2, 1});
        else if (n == "pew") push({1200, 500, RATE / 20, 0});
        else if (n == "nope") push({180, 160, RATE / 8, 0});
        else push({660, 660, RATE / 30, 0});
    } else if (kind == "music") {
        if (parts.size() > 1 && parts[1] == "stop") { song.on = false; return; }
        int64_t seed = (int64_t)numAt(1, 1);
        float quality = (float)numAt(2, 0.8), designQ = 0.5f;
        int part = 0;
        Rng r((int64_t)((uint64_t)seed * 41 + part * 7 + 3));
        int bpm = 88 + r.i(48) + part * 4;
        bool minor = r.chance(0.5f);
        static const int MINOR[5] = {0, 3, 5, 7, 10}, MAJOR[5] = {0, 2, 4, 7, 9};
        const int* scale = minor ? MINOR : MAJOR;
        int root = 57 + r.i(7);
        int bars = 8 + 4 * std::min(part, 4);
        int steps = bars * 8;
        std::vector<std::pair<int, int>> motif;
        int s = 0;
        while (s < 16) { int deg = r.i(7); motif.push_back({s, deg}); s += designQ > 0.5f && r.chance(0.35f) ? 1 : 2; }
        Song sg;
        sg.steps = steps;
        sg.mel.assign(steps, -1); sg.melLen.assign(steps, 1); sg.bass.assign(steps, -1);
        for (int bar2 = 0; bar2 < bars / 2; bar2++) {
            bool vary = quality > 0.4f && bar2 % 2 == 1;
            int shift = vary ? r.i(3) - 1 : 0;
            for (auto [st, deg] : motif) {
                if (vary && r.chance(0.2f * quality)) continue;
                int d = std::max(0, deg + shift);
                int midi = root + 12 * (d / 5) + scale[d % 5];
                int step = bar2 * 16 + st;
                if (step < steps) { sg.mel[step] = midi; sg.melLen[step] = 1; }
            }
            static const int PROG[4] = {0, 0, 3, 4};
            for (int b = 0; b < 4; b++) {
                int midi = root - 12 + scale[PROG[(bar2 + b) % 4] % 5];
                for (int k = 0; k < 3; k++) { int step = bar2 * 16 + b * 4 + k; if (step < steps) sg.bass[step] = midi; }
            }
        }
        sg.stepSec = 30.0f / bpm;
        sg.drums = quality > 0.35f;
        sg.voices = quality > 0.7f ? 3 : quality > 0.4f ? 2 : 1;
        sg.wave = quality > 0.55f ? 1 : 0;
        sg.detune = quality < 0.25f ? 0.012f : 0;
        sg.on = true;
        song = sg;
    }
}

int Mixer::play(std::shared_ptr<const std::vector<uint8_t>> bytes, float volume, float pan, float pitch, bool loop, bool isMusic) {
    if (!bytes || bytes->empty()) return 0;
    auto v = std::make_unique<Voice>();
    v->bytes = bytes;
    ma_decoder_config cfg = ma_decoder_config_init(ma_format_f32, 2, 0);
    if (ma_decoder_init_memory(bytes->data(), bytes->size(), &cfg, &v->dec) != MA_SUCCESS) { decodeFails++; return 0; }
    v->ok = true;
    ma_uint32 sr = 0;
    ma_decoder_get_data_format(&v->dec, nullptr, nullptr, &sr, nullptr, 0);
    v->srcRate = sr ? sr : RATE;
    v->vol = volume; v->pan = pan; v->pitch = std::max(0.25f, std::min(4.0f, pitch));
    v->loop = loop; v->music = isMusic;
    std::lock_guard<std::mutex> g(mu);
    if (isMusic) for (auto& o : voices) if (o->music) o->done = true;
    if (voices.size() >= 48) voices.erase(voices.begin());
    v->id = nextId++;
    int id = v->id;
    voices.push_back(std::move(v));
    return id;
}

void Mixer::stop(int id) {
    std::lock_guard<std::mutex> g(mu);
    for (auto& v : voices) if (v->id == id) v->done = true;
}

void Mixer::set(int id, float volume, float pan, float pitch) {
    std::lock_guard<std::mutex> g(mu);
    for (auto& v : voices) if (v->id == id) { v->vol = volume; v->pan = pan; v->pitch = std::max(0.25f, std::min(4.0f, pitch)); }
}

bool Mixer::playing(int id) {
    std::lock_guard<std::mutex> g(mu);
    for (auto& v : voices) if (v->id == id && !v->done) return true;
    return false;
}

void Mixer::stopAll() {
    std::lock_guard<std::mutex> g(mu);
    voices.clear();
    beeps.clear();
    song.on = false;
}

void Mixer::mix(float* out, int frames) {
    std::memset(out, 0, sizeof(float) * frames * 2);
    std::lock_guard<std::mutex> g(mu);
    // ---- pliki
    for (auto& vp : voices) {
        Voice& v = *vp;
        if (v.done) continue;
        float tl = v.vol * std::min(1.0f, 1 - v.pan), tr = v.vol * std::min(1.0f, 1 + v.pan);
        if (v.curL < 0) { v.curL = tl; v.curR = tr; }
        double step = v.srcRate / RATE * v.pitch;
        for (int i = 0; i < frames; i++) {
            if (!v.primed) { if (!v.readFrame(v.prev) || !v.readFrame(v.next)) { v.done = true; break; } v.primed = true; }
            v.frac += step;
            while (v.frac >= 1.0) {
                v.frac -= 1.0;
                v.prev[0] = v.next[0]; v.prev[1] = v.next[1];
                if (!v.readFrame(v.next)) { v.done = true; break; }
            }
            if (v.done) break;
            float f = (float)v.frac;
            v.curL += (tl - v.curL) * 0.002f;
            v.curR += (tr - v.curR) * 0.002f;
            out[i * 2] += (v.prev[0] + (v.next[0] - v.prev[0]) * f) * v.curL;
            out[i * 2 + 1] += (v.prev[1] + (v.next[1] - v.prev[1]) * f) * v.curR;
        }
    }
    voices.erase(std::remove_if(voices.begin(), voices.end(), [](auto& v) { return v->done; }), voices.end());
    // ---- syntezator: muzyka + efekty (mono na oba kanały)
    const double PI = 3.14159265358979;
    auto freq = [](int midi) { return 440.0 * std::pow(2.0, (midi - 69) / 12.0); };
    for (int i = 0; i < frames; i++) {
        double s = 0;
        if (song.on && song.steps > 0) {
            long long stepLen = std::max(1LL, (long long)(song.stepSec * RATE));
            long long total = stepLen * song.steps;
            long long p = song.pos % total;
            int step = (int)(p / stepLen);
            double inStep = (double)(p % stepLen) / stepLen;
            int mid = song.mel[step];
            if (mid >= 0) {
                song.mPhase += freq(mid) * (1.0 + song.detune) / RATE;
                double env = std::max(0.0, std::min(1.0, 1.0 - inStep / song.melLen[step]));
                double sq = std::fmod(song.mPhase, 1.0) < 0.5 ? 1.0 : -1.0;
                double tri = 4.0 * std::fabs(std::fmod(song.mPhase, 1.0) - 0.5) - 1.0;
                s += (song.wave == 1 ? 0.6 * tri + 0.4 * sq : sq) * 0.16 * env;
            }
            if (song.voices >= 2 && song.bass[step] >= 0) {
                song.bPhase += freq(song.bass[step]) / RATE;
                s += (4.0 * std::fabs(std::fmod(song.bPhase, 1.0) - 0.5) - 1.0) * 0.18;
            }
            if (song.drums) {
                if (step % 4 == 0 && inStep < 0.25) s += std::sin(2 * PI * 60.0 * inStep * song.stepSec * (1 - inStep)) * 0.3 * (1 - inStep * 4);
                if (song.voices >= 3 && step % 2 == 1 && inStep < 0.08) { noise = noise * 1103515245u + 12345u; s += ((noise >> 16) & 0xff) / 255.0 * 0.12 - 0.06; }
            }
            song.pos++;
        }
        for (auto it = beeps.begin(); it != beeps.end();) {
            double t = (double)it->i / it->len;
            double f = it->f0 + (it->f1 - it->f0) * t;
            it->phase += f / RATE;
            double w;
            if (it->wave == 1) w = std::sin(2 * PI * it->phase);
            else if (it->wave == 2) { noise = noise * 1103515245u + 12345u; w = ((noise >> 16) & 0xff) / 128.0 - 1.0; }
            else w = std::fmod(it->phase, 1.0) < 0.5 ? 1.0 : -1.0;
            s += w * 0.18 * (1 - t);
            if (++it->i >= it->len) it = beeps.erase(it); else ++it;
        }
        float v = (float)std::max(-1.0, std::min(1.0, s)) * 0.275f;
        out[i * 2] += v;
        out[i * 2 + 1] += v;
    }
    float m = muted ? 0 : master;
    for (int i = 0; i < frames * 2; i++) {
        float x = out[i] * m;
        out[i] = x > 1 ? 1 : x < -1 ? -1 : x;   // twarde ograniczenie (bez przesterów poza zakres)
    }
}

// ---------------------------------------------------------------- urządzenie

#ifndef VXE_NO_AUDIO_DEVICE
static void callback(ma_device* d, void* out, const void*, ma_uint32 frames) { ((Mixer*)d->pUserData)->mix((float*)out, (int)frames); }
#endif

bool Device::open(Mixer* m) {
#ifdef VXE_NO_AUDIO_DEVICE
    (void)m;
    return false;
#else
    close();
    auto* d = new ma_device();
    ma_device_config cfg = ma_device_config_init(ma_device_type_playback);
    cfg.playback.format = ma_format_f32;
    cfg.playback.channels = 2;
    cfg.sampleRate = RATE;
    cfg.dataCallback = callback;
    cfg.pUserData = m;
    cfg.performanceProfile = ma_performance_profile_low_latency;
    if (ma_device_init(nullptr, &cfg, d) != MA_SUCCESS) { delete d; return false; }
    if (ma_device_start(d) != MA_SUCCESS) { ma_device_uninit(d); delete d; return false; }
    dev = d;
    return true;
#endif
}

void Device::close() {
#ifndef VXE_NO_AUDIO_DEVICE
    if (dev) { ma_device_uninit((ma_device*)dev); delete (ma_device*)dev; dev = nullptr; }
#endif
}

Device::~Device() { close(); }

}  // namespace audio
}  // namespace vxe
