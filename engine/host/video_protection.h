// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <mutex>

namespace oreach {
class VideoProtection {
    enum class Level { normal, guarded, rescue };
    using Clock = std::chrono::steady_clock;
    struct ReportedFrame {
        std::uint32_t frame = 0;
        unsigned blocks = 0;
    };

    const int base_fec_;
    const bool enabled_;
    std::atomic<Level> desired_{Level::normal}, active_{Level::normal};
    std::atomic<unsigned> sent_data_{0};

    // 以下窗口和去重表只在 Sunshine 的控制线程上访问。
    std::array<ReportedFrame, 32> recent_{};
    unsigned reported_data_ = 0, missing_data_ = 0, reports_ = 0, failed_blocks_ = 0;
    int improving_windows_ = 0;
    Clock::time_point window_start_;

    // 安卓手动调整与采集线程可并发操作同一编码器。
    mutable std::mutex encoder_mutex_;
    int normal_kbps_, current_kbps_;
    Clock::time_point retry_after_{};

    int fec(Level level, bool key) const {
        if (level == Level::normal) return base_fec_;
        const int extra = level == Level::rescue ? (key ? 240 : 200) : (key ? 120 : 80);
        return std::max(base_fec_, extra);
    }

    int target(Level level, int normal) const {
        if (level == Level::normal) return normal;
        // 使用 RTSP 已扣除音频和包头的编码预算，关键帧的额外冗余也计入上限。
        const auto kbps = static_cast<std::int64_t>(normal);
        const auto delta = kbps * 100 / (100 + fec(level, false));
        const auto key = kbps * (100 + base_fec_) / (100 + fec(level, true));
        return static_cast<int>(std::max<std::int64_t>(1, std::min(delta, key)));
    }

public:
    VideoProtection(int normal_kbps, int base_fec, bool feedback, Clock::time_point now = Clock::now()) :
        base_fec_(base_fec), enabled_(feedback && base_fec > 0 && normal_kbps > 0),
        window_start_(now), normal_kbps_(normal_kbps), current_kbps_(normal_kbps) {}

    void sent(unsigned data) {
        if (enabled_) sent_data_.fetch_add(data, std::memory_order_relaxed);
    }

    void report(std::uint32_t frame, unsigned block, unsigned data, unsigned parity,
                unsigned received_data, unsigned received_parity) {
        if (!enabled_ || block >= 4 || data == 0 || data + parity > 255 ||
            received_data > data || received_parity > parity) return;
        auto &entry = recent_[frame % recent_.size()];
        if (entry.frame != frame) entry = {frame, 0};
        const auto bit = 1u << block;
        if (entry.blocks & bit) return;
        entry.blocks |= bit;
        reported_data_ += data;
        // 月光一旦能解码就上报，此时尚在途的校验包不能算成丢包。
        missing_data_ += data - received_data;
        ++reports_;
        if (received_data + received_parity < data) ++failed_blocks_;
    }

    void ping(Clock::time_point now = Clock::now()) {
        using namespace std::chrono_literals;
        if (!enabled_ || now - window_start_ < 300ms) return;
        window_start_ = now;
        const auto sent = sent_data_.exchange(0, std::memory_order_relaxed);
        const auto denominator = std::max(sent, reported_data_);
        const auto loss = denominator ? missing_data_ * 100 / denominator : 0;
        // 高帧率时月光每 100ms 最多发八个报告，连续不可修复块可补足抽样偏差。
        const bool severe = reports_ >= 2 && (loss >= 28 ||
            (failed_blocks_ >= 3 && loss >= 12 && missing_data_ * 100 >= reported_data_ * 35));
        const bool guarded = reports_ >= 2 && loss >= 10;
        reported_data_ = missing_data_ = reports_ = failed_blocks_ = 0;
        if (!denominator) return;

        auto level = desired_.load();
        if (severe || (guarded && level == Level::normal)) {
            desired_.store(severe ? Level::rescue : Level::guarded);
            improving_windows_ = 0;
        } else if (level != Level::normal && loss < (level == Level::rescue ? 15u : 5u)) {
            if (++improving_windows_ >= 4) {
                desired_.store(level == Level::rescue ? Level::guarded : Level::normal);
                improving_windows_ = 0;
            }
        } else {
            improving_windows_ = 0;
        }
    }

    int percentage(bool key, std::size_t data_packets) const {
        const auto value = fec(active_.load(), key);
        if (value <= base_fec_ || !data_packets) return value;
        // 每帧最多四个 RS 块。大关键帧取可表示的最大冗余，保留上游的超大帧处理。
        const int largest_block = static_cast<int>((data_packets + 3) / 4);
        return std::clamp(25500 / largest_block - 100, base_fec_, value);
    }

    int current_kbps() const {
        std::lock_guard lock(encoder_mutex_);
        return current_kbps_;
    }

    template<class Apply>
    int manual(int normal_kbps, Apply apply) {
        std::lock_guard lock(encoder_mutex_);
        const int accepted = apply(target(active_.load(), normal_kbps));
        if (accepted > 0) {
            normal_kbps_ = normal_kbps;
            current_kbps_ = accepted;
        }
        return accepted;
    }

    // 返回是否需要按新保护比例发送一张关键帧。
    template<class Apply>
    bool tune(Apply apply, Clock::time_point now = Clock::now()) {
        if (desired_.load() == active_.load()) return false;
        std::lock_guard lock(encoder_mutex_);
        const auto next = desired_.load(), previous = active_.load();
        if (next == previous || now < retry_after_) return false;
        const int kbps = target(next, normal_kbps_);
        // 先减冗余再升码率，先降码率再加冗余。驱动拒绝换档时保留原会话。
        if (next < previous) active_.store(next);
        const int accepted = kbps == current_kbps_ ? current_kbps_ : apply(kbps);
        if (accepted <= 0) {
            active_.store(previous);
            retry_after_ = now + std::chrono::seconds(2);
            return false;
        }
        current_kbps_ = accepted;
        active_.store(next);
        return next > previous;
    }
};
}
