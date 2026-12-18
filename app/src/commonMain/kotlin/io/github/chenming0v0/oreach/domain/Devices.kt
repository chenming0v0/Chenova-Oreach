// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** 同一设备在不同服务器的记录独立，避免跨账号混用。 */
data class RemoteDevice(
    val profileId: String,
    val id: String,
    val name: String,
    val platform: String,
    val online: Boolean,
    val acceptingSessions: Boolean,
    val leaseExpiresAt: Long,
    val assistId: String? = null,
) {
    val key: String get() = "$profileId:$id"
    fun onlineAt(now: Long): Boolean = online && leaseExpiresAt > now
}

data class ServerSnapshot(
    val devices: List<RemoteDevice> = emptyList(),
    val devicesSupported: Boolean = false,
    val relaySupported: Boolean = false,
    val loadedAt: Long? = null,
    val nextCursor: String? = null,
    val latency: LatencySample? = null,
    val notice: Notice? = null,
)

internal fun readDevices(profileId: String, json: JsonObject): List<RemoteDevice> =
    (json["items"] as? JsonArray ?: throw InputFailure("invalid_response")).map { item ->
        val device = item as? JsonObject ?: throw InputFailure("invalid_response")
        RemoteDevice(
            profileId, device.requiredText("device_id"), device.requiredText("display_name"),
            device.requiredText("platform"), device.flag("online"), device.flag("accepting_sessions"),
            device.integer("lease_expires_at") ?: throw InputFailure("invalid_response"), device.text("assist_id"),
        )
    }

internal fun queryValue(value: String): String = value.encodeToByteArray().joinToString("") { byte ->
    val number = byte.toInt() and 255
    val character = number.toChar()
    if (character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' || character in "-._~") character.toString()
    else "%" + number.toString(16).uppercase().padStart(2, '0')
}
