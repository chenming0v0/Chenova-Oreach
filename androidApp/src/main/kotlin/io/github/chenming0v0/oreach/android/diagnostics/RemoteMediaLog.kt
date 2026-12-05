// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import kotlinx.serialization.json.*

private val diagnosticNumber = Regex("-?[0-9]{1,20}(?:\\.[0-9]{1,8})?")

/** 只输出诊断字段白名单，不记录输入正文、身份、地址或错误原文中的凭据。 */
internal fun JsonObject.diagnosticFields(codes: List<String> = emptyList(), numbers: List<String> = emptyList()): String = buildString {
    codes.forEach { name -> code(name)?.let { append(" $name=$it") } }
    numbers.forEach { name ->
        (get(name) as? JsonPrimitive)?.contentOrNull?.takeIf(diagnosticNumber::matches)?.let { append(" $name=$it") }
    }
}

private fun JsonObject.targetFields(): String = diagnosticFields(numbers = listOf("media_id", "generation"))
private fun JsonObject.errorFields(): String = diagnosticFields(codes = listOf("code", "stage"), numbers = listOf("upstream_code")) +
    ((get("retryable") as? JsonPrimitive)?.booleanOrNull?.let { " retryable=$it" } ?: "")

/** 在原有快照/事件轮询上采样；错误和终态立即落盘，正常统计最多每五秒一条。 */
internal class RemoteMediaLog(
    private val record: (String, Boolean) -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var lastTarget = ""
    private var lastStatus = ""
    private var lastStatisticsAt: Long? = null
    private var lastEvent: ULong = 0u
    private var lastGap: ULong? = null

    @Synchronized fun completed(operation: String, raw: String) {
        val value = diagnosticObject(raw) ?: return
        when (operation) {
            "media.snapshot" -> snapshot(value)
            "media.events" -> events(value)
        }
    }

    private fun snapshot(value: JsonObject) {
        val target = (value["context"] as? JsonObject)?.targetFields().orEmpty()
        if (target != lastTarget) {
            lastTarget = target
            lastStatus = ""
            lastStatisticsAt = null
        }
        val phase = value.code("phase") ?: "unknown"
        val failure = value["error"] as? JsonObject
        val status = "remote.media.snapshot$target phase=$phase" + failure?.errorFields().orEmpty()
        val changed = lastStatus != status
        val terminal = phase in setOf("stopping", "closed") || failure != null
        if (changed) {
            lastStatus = status
            record(status, terminal)
        }
        val now = nowMs()
        if (lastStatisticsAt == null || now - requireNotNull(lastStatisticsAt) >= 5_000 || (changed && terminal)) {
            lastStatisticsAt = now
            val stats = value["statistics"] as? JsonObject ?: return
            val reception = stats["reception"] as? JsonObject
            record("remote.media.statistics$target phase=$phase" + stats.diagnosticFields(
                numbers = listOf("frames_received", "frames_decoded", "frames_presented", "audio_packets_received",
                    "audio_frames_decoded", "audio_frames_played", "video_packets_dropped", "video_queue_age_us")) +
                reception?.diagnosticFields(numbers = listOf("width", "height", "round_trip_ms", "packet_loss_percent")).orEmpty(), terminal)
        }
    }

    private fun events(value: JsonObject) {
        val next = (value["next_after_seq"] as? JsonPrimitive)?.contentOrNull?.toULongOrNull()
        if ((value["gap"] as? JsonPrimitive)?.booleanOrNull == true && next != null && next != lastGap) {
            lastGap = next
            record("remote.media.events_gap next_seq=$next", true)
        }
        for (item in value["events"] as? JsonArray ?: return) {
            val entry = item as? JsonObject ?: continue
            val seq = (entry["seq"] as? JsonPrimitive)?.contentOrNull?.toULongOrNull() ?: continue
            if (seq <= lastEvent) continue
            lastEvent = seq
            val event = entry["event"] as? JsonObject ?: continue
            val kind = event.code("kind") ?: continue
            if (kind !in setOf("error", "closed", "phase_changed", "operation_completed")) continue
            val target = (entry["context"] as? JsonObject)?.targetFields().orEmpty()
            val operation = event["operation"] as? JsonObject
            val error = (event["error"] as? JsonObject) ?: (operation?.get("error") as? JsonObject)
            if (kind == "operation_completed" && error == null) continue
            record("remote.media.event seq=$seq$target kind=$kind" +
                event.diagnosticFields(codes = listOf("phase", "reason")) + error?.errorFields().orEmpty(),
                error != null || kind == "closed")
        }
    }

    @Synchronized fun failed(operation: String, payload: String, failure: Throwable) {
        if (!operation.startsWith("media.") || diagnosticCode(operation.removePrefix("media.").replace('.', '_')) == null) return
        val request = diagnosticObject(payload)
        val detail = failure.message.orEmpty().let { if (it.startsWith("{")) it else it.substringAfter(", detail=", "") }
        val structured = diagnosticObject(detail)?.get("error") as? JsonObject
        val inputCount = (request?.get("events") as? JsonArray)?.size
        record("remote.media.request_failed operation=$operation" + request?.targetFields().orEmpty() +
            (structured?.errorFields() ?: " code=${failure.diagnosticFailure()}") +
            (inputCount?.let { " input_count=$it" } ?: ""), true)
    }
}
