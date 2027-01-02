// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <array>
#include <cstdint>
#include <string>

namespace oreach::windows {
// A codec sample is decoded before accepting the requested renderer/Pacer configuration.
// This is a configuration probe, not a sustained decoding-throughput measurement.
inline constexpr char decoder_probe_implementation[] = "moonlight-ffmpeg-h264-auto-config-v2";
inline constexpr char decoder_hardware_probe_implementation[] = "moonlight-ffmpeg-hardware-exact-config-v1";
enum class DecoderCodec { H264, Hevc, Av1 };
inline constexpr std::array<DecoderCodec, 3> decoder_probe_codecs{{DecoderCodec::H264, DecoderCodec::Hevc, DecoderCodec::Av1}};
inline const char* decoder_codec_name(DecoderCodec codec) {
    switch (codec) {
    case DecoderCodec::H264: return "h264";
    case DecoderCodec::Hevc: return "hevc";
    case DecoderCodec::Av1: return "av1";
    }
    return "unknown";
}
struct DecoderMode { int width, height, fps; };
inline constexpr std::array<DecoderMode, 5> decoder_probe_modes{{
    {1280, 720, 30}, {1280, 720, 60}, {1280, 720, 90}, {1280, 720, 120}, {1280, 720, 144},
}};
struct DecoderModeProbe {
    DecoderMode mode{};
    bool initialized = false;
    bool pull_ready = false;
    bool cleanup_completed = false;
    bool hardware = false;
    std::string backend;
    std::string reason = "not_probed";
    bool configured() const { return initialized && pull_ready && cleanup_completed && reason.empty(); }
};
struct DecoderProbe {
    DecoderCodec codec = DecoderCodec::H264;
    std::array<DecoderModeProbe, decoder_probe_modes.size()> modes{};
    bool audio = false;
    std::string reason = "not_probed";
    int max_fps() const;
    bool hardware() const;
    bool available() const;
};
// Caller holds sink owners_mutex. SDL is exclusively owned while no sink is active.
DecoderProbe probe_decoder_modes(int width = 1280, int height = 720, DecoderCodec codec = DecoderCodec::H264);
// No SDL/decoder initialization; empty means the output identity cannot be confirmed.
std::wstring decoder_probe_environment();
std::string decoder_probe_diagnostic(const DecoderProbe& probe, uint64_t probe_id);
}
