// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "window_input.h"
#include <condition_variable>
#include <deque>
#include <future>
#include <mutex>
#include <thread>
namespace oreach::windows {
class Video {
    HWND hwnd_; Events events_; Counters& counters_;
    Decoder decoder_; WindowInput input_;
    oreach_media_video_format_v1 format_{};
    std::mutex control_, mutex_;
    std::condition_variable wake_;
    std::deque<AccessUnit> packets_;
    std::deque<Decoded> frames_;
    std::thread decode_thread_, render_thread_;
    std::atomic<bool> stopping_{true}, started_{false};
    bool configured_ = false, hardware_ = false, need_key_ = true;
    uint64_t epoch_ = 0;
    std::wstring screenshot_;
    void decode_loop() noexcept;
    void render_loop(std::promise<void> ready) noexcept;
    void stats(const char* decoder_name, uint64_t pts, uint64_t time);
public:
    Video(HWND hwnd, Events e, Counters& c) : hwnd_(hwnd), events_(e), counters_(c), input_(e) {}
    ~Video();
    void options(bool hardware, bool native_input, oreach_windows_input_v1 callback, void* userdata);
    void setup(const oreach_media_video_format_v1& f);
    void start();
    int submit(const oreach_media_video_frame_v1& f);
    void stop() noexcept;
    void cleanup();
    bool clean();
    void readback(const std::wstring& path);
};
}
