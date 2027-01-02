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

data class Notice(val code: String, val message: String, val remoteCode: String? = null)

// 不把可能包含密码、邀请或身份材料的原生异常原文直接呈现在界面或日志中。
internal fun noticeFor(error: Throwable): Notice = noticeForCode(
    (error as? InputFailure)?.code ?: listOf(
        "tailnet_service_unreachable", "tailnet_service_timeout", "busy", "authorization_expired", "duplicate_request", "transport_closed", "not_found", "challenge_expired", "stale_generation", "surface_lost", "capture_revoked", "decoder_unavailable", "queue_full", "port_in_use",
        "route_expired", "route_unavailable", "source_mismatch", "official_not_configured", "device_configuration", "self_target",
        "assistance_credentials", "assistance_unavailable",
        "state_conflict", "session_expired", "device_offline", "authorization_denied", "network_not_initialized", "invalid_state", "cancelled",
        "identity_changed", "invitation_expired", "invalid_input", "invalid_response",
        "registration_closed", "registration_unavailable", "username_taken", "invite_invalid",
        "timeout", "unavailable", "unsupported", "permission_denied", "invalid_credentials",
        "certificate", "fingerprint", "unauthorized", "rate_limited", "io",
    ).firstOrNull { Regex("(?i)(?:^|[^a-z_])$it(?:$|[^a-z_])").containsMatchIn(error.message.orEmpty()) }
    ?: "unavailable",
)

internal fun noticeForCode(code: String): Notice = Notice(code, when (code) {
    "tailnet_service_unreachable" -> "无法连接对方的 TS 远控服务。请确认对方设备已打开辰夕易达并登录，且 Tailnet 访问规则允许连接。"
    "tailnet_service_timeout" -> "连接对方的 TS 远控服务超时。请确认对方设备已打开辰夕易达、双方 Tailscale 网络正常，且 Tailnet 访问规则允许连接。"
    "busy" -> "媒体资源仍在回收，请重试停止后再连接。"
    "stale_generation" -> "媒体授权已失效，请停止后重新申请。"
    "surface_lost", "capture_revoked" -> "画面或屏幕共享权限已撤销，请重新授权。"
    "decoder_unavailable" -> "当前设备无法解码所选画面格式。"
    "queue_full" -> "媒体队列已满，正在停止会话。"
    "port_in_use" -> "媒体端口被占用，请停止后重新申请连接。"
    "identity_changed" -> "对端身份与邀请不一致，请向对端重新核对邀请。"
    "invitation_expired" -> "邀请已过期，请让对端重新创建。"
    "assistance_credentials" -> "设备 ID 或验证码不正确，请核对后重试。"
    "assistance_unavailable" -> "本机的远程协助服务不可用。请刷新设备状态，若仍失败，请确认服务器支持远程协助。"
    "self_target" -> "这是本机，请在另一台设备上发起连接。"
    "invalid_input" -> "输入格式不正确，请检查地址、邀请或账号信息。"
    "registration_username" -> "用户名须为 3–32 位小写英文字母、数字或下划线，例如 chenlin。"
    "registration_password_length" -> "密码须为 10–128 位。"
    "registration_password_uppercase" -> "密码须包含至少一个大写英文字母（A–Z）。"
    "registration_password_lowercase" -> "密码须包含至少一个小写英文字母（a–z）。"
    "registration_password_symbol" -> "密码须包含至少一个英文符号，例如 . 或 !；空格不算。"
    "registration_closed" -> "此服务器已关闭注册，请联系管理员或选择其他服务器。"
    "registration_unavailable" -> "此服务器未启用账号服务，暂时无法注册。"
    "username_taken" -> "这个用户名已被使用，请更换后重试。"
    "invite_invalid" -> "邀请码无效或已使用，请核对后重试。"
    "invalid_response" -> "引擎返回的数据不符合接口契约，请更新匹配的引擎。"
    "timeout" -> "请求超时，请检查双方网络、防火墙和邀请有效期后重试。"
    "unsupported" -> "当前引擎尚未实现这项能力。"
    "permission_denied" -> "当前账号或系统权限不允许此操作。"
    "route_expired" -> "线路已过期，请刷新并重新选择。"
    "route_unavailable" -> "所选线路已不可用，请检查目标与账号并刷新。"
    "source_mismatch" -> "引擎线路来源与当前账号配置不一致，已阻止连接。"
    "official_not_configured" -> "官方来源尚未在可信平台入口配置，请完成官方地址装配。"
    "device_configuration" -> "请先填写本机名称并选择实际系统，再注册设备。"
    "state_conflict" -> "会话状态或身份已变化，请刷新并重新确认。"
    "session_expired", "authorization_expired" -> "会话授权已过期，请刷新线路并重新申请。"
    "duplicate_request" -> "这次申请已使用，请刷新线路并重新确认。"
    "transport_closed" -> "伙伴通路已关闭，请刷新线路后重新申请。"
    "not_found" -> "会话已不存在，请刷新当前请求。"
    "device_offline" -> "目标设备离线或正在准备远控，请稍后刷新线路。"
    "authorization_denied" -> "会话已拒绝、关闭或授权不匹配。"
    "invalid_state" -> "引擎正在处理上一项操作，请稍后重试。"
    "cancelled" -> "操作已取消。"
    "network_not_initialized" -> "平台尚未提供真实网卡状态。"
    "invalid_credentials", "unauthorized" -> "账号会话无效，请检查账号密码或重新登录。"
    "certificate", "fingerprint" -> "服务器证书验证失败，请核对部署端证书与指纹。"
    "rate_limited" -> "请求过于频繁，请稍后重试。"
    "io" -> "网络或存储操作失败，请检查连接及系统安全存储。"
    else -> "引擎当前不可用，请检查原生库加载、系统权限及网络状态。"
})
