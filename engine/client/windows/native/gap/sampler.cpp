// SPDX-License-Identifier: GPL-3.0-only
#include "sampler.h"
#include <algorithm>
extern "C" {
#include <libavutil/hwcontext.h>
#include <libavutil/pixdesc.h>
}
namespace oreach::windows::gap {
bool Sampler::read(const AVFrame& original, Image& image) {
    const AVFrame* frame = &original;
    std::unique_ptr<AVFrame, FreeFrame> mapped;
    if (frame->hw_frames_ctx) {
        mapped.reset(av_frame_alloc());
        if (!mapped || av_hwframe_transfer_data(mapped.get(), frame, 0) < 0) return false;
        // 硬件纹理可按宏块对齐，显示尺寸以解码器回报的真帧为准。
        mapped->width = std::min(mapped->width, frame->width);
        mapped->height = std::min(mapped->height, frame->height);
        frame = mapped.get();
    }
    int w = frame->width, h = frame->height;
    const auto* desc = av_pix_fmt_desc_get(AVPixelFormat(frame->format));
    if (w < 8 || h < 8 || !frame->data[0] || !desc || (desc->flags & AV_PIX_FMT_FLAG_HWACCEL)) return false;
    const int divisor = std::max({w, h, 384});
    const auto dimension = [divisor](int input) { return 8 * std::max(1, int((int64_t(input) * 384 + 4LL * divisor) / (8LL * divisor))); };
    image.width = dimension(w); image.height = dimension(h);
    scale_ = sws_getCachedContext(scale_, w, h, AVPixelFormat(frame->format), image.width, image.height,
                                  AV_PIX_FMT_BGRA, SWS_FAST_BILINEAR, nullptr, nullptr, nullptr);
    if (!scale_) return false;
    int matrix = SWS_CS_DEFAULT;
    if (original.colorspace == AVCOL_SPC_BT709) matrix = SWS_CS_ITU709;
    if (original.colorspace == AVCOL_SPC_BT2020_NCL || original.colorspace == AVCOL_SPC_BT2020_CL) matrix = SWS_CS_BT2020;
    const int* coefficients = sws_getCoefficients(matrix);
    sws_setColorspaceDetails(scale_, coefficients, original.color_range == AVCOL_RANGE_JPEG,
                            coefficients, 1, 0, 1 << 16, 1 << 16);
    image.pixels.resize(size_t(image.width) * image.height);
    uint8_t* dst[] = {reinterpret_cast<uint8_t*>(image.pixels.data()), nullptr, nullptr, nullptr};
    int stride[] = {image.width * 4, 0, 0, 0};
    if (sws_scale(scale_, frame->data, frame->linesize, 0, h, dst, stride) != image.height) return false;
    for (auto& pixel : image.pixels) pixel = withLuma(pixel);
    return true;
}
}
