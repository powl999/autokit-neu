// JNI bridge for app.neokit.link.NativeLink.
#include <android/native_window_jni.h>
#include <jni.h>
#include <pthread.h>

#include <cstring>
#include <memory>

#include "audio.h"
#include "common.h"
#include "link.h"
#include "video.h"

namespace nk {
Stats& stats() {
    static Stats s;
    return s;
}
}  // namespace nk

using namespace nk;

namespace {

JavaVM* gVm = nullptr;
jclass gCls = nullptr;
jmethodID gOnControl = nullptr, gOnEvent = nullptr;
pthread_key_t gDetachKey;
std::unique_ptr<Link> gLink;

void detachThread(void*) {
    if (gVm) gVm->DetachCurrentThread();
}

JNIEnv* env() {
    JNIEnv* e = nullptr;
    if (gVm->GetEnv(reinterpret_cast<void**>(&e), JNI_VERSION_1_6) == JNI_OK) return e;
    if (gVm->AttachCurrentThread(&e, nullptr) != JNI_OK) return nullptr;
    pthread_setspecific(gDetachKey, e);  // detach automatically when the native thread exits
    return e;
}

void onControl(uint32_t type, const uint8_t* p, uint32_t len) {
    JNIEnv* e = env();
    if (!e) return;
    jbyteArray arr = e->NewByteArray(jsize(len));
    if (len) e->SetByteArrayRegion(arr, 0, jsize(len), reinterpret_cast<const jbyte*>(p));
    e->CallStaticVoidMethod(gCls, gOnControl, jint(type), arr);
    if (e->ExceptionCheck()) e->ExceptionClear();
    e->DeleteLocalRef(arr);
}

void onEvent(int ev, int64_t a, int64_t b, const char* s) {
    JNIEnv* e = env();
    if (!e) return;
    jstring js = s ? e->NewStringUTF(s) : nullptr;
    e->CallStaticVoidMethod(gCls, gOnEvent, jint(ev), jlong(a), jlong(b), js);
    if (e->ExceptionCheck()) e->ExceptionClear();
    if (js) e->DeleteLocalRef(js);
}

void requestKeyFrame() {
    if (!gLink) return;
    uint8_t p[4];
    wr32(p, 12);  // Cmd.FRAME
    gLink->sendMessage(kCommand, p, 4);
}

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    gVm = vm;
    JNIEnv* e = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&e), JNI_VERSION_1_6) != JNI_OK) return -1;
    jclass c = e->FindClass("app/neokit/link/NativeLink");
    if (!c) return -1;
    gCls = reinterpret_cast<jclass>(e->NewGlobalRef(c));
    gOnControl = e->GetStaticMethodID(gCls, "onControl", "(I[B)V");
    gOnEvent = e->GetStaticMethodID(gCls, "onEvent", "(IJJLjava/lang/String;)V");
    pthread_key_create(&gDetachKey, detachThread);
    video().setCallbacks(onEvent, requestKeyFrame);
    audio().setEventFn(onEvent);
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL Java_app_neokit_link_NativeLink_nativeStart(JNIEnv*, jclass, jint fd, jint epIn, jint epOut,
                                                                        jint kind, jint heartbeatMs) {
    if (gLink) gLink->stop();
    video().reset();
    audio().reset();
    LinkCallbacks cb;
    cb.onControl = onControl;
    cb.onEvent = onEvent;
    gLink = std::make_unique<Link>(cb);
    return gLink->start(fd, epIn, epOut, kind == 0 ? Link::USB : Link::STREAM, heartbeatMs) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_app_neokit_link_NativeLink_nativeStop(JNIEnv*, jclass) {
    if (gLink) {
        gLink->stop();
        gLink.reset();
    }
    video().reset();
    audio().reset();
}

JNIEXPORT jboolean JNICALL Java_app_neokit_link_NativeLink_nativeSend(JNIEnv* e, jclass, jbyteArray msg, jint off,
                                                                       jint len) {
    if (!gLink) return JNI_FALSE;
    jbyte* p = e->GetByteArrayElements(msg, nullptr);
    bool ok = gLink->send(reinterpret_cast<uint8_t*>(p) + off, size_t(len));
    e->ReleaseByteArrayElements(msg, p, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_app_neokit_link_NativeLink_nativeSendMic(JNIEnv* e, jclass, jobject buf, jint len,
                                                                          jint decodeType) {
    if (!gLink) return JNI_FALSE;
    auto* p = static_cast<uint8_t*>(e->GetDirectBufferAddress(buf));
    if (!p) return JNI_FALSE;
    return gLink->sendMic(p, size_t(len), decodeType) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_app_neokit_link_NativeLink_nativeSetSurface(JNIEnv* e, jclass, jobject surface) {
    ANativeWindow* w = surface ? ANativeWindow_fromSurface(e, surface) : nullptr;
    video().setSurface(w);  // takes ownership of the reference
}

JNIEXPORT void JNICALL Java_app_neokit_link_NativeLink_nativeConfigureVideo(JNIEnv* e, jclass, jstring name,
                                                                             jboolean lowLatency) {
    const char* n = name ? e->GetStringUTFChars(name, nullptr) : nullptr;
    video().configure(n, lowLatency == JNI_TRUE);
    if (n) e->ReleaseStringUTFChars(name, n);
}

JNIEXPORT void JNICALL Java_app_neokit_link_NativeLink_nativeSetAudio(JNIEnv* e, jclass, jfloatArray gains, jfloat duck,
                                                                       jboolean follow, jint prebufferMs,
                                                                       jboolean forceJava) {
    float g[R_COUNT] = {1, 1, 1, 1, 1};
    jsize n = e->GetArrayLength(gains);
    e->GetFloatArrayRegion(gains, 0, n < R_COUNT ? n : R_COUNT, g);
    audio().setGains(g, duck, follow == JNI_TRUE, prebufferMs, forceJava == JNI_TRUE);
}

JNIEXPORT jint JNICALL Java_app_neokit_link_NativeLink_nativeAudioRead(JNIEnv* e, jclass, jint role, jobject buf,
                                                                        jint maxFrames) {
    auto* p = static_cast<int16_t*>(e->GetDirectBufferAddress(buf));
    if (!p) return -1;
    return audio().javaRead(role, p, maxFrames);
}

JNIEXPORT void JNICALL Java_app_neokit_link_NativeLink_nativeStats(JNIEnv* e, jclass, jlongArray out) {
    jlong tmp[S_COUNT];
    for (int i = 0; i < S_COUNT; i++) tmp[i] = stats().v[i].load(std::memory_order_relaxed);
    jsize n = e->GetArrayLength(out);
    e->SetLongArrayRegion(out, 0, n < S_COUNT ? n : S_COUNT, tmp);
}

JNIEXPORT void JNICALL Java_app_neokit_link_NativeLink_nativeResetStats(JNIEnv*, jclass) { stats().reset(); }

}  // extern "C"
