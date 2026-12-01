// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import kotlinx.serialization.json.JsonObject

/** 只连接本次不可变 attempt；配置状态与版本全部由公共 owner 维护。 */
internal class WindowsStreamConfiguration(
    private val owner: StreamConfigurationOwner,
    private val attempt: StreamStartAttempt,
) {
    private var stage = "授权与画面挂载"

    fun options(offer: String, authorization: MediaAuthorization, local: JsonObject, audioEnabled: Boolean): String {
        stage = "流配置校验"
        val capability = WindowsStreamCapabilities.read(offer, authorization, local, attempt.key)
        check(owner.capabilities(attempt.key, capability)) { "本次流配置已失效。" }
        StreamConfigurationPolicy.validateForStart(attempt.preference, capability)?.let { reason ->
            val details = capability.modes.filter { it.mode == attempt.preference.mode }
                .mapNotNull { it.unsupportedReason }.distinct().joinToString("；")
            error("unsupported: $reason${if (details.isEmpty()) "" else "；$details"}")
        }
        stage = "原生启动"
        return clientOptions(attempt.preference, audioEnabled)
    }

    fun submitted(target: MediaTarget) { owner.submitted(attempt.key, target) }
    fun streaming(target: MediaTarget) { owner.streaming(attempt.key, target) }
    fun failed(error: Throwable) { owner.failed(attempt.key, "$stage：${error.message ?: "媒体启动失败"}") }
    fun failed(reason: String) { owner.failed(attempt.key, reason) }
    fun closed() { owner.closed(attempt.key) }
}
