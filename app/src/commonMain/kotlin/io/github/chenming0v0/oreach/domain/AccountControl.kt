// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.put

/** 注册与快照保持在独立模块，账号 store 负责串行更新和安全存储。 */
internal class AccountControl(engine: EnginePort, private val sameAccountHost: Boolean) {
    val client = ControlPlaneClient(engine)

    suspend fun ensure(profile: ServerProfile, token: String, identity: LoginIdentity, device: LocalDevice?, previous: ControlProfile?): ControlProfile {
        val registered = try { client.status(profile)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (previous != null || noticeFor(error).code != "unauthorized") throw error
            client.register(profile, token, device ?: throw InputFailure("device_configuration"), sameAccountHost)
        }
        if (!registered.registered || registered.accountId != identity.accountId) throw InputFailure("identity_changed")
        return registered
    }

    suspend fun devices(profileId: String, cursor: String? = null): ServerSnapshot {
        val page = client.request("list", profileId) { cursor?.let { put("cursor", it) } }
        return ServerSnapshot(devices = readDevices(profileId, page), devicesSupported = true, nextCursor = page.text("next_cursor"))
    }

    suspend fun sessions(profile: ServerProfile): ControlProfile {
        val status = client.status(profile)
        val page = client.request("sessions", profile.id)
        val sessions = readSessions(profile.id, page["items"] as? JsonArray ?: throw InputFailure("invalid_response"))
        if (sessions.any { it.initiator.deviceId != status.deviceId && it.target.deviceId != status.deviceId }) throw InputFailure("invalid_response")
        return status.copy(sessions = sessions)
    }
}
