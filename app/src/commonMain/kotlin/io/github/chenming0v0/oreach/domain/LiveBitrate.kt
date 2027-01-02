// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

/** 只在对端明确返回 unsupported 时允许退回完整切换。超时保持当前画面。 */
internal suspend fun requestLiveBitrate(
    transport: CurrentStreamTransport, change: CurrentStreamSubmission, pollMillis: Long,
): StreamChangeResult? {
    val key = change.key
    var raw = transport.request("media.bitrate.set", CurrentStreamRequests.change(change))
    while (true) {
        val reply = CurrentStreamJson.objectValue(raw)
        check(reply["request_id"]?.jsonPrimitive?.content == key.requestId &&
            reply["stream_revision"]?.jsonPrimitive?.content?.toULongOrNull() == key.fromStreamRevision &&
            reply["budget_kbps"]?.jsonPrimitive?.content?.toUIntOrNull() == change.options.bitrateKbps) { "码率回执与当前请求不匹配" }
        when (reply["status"]?.jsonPrimitive?.content) {
            "applied" -> {
                check((reply["encoder_kbps"]?.jsonPrimitive?.intOrNull ?: 0) > 0) { "编码器未确认视频目标码率" }
                return StreamChangeResult.AppliedInPlace
            }
            "unsupported" -> return null
            "failed" -> return StreamChangeResult.Failed(reply.getValue("detail").jsonPrimitive.content)
            "pending" -> delay(pollMillis)
            else -> error("未知的实时码率回执")
        }
        raw = transport.request("media.bitrate.status", CurrentStreamRequests.status(key.attempt, key.target, key.requestId))
    }
}
