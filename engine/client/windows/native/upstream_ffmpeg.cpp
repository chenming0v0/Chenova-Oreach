// SPDX-License-Identifier: GPL-3.0-only
#include "moonlight_bridge.h"
// 原始源文件不变；在 codec open/send/receive 接点传递冻结 ABI 的帧身份与事件。
#define avcodec_open2 oreach::windows::observed_open_codec
#define avcodec_send_packet oreach::windows::observed_send_packet
#define avcodec_receive_frame oreach::windows::observed_receive_frame
#include "../vendor/moonlight-qt/app/streaming/video/ffmpeg.cpp"
#undef avcodec_send_packet
#undef avcodec_open2
#undef avcodec_receive_frame
