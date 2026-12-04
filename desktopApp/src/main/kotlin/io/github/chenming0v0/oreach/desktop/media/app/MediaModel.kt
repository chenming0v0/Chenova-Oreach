// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import kotlinx.serialization.json.*

internal fun jsonObject(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject
internal fun JsonObject.text(name: String) = get(name)?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
internal fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.content.toULong()
internal data class MediaTarget(val id: ULong, val generation: ULong) {
    fun json() = buildJsonObject { put("schema_version", 1); put("media_id", JsonPrimitive(id)); put("generation", JsonPrimitive(generation)) }.toString()
    companion object {
        fun accepted(value: String) = jsonObject(value).let { MediaTarget(it.number("media_id"), it.number("generation")) }
    }
}
internal data class MediaObservation(
    val phase: String = "idle", val firstFrame: Boolean = false, val frames: ULong = 0u,
    val paired: Boolean = false, val error: String? = null, val after: ULong = 0u,
) {
    fun snapshot(value: JsonObject): MediaObservation {
        val stats = value.getValue("statistics").jsonObject
        val presented = stats.number("frames_presented")
        val phase = value.getValue("phase").jsonPrimitive.content
        return copy(phase = phase, frames = presented,
            firstFrame = firstFrame || (presented > 0u && stats["last_presented_monotonic_us"] !is JsonNull && stats["last_presented_monotonic_us"] != null),
            error = value["error"]?.takeUnless { it is JsonNull }?.jsonObject?.text("detail") ?: error)
    }
    fun events(value: JsonObject, target: MediaTarget): MediaObservation {
        var result = this
        for (entry in value.getValue("events").jsonArray) {
            val event = entry.jsonObject
            val context = event.getValue("context").jsonObject
            if (context.number("media_id") != target.id || context.number("generation") != target.generation) continue
            val body = event.getValue("event").jsonObject
            result = when (body.text("kind")) {
                "first_frame_presented" -> result.copy(firstFrame = true)
                "pairing_completed" -> result.copy(paired = body.getValue("success").jsonPrimitive.boolean)
                "error" -> result.copy(error = body.getValue("error").jsonObject.text("detail"))
                else -> result
            }
        }
        return result.copy(after = value.number("next_after_seq"))
    }
    val label: String get() = when (phase) {
        "preparing_host" -> "正在准备共享桌面"
        "pairing" -> "正在等待配对 PIN 验证"
        "negotiating" -> "正在协商画面"
        "waiting_for_frame", "streaming" -> if (firstFrame) "已连接 · 正在显示远程画面" else "正在等待第一帧画面"
        "host_active" -> "伙伴正在查看本机桌面"
        "stopping" -> "正在停止并释放资源"
        "closed" -> "连接已停止"
        else -> "等待本次连接"
    }
}
internal fun verifyInputAccepted(request: String, response: String) {
    val sent = jsonObject(request)
    val accepted = jsonObject(response)
    check(accepted.getValue("schema_version").jsonPrimitive.int == 1) { "输入确认版本无效。" }
    check(accepted.getValue("accepted_count").jsonPrimitive.int == sent.getValue("events").jsonArray.size) { "输入没有完整送达队列，请停止后重试。" }
}
