// SPDX-License-Identifier: GPL-3.0-only
#pragma once
// 只重命名 DLL 内部桥符号，防止与 media-client 的真实网络 common-c 混接。
#define LiGetMicroseconds oreach_ml_microseconds
#define LiCompleteVideoFrame oreach_ml_complete_frame
#define LiWaitForNextVideoFrame oreach_ml_wait_frame
#define LiPollNextVideoFrame oreach_ml_poll_frame
#define LiWakeWaitForVideoFrame oreach_ml_wake_frame
#define LiRequestIdrFrame oreach_ml_request_idr
#define LiGetHdrMetadata oreach_ml_hdr_metadata
#define LiGetEstimatedRttInfo oreach_ml_rtt
#define LiGetCurrentHostDisplayHdrMode oreach_ml_hdr_mode
#include "../vendor/moonlight-common-c/src/Limelight.h"
