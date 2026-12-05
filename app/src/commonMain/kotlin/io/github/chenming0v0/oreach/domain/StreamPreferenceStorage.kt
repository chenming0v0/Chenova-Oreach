// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class StreamPreferenceStorage(private val secrets: SecretStore) {
    fun load(): StreamPreference? {
        val raw = secrets.read(KEY) ?: return null
        return try {
            val record = parseObject(raw)
            val preference = StreamPreference(
                revision = record.requiredText("revision").toLong(),
                width = record.requiredText("width").toInt(), height = record.requiredText("height").toInt(),
                fps = record.requiredText("fps").toInt(), bitrateKbps = record.requiredText("bitrate_kbps").toInt(),
                qualityPreset = record.text("quality_preset"),
            )
            preference.takeIf { StreamConfigurationPolicy.validate(it) == null }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun save(value: StreamPreference) = secrets.write(KEY, buildJsonObject {
        put("revision", value.revision)
        put("width", value.width)
        put("height", value.height)
        put("fps", value.fps)
        put("bitrate_kbps", value.bitrateKbps)
        put("quality_preset", value.qualityPreset)
    }.toString())

    private companion object { const val KEY = "stream-preference-v1" }
}
