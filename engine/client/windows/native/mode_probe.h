// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <array>
#include <cstdint>
#include <string>

namespace oreach::windows {
// 新版本证明正式 decoder/renderer/Pacer 接受目标配置；持续吞吐仍需真实流验收。
inline constexpr char decoder_probe_implementation[] = "moonlight-ffmpeg-h264-auto-config-v2";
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
    std::array<DecoderModeProbe, decoder_probe_modes.size()> modes{};
    bool audio = false;
    std::string reason = "not_probed";
    int max_fps() const;
    bool hardware() const;
    bool available() const { return max_fps() != 0; }
};
// 调用者持有 sink owners_mutex；仅在无 owner 时创建独占 SDL 资源。
DecoderProbe probe_decoder_modes(int width = 1280, int height = 720);
// 不初始化 SDL/解码器；空值表示当前输出身份不可确认。
std::wstring decoder_probe_environment();
std::string decoder_probe_diagnostic(const DecoderProbe& probe, uint64_t probe_id);
}
