// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "window_surface.h"
#include "windows_control.h"
#include <array>
namespace oreach::windows {
class WindowInput {
    Events events_;
    oreach_windows_input_v1 callback_ = nullptr;
    void* userdata_ = nullptr;
    std::array<bool, 256> keys_{};
    std::array<bool, 6> buttons_{};
    bool enabled_ = false, focused_ = false;
    void send(const std::string& event);
public:
    explicit WindowInput(Events events) : events_(events) {}
    void configure(bool enabled, oreach_windows_input_v1 callback, void* userdata);
    void handle(const SDL_Event& event, WindowSurface& renderer, int video_width, int video_height);
    void release();
    void focus(bool focused) { focused_ = focused; }
};
}
