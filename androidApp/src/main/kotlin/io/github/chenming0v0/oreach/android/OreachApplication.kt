// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.app.Application
import io.github.chenming0v0.oreach.android.security.KeystoreSecretStore
import io.github.chenming0v0.oreach.android.service.SessionController
import io.github.chenming0v0.oreach.android.media.*
import io.github.chenming0v0.oreach.domain.StreamConfigurationOwner

class OreachApplication : Application() {
    val diagnostics by lazy { io.github.chenming0v0.oreach.android.diagnostics.AndroidDiagnostics(this) }
    val secrets by lazy { KeystoreSecretStore(this) }
    val platform by lazy { AndroidPlatformConfiguration(this) }
    val native by lazy { NativeEnginePort(secrets, platform::configure, AndroidNativeLibraries::load, diagnostics) }
    val mediaBindings by lazy { MediaBindings(this, native, secrets) }
    val media: MediaCoordinator by lazy {
        MediaCoordinator(native, mediaBindings, diagnostics, StreamConfigurationOwner(secrets)) { sessions }.also {
            io.github.chenming0v0.oreach.android.media.host.capture.PrivilegedCaptureController(this, it)
        }
    }
    val mediaPort: AndroidMediaPort by lazy { AndroidMediaPort(native, media, mediaBindings) }
    val sessionEngine: io.github.chenming0v0.oreach.android.service.SessionEngine by lazy { io.github.chenming0v0.oreach.android.service.SessionEngine(this) }
    val runtimeOwner: io.github.chenming0v0.oreach.android.service.SessionRuntimeOwner by lazy { io.github.chenming0v0.oreach.android.service.SessionRuntimeOwner(this) }
    val sessions: SessionController by lazy { SessionController(this, native, diagnostics) { runtimeOwner.stopMedia() } }
    override fun onCreate() {
        super.onCreate()
        diagnostics.initialize()
        io.github.chenming0v0.oreach.android.privileges.AndroidPrivilegeManager.initialize(this)
        platform.observe(native)
    }
}
