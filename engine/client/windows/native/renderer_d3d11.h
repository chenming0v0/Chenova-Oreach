// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "decoder_ffmpeg.h"
#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>
#include <SDL.h>
extern "C" {
#include <libswscale/swscale.h>
}
namespace oreach::windows {
class D3dRenderer {
    HWND hwnd_;
    ID3D11Device* device_ = nullptr;
    ID3D11DeviceContext* context_ = nullptr;
    IDXGISwapChain* swapchain_ = nullptr;
    SwsContext* scaler_ = nullptr;
    int width_ = 0, height_ = 0;
    std::vector<uint8_t> pixels_;
public:
    explicit D3dRenderer(HWND hwnd);
    ~D3dRenderer();
    bool present(const Decoded& frame, SDL_Rect& rectangle, const std::wstring& screenshot);
};
void save_surface_bmp(SDL_Surface* surface, const std::wstring& path);
}
