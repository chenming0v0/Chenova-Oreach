// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <array>
#include <cstdint>
#include <string>

namespace oreach::windows {
// 此版本只证明固定样本和资源初始化；不能投影任何高帧率配置接受结果。
inline constexpr char decoder_probe_implementation[] = "moonlight-ffmpeg-h264-auto-sample-v1";
struct DecoderMode { int width, height, fps; };
inline constexpr std::array<DecoderMode, 5> decoder_probe_modes{{
    {1280, 720, 30}, {1280, 720, 60}, {1280, 720, 90}, {1280, 720, 120}, {1280, 720, 144},
}};
struct DecoderModeProbe {
    DecoderMode mode{};
    bool initialized = false;
    bool hardware = false;
    std::string backend;
    std::string reason = "not_probed";
};
struct DecoderProbe {
    std::array<DecoderModeProbe, decoder_probe_modes.size()> modes{};
    bool audio = false;
    std::string reason = "not_probed";
    bool available() const { return reason.empty() && modes.front().initialized; }
};
// 调用者持有 sink owners_mutex；仅在无 owner 时创建独占 SDL 资源。
DecoderProbe probe_decoder_modes();
// 不初始化 SDL/解码器；空值表示当前输出身份不可确认。
std::wstring decoder_probe_environment();
std::string decoder_probe_diagnostic(const DecoderProbe& probe, uint64_t probe_id);
}
