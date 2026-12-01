// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "window_input.h"
#include "moonlight_bridge.h"
#include <future>
#include <thread>
namespace oreach::windows {
class Video {
    HWND hwnd_;Events events_;Counters& counters_;
    WindowInput input_;
    std::mutex control_;
    oreach_media_video_format_v1 format_{};
    StreamObservation observation_;
    std::unique_ptr<MoonlightBridge> bridge_;
    std::thread thread_;
    std::atomic<bool> stopping_{true},started_{false};
    bool configured_=false,hardware_=false;
    void run(std::promise<void> ready) noexcept;
public:
    Video(HWND hwnd,Events events,Counters& counters) : hwnd_(hwnd),events_(events),counters_(counters),input_(events) {}
    ~Video();
    void options(bool hardware,bool native_input,oreach_windows_input_v1 callback,void* userdata);
    void setup(const oreach_media_video_format_v1& format);
    void start();
    int submit(const oreach_media_video_frame_v1& frame);
    void stop() noexcept;
    void cleanup();
    bool clean();
    void readback(const std::wstring& path);
    StreamObservationSnapshot observation() const { return observation_.snapshot(); }
};
}
