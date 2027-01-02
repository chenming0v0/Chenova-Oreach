// SPDX-License-Identifier: GPL-3.0-only
#include "mode_probe.h"
#include "common.h"
#include "mode_probe_session.h"
#include "moonlight_bridge.h"
#include <SDL.h>
#include <windows.h>
#include <memory>
#include <opus_multistream.h>
extern "C" {
#include <libavutil/log.h>
}

namespace oreach::windows {
namespace {
class SdlSubsystem {
    Uint32 flags_;
    bool had_events_;
    bool initialized_;
public:
    explicit SdlSubsystem(Uint32 flags) : flags_(flags), had_events_(SDL_WasInit(SDL_INIT_EVENTS) != 0),
        initialized_(SDL_InitSubSystem(flags) == 0) {}
    ~SdlSubsystem() {
        if (initialized_) SDL_QuitSubSystem(flags_);
        // 固定 SDL 2.32.10 在 VIDEO/AUDIO 初始化失败时会遗留一次 EVENTS 依赖引用。
        // probe 已独占空闲子系统；只回收本次新增的依赖，不关闭调用前已有的 EVENTS。
        else if (!had_events_ && SDL_WasInit(SDL_INIT_EVENTS)) SDL_QuitSubSystem(SDL_INIT_EVENTS);
    }
    bool ready() const { return initialized_; }
};
class ProbeGlobals {
    int log_level_ = av_log_get_level();
    bool had_hint_ = SDL_GetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE) != nullptr;
    std::string hint_ = had_hint_ ? SDL_GetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE) : "";
public:
    ~ProbeGlobals() {
        av_log_set_level(log_level_);
        if (had_hint_) SDL_SetHintWithPriority(SDL_HINT_RENDER_DIRECT3D_THREADSAFE, hint_.c_str(), SDL_HINT_OVERRIDE);
        else SDL_ResetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE);
    }
};
using ProbeWindow = std::unique_ptr<SDL_Window, decltype(&SDL_DestroyWindow)>;
using OpusDecoder = std::unique_ptr<OpusMSDecoder, decltype(&opus_multistream_decoder_destroy)>;

bool probe_audio() {
    SdlSubsystem audio(SDL_INIT_AUDIO);
    if (!audio.ready()) return false;
    int error = 0;
    unsigned char mapping[]{0, 1};
    OpusDecoder opus(opus_multistream_decoder_create(48000, 2, 1, 1, mapping, &error), opus_multistream_decoder_destroy);
    SDL_AudioSpec wanted{}, have{};
    wanted.freq = 48000; wanted.channels = 2; wanted.format = AUDIO_F32SYS; wanted.samples = 512;
    SDL_AudioDeviceID id = SDL_OpenAudioDevice(nullptr, 0, &wanted, &have, 0);
    bool available = id && opus && error == OPUS_OK;
    if (id) SDL_CloseAudioDevice(id);
    return available;
}
}

DecoderProbe probe_decoder_modes(int width, int height, DecoderCodec codec) {
    DecoderProbe result;
    result.codec = codec;
    for (size_t i = 0; i < result.modes.size(); ++i) result.modes[i].mode = {width, height, decoder_probe_modes[i].fps};
    // 上游 SDL renderer 会 Pump/Flush 窗口事件，不能借用其它线程已有的 SDL 子系统。
    if (SDL_WasInit(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO)) {
        result.reason = "sdl_resources_in_use";
        return result;
    }
    if (MoonlightBridge::active()) {
        result.reason = "moonlight_bridge_in_use";
        return result;
    }
    SDL_SetMainReady();
    ProbeGlobals globals;
    {
        SdlSubsystem video(SDL_INIT_VIDEO | SDL_INIT_EVENTS);
        if (!video.ready()) {
            result.reason = "sdl_video_initialization_failed";
            return result;
        }
        ProbeWindow window(SDL_CreateWindow("Oreach Moonlight capability probe", 0, 0, 1280, 720,
                                             SDL_WINDOW_HIDDEN), SDL_DestroyWindow);
        if (!window) {
            result.reason = "probe_window_creation_failed";
            return result;
        }
        for (size_t i = 0; i < decoder_probe_modes.size(); ++i) {
            result.modes[i] = configure_decoder_mode(window.get(), result.modes[i].mode, codec);
            // A missing codec/device should not repeat expensive initialization at every FPS.
            if (codec != DecoderCodec::H264 && !result.modes[i].configured() && i == 0) break;
        }
        result.reason = result.modes.front().configured() ? "" : result.modes.front().reason;
    }
    result.audio = codec == DecoderCodec::H264 && probe_audio();
    return result;
}

std::wstring decoder_probe_environment() {
    HDESK desktop = OpenInputDesktop(0, FALSE, DESKTOP_READOBJECTS);
    if (!desktop) return {};
    wchar_t name[256]{};
    DWORD needed = 0;
    bool named = GetUserObjectInformationW(desktop, UOI_NAME, name, sizeof(name), &needed) != FALSE;
    CloseDesktop(desktop);
    if (!named) return {};
    std::wostringstream identity;
    identity << name;
    bool found = false;
    for (DWORD index = 0;; ++index) {
        DISPLAY_DEVICEW device{}; device.cb = sizeof(device);
        if (!EnumDisplayDevicesW(nullptr, index, &device, 0)) break;
        if (!(device.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP)) continue;
        DEVMODEW mode{}; mode.dmSize = sizeof(mode);
        if (!EnumDisplaySettingsExW(device.DeviceName, ENUM_CURRENT_SETTINGS, &mode, 0)) return {};
        found = true;
        identity << L'|' << device.DeviceName << L'|' << device.DeviceID << L'|' << device.DeviceKey
                 << L'|' << device.StateFlags << L'|' << mode.dmPosition.x << L',' << mode.dmPosition.y
                 << L'|' << mode.dmPelsWidth << L'x' << mode.dmPelsHeight << L'@' << mode.dmDisplayFrequency
                 << L'|' << mode.dmBitsPerPel << L'|' << mode.dmDisplayOrientation;
        for (DWORD output = 0;; ++output) {
            DISPLAY_DEVICEW monitor{}; monitor.cb = sizeof(monitor);
            if (!EnumDisplayDevicesW(device.DeviceName, output, &monitor, EDD_GET_DEVICE_INTERFACE_NAME)) break;
            identity << L'|' << monitor.DeviceName << L'|' << monitor.DeviceID << L'|' << monitor.DeviceKey << L'|' << monitor.StateFlags;
        }
    }
    return found ? identity.str() : std::wstring{};
}

bool DecoderProbe::available() const {
    if (codec == DecoderCodec::H264) return max_fps() != 0;
    if (!reason.empty()) return false;
    for (const auto& row : modes) if (row.configured() && row.hardware) return true;
    return false;
}

int DecoderProbe::max_fps() const {
    if (!reason.empty()) return 0;
    int accepted = 0;
    for (size_t i = 0; i < modes.size(); ++i) {
        const auto& row = modes[i];
        const auto& expected = decoder_probe_modes[i];
        if (row.mode.width != modes.front().mode.width || row.mode.height != modes.front().mode.height ||
            row.mode.fps != expected.fps || !row.configured()) break;
        accepted = row.mode.fps;
    }
    return accepted;
}

bool DecoderProbe::hardware() const {
    const int maximum = max_fps();
    if (!maximum) return false;
    for (const auto& row : modes) {
        if (row.mode.fps > maximum) break;
        if (!row.hardware) return false;
    }
    return true;
}

std::string decoder_probe_diagnostic(const DecoderProbe& probe, uint64_t probe_id) {
    std::ostringstream out;
    out << "{\"version\":" << (probe.codec == DecoderCodec::H264 ? 2 : 3) << ",\"probe_id\":" << probe_id << ",\"process_id\":" << GetCurrentProcessId()
        << ",\"observed_monotonic_us\":" << clock_us() << ",\"implementation\":" << quote(probe.codec == DecoderCodec::H264 ? decoder_probe_implementation : decoder_hardware_probe_implementation)
        << ",\"selection\":" << quote(probe.codec == DecoderCodec::H264 ? "auto" : "force_hardware")
        << ",\"renderer_selection\":\"auto\",\"sample_width\":1280,\"sample_height\":720,\"sample_fps\":60"
        << ",\"codec\":" << quote(decoder_codec_name(probe.codec))
        << ",\"sample_source\":" << quote(std::string("moonlight-qt-a85f933ed0bcdefd47e70719a3b8d2f98b840897:") +
            (probe.codec == DecoderCodec::Av1 ? "k_AV1Main8TestFrame" :
            (probe.codec == DecoderCodec::Hevc ? "k_HEVCMainTestFrame" : "k_H264TestFrame")))
        << ",\"fps_consumer\":\"Pacer::initialize\",\"throughput_measured\":false"
        << ",\"available\":" << (probe.available() ? "true" : "false")
        << ",\"published_max_fps\":" << probe.max_fps() << ",\"reason\":" << quote(probe.reason) << ",\"modes\":[";
    for (size_t i = 0; i < probe.modes.size(); ++i) {
        const auto& row = probe.modes[i];
        if (i) out << ',';
        out << "{\"codec\":" << quote(decoder_codec_name(probe.codec)) << ",\"bit_depth\":8,\"hdr\":false,\"width\":" << row.mode.width
            << ",\"height\":" << row.mode.height << ",\"fps\":" << row.mode.fps
            << ",\"initialize_accepted\":" << (row.initialized ? "true" : "false")
            << ",\"pull_ready\":" << (row.pull_ready ? "true" : "false")
            << ",\"cleanup_completed\":" << (row.cleanup_completed ? "true" : "false")
            << ",\"fps_configure_accepted\":" << (row.configured() ? "true" : "false")
            << ",\"hardware\":" << (row.hardware ? "true" : "false")
            << ",\"backend\":" << quote(row.backend) << ",\"reason\":" << quote(row.reason) << '}';
    }
    return out.str() + "]}";
}
}
