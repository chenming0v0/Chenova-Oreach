// SPDX-License-Identifier: GPL-3.0-only
#include "session.h"
#include "gpu.h"
#include "sampler.h"
#include "../common.h"
#include <algorithm>
#include <cstdio>
#include <cstdlib>

namespace oreach::windows::gap {
namespace {
constexpr uint64_t maxPair = 160000, maxGap = 100000, period = 16667;
struct Cached { uint64_t shown = 0; Image image; };
}
Session::Session(int fps) : late_(std::max<uint64_t>(12000, 1000000 / fps + std::max(4000, 1000000 / fps / 3))),
    worker_(&Session::run, this) {}
Session::~Session() { stop(); }
void Session::stop() {
    {
        std::lock_guard lock(mutex_);
        stopping_ = true;
        output_.reset();
        wake_.notify_one();
    }
    if (worker_.joinable()) worker_.join();
    std::lock_guard lock(mutex_);
    older_ = {}; latest_ = {};
}
void Session::incoming() noexcept {
    std::lock_guard lock(mutex_);
    lastInput_ = clock_us();
    output_.reset();
    ++revision_;
    wake_.notify_one();
}
void Session::presented(AVFrame* frame, uint64_t index, uint64_t pts, uint64_t shown) noexcept {
    try {
        std::shared_ptr<AVFrame> copy(av_frame_clone(frame), FreeFrame{});
        if (!copy) return;
        // 快照只持有像素，及时释放携带 MoonlightBridge 生命周期的帧票据。
        av_buffer_unref(&copy->opaque_ref);
        std::lock_guard lock(mutex_);
        if (stopping_) return;
        bool continuous = latest_.frame && pts > latest_.pts && pts - latest_.pts <= maxPair &&
                          shown > latest_.shown && shown - latest_.shown <= maxPair &&
                          frame->width == latest_.frame->width && frame->height == latest_.frame->height;
        if (!continuous) older_ = {};
        else {
            if (!older_.frame || latest_.shown - older_.shown >= 40000) older_ = latest_;
            if (index != lastIndex_ + 1 || shown - latest_.shown > late_) warmUntil_ = shown + 500000;
        }
        latest_ = {std::move(copy), pts, shown}; lastIndex_ = index;
        output_.reset(); ++revision_; wake_.notify_one();
    } catch (const std::bad_alloc&) { incoming(); }
}
std::shared_ptr<const Layer> Session::output(uint64_t now) {
    std::lock_guard lock(mutex_);
    return output_ && now < output_->expires ? output_ : nullptr;
}
void Session::run() noexcept {
    try {
        Sampler sampler;
        Motion motion(hardwareBackends(std::getenv("OREACH_FRAMEGEN_BACKEND")));
        std::string logged;
        auto logBackend = [&] {
            if (logged != motion.name()) {
                logged = motion.name(); std::fprintf(stderr, "oreach framegen backend=%s\n", logged.c_str());
            }
        };
        logBackend();
        Cached old, cur;
        uint64_t prepared = 0, seen = 0;
        std::unique_lock lock(mutex_);
        auto changed = [&] { return stopping_ || seen != revision_; };
        auto until = [&](uint64_t deadline) {
            auto now = clock_us();
            return changed() || (now < deadline && wake_.wait_for(lock, std::chrono::microseconds(deadline - now), changed));
        };
        for (;;) {
            wake_.wait(lock, changed);
            if (stopping_) break;
            seen = revision_;
            if (!older_.frame) continue;
            const auto a = older_, b = latest_;
            const auto span = b.pts - a.pts;
            const auto due = std::max(b.shown, lastInput_) + late_;
            const auto expires = b.shown + std::min(maxGap, 2 * span);
            if (span == 0 || span > maxPair || b.shown - a.shown > maxPair || due >= expires) continue;
            const bool warmPair = b.shown <= warmUntil_ && b.shown - prepared >= 30000;
            if (!warmPair && until(due)) continue;
            if (clock_us() >= expires) continue;
            if (prepared != b.shown) {
                lock.unlock();
                if (cur.shown == a.shown) std::swap(old, cur);
                auto read = [&](const Sample& sample, Cached& cache) {
                    if (cache.shown == sample.shown) return true;
                    cache.shown = 0;
                    if (!sampler.read(*sample.frame, cache.image)) return false;
                    cache.shown = sample.shown; return true;
                };
                if (read(a, old) && read(b, cur) && old.image.width == cur.image.width && old.image.height == cur.image.height) {
                    motion.estimate(old.image, cur.image);
                    prepared = b.shown;
                    logBackend();
                }
                lock.lock();
            }
            if (prepared != b.shown) continue;
            uint64_t next = due;
            while (!until(next)) {
                const auto now = clock_us();
                if (now >= expires) break;
                lock.unlock();
                auto layer = std::make_shared<Layer>();
                layer->expires = expires; layer->width = cur.image.width; layer->height = cur.image.height;
                motion.predict(old.image, cur.image, int(256 * (now - b.shown) / span), layer->pixels);
                logBackend();
                const bool moved = std::any_of(layer->pixels.begin(), layer->pixels.end(), [](uint32_t pixel) { return pixel != clearPixel; });
                lock.lock();
                if (changed() || clock_us() >= expires) break;
                if (moved) output_ = std::move(layer);
                next = now + period;
                if (next >= expires) break;
            }
        }
    } catch (const std::exception& e) {
        std::fprintf(stderr, "oreach framegen stopped: %s\n", e.what());
    }
}
}
