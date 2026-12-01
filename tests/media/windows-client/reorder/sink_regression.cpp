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

// 一次注册贯穿三个窗口阶段；恢复输入可重用真实 IDR 字节，但每次提交的身份必须全新。
void run_restore(const Fixture& fixture, const std::filesystem::path& output) {
    ensure(!fixture.reordered && fixture.units.size() == FrameCount && fixture.units.front().key,
           "Restore requires the existing low-delay fixture and its real IDR");
    EventLog events(output / "restore-events.jsonl");
    TestWindow window;
    Sink sink;
    auto context = header<oreach_media_context_v1>();
    context.media_id = 371; context.wire_media_id = 371; context.generation = 1;
    auto binding = header<oreach_media_platform_binding_v1>();
    binding.kind = OREACH_MEDIA_PLATFORM_WINDOWS_HWND; binding.native_object = window.get();
    auto table = events.table();
    success(oreach_media_windows_sinks_create_v1(&binding, &context, &table, &sink.owner, &sink.video, &sink.audio, nullptr));
    const auto owner = sink.owner;
    const auto hwnd = window.get();
    const auto userdata = sink.video.userdata;
    bool released = false;
    auto record = [&](const std::string& fields) {
        ensure(sink.owner == (released ? 0 : owner) && sink.video.userdata == userdata && window.get() == hwnd &&
               binding.native_object == hwnd && IsWindow(hwnd), "Restore changed sink or caller HWND");
        return events.record(fields + ",\"owner\":" + std::to_string(owner) +
            ",\"video_userdata\":" + std::to_string(reinterpret_cast<uintptr_t>(sink.video.userdata)) +
            ",\"hwnd\":" + std::to_string(reinterpret_cast<uintptr_t>(window.get())) +
            ",\"media_id\":" + std::to_string(context.media_id) +
            ",\"wire_media_id\":" + std::to_string(context.wire_media_id) +
            ",\"generation\":" + std::to_string(context.generation) +
            ",\"visible\":" + (IsWindowVisible(hwnd) ? "true" : "false"));
    };
    auto phase = [&](const char* name, bool visible) {
        ensure(bool(IsWindowVisible(hwnd)) == visible, "Restore phase window visibility mismatch");
        return record("\"record\":\"phase\",\"phase\":" + quote(name));
    };
    success(oreach_windows_sinks_options_v1(owner, 0, 1, 0, nullptr, nullptr, nullptr));
    auto format = header<oreach_media_video_format_v1>();
    format.codec = OREACH_MEDIA_CODEC_H264; format.width = Width; format.height = Height;
    format.fps = Fps; format.bit_depth = 8; format.colorspace = 1;
    success(sink.video.setup(userdata, &format, nullptr));
    success(sink.video.start(userdata, nullptr));
    size_t source = 0, handled_requests = 0, need_idr_returns = 0, accepted = 0;
    bool need_idr = false;
    std::vector<uint64_t> submitted_at;
    auto send = [&](const char* name, size_t begin, size_t end, bool recovering) {
        auto start = clock_us();
        for (size_t i = begin; i < end; ++i) {
            while (clock_us() < start + (i - begin) * 1000000 / Fps)
                std::this_thread::sleep_for(std::chrono::milliseconds(1));
            auto requests = events.count(OREACH_MEDIA_EVENT_IDR_REQUESTED);
            if (recovering && (requests > handled_requests || need_idr)) source = 0;
            ensure(recovering || (!requests && !need_idr), "IDR requested before restore");
            handled_requests = requests;
            auto frame = fixture.frame(source, context);
            // 只改传输身份和时间；flags、字节指针和长度始终来自原 AU。
            frame.frame_index = IndexBase + i; frame.pts_us = PtsBase + i * 1000000 / Fps;
            const auto& unit = fixture.units.at(source);
            auto point = record("\"record\":\"submit\",\"phase\":" + quote(name) +
                ",\"sequence\":" + std::to_string(i) + ",\"source_au\":" + std::to_string(source) +
                ",\"frame_index\":" + std::to_string(frame.frame_index) + ",\"pts_us\":" + std::to_string(frame.pts_us) +
                ",\"offset\":" + std::to_string(unit.offset) + ",\"size\":" + std::to_string(frame.bytes.len) +
                ",\"flags\":" + std::to_string(frame.flags) + ",\"idr_requests\":" + std::to_string(requests));
            submitted_at.push_back(point.at);
            int result = sink.video.submit(userdata, &frame, nullptr);
            record("\"record\":\"submit_result\",\"sequence\":" + std::to_string(i) +
                   ",\"result\":" + std::to_string(result));
            ensure(result == 0 || (recovering && result == OREACH_MEDIA_NEED_IDR), "Restore submit failed");
            need_idr = result == OREACH_MEDIA_NEED_IDR;
            need_idr_returns += need_idr;
            accepted += result == 0;
            ++source;
        }
    };
    auto drain = [&](size_t count, bool complete) {
        auto deadline = clock_us() + 3000000;
        while (events.count(OREACH_MEDIA_EVENT_FRAME_DECODED) < count && clock_us() < deadline)
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        if (complete) ensure(events.count(OREACH_MEDIA_EVENT_FRAME_DECODED) == count, "Phase did not fully decode");
        std::this_thread::sleep_for(std::chrono::milliseconds(500));
    };
    phase("visible", true);
    send("visible", 0, 12, false); drain(12, true);
    ensure(events.count(OREACH_MEDIA_EVENT_FRAME_PRESENTED) > 0, "Initial visible phase did not present");
    auto hiding = phase("hide_requested", true);
    ShowWindow(hwnd, SW_HIDE);
    auto hidden = phase("hidden", false);
    send("hidden", 12, 24, false); drain(24, true);
    auto drained = phase("hidden_drained", false);
    ensure(hiding.presented == hidden.presented && hidden.presented == drained.presented,
           "Hidden window reported a new Present");
    phase("show_requested", false);
    ShowWindow(hwnd, SW_SHOW);
    auto restored = phase("restored", true);
    send("restored", 24, 48, true); drain(accepted, false);
    auto idle = phase("idle_begin", true);
    for (int i = 0; i < 5; ++i) {
        RedrawWindow(hwnd, nullptr, nullptr, RDW_INVALIDATE | RDW_UPDATENOW);
        std::this_thread::sleep_for(std::chrono::milliseconds(30));
    }
    auto idle_end = phase("idle_end", true);
    ensure(idle.presented == idle_end.presented, "Restore idle redraw duplicated presentation");
    Event first{};
    for (const auto& event : events.snapshot()) {
        ensure(event.kind != OREACH_MEDIA_EVENT_ERROR, "Restore produced a decoder/renderer error");
        if (!first.index && event.kind == OREACH_MEDIA_EVENT_FRAME_PRESENTED &&
            event.index >= IndexBase + 24 && event.index < IndexBase + FrameCount &&
            event.monotonic_us >= restored.at && event.monotonic_us >= submitted_at.at(size_t(event.index - IndexBase)))
            first = event;
    }
    ensure(first.index && idle.presented >= 12, "No new submitted frame actually presented after restore");
    auto stopping = phase("stop", true);
    sink.video.stop(userdata); sink.audio.stop(sink.audio.userdata);
    success(sink.video.cleanup(userdata, nullptr));
    success(sink.audio.cleanup(sink.audio.userdata, nullptr));
    phase("cleaned", true);
    success(oreach_media_windows_sinks_destroy_v1(owner, nullptr));
    // 销毁后只记录原注册身份；先解除自动清理，避免失败断言再次使用已释放的 userdata。
    sink.owner = 0; released = true;
    auto destroyed = phase("destroyed", true);
    ensure(destroyed.at - stopping.at < 10000000, "Restore stop/cleanup exceeded ten seconds");
    ensure(oreach_media_windows_sinks_destroy_v1(owner, nullptr) == OREACH_MEDIA_STALE_HANDLE,
           "Restored sink stale handle remained accessible");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    auto quiet = phase("quiet", true);
    ensure(quiet.count == destroyed.count, "Callback arrived after restored sink destroy");
    std::ofstream summary(output / "restore.json");
    summary << "{\"kind\":\"windows_same_sink_hidden_restore\",\"submitted\":" << submitted_at.size()
            << ",\"decoded\":" << quiet.decoded << ",\"presented\":" << quiet.presented
            << ",\"idle_presented\":" << idle.presented << ",\"cleanup_us\":" << destroyed.at - stopping.at
            << ",\"events_after_destroy\":" << destroyed.count
            << ",\"idr_requests\":" << events.count(OREACH_MEDIA_EVENT_IDR_REQUESTED)
            << ",\"need_idr_returns\":" << need_idr_returns
            << ",\"first_restored_frame_index\":" << first.index << ",\"first_restored_pts_us\":" << first.pts
            << ",\"first_restored_monotonic_us\":" << first.monotonic_us
            << ",\"restore_latency_us\":" << first.monotonic_us - restored.at
            << ",\"hwnd_preserved\":true,\"stale_handle_rejected\":true,\"cleanup_completed\":true}\n";
    ensure(bool(summary), "Cannot write restore summary");
}
}
