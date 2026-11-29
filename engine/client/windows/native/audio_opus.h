// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include <SDL.h>
#include <opus_multistream.h>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <thread>
#include <vector>
namespace oreach::windows {
class Audio {
    Events events_; Counters& counters_;
    std::mutex mutex_, control_;
    std::condition_variable wake_;
    std::deque<std::vector<uint8_t>> packets_;
    std::vector<float> ring_;
    size_t read_ = 0, used_ = 0;
    SDL_AudioDeviceID device_ = 0;
    OpusMSDecoder* decoder_ = nullptr;
    oreach_media_audio_format_v1 format_{};
    std::thread worker_;
    std::atomic<bool> stopping_{true};
    bool initialized_ = false, configured_ = false, muted_ = false;
    static void SDLCALL consume(void* userdata, Uint8* stream, int len) noexcept;
    void run() noexcept;
public:
    Audio(Events e, Counters& c) : events_(e), counters_(c) {}
    ~Audio();
    void muted(bool value);
    void setup(const oreach_media_audio_format_v1& f);
    void start();
    void submit(const oreach_media_audio_packet_v1& p);
    void stop() noexcept;
    void cleanup();
    bool clean();
};
}
