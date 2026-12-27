// SPDX-License-Identifier: GPL-3.0-only
#include "playback.h"
#include <cstdio>

namespace oreach::windows::gap {
void Playback::attach() {
    try {
        session_ = std::make_shared<Session>(fps_);
        bridge_.setFrameSink(session_);
    } catch (const std::exception& e) {
        std::fprintf(stderr, "oreach framegen worker unavailable: %s\n", e.what());
    }
}
void Playback::detach() {
    bridge_.setFrameSink(nullptr);
    overlay_.hide();
    if (session_) {
        session_->stop();
        session_.reset();
    }
}
void Playback::refresh(const WindowSurface& surface) {
    auto layer = session_ ? session_->output(clock_us()) : nullptr;
    if (!layer) { overlay_.hide(); return; }
    SDL_Rect video = surface.rectangle();
    overlay_.show(std::move(layer), {video.x, video.y, video.x + video.w, video.y + video.h});
}
}
