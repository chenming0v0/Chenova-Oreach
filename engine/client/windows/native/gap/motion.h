// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <cstdint>
#include <functional>
#include <utility>
#include <memory>
#include <string>
#include <vector>

namespace oreach::windows::gap {
// 低分辨率 BGR 像素，高字节保存同一像素的亮度。尺寸由采样器保证为 8 的倍数。
struct Image {
    int width = 0, height = 0;
    std::vector<uint32_t> pixels;
};
inline uint32_t withLuma(uint32_t rgb) {
    const uint32_t luma = (77 * ((rgb >> 16) & 255) + 150 * ((rgb >> 8) & 255) + 29 * (rgb & 255) + 128) >> 8;
    return (rgb & 0xffffff) | (luma << 24);
}
// 色键区透出原视频，避免用缩小后的采样图覆盖静止文字。
constexpr uint32_t clearPixel = 0x010001;
class Backend {
public:
    virtual ~Backend() = default;
    virtual const std::string& name() const = 0;
    virtual bool estimate(const Image& previous, const Image& current) = 0;
    virtual bool predict(const Image& current, int lead256, std::vector<uint32_t>& pixels) = 0;
};
std::unique_ptr<Backend> makeCpu();
using NextAccelerator = std::function<std::unique_ptr<Backend>()>;
class Motion {
    NextAccelerator next_;
    std::unique_ptr<Backend> active_;
    void selectNext();
public:
    explicit Motion(NextAccelerator next) : next_(std::move(next)) { selectNext(); }
    const std::string& name() const { return active_->name(); }
    void estimate(const Image& previous, const Image& current);
    void predict(const Image& previous, const Image& current, int lead256, std::vector<uint32_t>& pixels);
};
}
