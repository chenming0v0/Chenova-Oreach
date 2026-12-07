// SPDX-License-Identifier: GPL-3.0-only
#include "../../../engine/host/video_protection.h"
#include <cassert>

using namespace std::chrono_literals;
using Clock = std::chrono::steady_clock;

int main() {
    const Clock::time_point start{};
    oreach::VideoProtection protection(5708, 20, true, start);
    int calls = 0;
    auto accept = [&](int kbps) { ++calls; return kbps; };

    // 只报告有损的块。重复报告和未用到的尾部校验包都不能放大轻微丢包。
    protection.sent(1000);
    for (unsigned frame = 0; frame < 2; ++frame) {
        for (int copy = 0; copy < 8; ++copy) protection.report(frame, 0, 100, 20, 85, 15);
    }
    protection.ping(start + 300ms);
    protection.tune(accept, start + 300ms);
    assert(calls == 0 && protection.percentage(false, 30) == 20);

    protection.sent(200);
    for (unsigned frame = 2; frame < 12; ++frame) protection.report(frame, 0, 20, 4, 10, 2);
    protection.ping(start + 600ms);
    // 驱动拒绝第一次降档，维持原码率与冗余，冷却期间不重建编码器。
    protection.tune([](int) { return 0; }, start + 600ms);
    protection.tune(accept, start + 700ms);
    assert(calls == 0 && protection.current_kbps() == 5708 && protection.percentage(true, 60) == 20);
    const bool request_idr = protection.tune(accept, start + 2600ms);
    assert(request_idr && protection.current_kbps() == 1902);
    assert(protection.percentage(true, 60) == 240 && protection.percentage(false, 10) == 200);
    const int large_key_fec = protection.percentage(true, 400);
    assert(large_key_fec == 155 && 100 + (100 * large_key_fec + 99) / 100 == 255);

    const int accepted = protection.manual(6000, accept);
    assert(accepted == 2000);
    // 收到控制心跳但没有视频流量时，没有可用于恢复的健康样本。
    for (int i = 0; i < 4; ++i) protection.ping(start + 3s + i * 300ms);
    protection.tune(accept, start + 4s);
    assert(protection.current_kbps() == 2000);
    for (int i = 0; i < 8; ++i) {
        const auto now = start + 5s + i * 300ms;
        protection.sent(200);
        protection.ping(now);
        protection.tune(accept, now);
        if (i == 3) assert(protection.percentage(false, 10) == 80);
    }
    assert(protection.current_kbps() == 6000 && protection.percentage(true, 60) == 20);
}
