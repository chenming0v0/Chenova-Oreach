// SPDX-License-Identifier: GPL-3.0-only
#include "mode_probe.h"
#include "moonlight_bridge.h"
#include "windows_control.h"
#include "test_window.h"
#include <SDL.h>
#include <cstdlib>
#include <future>
#include <iostream>
#include <mutex>
extern "C" {
#include <libavutil/log.h>
}
using namespace oreach::windows;
namespace {
std::mutex log_mutex;
unsigned generations = 0;
std::atomic<unsigned> errors{0};
void check(bool value, const char* detail) { require(value, -25, 1, detail); }
void SDLCALL log(void*, int, SDL_LogPriority, const char* text) {
    std::lock_guard lock(log_mutex);
    if (std::string_view(text).find("OREACH_DECODER_MODE_PROBE ") != std::string_view::npos) ++generations;
    std::cout << text << '\n';
}
unsigned probe_count() { std::lock_guard lock(log_mutex); return generations; }
void OREACH_MEDIA_CALL event(void*, const oreach_media_event_v1* value) {
    if (value->kind == OREACH_MEDIA_EVENT_ERROR) ++errors;
}
Events events() {
    auto table = header<oreach_media_events_v1>(); table.on_event = event;
    auto context = header<oreach_media_context_v1>();
    context.media_id = context.wire_media_id = context.generation = 1;
    return {context, table};
}
std::string query() {
    auto buffer = header<oreach_media_buffer_v1>();
    check(oreach_media_windows_sinks_capabilities_v1(&buffer, nullptr) == -1 && buffer.written, "Capability size query failed");
    std::string value(size_t(buffer.written), '\0');
    buffer.data = reinterpret_cast<uint8_t*>(value.data()); buffer.capacity = value.size();
    check(oreach_media_windows_sinks_capabilities_v1(&buffer, nullptr) == 0, "Capability read failed");
    value.resize(size_t(buffer.written));
    return value;
}
void clean() {
    check(!MoonlightBridge::active(), "Probe left a bridge registered");
    check(!SDL_WasInit(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO), "Probe leaked SDL subsystems");
}
class Hint {
    const char* key_;
    bool had_;
    std::string value_;
public:
    Hint(const char* key, const char* value) : key_(key), had_(SDL_GetHint(key) != nullptr),
        value_(had_ ? SDL_GetHint(key) : "") { SDL_SetHintWithPriority(key, value, SDL_HINT_OVERRIDE); }
    ~Hint() {
        if (had_) SDL_SetHintWithPriority(key_, value_.c_str(), SDL_HINT_OVERRIDE);
        else SDL_ResetHint(key_);
    }
};
class Sink {
    uint64_t owner_ = 0;
    oreach_media_video_sink_v1 video_ = header<oreach_media_video_sink_v1>();
    oreach_media_audio_sink_v1 audio_ = header<oreach_media_audio_sink_v1>();
public:
    explicit Sink(HWND hwnd) {
        auto binding = header<oreach_media_platform_binding_v1>();
        binding.kind = OREACH_MEDIA_PLATFORM_WINDOWS_HWND; binding.native_object = hwnd;
        const auto e = events();
        check(oreach_media_windows_sinks_create_v1(&binding, &e.context, &e.table, &owner_, &video_, &audio_, nullptr) == 0,
              "Owner creation failed");
    }
    void start() {
        check(oreach_windows_sinks_options_v1(owner_, 1, 1, 0, nullptr, nullptr, nullptr) == 0, "AUTO options failed");
        auto format = header<oreach_media_video_format_v1>();
        format.codec = OREACH_MEDIA_CODEC_H264; format.width = 1280; format.height = 720;
        format.fps = 30; format.bit_depth = 8; format.colorspace = 1;
        check(video_.setup(video_.userdata, &format, nullptr) == 0, "Active decoder initialization failed");
        check(video_.start(video_.userdata, nullptr) == 0, "Active decoder start failed");
    }
    ~Sink() {
        video_.stop(video_.userdata); audio_.stop(audio_.userdata);
        if (video_.cleanup(video_.userdata, nullptr) || audio_.cleanup(audio_.userdata, nullptr) ||
            oreach_media_windows_sinks_destroy_v1(owner_, nullptr)) ++errors;
    }
};
void bridge_lifecycle() {
    Counters counters;
    {
        MoonlightBridge bridge(events(), counters);
        check(!bridge.waitForIdlePull(std::chrono::milliseconds(5)), "Idle observer invented a decoder thread");
        auto wait = [&] {
            VIDEO_FRAME_HANDLE handle{}; PDECODE_UNIT unit = nullptr;
            return bridge.take(&handle, &unit, true);
        };
        auto first = std::async(std::launch::async, wait);
        bool blocked = bridge.waitForIdlePull(std::chrono::milliseconds(1000));
        bridge.wake();
        bool woke = !first.get();
        check(blocked && woke, "Bridge wake did not release blocked pull");
        auto second = std::async(std::launch::async, wait);
        blocked = bridge.waitForIdlePull(std::chrono::milliseconds(1000));
        const auto rejected = probe_decoder_modes();
        bridge.stop();
        woke = !second.get();
        bridge.resetDecoder();
        check(blocked && woke, "Bridge stop did not release blocked pull");
        check(rejected.reason == "moonlight_bridge_in_use" && !rejected.available(), "Probe touched an existing bridge");
        check(MoonlightBridge::active() == &bridge, "Probe replaced an existing bridge");
        check(!counters.received && !counters.decoded && !counters.presented, "Idle probe fabricated frames");
    }
    clean();
}
void renderer_failure() {
    // dummy能创建SDL窗口但没有Win32 WM信息，使上游真实renderer初始化拒绝。
    Hint driver(SDL_HINT_VIDEODRIVER, "dummy");
    const auto failed = probe_decoder_modes();
    check(!failed.available() && failed.reason == "decoder_or_renderer_initialization_failed",
          "Renderer failure scenario did not reach the real decoder initialization");
    for (const auto& row : failed.modes) {
        check(!row.initialized && !row.pull_ready && !row.configured() && row.cleanup_completed,
              "Failed renderer retained a decoder or bridge");
    }
    clean();
}
void projection_cases() {
    for (unsigned mask = 0; mask < 32; ++mask) {
        DecoderProbe probe; probe.reason.clear();
        int expected = 0; bool continuous = true;
        for (size_t i = 0; i < probe.modes.size(); ++i) {
            auto& row = probe.modes[i]; row.mode = decoder_probe_modes[i];
            row.initialized = (mask & (1u << i)) != 0;
            row.pull_ready = row.initialized; row.cleanup_completed = true;
            row.reason = row.initialized ? "" : "decoder_or_renderer_initialization_failed";
            continuous = continuous && row.initialized;
            if (continuous) expected = row.mode.fps;
        }
        check(probe.max_fps() == expected, "Envelope crossed a missing candidate");
        if (expected) {
            probe.modes[0].cleanup_completed = false;
            check(!probe.available(), "Unjoined candidate was published");
            probe.modes[0].cleanup_completed = true; probe.reason = "desktop_output_changed_during_probe";
            check(!probe.available(), "Changed output reused successful modes");
        }
    }
}
void capabilities_lifecycle() {
    Hint renderer_hint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE, "0");
    av_log_set_level(AV_LOG_ERROR);
    const auto initial = query();
    check(initial.find("\"available\":true") != std::string::npos, "Default AUTO configuration unavailable");
    check(probe_count() == 1 && query() == initial && probe_count() == 1, "Size/read or idle cache repeated probe");
    clean();
    check(av_log_get_level() == AV_LOG_ERROR && std::string(SDL_GetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE)) == "0",
          "Probe changed global renderer/log state");
    TestWindow window;
    {
        Sink sink(window.get()); sink.start();
        auto bridge = MoonlightBridge::active();
        check(bridge && bridge->waitForIdlePull(std::chrono::milliseconds(1000)), "Formal decoder not blocked on its bridge");
        RECT before{}, after{}; GetWindowRect(window.get(), &before);
        auto flags = SDL_WasInit(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO);
        const auto count = probe_count();
        const auto log_level = av_log_get_level();
        const std::string hint = SDL_GetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE);
        for (int i = 0; i < 4; ++i) check(query() == initial, "Active capability snapshot changed");
        GetWindowRect(window.get(), &after);
        check(probe_count() == count && MoonlightBridge::active() == bridge, "Active query started a probe");
        check(flags == SDL_WasInit(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO), "Active query changed SDL ownership");
        check(EqualRect(&before, &after) && IsWindow(window.get()), "Active query changed shell window");
        check(log_level == av_log_get_level() && hint == SDL_GetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE),
              "Active query changed global decoder settings");
    }
    clean();
    {
        Hint failure(SDL_HINT_VIDEODRIVER, "oreach-invalid-probe-driver");
        const auto failed = query();
        check(failed.find("sdl_video_initialization_failed") != std::string::npos &&
              failed.find("\"codecs\":[]") != std::string::npos, "Initialization failure kept stale capability");
        clean();
        // 直接重复同一真实失败路径，确认清理后不会被遗留 EVENTS 拒绝为资源占用。
        const auto repeated = probe_decoder_modes();
        check(!repeated.available() && repeated.reason == "sdl_video_initialization_failed",
              "Repeated initialization failure retained SDL ownership");
        clean();
    }
    // 用真实短期owner触发下一次idle刷新，不依赖等待TTL或测试专用缓存修改器。
    { Sink owner(window.get()); query(); }
    const auto recovered = query();
    check(recovered.find("\"available\":true") != std::string::npos && probe_count() == 3, "Probe failed to recover after cleanup");
    check(IsWindow(window.get()), "Probe destroyed shell HWND");
    clean();
    check(!errors, "Unexpected event or cleanup failure");
}
}
int wmain() {
    try {
        wchar_t host[64]{}; DWORD size = 64; GetComputerNameW(host, &size);
        check(_wcsicmp(host, L"hei1491") != 0 && std::getenv("GITHUB_ACTIONS") &&
              std::string(std::getenv("GITHUB_ACTIONS")) == "true", "Cloud-only validation");
        // 超时终止前逐条落盘，保留初始化、失败及最后一次真实清理诊断。
        std::cout << std::unitbuf;
        std::cerr << std::unitbuf;
        SDL_LogSetOutputFunction(log, nullptr);
        bridge_lifecycle(); renderer_failure(); projection_cases(); capabilities_lifecycle();
        std::cout << "OREACH_MODE_PROBE_LIFECYCLE {\"version\":1,\"bridge_wait_wake_stop\":true,"
            "\"projection_cases\":32,\"active_isolation\":true,\"initialization_failure_recovered\":true,"
            "\"decoder_failure_released\":true,\"resources_released\":true,\"throughput_measured\":false}\n";
        return 0;
    } catch (const std::exception& e) { std::cerr << e.what() << '\n'; return 1; }
}
