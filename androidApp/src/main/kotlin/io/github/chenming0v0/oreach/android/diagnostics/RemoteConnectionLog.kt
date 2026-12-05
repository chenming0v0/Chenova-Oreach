// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val codePattern = Regex("[a-z][a-z0-9_]{0,47}")
internal fun diagnosticCode(value: String?): String? = value?.takeIf(codePattern::matches)

internal fun Throwable.diagnosticFailure(): String =
    if (this is CancellationException) "cancelled"
    else diagnosticCode(message?.substringBefore(':', "")) ?: javaClass.simpleName

private fun diagnosticObject(raw: String): JsonObject? = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
private fun JsonObject.code(key: String): String? = diagnosticCode((this[key] as? JsonPrimitive)?.contentOrNull)

/** 轮询只记录状态变化，字段取自协议枚举和错误码。 */
internal class RemoteConnectionLog(private val record: (String, Boolean) -> Unit) {
    private val lastPoll = mutableMapOf<String, String>()

    fun begin(operation: String, payload: String): String? {
        val step = when (operation) {
            "connect", "disconnect", "status" -> operation
            "tailnet_media" -> when (val action = diagnosticObject(payload)?.code("op")) {
                "get", "accept", "reject", "cancel" -> "tailnet.$action"
                else -> null
            }
            else -> null
        } ?: return null
        if (!step.isPoll()) {
            if (step == "connect" || step == "tailnet.accept") synchronized(this) { lastPoll.clear() }
            record("remote.$step.begin", false)
        }
        return step
    }

    fun completed(step: String, raw: String) {
        val reply = diagnosticObject(raw)
        val status = reply?.code("status") ?: "unknown"
        val state = reply?.code("state")
        val source = reply?.code("source")
        val role = reply?.code("role")
        val error = (reply?.get("error") as? JsonObject)?.code("code") ?: reply?.code("error")
        val event = buildString {
            append("remote.$step.result status=$status")
            state?.let { append(" state=$it") }
            source?.let { append(" source=$it") }
            role?.let { append(" role=$it") }
            error?.let { append(" code=$it") }
        }
        emit(step, event, error != null || status in setOf("media_terminated", "failed", "error", "disconnected", "closed"),
            skipInitial = step == "status" && status == "idle" && error == null)
    }

    fun failed(step: String, failure: Throwable) {
        emit(step, "remote.$step.failed code=${failure.diagnosticFailure()} exception=${failure.javaClass.simpleName}", true)
    }

    @Synchronized private fun emit(step: String, event: String, durable: Boolean, skipInitial: Boolean = false) {
        if (step.isPoll()) {
            val previous = lastPoll.put(step, event)
            if (previous == event || (previous == null && skipInitial)) return
        }
        record(event, durable)
    }

    private fun String.isPoll() = this == "status" || this == "tailnet.get"
}
