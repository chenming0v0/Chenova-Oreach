// SPDX-License-Identifier: GPL-3.0-only
#include <initguid.h>
#include "moonlight_observer.h"
#include "streaming/video/ffmpeg-renderers/d3d11va.h"
#include "d3d_guids.h"
// 此局部接点保留原 Present 调用和 hr；读回在提交前，统计在结果返回后。
#define Present(sync, flags) Present(oreach::windows::before_d3d11_present(m_SwapChain.Get(), (sync)), (flags)); oreach::windows::after_present(frame, hr)
#include "../vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/d3d11va.cpp"
#undef Present
