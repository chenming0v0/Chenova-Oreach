// SPDX-License-Identifier: GPL-3.0-only
#include "mode_probe_session.h"
#include "moonlight_bridge.h"
#include "streaming/video/ffmpeg.h"

namespace oreach::windows {
namespace {
class ProbeSession {
    Counters counters_;
    std::atomic<bool> failed_{false};
    static void OREACH_MEDIA_CALL event(void* userdata, const oreach_media_event_v1* value) noexcept {
        if (value->kind == OREACH_MEDIA_EVENT_ERROR) static_cast<ProbeSession*>(userdata)->failed_ = true;
    }
    Events events() {
        auto table = header<oreach_media_events_v1>();
        table.userdata = this; table.on_event = event;
        return {header<oreach_media_context_v1>(), table};
    }
public:
    // bridge 必须在 decoder 创建前注册，且在 decoder/Pacer 的所有线程退出后才注销。
    MoonlightBridge bridge{events(), counters_};
    std::unique_ptr<FFmpegVideoDecoder> decoder = std::make_unique<FFmpegVideoDecoder>(false);
    ~ProbeSession() {
        bridge.stop();
        decoder.reset();
        bridge.resetDecoder();
    }
    bool failed() const { return failed_.load(); }
};
}

DecoderModeProbe configure_decoder_mode(SDL_Window* window, DecoderMode mode) {
    DecoderModeProbe result;
    result.mode = mode;
    try {
        {
            ProbeSession session;
            DECODER_PARAMETERS params{};
            params.window = window;
            params.width = mode.width; params.height = mode.height; params.frameRate = mode.fps;
            params.videoFormat = VIDEO_FORMAT_H264;
            params.vds = StreamingPreferences::VDS_AUTO;
            params.renderer = StreamingPreferences::RS_AUTO;
            params.enableVsync = true; params.enableFramePacing = true;
            params.testOnly = false;
            result.initialized = session.decoder->initialize(&params);
            if (result.initialized) {
                result.hardware = session.decoder->isHardwareAccelerated();
                result.backend = session.decoder->getBackendRenderer()->getRendererName();
                // 此时正式 Pacer 已消费 frameRate；确认 decoder 进入合法桥的空队列等待。
                result.pull_ready = session.bridge.waitForIdlePull(std::chrono::milliseconds(1000));
                result.reason = session.failed() ? "probe_renderer_error" :
                    (result.pull_ready ? "" : "decoder_pull_not_ready");
            } else {
                result.reason = "decoder_or_renderer_initialization_failed";
            }
        }
        result.cleanup_completed = MoonlightBridge::active() == nullptr;
    } catch (const std::exception&) {
        result.initialized = false; result.pull_ready = false;
        result.hardware = false; result.backend.clear();
        result.reason = "decoder_probe_exception";
        result.cleanup_completed = MoonlightBridge::active() == nullptr;
    }
    return result;
}
}
