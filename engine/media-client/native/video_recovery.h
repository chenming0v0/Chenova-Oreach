// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <cstdint>

namespace om {
// 仅在视频包仍到达、却长期没有完整帧时补请求；不对断网或静止连接盲目重发。
class VideoRecovery {
    uint64_t last_request_=0;
public:
    bool request(uint64_t now, uint64_t first_packet, uint64_t last_packet, uint64_t last_frame) {
        constexpr uint64_t stall_us=1'500'000, retry_us=2'000'000, recent_us=250'000;
        const auto progress=last_frame ? last_frame : first_packet;
        if (!progress || now<progress || now-progress<stall_us || now<last_packet || now-last_packet>recent_us)
            return false;
        if (last_request_ && now-last_request_<retry_us) return false;
        last_request_=now;
        return true;
    }
};
}
