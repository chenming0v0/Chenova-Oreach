// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "streaming/video/overlaymanager.h"
class Session {
    Overlay::OverlayManager overlay_;
public:
    static Session* get() { static Session session;return &session; }
    Overlay::OverlayManager& getOverlayManager() { return overlay_; }
    void flushWindowEvents() { SDL_PumpEvents();SDL_FlushEvent(SDL_WINDOWEVENT); }
};
