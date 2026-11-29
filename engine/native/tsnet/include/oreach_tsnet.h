/* SPDX-License-Identifier: AGPL-3.0-only */
#ifndef OREACH_TSNET_H
#define OREACH_TSNET_H
#include <stdint.h>
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif
/* 返回字符串属于本库，必须使用 oreach_tsnet_free 释放。 */
uint32_t oreach_tsnet_abi_version(void);
char *oreach_tsnet_call(const char *json, size_t length);
void oreach_tsnet_free(char *value);
void oreach_tsnet_close(uint64_t handle);
/* 同一句柄允许一读一写并发。长度上限 65536，UDP 发送上限 65507。 */
char *oreach_tsnet_read(uint64_t handle, uint8_t *buffer, size_t capacity,
                      uint32_t timeout_ms, uint64_t cancel_id);
char *oreach_tsnet_write(uint64_t handle, const uint8_t *data, size_t length,
                       const char *to, size_t to_length,
                       uint32_t timeout_ms, uint64_t cancel_id);
/* ABI v1追加入口：TCP FIN保留读方向，重复成功调用幂等；UDP返回unsupported。
 * 与write共享排队预算，结果使用相同JSON envelope并由oreach_tsnet_free释放。 */
char *oreach_tsnet_shutdown_write(uint64_t handle, uint32_t timeout_ms, uint64_t cancel_id);
#ifdef __cplusplus
}
#endif
#endif
