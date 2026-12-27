// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "overlay.h"
#include "../moonlight_bridge.h"
#include "../window_surface.h"

namespace oreach::windows::gap {
class Playback {
    MoonlightBridge& bridge_;
    Overlay overlay_;
    int fps_;
    std::shared_ptr<Session> session_;
public:
    Playback(MoonlightBridge& bridge, HWND window, int fps) : bridge_(bridge), overlay_(window), fps_(fps) { attach(); }
    ~Playback() { detach(); }
    void attach();
    void detach();
    void refresh(const WindowSurface& surface);
};
}
