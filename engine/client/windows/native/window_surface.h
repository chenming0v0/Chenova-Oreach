// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include <SDL.h>
#include <windows.h>
namespace oreach::windows {
// 窗口包装和输入坐标只依赖几何信息，像素呈现由 Moonlight 持有。
class WindowSurface {
    SDL_Window* window_=nullptr;
    bool initialized_=false;
    int width_=0,height_=0;
public:
    ~WindowSurface();
    void open(HWND hwnd,int width,int height);
    SDL_Window* window() const { return window_; }
    SDL_Rect rectangle() const;
};
}
