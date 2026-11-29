// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.app.Application
import io.github.chenming0v0.oreach.android.security.KeystoreSecretStore
import io.github.chenming0v0.oreach.android.service.SessionController

class OreachApplication : Application() {
    val secrets by lazy { KeystoreSecretStore(this) }
    val sessions by lazy { SessionController(this, NativeEnginePort(secrets)) }
}
