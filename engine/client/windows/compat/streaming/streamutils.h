// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <SDL.h>
class StreamUtils {
public:
    static void scaleSourceToDestinationSurface(SDL_Rect* src,SDL_Rect* dst) {
        int h=int(SDL_ceilf(float(dst->w)*src->h/src->w));
        int w=int(SDL_ceilf(float(dst->h)*src->w/src->h));
        if(h>dst->h){dst->x+=(dst->w-w)/2;dst->w=w;}
        else{dst->y+=(dst->h-h)/2;dst->h=h;}
    }
    static void screenSpaceToNormalizedDeviceCoords(SDL_FRect* r,int w,int h) {
        r->x=r->x/(w/2.0f)-1;r->y=r->y/(h/2.0f)-1;r->w/=w/2.0f;r->h/=h/2.0f;
    }
    static void screenSpaceToNormalizedDeviceCoords(SDL_Rect* src,SDL_FRect* dst,int w,int h) {
        *dst={float(src->x),float(src->y),float(src->w),float(src->h)};screenSpaceToNormalizedDeviceCoords(dst,w,h);
    }
    static int getDisplayRefreshRate(SDL_Window* w) {
        SDL_DisplayMode m{};int index=SDL_GetWindowDisplayIndex(w);
        bool exclusive=(SDL_GetWindowFlags(w)&SDL_WINDOW_FULLSCREEN_DESKTOP)==SDL_WINDOW_FULLSCREEN;
        int rc=exclusive?SDL_GetWindowDisplayMode(w,&m):SDL_GetCurrentDisplayMode(index<0?0:index,&m);
        return rc==0 && m.refresh_rate>0?m.refresh_rate:60;
    }
};
