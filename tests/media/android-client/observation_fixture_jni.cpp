// SPDX-License-Identifier: AGPL-3.0-only
// 仅测试 APK：通过生产 C ABI 创建所有者、提交真实夹具并验证观察缓冲区。
#include "oreach_media_v1.h"
#include <jni.h>
#include <android/native_window_jni.h>
#include <algorithm>
#include <atomic>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

extern "C" int32_t oreach_android_sinks_observation_v2(uint64_t, oreach_media_buffer_v1*, oreach_media_error_v1*);
extern "C" int32_t oreach_media_android_sinks_options_v1(uint64_t, uint32_t, const oreach_media_bytes_v1*, oreach_media_error_v1*);
namespace {
template<class T> T header() { T value{}; value.abi_version = 1; value.struct_size = sizeof(T); return value; }
struct ObservationFixture {
    uint64_t owner = 0;
    jobject surface = nullptr;
    ANativeWindow* window = nullptr;
    oreach_media_context_v1 context{};
    oreach_media_video_sink_v1 video{};
    oreach_media_audio_sink_v1 audio{};
    std::atomic<uint64_t> decoded{0}, presented{0}, errors{0};
};
std::mutex fixture_mutex;
std::unordered_map<uint64_t, std::shared_ptr<ObservationFixture>> fixtures;
std::shared_ptr<ObservationFixture> find(jlong id) {
    std::lock_guard<std::mutex> lock(fixture_mutex);
    auto found = fixtures.find(static_cast<uint64_t>(id));
    if (found == fixtures.end()) throw std::runtime_error("观察测试 owner 不存在");
    return found->second;
}
void check(int rc) { if (rc != 0) throw std::runtime_error("观察测试 C ABI 返回 " + std::to_string(rc)); }
void failure(JNIEnv* env, const std::exception& error) {
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) { env->ThrowNew(type, error.what()); env->DeleteLocalRef(type); }
}
void event(void* userdata, const oreach_media_event_v1* value) {
    auto& fixture = *static_cast<ObservationFixture*>(userdata);
    if (value->kind == OREACH_MEDIA_EVENT_FRAME_DECODED) ++fixture.decoded;
    if (value->kind == OREACH_MEDIA_EVENT_FRAME_PRESENTED) ++fixture.presented;
    if (value->kind == OREACH_MEDIA_EVENT_ERROR) ++fixture.errors;
}
int cleanup(ObservationFixture& fixture) {
    fixture.video.stop(fixture.video.userdata); fixture.audio.stop(fixture.audio.userdata);
    int video = fixture.video.cleanup(fixture.video.userdata, nullptr);
    int audio = fixture.audio.cleanup(fixture.audio.userdata, nullptr);
    return video ? video : audio ? audio : oreach_media_android_sinks_destroy_v1(fixture.owner, nullptr);
}
}
#define JNI(name) Java_io_github_chenming0v0_oreach_media_client_StreamOutputObservationDeviceTest_##name
extern "C" JNIEXPORT jlong JNICALL JNI(nativeOpen)(JNIEnv* env, jclass, jobject surface) {
    try {
        auto fixture = std::make_shared<ObservationFixture>();
        fixture->surface = env->NewGlobalRef(surface); fixture->window = ANativeWindow_fromSurface(env, surface);
        if (!fixture->surface || !fixture->window) {
            if (fixture->surface) env->DeleteGlobalRef(fixture->surface);
            if (fixture->window) ANativeWindow_release(fixture->window);
            throw std::runtime_error("无法持有测试 Surface");
        }
        auto binding = header<oreach_media_platform_binding_v1>();
        JavaVM* vm = nullptr; env->GetJavaVM(&vm);
        binding.kind = OREACH_MEDIA_PLATFORM_ANDROID_SURFACE;
        binding.java_vm = vm; binding.java_global_ref = fixture->surface; binding.native_object = fixture->window;
        fixture->context = header<oreach_media_context_v1>();
        fixture->context.media_id = (uint64_t{1} << 63) + 17;
        fixture->context.wire_media_id = (uint64_t{1} << 54) + 31;
        fixture->context.generation = (uint64_t{1} << 32) + 3;
        auto events = header<oreach_media_events_v1>(); events.userdata = fixture.get(); events.on_event = event;
        fixture->video = header<oreach_media_video_sink_v1>(); fixture->audio = header<oreach_media_audio_sink_v1>();
        int rc = oreach_media_android_sinks_create_v1(&binding, &fixture->context, &events, &fixture->owner,
                &fixture->video, &fixture->audio, nullptr);
        if (rc) { env->DeleteGlobalRef(fixture->surface); ANativeWindow_release(fixture->window); check(rc); }
        std::lock_guard<std::mutex> lock(fixture_mutex);
        fixtures.emplace(fixture->owner, fixture);
        return static_cast<jlong>(fixture->owner);
    } catch (const std::exception& error) { failure(env, error); return 0; }
}
extern "C" JNIEXPORT void JNICALL JNI(nativeStart)(JNIEnv* env, jclass, jlong owner) {
    try {
        auto fixture = find(owner);
        auto codec = header<oreach_media_bytes_v1>();
        check(oreach_media_android_sinks_options_v1(fixture->owner, 1, &codec, nullptr));
        auto format = header<oreach_media_video_format_v1>();
        format.codec = OREACH_MEDIA_CODEC_H264; format.width = 1280; format.height = 720;
        format.fps = 30; format.bit_depth = 8; format.colorspace = 1;
        check(fixture->video.setup(fixture->video.userdata, &format, nullptr));
        check(fixture->video.start(fixture->video.userdata, nullptr));
    } catch (const std::exception& error) { failure(env, error); }
}
extern "C" JNIEXPORT jint JNICALL JNI(nativeVideo)(JNIEnv* env, jclass, jlong owner, jbyteArray bytes, jlong frame, jlong pts) {
    try {
        auto fixture = find(owner);
        std::vector<uint8_t> data(env->GetArrayLength(bytes));
        env->GetByteArrayRegion(bytes, 0, data.size(), reinterpret_cast<jbyte*>(data.data()));
        auto packet = header<oreach_media_video_frame_v1>(); packet.context = fixture->context;
        packet.bytes = header<oreach_media_bytes_v1>(); packet.bytes.data = data.data(); packet.bytes.len = data.size();
        packet.frame_index = static_cast<uint64_t>(frame); packet.pts_us = static_cast<uint64_t>(pts);
        return fixture->video.submit(fixture->video.userdata, &packet, nullptr);
    } catch (const std::exception& error) { failure(env, error); return OREACH_MEDIA_INTERNAL; }
}
extern "C" JNIEXPORT jstring JNICALL JNI(nativeSnapshot)(JNIEnv* env, jclass, jlong owner) {
    try {
        auto output = header<oreach_media_buffer_v1>();
        int rc = oreach_android_sinks_observation_v2(owner, &output, nullptr);
        if (rc != OREACH_MEDIA_BUFFER_TOO_SMALL || !output.written) throw std::runtime_error("零容量查询未返回所需长度");
        // 真实回调可能在两次读取之间填入首帧；容量增长时仅重读，不重新创建/启动。
        for (int attempt = 0; attempt < 3; ++attempt) {
            std::vector<uint8_t> bytes(output.written + 16, 0xa5);
            output.capacity = output.written; output.data = bytes.data();
            rc = oreach_android_sinks_observation_v2(owner, &output, nullptr);
            if (!std::all_of(bytes.begin() + output.capacity, bytes.end(), [](uint8_t value) { return value == 0xa5; }))
                throw std::runtime_error("观察读取写越界");
            if (rc == OREACH_MEDIA_BUFFER_TOO_SMALL) continue;
            check(rc);
            if (output.written > output.capacity) throw std::runtime_error("观察长度超过容量");
            std::string json(reinterpret_cast<char*>(bytes.data()), output.written);
            return env->NewStringUTF(json.c_str());
        }
        throw std::runtime_error("观察两段读取未收敛");
    } catch (const std::exception& error) { failure(env, error); return nullptr; }
}
extern "C" JNIEXPORT jlongArray JNICALL JNI(nativeProbe)(JNIEnv* env, jclass, jlong owner) {
    auto output = header<oreach_media_buffer_v1>();
    int rc = oreach_android_sinks_observation_v2(owner, &output, nullptr);
    jlong values[] = {rc, static_cast<jlong>(output.written), 0, 0, 0};
    { std::lock_guard<std::mutex> lock(fixture_mutex);
      auto found = fixtures.find(static_cast<uint64_t>(owner));
      if (found != fixtures.end()) {
          values[2] = found->second->decoded.load(); values[3] = found->second->presented.load(); values[4] = found->second->errors.load();
      } }
    auto result = env->NewLongArray(5); if (result) env->SetLongArrayRegion(result, 0, 5, values); return result;
}
extern "C" JNIEXPORT void JNICALL JNI(nativeClose)(JNIEnv* env, jclass, jlong owner) {
    try {
        auto fixture = find(owner); check(cleanup(*fixture));
        env->DeleteGlobalRef(fixture->surface); ANativeWindow_release(fixture->window);
        std::lock_guard<std::mutex> lock(fixture_mutex); fixtures.erase(static_cast<uint64_t>(owner));
    } catch (const std::exception& error) { failure(env, error); }
}
