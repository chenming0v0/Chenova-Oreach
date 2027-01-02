// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class StreamPreferenceStorage(private val secrets: SecretStore) {
    fun load(): Pair<StreamPreference, Map<String, StreamPreference>> {
        val record = secrets.read(KEY)?.let(::parseObject) ?: return StreamPreference() to emptyMap()
        val devices = (record["devices"] as? JsonObject).orEmpty().mapNotNull { (key, item) ->
            (item as? JsonObject)?.let(::decode)?.let { key to it }
        }.toMap()
        return (decode(record) ?: StreamPreference()) to devices
    }

    private fun decode(record: JsonObject): StreamPreference? {
        return try {
            val preference = StreamPreference(
                revision = record.requiredText("revision").toLong(),
                width = record.requiredText("width").toInt(), height = record.requiredText("height").toInt(),
                fps = record.requiredText("fps").toInt(), bitrateKbps = record.requiredText("bitrate_kbps").toInt(),
                qualityPreset = record.text("quality_preset"),
                codec = record.text("codec"),
            )
            preference.takeIf { StreamConfigurationPolicy.validate(it) == null }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun encode(value: StreamPreference) = buildJsonObject {
        put("revision", value.revision)
        put("width", value.width)
        put("height", value.height)
        put("fps", value.fps)
        put("bitrate_kbps", value.bitrateKbps)
        put("quality_preset", value.qualityPreset)
        put("codec", value.codec)
    }

    fun save(default: StreamPreference, devices: Map<String, StreamPreference>) {
        val record = JsonObject(encode(default) + ("devices" to JsonObject(devices.mapValues { encode(it.value) })))
        secrets.write(KEY, record.toString())
    }

    private companion object { const val KEY = "stream-preference-v1" }
}
