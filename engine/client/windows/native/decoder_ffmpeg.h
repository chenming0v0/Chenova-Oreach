// SPDX-License-Identifier: GPL-3.0-only
// 参考 Moonlight Qt a85f933e app/streaming/video/ffmpeg.cpp；来源见 SOURCES.md。
#pragma once
#include "common.h"
#include <functional>
#include <memory>
#include <vector>
extern "C" {
#include <libavcodec/avcodec.h>
}
namespace oreach::windows {
struct FrameDeleter { void operator()(AVFrame* f) const { av_frame_free(&f); } };
using Frame = std::unique_ptr<AVFrame, FrameDeleter>;
struct FrameTag { uint64_t index, pts, queued; uint32_t colorspace; bool hardware = false; };
struct Decoded { Frame frame; FrameTag tag; };
struct AccessUnit { std::vector<uint8_t> bytes; FrameTag tag; bool key; uint64_t epoch; };
class Decoder {
    AVCodecContext* context_ = nullptr;
    oreach_media_video_format_v1 format_{};
    bool hardware_ = false;
    void drain(const std::function<void(Decoded)>& deliver);
public:
    ~Decoder();
    void open(const oreach_media_video_format_v1& format, bool hardware);
    void reset();
    void decode(const AccessUnit& packet, const std::function<void(Decoded)>& deliver);
    bool hardware() const { return hardware_; }
    const char* name() const { return hardware_ ? "ffmpeg-h264-d3d11va-copyback" : "ffmpeg-h264-software"; }
};
}
