// SPDX-License-Identifier: AGPL-3.0-only
#include "oreach_media_v1.h"
#include <jni.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

extern "C" int32_t oreach_media_android_sinks_options_v1(uint64_t, uint32_t, const oreach_media_bytes_v1*, oreach_media_error_v1*);
namespace {
template<class T> T header() { T t{}; t.abi_version = 1; t.struct_size = sizeof(T); return t; }
struct Fixture {
    uint64_t owner = 0;
    jobject surface = nullptr;
    ANativeWindow* window = nullptr;
    oreach_media_context_v1 context{};
    oreach_media_video_sink_v1 video{};
    oreach_media_audio_sink_v1 audio{};
    std::atomic<uint64_t> decoded{0}, presented{0}, played{0}, idr{0}, errors{0}, pts{0};
    uint64_t sequence = 0;
    std::mutex statistics_mutex;
    std::string statistics_json = "{}";
};
std::mutex mutex;
std::unordered_map<uint64_t, std::shared_ptr<Fixture>> fixtures;
std::atomic<uint64_t> next{1};
std::shared_ptr<Fixture> find(jlong id) { std::lock_guard<std::mutex> lock(mutex); auto i = fixtures.find(id); return i == fixtures.end() ? nullptr : i->second; }
void event(void* user, const oreach_media_event_v1* e) {
    auto& f = *static_cast<Fixture*>(user);
    if (e->kind == OREACH_MEDIA_EVENT_FRAME_DECODED) ++f.decoded;
    if (e->kind == OREACH_MEDIA_EVENT_FRAME_PRESENTED) { ++f.presented; f.pts = e->pts_us; }
    if (e->kind == OREACH_MEDIA_EVENT_AUDIO_PLAYED) f.played = e->value;
    if (e->kind == OREACH_MEDIA_EVENT_IDR_REQUESTED) ++f.idr;
    if (e->kind == OREACH_MEDIA_EVENT_ERROR) ++f.errors;
    if (e->kind == OREACH_MEDIA_EVENT_STATISTICS) {
        std::lock_guard<std::mutex> guard(f.statistics_mutex);
        f.statistics_json.assign(reinterpret_cast<const char*>(e->payload.data), e->payload.len);
    }
}
void throw_error(JNIEnv* env, const char* text) { auto type = env->FindClass("java/lang/IllegalStateException"); if (type) { env->ThrowNew(type, text); env->DeleteLocalRef(type); } }
std::vector<uint8_t> copy(JNIEnv* env, jbyteArray data) {
    std::vector<uint8_t> bytes(env->GetArrayLength(data));
    env->GetByteArrayRegion(data, 0, bytes.size(), reinterpret_cast<jbyte*>(bytes.data())); return bytes;
}
int cleanup(Fixture& f) {
    f.video.stop(f.video.userdata); f.audio.stop(f.audio.userdata);
    int a = f.video.cleanup(f.video.userdata, nullptr), b = f.audio.cleanup(f.audio.userdata, nullptr);
    return a ? a : b ? b : oreach_media_android_sinks_destroy_v1(f.owner, nullptr);
}
}
#define JNI(name) Java_io_github_chenming0v0_oreach_android_media_client_NativeSinkFixture_##name
extern "C" JNIEXPORT jlong JNICALL JNI(open)(JNIEnv* env, jobject, jobject surface, jstring forced) {
    try {
        auto f = std::make_shared<Fixture>(); uint64_t id = next++;
        f->surface = env->NewGlobalRef(surface); f->window = ANativeWindow_fromSurface(env, surface);
        if (!f->surface || !f->window) { if (f->surface) env->DeleteGlobalRef(f->surface); if (f->window) ANativeWindow_release(f->window); throw_error(env, "无法持有测试 Surface"); return 0; }
        auto b = header<oreach_media_platform_binding_v1>(); b.kind = OREACH_MEDIA_PLATFORM_ANDROID_SURFACE;
        JavaVM* vm = nullptr; env->GetJavaVM(&vm); b.java_vm = vm; b.java_global_ref = f->surface; b.native_object = f->window;
        f->context = header<oreach_media_context_v1>(); f->context.media_id = id; f->context.wire_media_id = id; f->context.generation = 1;
        auto events = header<oreach_media_events_v1>(); events.userdata = f.get(); events.on_event = event;
        f->video = header<oreach_media_video_sink_v1>(); f->audio = header<oreach_media_audio_sink_v1>();
        int rc = oreach_media_android_sinks_create_v1(&b, &f->context, &events, &f->owner, &f->video, &f->audio, nullptr);
        if (!rc) {
            const char* chars = env->GetStringUTFChars(forced, nullptr); std::string name(chars ? chars : ""); if (chars) env->ReleaseStringUTFChars(forced, chars);
            auto bytes = header<oreach_media_bytes_v1>(); bytes.data = reinterpret_cast<const uint8_t*>(name.data()); bytes.len = name.size();
            rc = oreach_media_android_sinks_options_v1(f->owner, 0, &bytes, nullptr);
            auto vf = header<oreach_media_video_format_v1>(); vf.codec = OREACH_MEDIA_CODEC_H264; vf.width = 1280; vf.height = 720; vf.fps = 30; vf.bit_depth = 8; vf.colorspace = 1;
            if (!rc) rc = f->video.setup(f->video.userdata, &vf, nullptr);
            if (!rc) rc = f->video.start(f->video.userdata, nullptr);
            auto af = header<oreach_media_audio_format_v1>(); af.sample_rate = 48000; af.channels = 2; af.streams = 1; af.coupled_streams = 1; af.samples_per_frame = 960; af.channel_mask = 3; af.mapping[1] = 1;
            if (!rc) rc = f->audio.setup(f->audio.userdata, &af, nullptr);
            if (!rc) rc = f->audio.start(f->audio.userdata, nullptr);
        }
        if (rc) {
            if (f->owner && cleanup(*f) != 0) { std::lock_guard<std::mutex> lock(mutex); fixtures.emplace(id, f); }
            else { env->DeleteGlobalRef(f->surface); ANativeWindow_release(f->window); }
            throw_error(env, ("sink setup/start=" + std::to_string(rc)).c_str()); return 0;
        }
        std::lock_guard<std::mutex> lock(mutex); fixtures.emplace(id, f); return id;
    } catch (...) { throw_error(env, "测试 sink 创建异常"); return 0; }
}
extern "C" JNIEXPORT jint JNICALL JNI(video)(JNIEnv* env, jobject, jlong id, jbyteArray data, jlong frame, jlong pts) {
    try {
        auto f = find(id); if (!f) return OREACH_MEDIA_STALE_HANDLE;
        auto bytes = copy(env, data); auto packet = header<oreach_media_video_frame_v1>(); packet.context = f->context;
        packet.bytes = header<oreach_media_bytes_v1>(); packet.bytes.data = bytes.data(); packet.bytes.len = bytes.size(); packet.frame_index = frame; packet.pts_us = pts;
        return f->video.submit(f->video.userdata, &packet, nullptr);
    } catch (...) { return OREACH_MEDIA_INTERNAL; }
}
extern "C" JNIEXPORT jint JNICALL JNI(audio)(JNIEnv* env, jobject, jlong id, jbyteArray data) {
    try {
        auto f = find(id); if (!f) return OREACH_MEDIA_STALE_HANDLE;
        auto bytes = copy(env, data); auto packet = header<oreach_media_audio_packet_v1>(); packet.context = f->context;
        packet.bytes = header<oreach_media_bytes_v1>(); packet.bytes.data = bytes.data(); packet.bytes.len = bytes.size(); packet.sequence = ++f->sequence;
        return f->audio.submit(f->audio.userdata, &packet, nullptr);
    } catch (...) { return OREACH_MEDIA_INTERNAL; }
}
extern "C" JNIEXPORT jlongArray JNICALL JNI(stats)(JNIEnv* env, jobject, jlong id) {
    auto f = find(id); if (!f) return nullptr;
    jlong values[] = {static_cast<jlong>(f->decoded.load()), static_cast<jlong>(f->presented.load()), static_cast<jlong>(f->played.load()), static_cast<jlong>(f->idr.load()), static_cast<jlong>(f->errors.load()), static_cast<jlong>(f->pts.load())};
    auto result = env->NewLongArray(6); if (result) env->SetLongArrayRegion(result, 0, 6, values); return result;
}
extern "C" JNIEXPORT jint JNICALL JNI(close)(JNIEnv* env, jobject, jlong id) {
    try {
        auto f = find(id); if (!f) return OREACH_MEDIA_STALE_HANDLE;
        int rc = cleanup(*f); if (rc) return rc;
        env->DeleteGlobalRef(f->surface); ANativeWindow_release(f->window);
        std::lock_guard<std::mutex> lock(mutex); fixtures.erase(id); return 0;
    } catch (...) { return OREACH_MEDIA_INTERNAL; }
}

extern "C" JNIEXPORT jstring JNICALL JNI(statistics)(JNIEnv* env, jobject, jlong id) {
    auto f = find(id); if (!f) return nullptr;
    std::lock_guard<std::mutex> guard(f->statistics_mutex);
    return env->NewStringUTF(f->statistics_json.c_str());
}
