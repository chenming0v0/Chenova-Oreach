// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "qt_types.h"
class Utils {
public:
    template<class T> static bool getEnvironmentVariableOverride(const char* name,T* value) {
        const char* text=std::getenv(name);if(!text)return false;
        char* end=nullptr;long parsed=std::strtol(text,&end,0);
        if(end==text || *end)return false;*value=static_cast<T>(parsed);return true;
    }
};
class WMUtils {
public:
    // Windows 不启用 GL/Vulkan；设备能力由实际 D3D renderer 探测。
    static bool isGpuSlow() { return false; }
};
