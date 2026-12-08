// SPDX-License-Identifier: AGPL-3.0-only
#pragma once

// 触摸模拟主机不绘制鼠标；只请求客户端显示光标，不发送 Windows 光标切换消息。
#define OREACH_TOUCH_CURSOR_FEATURE 0x10000000u
