// SPDX-License-Identifier: AGPL-3.0-only
#include "android_media.hpp"
#include <algorithm>

namespace oreach::android {
std::mutex owners_mutex;
std::unordered_map<uint64_t, std::shared_ptr<Owner>> owners;
static std::atomic<uint64_t> next_owner{1};
std::shared_ptr<Owner> lookup(uint64_t id) {
    std::lock_guard<std::mutex> lock(owners_mutex); auto it = owners.find(id);
    return it == owners.end() ? nullptr : it->second;
}
Owner::~Owner() {
    if (opus) opus_multistream_decoder_destroy(opus);
    Env env(vm); if (env.env && bridge) env->DeleteGlobalRef(bridge);
}
bool bytes_valid(const oreach_media_bytes_v1& bytes, uint64_t maximum) {
    return valid(&bytes) && bytes.len <= maximum && (!bytes.len || bytes.data);
}
bool same_context(const Owner& owner, const oreach_media_context_v1& context) {
    return valid(&context) && context.media_id == owner.context.media_id && context.wire_media_id == owner.context.wire_media_id && context.generation == owner.context.generation;
}
int result(oreach_media_error_v1* error, int code, uint32_t stage, const std::string& detail) {
    if (valid(error)) {
        error->code = code; error->stage = stage; error->upstream_code = 0; error->has_upstream_code = 0;
        if (valid(&error->detail)) {
            error->detail.written = detail.size();
            if (error->detail.capacity >= detail.size() && error->detail.data && !detail.empty())
                std::memcpy(error->detail.data, detail.data(), detail.size());
        }
    }
    return code;
}
void emit(Owner& owner, uint32_t kind, int status, uint64_t frame, uint64_t pts, uint64_t time, uint64_t value, const std::string& payload) {
    auto e = header<oreach_media_event_v1>(); e.context = owner.context; e.kind = kind; e.status = status;
    e.frame_index = frame; e.pts_us = pts; e.monotonic_us = time; e.value = value;
    e.payload = header<oreach_media_bytes_v1>(); e.payload.data = reinterpret_cast<const uint8_t*>(payload.data()); e.payload.len = payload.size();
    owner.events.on_event(owner.events.userdata, &e);
}
}
using namespace oreach::android;
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_capabilities_for_size_v1(uint32_t width, uint32_t height, oreach_media_buffer_v1* output, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_REQUEST, [&] {
        if (!valid(output) || (output->capacity && !output->data) || !width || width > 8192 || !height || height > 8192)
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_REQUEST);
        output->written = 0;
        Env env(java_vm); if (!env.env || !methods.selector) return result(error, OREACH_MEDIA_INVALID_STATE, OREACH_MEDIA_STAGE_REQUEST, "先由应用 ClassLoader 调用 NativeBridge.initialize()");
        auto value = static_cast<jstring>(env->CallStaticObjectMethod(methods.selector, methods.capabilities, jint(width), jint(height)));
        std::string failure = exception(env.env);
        if (!failure.empty()) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REQUEST, failure);
        std::string json = java_string(env.env, value); if (value) env->DeleteLocalRef(value);
        output->written = json.size();
        if (output->capacity < json.size()) return result(error, OREACH_MEDIA_BUFFER_TOO_SMALL, OREACH_MEDIA_STAGE_REQUEST);
        if (!json.empty()) std::memcpy(output->data, json.data(), json.size());
        return result(error, 0, OREACH_MEDIA_STAGE_REQUEST);
    });
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_media_android_sinks_capabilities_v1(oreach_media_buffer_v1* output, oreach_media_error_v1* error) {
    return oreach_android_sinks_capabilities_for_size_v1(1280, 720, output, error);
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_media_android_sinks_create_v1(
    const oreach_media_platform_binding_v1* binding, const oreach_media_context_v1* context,
    const oreach_media_events_v1* events, uint64_t* out_handle, oreach_media_video_sink_v1* video,
    oreach_media_audio_sink_v1* audio, oreach_media_error_v1* error) {
    if (out_handle) *out_handle = 0;
    return guarded(error, OREACH_MEDIA_STAGE_REGISTRY, [&] {
        if (!out_handle || !valid(binding) || binding->kind != OREACH_MEDIA_PLATFORM_ANDROID_SURFACE || binding->reserved ||
            !binding->java_vm || !binding->java_global_ref || !binding->native_object ||
            !valid(context) || !context->media_id || !context->wire_media_id || !context->generation ||
            !valid(events) || !events->on_event || !valid(video) || !valid(audio))
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_REGISTRY);
        if (binding->java_vm != java_vm || !methods.bridge)
            return result(error, OREACH_MEDIA_INVALID_STATE, OREACH_MEDIA_STAGE_REGISTRY, "JNI 尚未从应用 ClassLoader 初始化");
        auto owner = std::make_shared<Owner>(); owner->id = next_owner.fetch_add(1);
        owner->vm = java_vm; owner->surface = static_cast<jobject>(binding->java_global_ref); owner->context = *context; owner->events = *events;
        Env env(owner->vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REGISTRY);
        jobject local = env->NewObject(methods.bridge, methods.ctor, static_cast<jlong>(owner->id), owner->surface);
        std::string failure = exception(env.env);
        if (!failure.empty() || !local) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REGISTRY, failure);
        owner->bridge = env->NewGlobalRef(local); env->DeleteLocalRef(local);
        if (!owner->bridge) { exception(env.env); return result(error, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_REGISTRY); }
        { std::lock_guard<std::mutex> lock(owners_mutex); owners.emplace(owner->id, owner); }
        *video = header<oreach_media_video_sink_v1>(); video->userdata = owner.get();
        video->setup = video_setup; video->start = video_start; video->submit = video_submit; video->stop = video_stop; video->cleanup = video_cleanup;
        *audio = header<oreach_media_audio_sink_v1>(); audio->userdata = owner.get();
        audio->setup = audio_setup; audio->start = audio_start; audio->submit = audio_submit; audio->stop = audio_stop; audio->cleanup = audio_cleanup;
        audio->capabilities = OREACH_MEDIA_AUDIO_CAP_ARBITRARY_DURATION;
        *out_handle = owner->id; return result(error, 0, OREACH_MEDIA_STAGE_REGISTRY);
    });
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_media_android_sinks_options_v1(
    uint64_t handle, uint32_t muted, const oreach_media_bytes_v1* codec, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_REQUEST, [&] {
        auto o = lookup(handle); if (!o) return result(error, OREACH_MEDIA_STALE_HANDLE, OREACH_MEDIA_STAGE_REQUEST);
        std::scoped_lock lock(o->video_mutex, o->audio_mutex);
        if (!o->video_clean || !o->audio_clean) return result(error, OREACH_MEDIA_BUSY, OREACH_MEDIA_STAGE_REQUEST);
        if (muted > 1 || !codec || !bytes_valid(*codec, 256)) return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_REQUEST);
        std::string name; if (codec->len) name.assign(reinterpret_cast<const char*>(codec->data), codec->len);
        if (!std::all_of(name.begin(), name.end(), [](unsigned char c) { return c >= 0x20 && c < 0x7f; })) return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_REQUEST);
        Env env(o->vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REQUEST);
        jstring value = env->NewStringUTF(name.c_str()); if (!value) { exception(env.env); return result(error, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_REQUEST); }
        env->CallVoidMethod(o->bridge, methods.options, value, static_cast<jboolean>(muted)); env->DeleteLocalRef(value);
        std::string failure = exception(env.env); if (!failure.empty()) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REQUEST, failure);
        o->muted = muted != 0; return result(error, 0, OREACH_MEDIA_STAGE_REQUEST);
    });
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_video_capabilities_v2(
    uint64_t handle, uint32_t width, uint32_t height, uint32_t fps, const oreach_media_bytes_v1* codec, uint32_t* capabilities, oreach_media_error_v1* error) {
    if (capabilities) *capabilities = 0;
    return guarded(error, OREACH_MEDIA_STAGE_DECODE, [&] {
        if (!capabilities || !width || width > 8192 || !height || height > 8192 || !fps || fps > 240 || !codec || !bytes_valid(*codec, 16) || !codec->len)
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_DECODE);
        std::string codec_token(reinterpret_cast<const char*>(codec->data), codec->len);
        if (codec_token != "h264" && codec_token != "hevc" && codec_token != "av1")
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_DECODE, "未知视频编码");
        auto o = lookup(handle); if (!o) return result(error, OREACH_MEDIA_STALE_HANDLE, OREACH_MEDIA_STAGE_DECODE);
        std::lock_guard<std::mutex> guard(o->video_mutex);
        if (!o->video_clean) return result(error, OREACH_MEDIA_BUSY, OREACH_MEDIA_STAGE_DECODE);
        if (o->video_cancelled) return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_DECODE);
        Env env(o->vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_DECODE);
        jstring codec_name = env->NewStringUTF(codec_token.c_str());
        if (!codec_name) { exception(env.env); return result(error, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_DECODE); }
        int flags = env->CallIntMethod(o->bridge, methods.video_capabilities, jint(width), jint(height), jint(fps), codec_name);
        env->DeleteLocalRef(codec_name);
        int rc = call_result(*o, env, flags < 0 ? flags : 0, false, error);
        if (rc != OREACH_MEDIA_OK) return rc;
        // Moonlight Java 的 AVC RFI 位为 2，冻结原生 ABI 的 H.264 位为 1，不能直接透传。
        constexpr int moonlight_rfi_avc = 2;
        *capabilities = (flags & moonlight_rfi_avc) ? OREACH_MEDIA_VIDEO_CAP_REFERENCE_INVALIDATION_H264 : 0;
        return result(error, OREACH_MEDIA_OK, OREACH_MEDIA_STAGE_DECODE);
    });
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_video_capabilities_v1(
    uint64_t handle, uint32_t width, uint32_t height, uint32_t fps, uint32_t* capabilities, oreach_media_error_v1* error) {
    static constexpr uint8_t h264_token[] = {'h', '2', '6', '4'};
    auto codec = header<oreach_media_bytes_v1>();
    codec.data = h264_token;
    codec.len = sizeof(h264_token);
    return oreach_android_sinks_video_capabilities_v2(handle, width, height, fps, &codec, capabilities, error);
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_media_android_sinks_destroy_v1(uint64_t handle, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_STOP, [&] {
        std::shared_ptr<Owner> owner;
        { std::lock_guard<std::mutex> lock(owners_mutex); auto found = owners.find(handle);
          if (found == owners.end()) return result(error, OREACH_MEDIA_STALE_HANDLE, OREACH_MEDIA_STAGE_STOP);
          owner = found->second;
          if (!owner->video_clean || !owner->audio_clean || owner.use_count() != 2)
              return result(error, OREACH_MEDIA_BUSY, OREACH_MEDIA_STAGE_STOP, "先等待 client_stop、sink cleanup 与 Surface 回调结束");
          owners.erase(found); }
        owner.reset(); return result(error, 0, OREACH_MEDIA_STAGE_STOP);
    });
}

extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_observation_v2(
    uint64_t handle, oreach_media_buffer_v1* output, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_REQUEST, [&] {
        if (!valid(output) || (output->capacity && !output->data))
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_REQUEST);
        output->written = 0;
        // lookup 的共享引用使并发 destroy 返回 Busy；成功销毁后的句柄不可再次读取。
        auto owner = lookup(handle);
        if (!owner) return result(error, OREACH_MEDIA_STALE_HANDLE, OREACH_MEDIA_STAGE_REQUEST);
        Env env(owner->vm);
        if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REQUEST);
        auto value = static_cast<jstring>(env->CallObjectMethod(owner->bridge, methods.stream_observation,
                static_cast<jlong>(owner->context.media_id), static_cast<jlong>(owner->context.wire_media_id),
                static_cast<jlong>(owner->context.generation)));
        std::string failure = exception(env.env);
        if (!failure.empty() || !value) {
            if (value) env->DeleteLocalRef(value);
            return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REQUEST, failure);
        }
        std::string json = java_string(env.env, value); env->DeleteLocalRef(value);
        if (json.empty() || json.front() != '{')
            return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_REQUEST, "观察快照读取失败");
        output->written = json.size();
        if (output->capacity < json.size()) return result(error, OREACH_MEDIA_BUFFER_TOO_SMALL, OREACH_MEDIA_STAGE_REQUEST);
        if (!json.empty()) std::memcpy(output->data, json.data(), json.size());
        return result(error, OREACH_MEDIA_OK, OREACH_MEDIA_STAGE_REQUEST);
    });
}
