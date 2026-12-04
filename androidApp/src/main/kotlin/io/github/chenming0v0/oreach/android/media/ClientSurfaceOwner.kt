// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.view.Surface
import io.github.chenming0v0.oreach.android.media.client.ClientSurfaceSession
import io.github.chenming0v0.oreach.domain.MediaAuthorization

/** 每个视图固定所属批准；旧视图的迟到失败只能影响旧会话。 */
internal class ClientSurfaceOwner(private val coordinator: MediaCoordinator, private val auth: MediaAuthorization) : ClientSurfaceSession {
    private fun current() = coordinator.state.value.authorization == auth
    override fun registerSurface(surface: Surface): Long = coordinator.registerSurfaceFor(auth, surface)
    override fun unregisterSurface(id: Long) = coordinator.unregisterSurface(id)
    override fun interruptForSurfaceLoss(id: Long) { if (current()) coordinator.interruptForSurfaceLoss(id) }
    override suspend fun stopAndAwaitClosed(id: Long) { if (current()) coordinator.stopAndAwaitClosed(id) }
    override suspend fun connectSurface(id: Long) { if (current()) coordinator.connectSurface(id) }
    override fun surfaceFailure(error: Throwable) { if (current()) coordinator.surfaceFailure(error) }
}
