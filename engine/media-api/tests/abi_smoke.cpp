// SPDX-License-Identifier: AGPL-3.0-only
#include "oreach_media_v1.h"
#include <type_traits>
static_assert(std::is_standard_layout<oreach_media_video_frame_v1>::value, "视频帧必须为标准布局");
static_assert(std::is_trivially_copyable<oreach_media_video_sink_v1>::value, "回调表必须可按值复制");
int oreach_media_abi_cpp_smoke() { return OREACH_MEDIA_ABI_VERSION; }
