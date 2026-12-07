// SPDX-License-Identifier: GPL-3.0-only
#include "motion.h"
#include "ffmpeg-motion/tss.h"
#include <algorithm>
#include <cstdlib>

namespace oreach::windows::gap {
namespace {
constexpr int block = 8;
struct Match { int dx, dy, sad, still; };
class Cpu final : public Backend {
    std::vector<Match> back_, forward_;
    std::vector<uint8_t> previous_, current_;
    static void search(std::vector<uint8_t>& image, std::vector<uint8_t>& reference, int w, int h, std::vector<Match>& field) {
        ffmpeg::AVMotionEstContext context{};
        ffmpeg::ff_me_init_context(&context, block, 16, w, h, 0, w - block, 0, h - block);
        context.data_cur = image.data();
        context.data_ref = reference.data();
        context.linesize = w;
        field.resize((w / block) * (h / block));
        for (int y = 0; y < h; y += block) {
            for (int x = 0; x < w; x += block) {
                int mv[2];
                // 先搜索短位移，防止滚动文字和重复纹理被远处的相似块抢占。
                context.search_param = 8;
                int best = int(ffmpeg::ff_me_search_tss(&context, x, y, mv));
                if (best > 2 * block * block) {
                    int wide[2];
                    context.search_param = 16;
                    int cost = int(ffmpeg::ff_me_search_tss(&context, x, y, wide));
                    if (cost < best) { best = cost; mv[0] = wide[0]; mv[1] = wide[1]; }
                }
                int still = int(ffmpeg::ff_me_cmp_sad(&context, x, y, x, y));
                field[(y / block) * (w / block) + x / block] = {mv[0] - x, mv[1] - y, best, still};
            }
        }
    }
public:
    const std::string& name() const override { static const std::string label = "CPU"; return label; }
    bool estimate(const Image& previous, const Image& current) override {
        previous_.resize(current.pixels.size());
        current_.resize(current.pixels.size());
        for (size_t i = 0; i < current_.size(); ++i) {
            previous_[i] = uint8_t(previous.pixels[i] >> 24);
            current_[i] = uint8_t(current.pixels[i] >> 24);
        }
        search(current_, previous_, current.width, current.height, back_);
        search(previous_, current_, current.width, current.height, forward_);
        return true;
    }
    bool predict(const Image& current, int lead256, std::vector<uint32_t>& pixels) override {
        const int w = current.width, h = current.height;
        pixels.assign(current.pixels.size(), clearPixel);
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                const auto& v = back_[(y / block) * (w / block) + x / block];
                if (v.sad > 14 * 64 || v.still - v.sad < 2 * 64) continue;
                const auto delta = [lead256](int n) { return (n * lead256 + (n >= 0 ? 128 : -128)) / 256; };
                int sx = x + delta(v.dx), sy = y + delta(v.dy);
                int px = sx + v.dx, py = sy + v.dy;
                if (sx < 0 || sx >= w || sy < 0 || sy >= h || px < 0 || px >= w || py < 0 || py >= h) continue;
                const auto& f = forward_[(py / block) * (w / block) + px / block];
                if (std::abs(v.dx + f.dx) + std::abs(v.dy + f.dy) > 2) continue;
                pixels[y * w + x] = current.pixels[sy * w + sx] & 0xffffff;
            }
        }
        return true;
    }
};
}
std::unique_ptr<Backend> makeCpu() { return std::make_unique<Cpu>(); }
void Motion::selectNext() {
    active_.reset();
    if (next_) active_ = next_();
    if (!active_) {
        next_ = {};
        active_ = makeCpu();
    }
}
void Motion::estimate(const Image& previous, const Image& current) {
    while (!active_->estimate(previous, current)) selectNext();
}
void Motion::predict(const Image& previous, const Image& current, int lead256, std::vector<uint32_t>& pixels) {
    while (!active_->predict(current, lead256, pixels)) {
        selectNext();
        estimate(previous, current);
    }
}
}
