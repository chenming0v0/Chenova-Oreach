// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "oreach_media_v1.h"
#include <jni.h>
#include <opus_multistream.h>
#include <atomic>
#include <exception>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace oreach::android {
template<class T> bool valid(const T* p) { return p && p->abi_version == 1 && p->struct_size == sizeof(T); }
template<class T> T header() { T t{}; t.abi_version = 1; t.struct_size = sizeof(T); return t; }
int result(oreach_media_error_v1*, int, uint32_t, const std::string& detail = std::string());
bool bytes_valid(const oreach_media_bytes_v1&, uint64_t maximum);
struct Env {
    JavaVM* vm; JNIEnv* env = nullptr; bool attached = false;
    explicit Env(JavaVM*);
    ~Env();
    JNIEnv* operator->() const { return env; }
};
struct Methods {
    jclass bridge = nullptr, selector = nullptr;
    jmethodID ctor, options, capabilities, video_capabilities, video_setup, video_start, video_submit, video_stop, video_detach, video_cleanup;
    jmethodID audio_setup, audio_start, audio_submit, audio_stop, audio_cleanup, last_error, stream_observation;
};
extern JavaVM* java_vm;
extern Methods methods;
struct Owner {
    uint64_t id = 0;
    JavaVM* vm = nullptr;
    jobject bridge = nullptr;
    jobject surface = nullptr; // 借用 registry pin 中的 GlobalRef，不释放该引用。
    oreach_media_context_v1 context{};
    oreach_media_events_v1 events{};
    std::mutex video_mutex, audio_mutex;
    std::atomic<bool> video_stopped{true}, audio_stopped{true}, video_clean{true}, audio_clean{true};
    bool muted = false;
    std::atomic<bool> video_cancelled{false}, audio_cancelled{false};
    OpusMSDecoder* opus = nullptr;
    std::vector<opus_int16> pcm;
    uint32_t channels = 0, max_samples = 0;
    ~Owner();
};
extern std::mutex owners_mutex;
extern std::unordered_map<uint64_t, std::shared_ptr<Owner>> owners;
std::shared_ptr<Owner> lookup(uint64_t);
bool same_context(const Owner&, const oreach_media_context_v1&);
std::string exception(JNIEnv*);
std::string java_string(JNIEnv*, jstring);
int call_result(Owner&, Env&, int, bool, oreach_media_error_v1*);
void emit(Owner&, uint32_t, int, uint64_t, uint64_t, uint64_t, uint64_t, const std::string&);
int video_setup(void*, const oreach_media_video_format_v1*, oreach_media_error_v1*);
int video_start(void*, oreach_media_error_v1*);
int video_submit(void*, const oreach_media_video_frame_v1*, oreach_media_error_v1*);
void video_stop(void*);
int video_cleanup(void*, oreach_media_error_v1*);
int audio_setup(void*, const oreach_media_audio_format_v1*, oreach_media_error_v1*);
int audio_start(void*, oreach_media_error_v1*);
int audio_submit(void*, const oreach_media_audio_packet_v1*, oreach_media_error_v1*);
void audio_stop(void*);
int audio_cleanup(void*, oreach_media_error_v1*);
// 所有跨 ABI 调用均捕获异常；错误字符串不包含媒体或认证数据。
template<class F> int guarded(oreach_media_error_v1* e, uint32_t stage, F&& f) noexcept {
    try { return f(); } catch (const std::exception&) { return result(e, OREACH_MEDIA_INTERNAL, stage, "Android sink 内部分配或系统异常"); }
    catch (...) { return result(e, OREACH_MEDIA_INTERNAL, stage, "Android sink 未知异常"); }
}
}

// 平台私有选项，不修改公共 v1 ABI；必须在 setup 前调用。
extern "C" __attribute__((visibility("default"))) int32_t oreach_media_android_sinks_options_v1(
    uint64_t handle, uint32_t muted, const oreach_media_bytes_v1* codec, oreach_media_error_v1* error);

// v1 ABI 保留旧签名，仅作 H.264 查询；codec-aware 查询使用 v2。
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_video_capabilities_v1(
    uint64_t handle, uint32_t width, uint32_t height, uint32_t fps, uint32_t* capabilities, oreach_media_error_v1* error);
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_video_capabilities_v2(
    uint64_t handle, uint32_t width, uint32_t height, uint32_t fps, const oreach_media_bytes_v1* codec, uint32_t* capabilities, oreach_media_error_v1* error);

// 可选私有观察导出，沿用冻结的 v1 buffer/error，不修改公共 sink 头。
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_sinks_observation_v2(
    uint64_t owner, oreach_media_buffer_v1* output, oreach_media_error_v1* error);
