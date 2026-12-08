// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.service

import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 运行时只持有应用；权限窗口仅在可见 Activity 附着期间可用。 */
class SessionEngine(private val app: OreachApplication) : EnginePort {
    private var permissions = WeakReference<SessionPermissions>(null)
    override val tailscaleConfigured = true
    override val connectivityRestored get() = app.platform.connectivityRestored

    fun attach(value: SessionPermissions) { permissions = WeakReference(value) }
    fun detach(value: SessionPermissions) { if (permissions.get() === value) permissions.clear() }

    override suspend fun request(operation: String, payload: String): String {
        if (requiresLocalNetwork(operation, payload) && Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(app, SessionPermissions.LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            withContext(Dispatchers.Main.immediate) {
                val window = permissions.get() ?: throw SecurityException("permission_denied: 请打开应用并授予局域网权限")
                window.requireNetworkPermission()
            }
        }
        if (operation in setOf("listen", "connect")) withContext(Dispatchers.Main.immediate) {
            permissions.get()?.requestSessionNotification()
        }
        return app.sessions.request(operation, app.platform.payload(operation, payload))
    }

    override fun shutdown() = app.sessions.shutdown()
}
