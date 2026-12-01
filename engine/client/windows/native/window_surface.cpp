// SPDX-License-Identifier: GPL-3.0-only
#include "window_surface.h"
#include "streaming/streamutils.h"
namespace oreach::windows {
WindowSurface::~WindowSurface() {
    // SDL foreign window 仅销毁包装；HWND 继续由壳持有。
    if(window_)SDL_DestroyWindow(window_);
    if(initialized_)SDL_QuitSubSystem(SDL_INIT_VIDEO|SDL_INIT_EVENTS);
}
void WindowSurface::open(HWND hwnd,int width,int height) {
    SDL_SetMainReady();
    require(SDL_InitSubSystem(SDL_INIT_VIDEO|SDL_INIT_EVENTS)==0,-12,11,"SDL video initialization failed");
    initialized_=true;width_=width;height_=height;
    window_=SDL_CreateWindowFrom(hwnd);
    require(window_!=nullptr,-12,11,"SDL HWND wrapping failed");
}
SDL_Rect WindowSurface::rectangle() const {
    SDL_Rect src{0,0,width_,height_},dst{};
    SDL_GetWindowSizeInPixels(window_,&dst.w,&dst.h);
    if(dst.w>0 && dst.h>0)StreamUtils::scaleSourceToDestinationSurface(&src,&dst);
    return dst;
}
}
