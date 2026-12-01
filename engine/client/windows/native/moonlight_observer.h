// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "moonlight_bridge.h"
#include <SDL.h>
#include <d3d11.h>
#include <dxgi.h>
#include <d3d9.h>
namespace oreach::windows {
void observerWindow(HWND window);
AVFrame* observe_render_frame(AVFrame* frame);
void observed_sdl_present(SDL_Renderer* renderer) noexcept;
UINT before_d3d11_present(IDXGISwapChain* chain,UINT interval) noexcept;
const RECT* before_d3d9_present(IDirect3DDevice9* device,const RECT* source) noexcept;
void after_present(AVFrame* frame,HRESULT result) noexcept;
}
