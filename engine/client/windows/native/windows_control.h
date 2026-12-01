// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "oreach_media_v1.h"
// 本模块本机辅助接口，不扩展冻结合同，不通过网络传递函数指针。
#ifdef __cplusplus
extern "C" {
#endif
typedef int32_t (OREACH_MEDIA_CALL *oreach_windows_input_v1)(void*, const oreach_media_bytes_v1*, oreach_media_error_v1*);
int32_t OREACH_MEDIA_CALL oreach_windows_sinks_options_v1(uint64_t owner, uint32_t hardware, uint32_t muted, uint32_t native_input, oreach_windows_input_v1 input, void* userdata, oreach_media_error_v1* error);
int32_t OREACH_MEDIA_CALL oreach_windows_sinks_set_volume_v1(uint64_t media_id, uint64_t generation, uint32_t percent, oreach_media_error_v1* error);
int32_t OREACH_MEDIA_CALL oreach_windows_sinks_readback_v1(uint64_t owner, const oreach_media_bytes_v1* utf8_path, oreach_media_error_v1* error);
int32_t OREACH_MEDIA_CALL oreach_windows_sinks_observation_v2(uint64_t owner, oreach_media_buffer_v1* output, oreach_media_error_v1* error);
#ifdef __cplusplus
}
#endif
