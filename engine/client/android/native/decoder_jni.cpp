// SPDX-License-Identifier: AGPL-3.0-only
#include "android_media.hpp"

namespace oreach::android {
JavaVM* java_vm = nullptr;
Methods methods{};
Env::Env(JavaVM* v) : vm(v) {
    if (!vm) return;
    auto status = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) { attached = vm->AttachCurrentThread(&env, nullptr) == JNI_OK; if (!attached) env = nullptr; }
    else if (status != JNI_OK) env = nullptr;
}
Env::~Env() { if (attached) vm->DetachCurrentThread(); }
std::string java_string(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* data = env->GetStringUTFChars(value, nullptr);
    if (!data) { env->ExceptionClear(); return "JNI 字符串读取失败"; }
    std::string out(data); env->ReleaseStringUTFChars(value, data); return out;
}
std::string exception(JNIEnv* env) {
    if (!env->ExceptionCheck()) return {};
    jthrowable throwable = env->ExceptionOccurred(); env->ExceptionClear();
    jclass type = env->GetObjectClass(throwable);
    jmethodID to_string = type ? env->GetMethodID(type, "toString", "()Ljava/lang/String;") : nullptr;
    jstring text = to_string ? static_cast<jstring>(env->CallObjectMethod(throwable, to_string)) : nullptr;
    std::string detail = env->ExceptionCheck() ? "JNI framework 异常" : java_string(env, text);
    env->ExceptionClear(); if (text) env->DeleteLocalRef(text); if (type) env->DeleteLocalRef(type); env->DeleteLocalRef(throwable);
    return detail;
}
int call_result(Owner& o, Env& env, int rc, bool audio, oreach_media_error_v1* error) {
    uint32_t stage = audio ? OREACH_MEDIA_STAGE_AUDIO : OREACH_MEDIA_STAGE_DECODE;
    std::string detail = exception(env.env);
    if (!detail.empty()) return result(error, OREACH_MEDIA_NATIVE_FAILURE, stage, detail);
    if (rc < 0) {
        auto text = static_cast<jstring>(env->CallObjectMethod(o.bridge, methods.last_error, static_cast<jboolean>(audio)));
        detail = java_string(env.env, text); if (text) env->DeleteLocalRef(text);
        if (env->ExceptionCheck()) { detail = exception(env.env); }
    }
    return result(error, rc, stage, detail);
}
int video_setup(void* userdata, const oreach_media_video_format_v1* f, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_DECODE, [&] {
        auto& o = *static_cast<Owner*>(userdata); std::lock_guard<std::mutex> guard(o.video_mutex);
        if (!valid(f) || f->reserved || f->width == 0 || f->height == 0 || f->width > 8192 || f->height > 8192 || f->fps == 0 || f->fps > 240)
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_DECODE);
        if ((f->codec != OREACH_MEDIA_CODEC_H264 && f->codec != OREACH_MEDIA_CODEC_HEVC && f->codec != OREACH_MEDIA_CODEC_AV1) || f->bit_depth != 8 || f->hdr || f->colorspace > 1)
            return result(error, OREACH_MEDIA_UNSUPPORTED, OREACH_MEDIA_STAGE_DECODE, "Android sink 仅支持 H.264/HEVC/AV1 SDR/8-bit");
        if (!o.video_clean) return result(error, OREACH_MEDIA_BUSY, OREACH_MEDIA_STAGE_DECODE);
        if (o.video_cancelled) return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_DECODE);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_DECODE);
        o.video_clean = false; o.video_stopped = false;
        const char* codec = f->codec == OREACH_MEDIA_CODEC_H264 ? "h264" :
                            f->codec == OREACH_MEDIA_CODEC_HEVC ? "hevc" : "av1";
        jstring codec_name = env->NewStringUTF(codec);
        if (!codec_name) { exception(env.env); return result(error, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_DECODE); }
        int rc = env->CallIntMethod(o.bridge, methods.video_setup, f->width, f->height, f->fps, f->colorspace, codec_name);
        env->DeleteLocalRef(codec_name);
        return call_result(o, env, rc, false, error);
    });
}
int video_start(void* userdata, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_DECODE, [&] {
        auto& o = *static_cast<Owner*>(userdata); std::lock_guard<std::mutex> guard(o.video_mutex);
        if (o.video_clean || o.video_stopped || o.video_cancelled) return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_DECODE);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_DECODE);
        int rc = call_result(o, env, env->CallIntMethod(o.bridge, methods.video_start), false, error);
        if (o.video_stopped) { env->CallVoidMethod(o.bridge, methods.video_stop); exception(env.env); return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_DECODE); }
        return rc;
    });
}
int video_submit(void* userdata, const oreach_media_video_frame_v1* packet, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_DECODE, [&] {
        auto& o = *static_cast<Owner*>(userdata); std::lock_guard<std::mutex> guard(o.video_mutex);
        if (o.video_stopped) return result(error, OREACH_MEDIA_OK, OREACH_MEDIA_STAGE_DECODE);
        if (!valid(packet) || !same_context(o, packet->context) || !bytes_valid(packet->bytes, 16 * 1024 * 1024) || !packet->bytes.len || packet->pts_us > INT64_MAX || (packet->flags & ~OREACH_MEDIA_FRAME_KEY))
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_DECODE);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_DECODE);
        jobject data = env->NewDirectByteBuffer(const_cast<uint8_t*>(packet->bytes.data), static_cast<jlong>(packet->bytes.len));
        if (!data) { exception(env.env); return result(error, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_DECODE); }
        int rc = env->CallIntMethod(o.bridge, methods.video_submit, data, static_cast<jlong>(packet->frame_index), static_cast<jlong>(packet->pts_us), static_cast<jboolean>((packet->flags & OREACH_MEDIA_FRAME_KEY) != 0));
        env->DeleteLocalRef(data); return call_result(o, env, rc, false, error);
    });
}
void video_stop(void* userdata) {
    try { auto& o = *static_cast<Owner*>(userdata); o.video_cancelled = true; o.video_stopped = true; Env env(o.vm);
        if (env.env) { env->CallVoidMethod(o.bridge, methods.video_stop); exception(env.env); }
    } catch (...) { }
}
int video_cleanup(void* userdata, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_STOP, [&] {
        auto& o = *static_cast<Owner*>(userdata); video_stop(userdata); std::lock_guard<std::mutex> guard(o.video_mutex);
        if (o.video_clean) return result(error, 0, OREACH_MEDIA_STAGE_STOP);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_STOP);
        int rc = call_result(o, env, env->CallIntMethod(o.bridge, methods.video_cleanup), false, error);
        if (!rc) o.video_clean = true; return rc;
    });
}

static void JNICALL event(JNIEnv* env, jclass, jlong id, jint kind, jint status, jlong frame, jlong pts, jlong time, jlong value, jstring payload) noexcept {
    try {
        auto o = lookup(static_cast<uint64_t>(id)); if (!o) return;
        if ((kind == 5 || kind == 6 || kind == 11) && o->video_stopped) return;
        if (kind == 7 && o->audio_stopped) return;
        emit(*o, kind, status, frame, pts, time, value, java_string(env, payload));
    } catch (...) { /* Java 回调边界不允许 C++ 异常外泄。 */ }
}
static void JNICALL detach(JNIEnv* env, jclass, jobject surface) noexcept {
    try {
        std::vector<std::shared_ptr<Owner>> matching;
        { std::lock_guard<std::mutex> guard(owners_mutex);
          for (auto& entry : owners) if (env->IsSameObject(entry.second->surface, surface)) matching.push_back(entry.second); }
        for (auto& o : matching) {
            video_stop(o.get());
            // Java 屏障同时覆盖 drain 的 releaseOutputBuffer 和 submit 的输入复制。
            env->CallVoidMethod(o->bridge, methods.video_detach); exception(env);
            { std::lock_guard<std::mutex> guard(o->video_mutex); }
            emit(*o, OREACH_MEDIA_EVENT_STOP_REQUESTED, 0, 0, 0, 0, 0, "\"surface_lost\"");
        }
    } catch (...) { }
}
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    using namespace oreach::android;
    JNIEnv* env = nullptr; if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass bridge = env->FindClass("io/github/chenming0v0/oreach/media/client/NativeBridge");
    jclass selector = bridge; // 能力查询经保留的 NativeBridge 连接 Moonlight Helper。
    if (!bridge || !selector) { env->ExceptionClear(); return JNI_ERR; }
    methods.bridge = static_cast<jclass>(env->NewGlobalRef(bridge)); methods.selector = static_cast<jclass>(env->NewGlobalRef(selector));
    methods.ctor = env->GetMethodID(bridge, "<init>", "(JLandroid/view/Surface;)V");
    methods.options = env->GetMethodID(bridge, "options", "(Ljava/lang/String;Z)V");
    methods.capabilities = env->GetStaticMethodID(selector, "capabilities", "(II)Ljava/lang/String;");
    methods.video_capabilities = env->GetMethodID(bridge, "videoCapabilities", "(IIILjava/lang/String;)I");
    methods.video_setup = env->GetMethodID(bridge, "videoSetup", "(IIIILjava/lang/String;)I");
    methods.video_start = env->GetMethodID(bridge, "videoStart", "()I");
    methods.video_submit = env->GetMethodID(bridge, "videoSubmit", "(Ljava/nio/ByteBuffer;JJZ)I");
    methods.video_stop = env->GetMethodID(bridge, "videoStop", "()V");
    methods.video_detach = env->GetMethodID(bridge, "videoDetach", "()V");
    methods.video_cleanup = env->GetMethodID(bridge, "videoCleanup", "()I");
    methods.audio_setup = env->GetMethodID(bridge, "audioSetup", "(IIII)I");
    methods.audio_start = env->GetMethodID(bridge, "audioStart", "()I");
    methods.audio_submit = env->GetMethodID(bridge, "audioSubmit", "(Ljava/nio/ByteBuffer;I)I");
    methods.audio_stop = env->GetMethodID(bridge, "audioStop", "()V");
    methods.audio_cleanup = env->GetMethodID(bridge, "audioCleanup", "()I");
    methods.last_error = env->GetMethodID(bridge, "lastError", "(Z)Ljava/lang/String;");
    methods.stream_observation = env->GetMethodID(bridge, "streamObservation", "(JJJ)Ljava/lang/String;");
    JNINativeMethod natives[] = {
        {const_cast<char*>("nativeEvent"), const_cast<char*>("(JIIJJJJLjava/lang/String;)V"), reinterpret_cast<void*>(event)},
        {const_cast<char*>("detachSurface"), const_cast<char*>("(Landroid/view/Surface;)V"), reinterpret_cast<void*>(detach)}
    };
    if (env->ExceptionCheck() || !methods.bridge || !methods.selector || env->RegisterNatives(bridge, natives, 2) != JNI_OK) {
        env->ExceptionClear(); if (methods.bridge) env->DeleteGlobalRef(methods.bridge); if (methods.selector) env->DeleteGlobalRef(methods.selector);
        methods = {}; return JNI_ERR;
    }
    env->DeleteLocalRef(bridge); java_vm = vm; return JNI_VERSION_1_6;
}
