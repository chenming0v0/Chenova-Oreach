// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <SDL.h>
namespace Overlay {
enum OverlayType { OverlayDebug, OverlayStatusUpdate, OverlayMax };
class IOverlayRenderer {
public: virtual ~IOverlayRenderer()=default; virtual void notifyOverlayUpdated(OverlayType type)=0;
};
// 调试信息通过冻结 ABI 的统计事件展示；当前 UI 不申请位图 overlay。
class OverlayManager {
    char text_[1024]{};
public:
    bool isOverlayEnabled(OverlayType) const { return false; }
    char* getOverlayText(OverlayType) { return text_; }
    int getOverlayMaxTextLength() const { return sizeof(text_); }
    void setOverlayTextUpdated(OverlayType) {}
    SDL_Surface* getUpdatedOverlaySurface(OverlayType) { return nullptr; }
    void setOverlayRenderer(IOverlayRenderer*) {}
};
}
