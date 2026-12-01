// SPDX-License-Identifier: GPL-3.0-only
#include "moonlight_observer.h"
#include "streaming/video/ffmpeg-renderers/sdlvid.h"
// 只观察原 renderer 已选定的帧与提交，不替换纹理上传、转换和渲染。
#define hasFrameFormatChanged(frame) hasFrameFormatChanged(oreach::windows::observe_render_frame(frame))
#define SDL_RenderPresent oreach::windows::observed_sdl_present
#include "../vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/sdlvid.cpp"
#undef SDL_RenderPresent
#undef hasFrameFormatChanged
