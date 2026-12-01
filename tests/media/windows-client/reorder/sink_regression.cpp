// SPDX-License-Identifier: GPL-3.0-only
#include "fixture.h"
#include "event_log.h"
#include "windows_control.h"
#include "test_window.h"
#include <windows.h>
#include <chrono>
#include <fstream>
#include <thread>

namespace reorder {
using namespace oreach::windows;
static void success(int result) { ensure(result == 0, "Low-delay sink ABI operation failed"); }
struct Sink {
    uint64_t owner = 0;
    oreach_media_video_sink_v1 video = header<oreach_media_video_sink_v1>();
    oreach_media_audio_sink_v1 audio = header<oreach_media_audio_sink_v1>();
    ~Sink() {
        if (owner) {
            video.stop(video.userdata); audio.stop(audio.userdata);
            video.cleanup(video.userdata, nullptr); audio.cleanup(audio.userdata, nullptr);
            oreach_media_windows_sinks_destroy_v1(owner, nullptr);
        }
    }
};
void run_sink(const Fixture& fixture, const std::filesystem::path& output, bool hidden) {
    ensure(!fixture.reordered, "Moonlight full sink requires the low-delay stream contract");
    const std::string name = hidden ? "hidden" : "present";
    EventLog events(output / (name + "-events.jsonl"));
    TestWindow window;
    Sink sink;
    auto context = header<oreach_media_context_v1>();
    context.media_id = hidden ? 2983 : 2982; context.wire_media_id = context.media_id; context.generation = 1;
    auto binding = header<oreach_media_platform_binding_v1>();
    binding.kind = OREACH_MEDIA_PLATFORM_WINDOWS_HWND; binding.native_object = window.get();
    auto table = events.table();
    success(oreach_media_windows_sinks_create_v1(&binding, &context, &table, &sink.owner, &sink.video, &sink.audio, nullptr));
    success(oreach_windows_sinks_options_v1(sink.owner, 0, 1, 0, nullptr, nullptr, nullptr));
    auto format = header<oreach_media_video_format_v1>();
    format.codec = OREACH_MEDIA_CODEC_H264; format.width = Width; format.height = Height;
    format.fps = Fps; format.bit_depth = 8; format.colorspace = 1;
    success(sink.video.setup(sink.video.userdata, &format, nullptr));
    success(sink.video.start(sink.video.userdata, nullptr));
    if (hidden) ShowWindow(window.get(), SW_HIDE);
    ensure(bool(IsWindowVisible(window.get())) != hidden, "Window visibility did not match the scenario");
    const size_t submitted = hidden ? 12 : fixture.units.size();
    auto start = clock_us();
    for (size_t i = 0; i < submitted; ++i) {
        auto deadline = start + i * 1000000 / Fps;
        while (clock_us() < deadline) std::this_thread::sleep_for(std::chrono::milliseconds(1));
        auto frame = fixture.frame(i, context);
        success(sink.video.submit(sink.video.userdata, &frame, nullptr));
    }
    // 无 B 帧码流不需要 EOS；等待全部输出，隐藏窗口仍须解码并准确回收。
    auto deadline = clock_us() + 3000000;
    while (events.count(OREACH_MEDIA_EVENT_FRAME_DECODED) < submitted && clock_us() < deadline)
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    size_t before_idle = events.count(OREACH_MEDIA_EVENT_FRAME_PRESENTED);
    for (int i = 0; i < 5; ++i) {
        RedrawWindow(window.get(), nullptr, nullptr, RDW_INVALIDATE | RDW_UPDATENOW);
        std::this_thread::sleep_for(std::chrono::milliseconds(30));
    }
    ensure(events.count(OREACH_MEDIA_EVENT_FRAME_PRESENTED) == before_idle, "Idle window redraw duplicated presentation");
    auto stopping = clock_us();
    sink.video.stop(sink.video.userdata); sink.audio.stop(sink.audio.userdata);
    success(sink.video.cleanup(sink.video.userdata, nullptr));
    success(sink.audio.cleanup(sink.audio.userdata, nullptr));
    uint64_t destroyed = sink.owner;
    success(oreach_media_windows_sinks_destroy_v1(sink.owner, nullptr)); sink.owner = 0;
    auto cleanup_us = clock_us() - stopping;
    ensure(cleanup_us < 10000000, "Stop/cleanup exceeded ten seconds");
    ensure(IsWindow(window.get()) != FALSE, "Sink destroyed caller HWND");
    ensure(oreach_media_windows_sinks_destroy_v1(destroyed, nullptr) == OREACH_MEDIA_STALE_HANDLE,
           "Destroyed sink owner remained accessible");
    auto after_destroy = events.snapshot().size();
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    ensure(events.snapshot().size() == after_destroy, "Callback arrived after destroy");
    events.validate(fixture, submitted, hidden);
    std::ofstream summary(output / (name + ".json"));
    summary << "{\"kind\":\"windows_low_delay_sink\",\"submitted\":" << submitted
            << ",\"decoded\":" << events.count(OREACH_MEDIA_EVENT_FRAME_DECODED)
            << ",\"presented\":" << events.count(OREACH_MEDIA_EVENT_FRAME_PRESENTED)
            << ",\"idle_presented\":" << before_idle << ",\"cleanup_us\":" << cleanup_us
            << ",\"events_after_destroy\":" << after_destroy
            << ",\"hidden\":" << (hidden ? "true" : "false")
            << ",\"hwnd_preserved\":true,\"stale_handle_rejected\":true,\"cleanup_completed\":true}\n";
    ensure(bool(summary), "Cannot write sink evidence");
}
}
