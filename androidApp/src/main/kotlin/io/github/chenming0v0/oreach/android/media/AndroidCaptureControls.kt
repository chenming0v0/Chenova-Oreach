// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.chenming0v0.oreach.android.media.host.ProjectionConsent
import io.github.chenming0v0.oreach.android.media.host.input.HostInputRouter
import io.github.chenming0v0.oreach.android.media.host.input.HostInputKind
import io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 已认证的被控会话直接进入系统录屏授权。 */
class AndroidCaptureControls(activity: ComponentActivity, coordinator: MediaCoordinator, notice: (String) -> Unit) {
    private val consent = ProjectionConsent(activity, coordinator, coordinator::projectionCallbacks)
    private var requestedFor: Pair<String, ULong>? = null

    init {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                coordinator.state.collect { state ->
                    if (!state.active || state.phase == "stopping") {
                        requestedFor = null
                        if (state.authorization == null) consent.cancel()
                        return@collect
                    }
                    val authorization = state.authorization ?: return@collect
                    val key = authorization.sessionId to authorization.generation
                    if (!state.host || state.phase != "awaiting_permission" || requestedFor == key) return@collect
                    if (io.github.chenming0v0.oreach.android.privileges.AndroidPrivilegeManager.usesPrivilegedCapture) return@collect
                    val owner = coordinator.projectionCallbacks()
                    val audio = Build.VERSION.SDK_INT >= 29 &&
                        ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    try {
                        io.github.chenming0v0.oreach.android.privileges.AndroidPrivilegeManager.prepareInput()
                        coordinator.configureCapture(authorization, audio, HostInputRouter.availableKind() != HostInputKind.VIEW_ONLY)
                        requestedFor = key
                        consent.request(owner)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        val message = failure.message ?: "无法启动系统屏幕共享"
                        owner.onFailure("permission_denied", message)
                        notice(message)
                    }
                }
            }
        }
    }

    fun close() { consent.cancel() }
}
