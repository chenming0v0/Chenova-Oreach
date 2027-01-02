// SPDX-License-Identifier: GPL-3.0-only
#include "mode_probe_session.h"
#include "moonlight_bridge.h"
#include "streaming/video/ffmpeg.h"
#include <d3d11.h>
#include <dxva2api.h>
#include "d3d_guids.h"
#include <algorithm>
extern "C" {
#include <libavutil/hwcontext.h>
#include <libavutil/hwcontext_d3d11va.h>
#include <libavutil/hwcontext_dxva2.h>
}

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

bool decoder_hardware_mode(FFmpegVideoDecoder& decoder, DecoderMode mode, DecoderCodec codec) {
    const auto* context = decoder.decoderContext();
    if (!decoder.isHardwareAccelerated() || !context || !context->hw_device_ctx || mode.width <= 0 || mode.height <= 0) return false;
    const auto* device = reinterpret_cast<const AVHWDeviceContext*>(context->hw_device_ctx->data);
    const GUID* profile = nullptr;
    switch (codec) {
    case DecoderCodec::H264: profile = &D3D11_DECODER_PROFILE_H264_VLD_NOFGT; break;
    case DecoderCodec::Hevc: profile = &D3D11_DECODER_PROFILE_HEVC_VLD_MAIN; break;
    case DecoderCodec::Av1: profile = &D3D11_DECODER_PROFILE_AV1_VLD_PROFILE0; break;
    }
    if (!profile) return false;
    if (device->type == AV_HWDEVICE_TYPE_D3D11VA) {
        auto* hardware = static_cast<AVD3D11VADeviceContext*>(device->hwctx);
        if (!hardware || !hardware->video_device) return false;
        // avcodec_open2 alone does not create a hardware decoder; test its exact NV12 dimensions.
        D3D11_VIDEO_DECODER_DESC desc{};
        desc.Guid = *profile; desc.SampleWidth = UINT(mode.width); desc.SampleHeight = UINT(mode.height);
        desc.OutputFormat = DXGI_FORMAT_NV12;
        UINT count = 0;
        if (FAILED(hardware->video_device->GetVideoDecoderConfigCount(&desc, &count))) return false;
        for (UINT i = 0; i < count; ++i) {
            D3D11_VIDEO_DECODER_CONFIG config{};
            if (FAILED(hardware->video_device->GetVideoDecoderConfig(&desc, i, &config))) continue;
            ID3D11VideoDecoder* candidate = nullptr;
            const HRESULT result = hardware->video_device->CreateVideoDecoder(&desc, &config, &candidate);
            if (candidate) candidate->Release();
            if (SUCCEEDED(result) && candidate) return true;
        }
        return false;
    }
    if (device->type == AV_HWDEVICE_TYPE_DXVA2) {
        auto* hardware = static_cast<AVDXVA2DeviceContext*>(device->hwctx);
        if (!hardware || !hardware->devmgr) return false;
        HANDLE handle = nullptr;
        if (FAILED(hardware->devmgr->OpenDeviceHandle(&handle))) return false;
        IDirectXVideoDecoderService* service = nullptr;
        bool accepted = false;
        if (SUCCEEDED(hardware->devmgr->GetVideoService(handle, IID_IDirectXVideoDecoderService, reinterpret_cast<void**>(&service)))) {
            DXVA2_VideoDesc desc{};
            desc.SampleWidth = UINT(mode.width); desc.SampleHeight = UINT(mode.height);
            desc.Format = static_cast<D3DFORMAT>(MAKEFOURCC('N', 'V', '1', '2'));
            desc.InputSampleFreq = {UINT(mode.fps), 1}; desc.OutputFrameFreq = desc.InputSampleFreq;
            UINT count = 0;
            DXVA2_ConfigPictureDecode* configs = nullptr;
            if (SUCCEEDED(service->GetDecoderConfigurations(*profile, &desc, nullptr, &count, &configs))) {
                for (UINT i = 0; i < count && !accepted; ++i) {
                    const UINT surfaces = std::max<UINT>(1, configs[i].ConfigMinRenderTargetBuffCount);
                    if (surfaces > 32) continue;
                    std::array<IDirect3DSurface9*, 32> targets{};
                    if (SUCCEEDED(service->CreateSurface(UINT(mode.width), UINT(mode.height), surfaces - 1,
                            desc.Format, D3DPOOL_DEFAULT, 0, DXVA2_VideoDecoderRenderTarget, targets.data(), nullptr))) {
                        IDirectXVideoDecoder* candidate = nullptr;
                        accepted = SUCCEEDED(service->CreateVideoDecoder(*profile, &desc, &configs[i], targets.data(), surfaces, &candidate)) && candidate;
                        if (candidate) candidate->Release();
                    }
                    for (auto* target : targets) if (target) target->Release();
                }
            }
            CoTaskMemFree(configs);
            service->Release();
        }
        hardware->devmgr->CloseDeviceHandle(handle);
        return accepted;
    }
    // Unknown device types cannot be inferred from a codec name or device enumeration alone.
    return false;
}

DecoderModeProbe configure_decoder_mode(SDL_Window* window, DecoderMode mode, DecoderCodec codec) {
    DecoderModeProbe result;
    result.mode = mode;
    try {
        {
            ProbeSession session;
            DECODER_PARAMETERS params{};
            params.window = window;
            params.width = mode.width; params.height = mode.height; params.frameRate = mode.fps;
            params.videoFormat = codec == DecoderCodec::Av1 ? VIDEO_FORMAT_AV1_MAIN8 :
                (codec == DecoderCodec::Hevc ? VIDEO_FORMAT_H265 : VIDEO_FORMAT_H264);
            params.vds = codec == DecoderCodec::H264 ? StreamingPreferences::VDS_AUTO : StreamingPreferences::VDS_FORCE_HARDWARE;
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
                if (result.reason.empty() && codec != DecoderCodec::H264 &&
                        !decoder_hardware_mode(*session.decoder, mode, codec)) {
                    result.reason = "exact_hardware_decoder_configuration_failed";
                }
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
