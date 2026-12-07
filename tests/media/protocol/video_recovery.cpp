// SPDX-License-Identifier: AGPL-3.0-only
#include "../../../engine/media-client/native/video_recovery.h"
#include <cassert>
#include <iostream>
int main() {
    om::VideoRecovery startup;
    assert(!startup.request(2'000'000,0,0,0));
    assert(!startup.request(2'000'000,1'000'000,2'000'000,0));
    assert(startup.request(2'500'000,1'000'000,2'500'000,0));
    assert(!startup.request(3'000'000,1'000'000,3'000'000,0));
    assert(startup.request(4'500'000,1'000'000,4'500'000,0));
    assert(!startup.request(6'500'000,1'000'000,4'500'000,0));
    om::VideoRecovery playing;
    assert(!playing.request(8'000'000,1'000'000,8'000'000,7'500'000));
    assert(playing.request(9'000'000,1'000'000,9'000'000,7'500'000));
    assert(!playing.request(10'000'000,1'000'000,10'000'000,9'900'000));
    assert(playing.request(12'000'000,1'000'000,12'000'000,9'900'000));
    std::cout << "startup, stalled playback, retry limit, disconnected path and recovered stream passed\n";
}
