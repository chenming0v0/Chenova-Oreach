// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "motion.h"

namespace oreach::windows::gap {
// 自动模式先尝试 AMD 和 NVIDIA，按独立显存排序。指定厂商时仅枚举该厂商设备。
NextAccelerator hardwareBackends(const char* preference);
}
