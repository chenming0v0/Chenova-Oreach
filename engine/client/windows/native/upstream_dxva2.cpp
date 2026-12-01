// SPDX-License-Identifier: GPL-3.0-only
#include <initguid.h>
#include "moonlight_observer.h"
#include "streaming/video/ffmpeg-renderers/dxva2.h"
#define PresentEx(src, dst, window, dirty, flags) PresentEx(oreach::windows::before_d3d9_present(m_Device.Get(), (src)), (dst), (window), (dirty), (flags)); oreach::windows::after_present(frame, hr)
#include "../vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/dxva2.cpp"
#undef PresentEx
