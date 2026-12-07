// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "frame_sink.h"
#include "motion.h"
#include <condition_variable>
#include <mutex>
#include <thread>

namespace oreach::windows::gap {
struct Layer {
    uint64_t expires = 0;
    int width = 0, height = 0;
    std::vector<uint32_t> pixels;
};
class Session final : public FrameSink {
    struct Sample { std::shared_ptr<AVFrame> frame; uint64_t pts = 0, shown = 0; };
    std::mutex mutex_;
    std::condition_variable wake_;
    uint64_t revision_ = 0, lastInput_ = 0, lastIndex_ = 0, warmUntil_ = 0;
    Sample older_, latest_;
    std::shared_ptr<const Layer> output_;
    bool stopping_ = false;
    const uint64_t late_;
    std::thread worker_;
    void run() noexcept;
public:
    explicit Session(int fps);
    ~Session();
    void incoming() noexcept override;
    void presented(AVFrame* frame, uint64_t index, uint64_t pts, uint64_t shown) noexcept override;
    std::shared_ptr<const Layer> output(uint64_t now);
    void stop();
};
}
