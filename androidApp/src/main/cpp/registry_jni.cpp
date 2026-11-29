// SPDX-License-Identifier: AGPL-3.0-only
#include <jni.h>
#include <dlfcn.h>
#include <cstdio>
#include "oreach_media_v1.h"

namespace {
void fail(JNIEnv *env, int code) {
    char message[96];
    std::snprintf(message, sizeof(message), "platform_registry: native status %d", code);
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) { env->ThrowNew(type, message); env->DeleteLocalRef(type); }
}
void *symbol(JNIEnv *env, const char *name) {
    // 与 UniFFI 使用同一 SONAME；进程级 DSO 引用保留到进程结束。
    static void *engine = dlopen("liboreach_engine.so", RTLD_NOW | RTLD_LOCAL);
    void *value = engine ? dlsym(engine, name) : nullptr;
    if (!value) fail(env, OREACH_MEDIA_UNSUPPORTED);
    return value;
}
}
extern "C" JNIEXPORT jlong JNICALL
Java_io_github_chenming0v0_oreach_android_media_RegistryNative_register(
    JNIEnv *env, jobject, jlong token, jobject value, jboolean capture) {
    using Register = decltype(&oreach_media_register_surface_v1);
    auto fn = reinterpret_cast<Register>(symbol(env, capture ? "oreach_media_register_capture_v1" : "oreach_media_register_surface_v1"));
    if (!fn) return 0;
    oreach_media_platform_registration_v1 registration{};
    registration.abi_version = OREACH_MEDIA_ABI_VERSION;
    registration.struct_size = sizeof(registration);
    registration.kind = capture ? OREACH_MEDIA_PLATFORM_ANDROID_CAPTURE : OREACH_MEDIA_PLATFORM_ANDROID_SURFACE;
    registration.jni_env = env;
    registration.java_object = value;
    uint64_t id = 0;
    const int rc = fn(static_cast<uint64_t>(token), &registration, &id, nullptr);
    if (rc != OREACH_MEDIA_OK) { fail(env, rc); return 0; }
    return static_cast<jlong>(id);
}
extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chenming0v0_oreach_android_media_RegistryNative_unregister(
    JNIEnv *env, jobject, jlong token, jlong id, jboolean capture) {
    using Unregister = decltype(&oreach_media_unregister_surface_v1);
    auto fn = reinterpret_cast<Unregister>(symbol(env, capture ? "oreach_media_unregister_capture_v1" : "oreach_media_unregister_surface_v1"));
    if (!fn) return JNI_FALSE;
    const int rc = fn(static_cast<uint64_t>(token), static_cast<uint64_t>(id), nullptr);
    if (rc == OREACH_MEDIA_BUSY) return JNI_FALSE;
    if (rc != OREACH_MEDIA_OK) { fail(env, rc); return JNI_FALSE; }
    return JNI_TRUE;
}
