// SPDX-License-Identifier: GPL-3.0-only
#include "moonlight_bridge.h"
// 原始源文件不变；在实际 send/receive 返回后挂接冻结 ABI 的元数据和事件。
#define avcodec_send_packet oreach::windows::observed_send_packet
#define avcodec_receive_frame oreach::windows::observed_receive_frame
#include "../vendor/moonlight-qt/app/streaming/video/ffmpeg.cpp"
#undef avcodec_send_packet
#undef avcodec_receive_frame
