// SPDX-License-Identifier: GPL-3.0-only
#pragma once

// 受控 Sunshine 在 RTSP DESCRIBE 中公布此能力。两个无负载消息走可靠鼠标通道。
#define OREACH_LOCAL_CURSOR_FEATURE 0x20000000u
#define OREACH_CURSOR_LOCAL_MAGIC   0x434f5201u
#define OREACH_CURSOR_HOST_MAGIC    0x434f5202u

#ifdef __cplusplus
extern "C" {
#endif
int oreach_send_cursor_mode(int local);
#ifdef __cplusplus
}
#endif
