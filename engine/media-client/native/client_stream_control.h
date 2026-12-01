// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "oreach_media_v1.h"

#ifdef __cplusplus
extern "C" {
#endif

// 可选私有扩展；新句柄配置后核验既有身份，不创建配对attempt。
int32_t OREACH_MEDIA_CALL oreach_media_client_revalidate_pairing_v2(
    uint64_t handle, oreach_media_error_v1* error);

#ifdef __cplusplus
}
#endif
