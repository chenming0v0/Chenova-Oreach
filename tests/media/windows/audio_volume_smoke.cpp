// SPDX-License-Identifier: GPL-3.0-only
#include "oreach_media_v1.h"
#include "windows_control.h"
#include <opus_multistream.h>
#include <windows.h>
#include <atomic>
#include <chrono>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace {
using Create = int32_t (OREACH_MEDIA_CALL *)(const oreach_media_platform_binding_v1 *, const oreach_media_context_v1 *,
    const oreach_media_events_v1 *, uint64_t *, oreach_media_video_sink_v1 *, oreach_media_audio_sink_v1 *, oreach_media_error_v1 *);
using Destroy = int32_t (OREACH_MEDIA_CALL *)(uint64_t, oreach_media_error_v1 *);
using Options = decltype(&oreach_windows_sinks_options_v1);
using SetVolume = decltype(&oreach_windows_sinks_set_volume_v1);

struct Evidence {
    std::atomic<uint64_t> played{0};
    std::atomic<uint64_t> failures{0};
};
void OREACH_MEDIA_CALL on_event(void *userdata, const oreach_media_event_v1 *event) {
    auto &evidence = *static_cast<Evidence *>(userdata);
    if (event->kind == OREACH_MEDIA_EVENT_AUDIO_PLAYED) evidence.played.store(event->value);
    if (event->kind == OREACH_MEDIA_EVENT_ERROR) ++evidence.failures;
}
void ensure(bool condition, const char *message) {
    if (!condition) throw std::runtime_error(message);
}
void check(int32_t result, const char *message) {
    if (result != OREACH_MEDIA_OK) throw std::runtime_error(std::string(message) + ": " + std::to_string(result));
}
HWND make_window() {
    static const wchar_t name[] = L"OreachVolumeCloudWindow";
    WNDCLASSW type{};
    type.lpfnWndProc = DefWindowProcW;
    type.hInstance = GetModuleHandleW(nullptr);
    type.lpszClassName = name;
    RegisterClassW(&type);
    HWND window = CreateWindowExW(0, name, name, WS_OVERLAPPEDWINDOW, 0, 0, 64, 64, nullptr, nullptr, type.hInstance, nullptr);
    ensure(window != nullptr, "cannot create test HWND");
    return window;
}
void submit_tone(oreach_media_audio_sink_v1 &sink, const oreach_media_context_v1 &context,
                 OpusMSEncoder *encoder, uint64_t &sequence, std::vector<float> &pcm, std::vector<uint8_t> &encoded) {
    constexpr int frames = 960;
    for (int i = 0; i < frames; ++i) {
        const float sample = float(std::sin(double(sequence * frames + i) * 2.0 * 3.141592653589793 * 440.0 / 48000.0) * 0.08);
        pcm[size_t(i) * 2] = pcm[size_t(i) * 2 + 1] = sample;
    }
    const int bytes = opus_multistream_encode_float(encoder, pcm.data(), frames, encoded.data(), int(encoded.size()));
    ensure(bytes > 0, "Opus fixture encoding failed");
    auto packet = oreach_media_audio_packet_v1{};
    packet.abi_version = OREACH_MEDIA_ABI_VERSION;
    packet.struct_size = sizeof(packet);
    packet.context = context;
    packet.bytes.abi_version = OREACH_MEDIA_ABI_VERSION;
    packet.bytes.struct_size = sizeof(packet.bytes);
    packet.bytes.data = encoded.data();
    packet.bytes.len = uint64_t(bytes);
    packet.sequence = ++sequence;
    packet.receive_monotonic_us = sequence * 20000;
    check(sink.submit(sink.userdata, &packet, nullptr), "audio submit failed");
}
void feed(oreach_media_audio_sink_v1 &sink, const oreach_media_context_v1 &context, OpusMSEncoder *encoder,
          uint64_t &sequence, std::vector<float> &pcm, std::vector<uint8_t> &encoded, int count, int delay_ms) {
    for (int i = 0; i < count; ++i) {
        submit_tone(sink, context, encoder, sequence, pcm, encoded);
        if (delay_ms) std::this_thread::sleep_for(std::chrono::milliseconds(delay_ms));
    }
}
void wait_played(Evidence &evidence, uint64_t minimum) {
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(4);
    while (evidence.played.load() < minimum && std::chrono::steady_clock::now() < deadline)
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
    ensure(evidence.played.load() >= minimum, "SDL did not resume consuming stereo PCM");
}
}

int wmain(int argc, wchar_t **argv) {
    HMODULE library = nullptr;
    HWND window = nullptr;
    uint64_t owner = 0;
    oreach_media_audio_sink_v1 audio{};
    OpusMSEncoder *encoder = nullptr;
    Evidence evidence;
    try {
        ensure(argc == 3, "usage: audio_volume_smoke <absolute oreach_windows_media.dll> <evidence.json>");
        library = LoadLibraryW(argv[1]);
        ensure(library != nullptr, "cannot load Windows media sink library");
        const auto create = reinterpret_cast<Create>(GetProcAddress(library, "oreach_media_windows_sinks_create_v1"));
        const auto destroy = reinterpret_cast<Destroy>(GetProcAddress(library, "oreach_media_windows_sinks_destroy_v1"));
        const auto options = reinterpret_cast<Options>(GetProcAddress(library, "oreach_windows_sinks_options_v1"));
        const auto set_volume = reinterpret_cast<SetVolume>(GetProcAddress(library, "oreach_windows_sinks_set_volume_v1"));
        ensure(create && destroy && options && set_volume, "volume-control exports are incomplete");
        window = make_window();
        auto context = oreach_media_context_v1{};
        context.abi_version = OREACH_MEDIA_ABI_VERSION;
        context.struct_size = sizeof(context);
        context.media_id = 731;
        context.wire_media_id = 901;
        context.generation = 4;
        auto binding = oreach_media_platform_binding_v1{};
        binding.abi_version = OREACH_MEDIA_ABI_VERSION;
        binding.struct_size = sizeof(binding);
        binding.kind = OREACH_MEDIA_PLATFORM_WINDOWS_HWND;
        binding.native_object = window;
        auto events = oreach_media_events_v1{};
        events.abi_version = OREACH_MEDIA_ABI_VERSION;
        events.struct_size = sizeof(events);
        events.userdata = &evidence;
        events.on_event = on_event;
        auto video = oreach_media_video_sink_v1{};
        video.abi_version = OREACH_MEDIA_ABI_VERSION;
        video.struct_size = sizeof(video);
        audio.abi_version = OREACH_MEDIA_ABI_VERSION;
        audio.struct_size = sizeof(audio);
        check(create(&binding, &context, &events, &owner, &video, &audio, nullptr), "sink creation failed");
        check(options(owner, 0, 0, 0, nullptr, nullptr, nullptr), "sink options failed");
        check(set_volume(context.media_id, context.generation, 75, nullptr), "initial volume failed");
        auto format = oreach_media_audio_format_v1{};
        format.abi_version = OREACH_MEDIA_ABI_VERSION;
        format.struct_size = sizeof(format);
        format.sample_rate = 48000;
        format.channels = 2;
        format.streams = 1;
        format.coupled_streams = 1;
        format.samples_per_frame = 960;
        format.channel_mask = 3;
        format.mapping[0] = 0;
        format.mapping[1] = 1;
        check(audio.setup(audio.userdata, &format, nullptr), "stereo audio setup failed");
        check(audio.start(audio.userdata, nullptr), "stereo audio start failed");
        int opus_error = OPUS_OK;
        encoder = opus_multistream_encoder_create(48000, 2, 1, 1, format.mapping, OPUS_APPLICATION_AUDIO, &opus_error);
        ensure(encoder && opus_error == OPUS_OK, "Opus stereo encoder unavailable");
        std::vector<float> pcm(1920);
        std::vector<uint8_t> encoded(4096);
        uint64_t sequence = 0;
        feed(audio, context, encoder, sequence, pcm, encoded, 35, 20);
        wait_played(evidence, 4800);
        const uint64_t audible_frames = evidence.played.load();
        check(set_volume(context.media_id, context.generation, 0, nullptr), "mute failed");
        const uint64_t muted_base = evidence.played.load();
        feed(audio, context, encoder, sequence, pcm, encoded, 60, 1);
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        ensure(evidence.played.load() == muted_base, "muted sink played queued or newly submitted PCM");
        const uint64_t muted_frames_after = evidence.played.load();
        check(set_volume(context.media_id, context.generation, 35, nullptr), "volume restore failed");
        feed(audio, context, encoder, sequence, pcm, encoded, 35, 20);
        wait_played(evidence, muted_base + 4800);
        const uint64_t resumed_frames = evidence.played.load();
        ensure(set_volume(context.media_id, context.generation + 1, 50, nullptr) == OREACH_MEDIA_STALE_HANDLE,
               "stale media generation was accepted");
        ensure(set_volume(context.media_id, context.generation, 101, nullptr) == OREACH_MEDIA_INVALID_INPUT,
               "out-of-range volume was accepted");
        audio.stop(audio.userdata);
        check(audio.cleanup(audio.userdata, nullptr), "audio cleanup failed");
        const auto stopped = evidence.played.load();
        std::this_thread::sleep_for(std::chrono::milliseconds(200));
        ensure(evidence.played.load() == stopped, "audio callback continued after cleanup");
        check(destroy(owner, nullptr), "sink destroy failed");
        owner = 0;
        opus_multistream_encoder_destroy(encoder);
        encoder = nullptr;
        std::ofstream evidence_file(std::filesystem::path(argv[2]), std::ios::binary);
        ensure(bool(evidence_file), "cannot write cloud evidence");
        evidence_file << "{\"audio_initial_frames\":" << audible_frames
                      << ",\"muted_frames_before\":" << muted_base
                      << ",\"muted_frames_after\":" << muted_frames_after
                      << ",\"resumed_frames\":" << resumed_frames
                      << ",\"stale_generation_rejected\":true,\"cleanup_joined\":true}\n";
        evidence_file.close();
        DestroyWindow(window);
        window = nullptr;
        FreeLibrary(library);
        library = nullptr;
        std::cout << "audio_volume_zero_flush=passed audio_resume=passed stale_generation=passed stop_cleanup=passed\n";
        return 0;
    } catch (const std::exception &error) {
        if (owner && audio.stop && audio.cleanup) {
            audio.stop(audio.userdata);
            audio.cleanup(audio.userdata, nullptr);
            if (library) {
                auto destroy = reinterpret_cast<Destroy>(GetProcAddress(library, "oreach_media_windows_sinks_destroy_v1"));
                if (destroy) destroy(owner, nullptr);
            }
        }
        if (encoder) opus_multistream_encoder_destroy(encoder);
        if (window) DestroyWindow(window);
        if (library) FreeLibrary(library);
        std::cerr << error.what() << '\n';
        return 1;
    }
}
