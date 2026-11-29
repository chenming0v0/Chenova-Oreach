// SPDX-License-Identifier: GPL-3.0-only
// 低延迟、slice threading 和 send/receive 流程改编自 Moonlight Qt；见 SOURCES.md。
#include "decoder_ffmpeg.h"
#include <algorithm>
#include <thread>
#include <limits>
extern "C" {
#include <libavutil/hwcontext.h>
}
namespace oreach::windows {
static AVPixelFormat select_hw(AVCodecContext*, const AVPixelFormat* formats) {
    for (; *formats != AV_PIX_FMT_NONE; ++formats) if (*formats == AV_PIX_FMT_D3D11) return *formats;
    return AV_PIX_FMT_NONE;
}
Decoder::~Decoder() { avcodec_free_context(&context_); }
void Decoder::open(const oreach_media_video_format_v1& f, bool hw) {
    avcodec_free_context(&context_); hardware_ = false; format_ = f;
    const AVCodec* codec = avcodec_find_decoder(AV_CODEC_ID_H264);
    require(codec != nullptr, -12, 10, "H264 decoder unavailable");
    context_ = avcodec_alloc_context3(codec);
    require(context_ != nullptr, -12, 10, "H264 context allocation failed");
    context_->width = int(f.width); context_->height = int(f.height);
    context_->pkt_timebase = AVRational{1, 1000000};
    context_->flags |= AV_CODEC_FLAG_LOW_DELAY | AV_CODEC_FLAG_COPY_OPAQUE;
    context_->err_recognition = AV_EF_EXPLODE;
    context_->thread_type = FF_THREAD_SLICE;
    context_->thread_count = int(std::min(4u, std::max(1u, std::thread::hardware_concurrency())));
    if (hw) {
        bool supported = false;
        for (int i = 0;; ++i) {
            const AVCodecHWConfig* c = avcodec_get_hw_config(codec, i);
            if (!c) break;
            supported |= c->device_type == AV_HWDEVICE_TYPE_D3D11VA && (c->methods & AV_CODEC_HW_CONFIG_METHOD_HW_DEVICE_CTX);
        }
        if (supported && av_hwdevice_ctx_create(&context_->hw_device_ctx, AV_HWDEVICE_TYPE_D3D11VA, nullptr, nullptr, 0) >= 0) {
            hardware_ = true; context_->get_format = select_hw; context_->thread_count = 1;
        }
    }
    int rc = avcodec_open2(context_, codec, nullptr);
    if (rc < 0 && hardware_) { open(f, false); return; }
    require(rc >= 0, -12, 10, "H264 decoder initialization failed");
}
void Decoder::reset() { avcodec_flush_buffers(context_); }
void Decoder::drain(const std::function<void(Decoded)>& deliver) {
    for (;;) {
        Frame f(av_frame_alloc()); require(bool(f), -27, 10, "Frame allocation failed");
        int rc = avcodec_receive_frame(context_, f.get());
        if (rc == AVERROR(EAGAIN) || rc == AVERROR_EOF) return;
        require(rc >= 0 && !f->decode_error_flags, OREACH_MEDIA_NEED_IDR, 10, "H264 decode needs IDR");
        require(f->opaque_ref && f->opaque_ref->size == sizeof(FrameTag), -25, 10, "Decoded frame lost AU metadata");
        FrameTag tag{}; std::memcpy(&tag, f->opaque_ref->data, sizeof(tag));
        require(f->width > 0 && f->width <= 4096 && f->height > 0 && f->height <= 2160, -3, 10, "Decoded dimensions exceed supported output");
        tag.hardware = f->format == AV_PIX_FMT_D3D11;
        if (tag.hardware) {
            Frame sw(av_frame_alloc()); require(bool(sw), -27, 10, "Copyback frame allocation failed");
            require(av_hwframe_transfer_data(sw.get(), f.get(), 0) >= 0, OREACH_MEDIA_NEED_IDR, 10, "D3D11VA copyback failed");
            require(av_frame_copy_props(sw.get(), f.get()) >= 0, -27, 10, "Copyback metadata failed");
            f = std::move(sw);
        }
        deliver(Decoded{std::move(f), tag});
    }
}
void Decoder::decode(const AccessUnit& unit, const std::function<void(Decoded)>& deliver) {
    AVPacket* raw = av_packet_alloc();
    require(raw != nullptr, -27, 10, "Packet allocation failed");
    auto free_packet = [](AVPacket* p) { av_packet_free(&p); };
    std::unique_ptr<AVPacket, decltype(free_packet)> packet(raw, free_packet);
    require(av_new_packet(raw, int(unit.bytes.size())) >= 0, -27, 10, "Packet buffer allocation failed");
    std::memcpy(raw->data, unit.bytes.data(), unit.bytes.size());
    raw->pts = int64_t(unit.tag.pts); raw->dts = AV_NOPTS_VALUE;
    raw->opaque_ref = av_buffer_alloc(sizeof(FrameTag));
    require(raw->opaque_ref != nullptr, -27, 10, "Packet metadata allocation failed");
    std::memcpy(raw->opaque_ref->data, &unit.tag, sizeof(unit.tag));
    if (unit.key) raw->flags |= AV_PKT_FLAG_KEY;
    int rc = avcodec_send_packet(context_, raw);
    if (rc == AVERROR(EAGAIN)) { drain(deliver); rc = avcodec_send_packet(context_, raw); }
    require(rc >= 0, OREACH_MEDIA_NEED_IDR, 10, "H264 submit needs IDR");
    drain(deliver);
}
}
