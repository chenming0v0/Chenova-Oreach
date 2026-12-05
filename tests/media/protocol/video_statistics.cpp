// SPDX-License-Identifier: AGPL-3.0-only
#include "../../../engine/media-client/native/video_statistics.h"
#include <cassert>
#include <iostream>
int main() {
    om::VideoPacketStatistics ordered;
    assert(!ordered.loss_percent());
    for(unsigned n=0;n<3000;++n) ordered.receive(static_cast<uint16_t>(n));
    assert(ordered.loss_percent()==0.0f);
    om::VideoPacketStatistics reordered;
    reordered.receive(65000);
    for(unsigned n=1;n<4000;n+=2) {
        reordered.receive(static_cast<uint16_t>(65000+n+1));
        reordered.receive(static_cast<uint16_t>(65000+n));
        reordered.receive(static_cast<uint16_t>(65000+n));
    }
    assert(reordered.loss_percent()==0.0f);
    om::VideoPacketStatistics gap;
    for(unsigned n=0;n<1024;++n) if(n!=10) gap.receive(static_cast<uint16_t>(n));
    assert(!gap.loss_percent());
    for(unsigned n=1024;n<2048;++n) gap.receive(static_cast<uint16_t>(n));
    assert(gap.loss_percent()==100.0f/1024.0f);
    om::VideoPacketStatistics fresh;
    fresh.receive(0); assert(!fresh.loss_percent());
    std::cout << "4 video packet statistics scenarios passed\n";
}
