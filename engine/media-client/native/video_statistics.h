// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <array>
#include <cstdint>
#include <mutex>
#include <optional>
#include "video_receive_statistics.h"

namespace om {
// 每个客户端句柄独立计数；保留 1024 包重排窗口，避免乱序和重复包误报。
class VideoPacketStatistics {
    std::mutex mutex_;
    std::array<uint64_t, 16> seen_{};
    std::optional<uint16_t> highest_;
    unsigned span_=0;
    uint64_t expected_=0, lost_=0;
public:
    void receive(uint16_t sequence) {
        std::lock_guard<std::mutex> lock(mutex_);
        if(!highest_) { highest_=sequence; seen_[0]=1; span_=1; return; }
        const auto advance=static_cast<int16_t>(sequence-*highest_);
        if(advance>0) {
            for(int n=0;n<advance;++n) {
                if(span_==1024) { ++expected_; if((seen_[15]>>63)==0) ++lost_; }
                else ++span_;
                for(int i=15;i>0;--i) seen_[i]=(seen_[i]<<1)|(seen_[i-1]>>63);
                seen_[0]<<=1;
            }
            highest_=sequence; seen_[0]|=1;
        } else {
            const auto age=static_cast<uint16_t>(*highest_-sequence);
            if(age<span_) seen_[age/64]|=uint64_t(1)<<(age%64);
        }
    }
    std::optional<float> loss_percent() {
        std::lock_guard<std::mutex> lock(mutex_);
        return expected_ ? std::optional<float>(float(lost_)*100.0f/float(expected_)) : std::nullopt;
    }
};
}
