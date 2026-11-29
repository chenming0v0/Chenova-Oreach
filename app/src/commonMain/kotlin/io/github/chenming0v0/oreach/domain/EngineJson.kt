// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

internal fun parseObject(raw: String): JsonObject =
    Json.parseToJsonElement(raw) as? JsonObject ?: throw InputFailure("invalid_response")

internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.requiredText(key: String): String =
    text(key)?.takeIf { it.isNotBlank() } ?: throw InputFailure("invalid_response")
internal fun JsonObject.flag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.number(key: String): Double? = (get(key) as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.integer(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
internal class InputFailure(val code: String) : IllegalArgumentException(code)

data class Notice(val code: String, val message: String)

// 不把可能包含密码、邀请或身份材料的原生异常原文直接呈现在界面或日志中。
internal fun noticeFor(error: Throwable): Notice = noticeForCode(
    (error as? InputFailure)?.code ?: listOf(
        "identity_changed", "invitation_expired", "invalid_input", "invalid_response",
        "timeout", "unavailable", "unsupported", "permission_denied", "invalid_credentials",
        "certificate", "fingerprint", "unauthorized", "rate_limited", "io",
    ).firstOrNull { Regex("(?i)(?:^|[^a-z_])$it(?:$|[^a-z_])").containsMatchIn(error.message.orEmpty()) }
    ?: "unavailable",
)

internal fun noticeForCode(code: String): Notice = Notice(code, when (code) {
    "identity_changed" -> "对端身份与邀请不一致，请向对端重新核对邀请。"
    "invitation_expired" -> "邀请已过期，请让对端重新创建。"
    "invalid_input" -> "输入格式不正确，请检查地址、邀请或账号信息。"
    "invalid_response" -> "引擎返回的数据不符合接口契约，请更新匹配的引擎。"
    "timeout" -> "请求超时，请检查双方网络、防火墙和邀请有效期后重试。"
    "unsupported" -> "当前引擎尚未实现这项能力。"
    "permission_denied" -> "系统未授予本地网络权限，请在系统设置中允许后重试。"
    "invalid_credentials", "unauthorized" -> "账号会话无效，请检查账号密码或重新登录。"
    "certificate", "fingerprint" -> "服务器证书验证失败，请核对部署端证书与指纹。"
    "rate_limited" -> "请求过于频繁，请稍后重试。"
    "io" -> "网络或存储操作失败，请检查连接及系统安全存储。"
    else -> "引擎当前不可用，请检查原生库加载、系统权限及网络状态。"
})
