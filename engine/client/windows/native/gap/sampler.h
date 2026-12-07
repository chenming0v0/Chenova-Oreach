// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "motion.h"
extern "C" {
#include <libavutil/frame.h>
#include <libswscale/swscale.h>
}
namespace oreach::windows::gap {
struct FreeFrame { void operator()(AVFrame* f) const { av_frame_free(&f); } };
class Sampler {
    SwsContext* scale_ = nullptr;
public:
    ~Sampler() { sws_freeContext(scale_); }
    bool read(const AVFrame& frame, Image& image);
};
}
