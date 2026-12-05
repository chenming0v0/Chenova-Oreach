// SPDX-License-Identifier: GPL-3.0-only
#include "audio_opus.h"
#include "moonlight_video.h"
#include <map>
#include <memory>
#include <filesystem>
#include <algorithm>
#include "capabilities.h"

namespace oreach::windows {
struct Owner {
    Counters counters;
    oreach_media_context_v1 context;
    Video video;
    Audio audio;
    Owner(HWND hwnd, Events e) : context(e.context), video(hwnd, e, counters), audio(e, counters) {}
};
static std::mutex owners_mutex;
static std::map<uint64_t, std::unique_ptr<Owner>> owners;
static uint64_t next_owner = 1;
static Owner& lookup(uint64_t handle) {
    auto it = owners.find(handle); require(it != owners.end(), -7, 15, "Unknown Windows sink owner"); return *it->second;
}
static int32_t OREACH_MEDIA_CALL video_setup(void* p, const oreach_media_video_format_v1* f, oreach_media_error_v1* e) {
    return boundary(e, [&]{ require(valid(f), -2, 10, "Invalid video format header"); static_cast<Owner*>(p)->video.setup(*f); });
}
static int32_t OREACH_MEDIA_CALL video_start(void* p, oreach_media_error_v1* e) { return boundary(e, [&]{ static_cast<Owner*>(p)->video.start(); }); }
static int32_t OREACH_MEDIA_CALL video_submit(void* p, const oreach_media_video_frame_v1* f, oreach_media_error_v1* e) {
    int value = 0; int rc = boundary(e, [&]{ require(valid(f), -2, 10, "Invalid frame header"); value = static_cast<Owner*>(p)->video.submit(*f); });
    return rc ? rc : result(e, value);
}
static void OREACH_MEDIA_CALL video_stop(void* p) { static_cast<Owner*>(p)->video.stop(); }
static int32_t OREACH_MEDIA_CALL video_cleanup(void* p, oreach_media_error_v1* e) { return boundary(e, [&]{ static_cast<Owner*>(p)->video.cleanup(); }); }
static int32_t OREACH_MEDIA_CALL audio_setup(void* p, const oreach_media_audio_format_v1* f, oreach_media_error_v1* e) {
    return boundary(e, [&]{ require(valid(f), -2, 12, "Invalid audio format header"); static_cast<Owner*>(p)->audio.setup(*f); });
}
static int32_t OREACH_MEDIA_CALL audio_start(void* p, oreach_media_error_v1* e) { return boundary(e, [&]{ static_cast<Owner*>(p)->audio.start(); }); }
static int32_t OREACH_MEDIA_CALL audio_submit(void* p, const oreach_media_audio_packet_v1* f, oreach_media_error_v1* e) {
    return boundary(e, [&]{ require(valid(f), -2, 12, "Invalid audio packet header"); static_cast<Owner*>(p)->audio.submit(*f); });
}
static void OREACH_MEDIA_CALL audio_stop(void* p) { static_cast<Owner*>(p)->audio.stop(); }
static int32_t OREACH_MEDIA_CALL audio_cleanup(void* p, oreach_media_error_v1* e) { return boundary(e, [&]{ static_cast<Owner*>(p)->audio.cleanup(); }); }
}
using namespace oreach::windows;
#define EXPORT extern "C" __declspec(dllexport) int32_t OREACH_MEDIA_CALL
EXPORT oreach_media_windows_sinks_create_v1(const oreach_media_platform_binding_v1* binding, const oreach_media_context_v1* context,
    const oreach_media_events_v1* events, uint64_t* handle, oreach_media_video_sink_v1* video, oreach_media_audio_sink_v1* audio, oreach_media_error_v1* error) {
    if (handle) *handle = 0;
    return boundary(error, [&] {
        require(handle && valid(video) && valid(audio) && valid(binding) && valid(context) && valid(events) && events->on_event, -2, 15, "Invalid sink creation header");
        require(binding->kind == OREACH_MEDIA_PLATFORM_WINDOWS_HWND && binding->reserved == 0 && binding->native_object && !binding->java_vm && !binding->java_global_ref, -2, 15, "Invalid Windows platform binding");
        DWORD pid = 0; HWND hwnd = static_cast<HWND>(binding->native_object);
        require(IsWindow(hwnd) && GetWindowThreadProcessId(hwnd, &pid) && pid == GetCurrentProcessId(), -7, 15, "Surface must be a live HWND in this process");
        require(context->media_id && context->wire_media_id && context->generation, -2, 15, "Invalid media context");
        std::lock_guard lock(owners_mutex); require(owners.empty(), -4, 15, "Windows media sink already active");
        auto owner = std::make_unique<Owner>(hwnd, Events{*context, *events});
        auto v = header<oreach_media_video_sink_v1>(); v.userdata = owner.get();
        v.setup = video_setup; v.start = video_start; v.submit = video_submit; v.stop = video_stop; v.cleanup = video_cleanup;
        auto a = header<oreach_media_audio_sink_v1>(); a.userdata = owner.get();
        a.setup = audio_setup; a.start = audio_start; a.submit = audio_submit; a.stop = audio_stop; a.cleanup = audio_cleanup;
        a.capabilities = OREACH_MEDIA_AUDIO_CAP_ARBITRARY_DURATION;
        uint64_t id = next_owner++; owners.emplace(id, std::move(owner)); *handle = id; *video = v; *audio = a;
    });
}
EXPORT oreach_media_windows_sinks_destroy_v1(uint64_t handle, oreach_media_error_v1* error) {
    return boundary(error, [&] { std::lock_guard lock(owners_mutex); auto& o = lookup(handle);
        require(o.video.clean() && o.audio.clean(), -4, 14, "Client stop and sink cleanup required before destroy"); owners.erase(handle); });
}
EXPORT oreach_windows_sinks_options_v1(uint64_t handle, uint32_t hardware, uint32_t muted, uint32_t native_input,
    oreach_windows_input_v1 input, void* userdata, oreach_media_error_v1* error) {
    return boundary(error, [&] { require(hardware <= 1 && muted <= 1 && native_input <= 1 && (!native_input || input), -2, 1, "Invalid Windows sink options");
        std::lock_guard lock(owners_mutex); auto& o = lookup(handle);
        require(o.video.clean() && o.audio.clean(), -8, 1, "Sink options require idle owner");
        o.video.options(hardware, native_input, input, userdata); o.audio.muted(muted);
    });
}
EXPORT oreach_windows_sinks_set_volume_v1(uint64_t media_id, uint64_t generation, uint32_t percent, oreach_media_error_v1* error) {
    return boundary(error, [&] {
        require(media_id && generation && percent <= 100, -2, 12, "Invalid Windows audio volume request");
        std::lock_guard lock(owners_mutex);
        auto it = std::find_if(owners.begin(), owners.end(), [&](const auto& entry) {
            return entry.second->context.media_id == media_id && entry.second->context.generation == generation;
        });
        require(it != owners.end(), -7, 12, "Windows audio target is stale");
        it->second->audio.volume(percent);
    });
}
EXPORT oreach_windows_sinks_readback_v1(uint64_t handle, const oreach_media_bytes_v1* path, oreach_media_error_v1* error) {
    return boundary(error, [&] { require(path && valid_bytes(*path, 32768) && path->len, -2, 11, "Invalid readback path");
        std::string utf8(reinterpret_cast<const char*>(path->data), size_t(path->len));
        require(utf8.find('\0') == std::string::npos, -2, 11, "Readback path contains NUL");
        require(MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, utf8.data(), int(utf8.size()), nullptr, 0) > 0, -2, 11, "Readback path must be UTF8");
        auto p = std::filesystem::u8path(utf8); require(p.is_absolute(), -2, 11, "Readback path must be absolute");
        std::lock_guard lock(owners_mutex); lookup(handle).video.readback(p.wstring());
    });
}

EXPORT oreach_windows_sinks_observation_v2(uint64_t owner, oreach_media_buffer_v1* output_json, oreach_media_error_v1* error) {
    return boundary(error, [&] {
        StreamObservationSnapshot snapshot;
        oreach_media_context_v1 context{};
        {
            std::lock_guard lock(owners_mutex);
            auto& o = lookup(owner); context = o.context; snapshot = o.video.observation();
        }
        output(output_json, observation_json(owner, context, snapshot));
    });
}

EXPORT oreach_media_windows_sinks_capabilities_v1(oreach_media_buffer_v1* output_json, oreach_media_error_v1* error) {
    return boundary(error, [&] {
        std::lock_guard lock(owners_mutex);
        output(output_json, capabilities(!owners.empty()));
    });
}

EXPORT oreach_windows_sinks_capabilities_for_size_v1(uint32_t width, uint32_t height, oreach_media_buffer_v1* output_json, oreach_media_error_v1* error) {
    return boundary(error, [&] {
        require(width && width <= 8192 && height && height <= 8192, -2, 1, "Invalid display size");
        std::lock_guard lock(owners_mutex);
        output(output_json, capabilities(!owners.empty(), int(width), int(height)));
    });
}
