// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import io.github.chenming0v0.oreach.desktop.DesktopEnginePort
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationView
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole

internal interface MediaBackend {
    suspend fun token(): ULong
    suspend fun request(operation: String, payload: String): String
    suspend fun begin(role: PlatformMediaRole, peer: String, confirmed: Boolean, invitation: String?, advertise: String?): ULong
    suspend fun authorization(id: ULong): MediaAuthorizationView
    suspend fun offer(): String
    suspend fun start(id: ULong, options: String, surface: ULong?): String
    suspend fun cancel(id: ULong)
    suspend fun release(id: ULong)
}
internal class NativeMediaBackend(private val engine: DesktopEnginePort) : MediaBackend {
    override suspend fun token() = engine.mediaCall { it.platformToken() }
    override suspend fun request(operation: String, payload: String) = engine.request(operation, payload)
    override suspend fun begin(role: PlatformMediaRole, peer: String, confirmed: Boolean, invitation: String?, advertise: String?) =
        engine.mediaCall { it.mediaAuthorizationStart(role, peer, confirmed, invitation, advertise) }
    override suspend fun authorization(id: ULong) = engine.mediaCall { it.mediaAuthorizationStatus(id) }
    override suspend fun offer() = engine.mediaCall { it.mediaOffer() }
    override suspend fun start(id: ULong, options: String, surface: ULong?) = engine.mediaCall { it.mediaStartAuthorized(id, options, surface) }
    override suspend fun cancel(id: ULong) = engine.mediaCall { it.mediaAuthorizationCancel(id) }
    override suspend fun release(id: ULong) = engine.mediaCall { it.mediaAuthorizationRelease(id) }
}
