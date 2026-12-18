// Dźwięk silnika VX: mikser (efekty syntezowane, tony, muzyka z ziarna, pliki WAV/MP3/OGG/FLAC, dźwięk 3D)
// i wyjście na kartę dźwiękową (miniaudio: Windows/Linux/Android). Ten sam kod na każdej platformie.
#pragma once

#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace vxe {
namespace audio {

constexpr int RATE = 44100;

struct Voice;

class Mixer {
public:
    Mixer();
    ~Mixer();
    /** Zdarzenie skryptu: "sfx:jump", "tone:440:0.2", "music:7:0.8", "music:stop". */
    void event(const std::string& e);
    /** Plik dźwiękowy z pamięci (bajty wspólne – wiele głosów może grać ten sam plik). Zwraca id głosu albo 0. */
    int play(std::shared_ptr<const std::vector<uint8_t>> bytes, float volume, float pan, float pitch, bool loop, bool isMusic);
    void stop(int id);
    void set(int id, float volume, float pan, float pitch);
    bool playing(int id);
    void stopAll();
    /** Wypełnia bufor: frames ramek stereo (float, przeplatane L R). Wołane z wątku karty dźwiękowej. */
    void mix(float* out, int frames);
    void setMaster(float v) { master = v; }
    void setMuted(bool m) { muted = m; }

private:
    std::mutex mu;
    std::vector<std::unique_ptr<Voice>> voices;
    int nextId = 1;
    float master = 0.9f;
    bool muted = false;
    // syntezator (port games/Synth.kt – identyczne brzmienie na telefonie i PC)
    struct Beep { double f0, f1; int len, wave, i = 0; double phase = 0; };
    std::vector<Beep> beeps;
    struct Song { bool on = false; std::vector<int> mel, melLen, bass; int steps = 0; float stepSec = 0.25f; bool drums = false; int voices = 1, wave = 0; float detune = 0; long long pos = 0; double mPhase = 0, bPhase = 0; };
    Song song;
    uint32_t noise = 12345;
    int decodeFails = 0;
};

/** Wyjście na urządzenie (nie ma go w trybie bez okna). */
class Device {
public:
    ~Device();
    bool open(Mixer* m);
    void close();
private:
    void* dev = nullptr;
};

}  // namespace audio
}  // namespace vxe
