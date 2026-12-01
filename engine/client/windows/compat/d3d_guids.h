// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#ifdef __MINGW32__
#include <dxva.h>
#include <type_traits>
// mingw-w64 的该枚举没有 SDK 的复合位运算；模板让新版 SDK 自带重载优先。
template<class T, std::enable_if_t<std::is_same_v<T,D3D11_FENCE_FLAG>,int> = 0>
inline T& operator|=(T& a,T b) { return a=static_cast<T>(static_cast<unsigned>(a)|static_cast<unsigned>(b)); }
// mingw-w64 在 dxva.h 提供相同 GUID；补齐 Windows SDK 使用的 D3D11 名称。
#define D3D11_DECODER_PROFILE_AV1_VLD_PROFILE0 DXVA_ModeAV1_VLD_Profile0
#define D3D11_DECODER_PROFILE_AV1_VLD_PROFILE1 DXVA_ModeAV1_VLD_Profile1
#endif
