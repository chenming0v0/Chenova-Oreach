// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "decoder_ffmpeg.h"
#include "renderer_d3d11.h"
#include <SDL.h>
#include <windows.h>
extern "C" {
#include <libswscale/swscale.h>
}
namespace oreach::windows {
class Renderer {
    std::unique_ptr<D3dRenderer> d3d_;
    HWND hwnd_ = nullptr;
    SDL_Window* window_ = nullptr;
    SDL_Renderer* renderer_ = nullptr;
    SDL_Texture* texture_ = nullptr;
    SwsContext* scaler_ = nullptr;
    int width_ = 0, height_ = 0;
    Uint32 pixel_ = 0;
    SDL_Rect rectangle_{};
    bool initialized_ = false;
public:
    ~Renderer();
    void open(HWND hwnd, bool d3d11);
    bool present(const Decoded& decoded, const std::wstring& screenshot = {});
    SDL_Window* window() const { return window_; }
    SDL_Rect rectangle() const { return rectangle_; }
    void invalidate();
    std::string name() const;
};
}
