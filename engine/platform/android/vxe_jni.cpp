// Most JNI: aplikacja Android (Kotlin) ↔ silnik VX (C++). Wszystkie wywołania z wątku GL.
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <jni.h>

#include <cstdio>
#include <string>
#include <vector>

#include "../../src/engine/engine.h"
#include "../../src/render/renderer.h"

namespace {

struct Host {
    vxe::Engine engine;
    vxe::Renderer renderer;
    vxe::audio::Device audio;
    std::string loadError;
    jobject assetsRef = nullptr;
    AAssetManager* assets = nullptr;
    std::string base, filesDir;
};

std::string str(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_pl_virtualexchange_vxengine_VxNative_create(JNIEnv* env, jclass, jstring script, jobject assetMgr, jstring base,
                                                                         jstring filesDir) {
    auto* h = new Host();
    std::string src = str(env, script);
    // Zasoby gry: najpierw folder projektu w pamięci aplikacji, potem pliki wbudowane w APK (assets/vx/...)
    if (assetMgr) { h->assetsRef = env->NewGlobalRef(assetMgr); h->assets = AAssetManager_fromJava(env, h->assetsRef); }
    h->base = str(env, base);
    h->filesDir = str(env, filesDir);
    h->engine.setAssetReader([h](const std::string& name, std::vector<uint8_t>& out) {
        if (!h->filesDir.empty()) {
            if (FILE* f = std::fopen((h->filesDir + "/" + name).c_str(), "rb")) {
                std::fseek(f, 0, SEEK_END);
                long n = std::ftell(f);
                std::fseek(f, 0, SEEK_SET);
                out.resize(n > 0 ? (size_t)n : 0);
                size_t got = n > 0 ? std::fread(out.data(), 1, (size_t)n, f) : 0;
                std::fclose(f);
                if ((long)got == n) return true;
            }
        }
        if (!h->assets) return false;
        AAsset* a = AAssetManager_open(h->assets, (h->base + name).c_str(), AASSET_MODE_BUFFER);
        if (!a) return false;
        off_t n = AAsset_getLength(a);
        out.resize((size_t)n);
        int got = AAsset_read(a, out.data(), (size_t)n);
        AAsset_close(a);
        return got == n;
    });
    h->audio.open(&h->engine.mixer());
    // Projekt (.vxp, JSON) albo sam skrypt VX
    if (!src.empty() && src[0] == '{') {
        try { h->loadError = h->engine.loadProject(vxe::Json::parse(src), false); }
        catch (std::exception& e) { h->loadError = e.what(); }
    } else h->loadError = h->engine.load(src);
    return (jlong)h;
}

JNIEXPORT void JNICALL Java_pl_virtualexchange_vxengine_VxNative_destroy(JNIEnv* env, jclass, jlong handle) {
    auto* h = (Host*)handle;
    h->audio.close();
    if (h->assetsRef) env->DeleteGlobalRef(h->assetsRef);
    delete h;
}

/** Pauza aplikacji: dźwięk milknie (urządzenie zamknięte), po powrocie gra dalej. */
JNIEXPORT void JNICALL Java_pl_virtualexchange_vxengine_VxNative_setPaused(JNIEnv*, jclass, jlong handle, jboolean paused) {
    auto* h = (Host*)handle;
    if (paused) h->audio.close();
    else h->audio.open(&h->engine.mixer());
}

JNIEXPORT jstring JNICALL Java_pl_virtualexchange_vxengine_VxNative_surfaceCreated(JNIEnv* env, jclass, jlong handle) {
    auto* h = (Host*)handle;
    h->renderer.lost();
    return env->NewStringUTF(h->renderer.init().c_str());
}

JNIEXPORT void JNICALL Java_pl_virtualexchange_vxengine_VxNative_frame(JNIEnv* env, jclass, jlong handle, jfloat dt, jint w, jint h_,
                                                                      jfloatArray touches, jint buttons) {
    auto* h = (Host*)handle;
    vxe::Input in;
    if (touches) {
        jsize n = env->GetArrayLength(touches);
        jfloat* t = env->GetFloatArrayElements(touches, nullptr);
        for (jsize i = 0; i + 2 < n; i += 3) in.touches.push_back({(int)t[i], t[i + 1], t[i + 2], true});
        env->ReleaseFloatArrayElements(touches, t, JNI_ABORT);
    }
    // klawiatura/pad sprzętowy: bity 0..5 = lewo, prawo, góra, dół, A, B
    const char* names[] = {"left", "right", "up", "down", "space", "x"};
    for (int i = 0; i < 6; i++) if (buttons & (1 << i)) in.keysDown.push_back(names[i]);
    h->engine.frame(dt, w, h_, in);
    h->renderer.draw(h->engine.frameData(), h->engine.meshes(), h->engine.textures());
}

JNIEXPORT jstring JNICALL Java_pl_virtualexchange_vxengine_VxNative_takeAudio(JNIEnv* env, jclass, jlong handle) {
    std::string out;
    for (auto& a : ((Host*)handle)->engine.takeAudio()) { out += a; out += '\n'; }
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jstring JNICALL Java_pl_virtualexchange_vxengine_VxNative_error(JNIEnv* env, jclass, jlong handle) {
    return env->NewStringUTF(((Host*)handle)->engine.error().c_str());
}

JNIEXPORT jstring JNICALL Java_pl_virtualexchange_vxengine_VxNative_log(JNIEnv* env, jclass, jlong handle) {
    std::string out;
    for (auto& l : ((Host*)handle)->engine.log()) { out += l; out += '\n'; }
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jstring JNICALL Java_pl_virtualexchange_vxengine_VxNative_check(JNIEnv* env, jclass, jstring script) {
    return env->NewStringUTF(vx::VM::check(str(env, script)).c_str());
}

}  // extern "C"
