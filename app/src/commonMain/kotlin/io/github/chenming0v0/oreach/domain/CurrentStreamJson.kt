// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.*

/** 只序列化已冻结的请求；session沿批准身份，request_id才受32位hex限制。 */
object CurrentStreamRequests {
    const val changeOperation = "media.stream.change"
    const val statusOperation = "media.stream.status"
    const val displayListOperation = "media.display.list"
    const val displayChangeOperation = "media.display.change"

    fun displayChange(submission: CurrentStreamSubmission): String = buildJsonObject {
        put("stream", CurrentStreamJson.objectValue(change(submission)))
        put("display_id", requireNotNull(submission.displayId))
    }.toString()

    fun change(submission: CurrentStreamSubmission): String = buildJsonObject {
        val key = submission.key
        put("schema_version", 2); put("session_id", key.attempt.sessionId)
        put("target", targetJson(key.target)); put("request_id", key.requestId)
        put("expected_stream_revision", JsonPrimitive(key.fromStreamRevision))
        put("options", options(submission.options))
    }.toString()

    fun status(attempt: StreamAttemptKey, target: MediaTarget, requestId: String? = null): String {
        requireCurrentTarget(attempt, target)
        require(requestId == null || currentStreamRequestId(requestId))
        return buildJsonObject {
            put("schema_version", 2); put("session_id", attempt.sessionId)
            put("target", targetJson(target)); put("request_id", requestId?.let { JsonPrimitive(it) } ?: JsonNull)
        }.toString()
    }

    private fun targetJson(value: MediaTarget) = buildJsonObject {
        put("schema_version", 1); put("media_id", JsonPrimitive(value.mediaId)); put("generation", JsonPrimitive(value.generation))
    }
    private fun options(value: CurrentStreamOptions) = buildJsonObject {
        put("width", value.width); put("height", value.height); put("fps", value.fps)
        put("bitrate_kbps", JsonPrimitive(value.bitrateKbps)); put("codec", value.codec); put("bit_depth", value.bitDepth)
        put("hdr", value.hdr); put("audio", value.audio); put("packet_size", value.packetSize)
    }
}

/** 独立严格读取器；不复用v1宽松的字符串/数值访问器。 */
internal class CurrentStreamJson(private val value: JsonObject, fields: String) {
    init { require(value.keys == fields.split(' ').toSet()) { "v2对象含缺失或未知字段" } }

    fun objectValue(key: String): JsonObject = value.getValue(key) as? JsonObject ?: invalid()
    fun nullableObject(key: String): JsonObject? = nullable(key) { objectValue(key) }
    fun text(key: String): String {
        val p = primitive(key)
        require(p.isString) { "v2字段必须是字符串" }
        return p.content
    }
    fun nullableText(key: String): String? = nullable(key) { text(key) }
    fun bool(key: String): Boolean {
        val p = primitive(key)
        require(!p.isString)
        return p.booleanOrNull ?: invalid()
    }
    fun unsigned(key: String): ULong {
        val p = primitive(key)
        require(!p.isString && unsignedPattern.matches(p.content))
        return p.content.toULongOrNull() ?: invalid()
    }
    fun uint(key: String): UInt = unsigned(key).also { require(it <= UInt.MAX_VALUE.toULong()) }.toUInt()
    fun int(key: String): Int = unsigned(key).also { require(it <= Int.MAX_VALUE.toULong()) }.toInt()
    fun double(key: String): Double {
        val p = primitive(key)
        require(!p.isString)
        return (p.doubleOrNull ?: invalid()).also { require(it.isFinite()) }
    }
    fun nullableUnsigned(key: String): ULong? = nullable(key) { unsigned(key) }
    fun nullableUInt(key: String): UInt? = nullable(key) { uint(key) }
    fun nullableInt(key: String): Int? = nullable(key) { int(key) }
    fun strings(key: String): List<String> = (value.getValue(key) as? JsonArray ?: invalid()).map {
        val p = it as? JsonPrimitive ?: invalid()
        require(p.isString)
        p.content
    }
    private fun primitive(key: String): JsonPrimitive {
        val p = value.getValue(key)
        require(p != JsonNull)
        return p as? JsonPrimitive ?: invalid()
    }
    private fun <T> nullable(key: String, read: () -> T): T? = if (value.getValue(key) == JsonNull) null else read()

    companion object {
        private val unsignedPattern = Regex("0|[1-9][0-9]*")
        fun objectValue(raw: String): JsonObject = Json.parseToJsonElement(raw) as? JsonObject ?: invalid()
        private fun invalid(): Nothing = throw IllegalArgumentException("流切换v2字段类型或数值无效")
    }
}
