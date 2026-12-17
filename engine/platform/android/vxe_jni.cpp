// Most JNI: aplikacja Android (Kotlin) ↔ silnik VX (C++). Wszystkie wywołania z wątku GL.
#include <jni.h>

#include <string>

#include "../../src/engine/engine.h"
#include "../../src/render/renderer.h"

namespace {

struct Host {
    vxe::Engine engine;
    vxe::Renderer renderer;
    std::string loadError;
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

JNIEXPORT jlong JNICALL Java_pl_virtualexchange_vxengine_VxNative_create(JNIEnv* env, jclass, jstring script) {
    auto* h = new Host();
    std::string src = str(env, script);
    // Projekt (.vxp, JSON) albo sam skrypt VX
    if (!src.empty() && src[0] == '{') {
        try { h->loadError = h->engine.loadProject(vxe::Json::parse(src), false); }
        catch (std::exception& e) { h->loadError = e.what(); }
    } else h->loadError = h->engine.load(src);
    return (jlong)h;
}

JNIEXPORT void JNICALL Java_pl_virtualexchange_vxengine_VxNative_destroy(JNIEnv*, jclass, jlong handle) {
    delete (Host*)handle;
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
    h->renderer.draw(h->engine.frameData(), h->engine.meshes());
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
