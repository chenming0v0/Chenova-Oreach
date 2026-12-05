// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.os.Bundle
import android.widget.LinearLayout
import androidx.activity.addCallback
import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.ui.phone.PhoneApp
import io.github.chenming0v0.oreach.ui.phone.PhoneBackController
import io.github.chenming0v0.oreach.ui.integration.LocalUiRemotePlatform
import io.github.chenming0v0.oreach.ui.integration.UiRemotePlatform
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.OreachApp
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import io.github.chenming0v0.oreach.domain.LocalDevice
import org.json.JSONObject
import java.io.File

/** 仅debug云端夹具：四导航、选线、会话和媒体均使用生产实现，只指定双AVD的网络接口。 */
class CloudMediaRouteActivity : ComponentActivity() {
    private lateinit var permissions: SessionPermissions
    private lateinit var controls: LegacyCaptureControls
    val formalObservation = CloudFormalObservation()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as OreachApplication
        permissions = SessionPermissions(this) { message ->
            File(filesDir, "media-evidence/app").apply { mkdirs() }.resolve("permission-error.txt").writeText(message)
        }
        val registrationRequests = CloudRegistrationRequests(File(filesDir, "media-evidence/app"),
            intent.getIntExtra("diagnosticAttempt", 0))
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                if (requiresLocalNetwork(operation, payload)) permissions.requireNetworkPermission()
                if (operation == "connect") permissions.requestSessionNotification()
                val request = JSONObject(payload)
                if (operation == "connect" || operation == "control_plane" && request.optString("op") in setOf("accept", "join_same_account")) {
                    request.put("bind_addr", requireNotNull(intent.getStringExtra("bindAddress")))
                    request.put("advertise_addr", requireNotNull(intent.getStringExtra("advertiseAddress")))
                }
                val response = registrationRequests.observe(operation, request) {
                    app.sessions.request(operation, request.toString())
                }
                if (intent.getStringExtra("uiRoot") == "PhoneApp") formalObservation.engineResult(operation, request, response)
                return response
            }
            override fun shutdown() = app.sessions.shutdown()
        }
        controls = LegacyCaptureControls(this, app.media, permissions) { }
        val formal = intent.getStringExtra("uiRoot") == "PhoneApp"
        val back = PhoneBackController()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(controls.view) }
        root.addView(ComposeView(this).apply { setContent {
            if (formal) {
                val platform = rememberAndroidRemotePlatform(app.mediaPort)
                val observed = remember(platform) { UiRemotePlatform(
                    content = { state, modifier, options ->
                        platform.content(state, modifier, options)
                        SideEffect { formalObservation.surface(state, options) }
                    }, presentation = platform.presentation) }
                CompositionLocalProvider(LocalUiRemotePlatform provides observed) {
                    PhoneApp(engine, app.secrets, localDevice = LocalDevice("Media75 cloud", "android"),
                        mediaPlatform = app.mediaPort, back = back,
                        mediaContent = { state, modifier -> AndroidMediaContent(app.mediaPort, state, modifier) })
                    SideEffect { formalObservation.rootComposed() }
                }
            } else OreachApp(engine, app.secrets, localDevice = LocalDevice("Media75 cloud", "android"), mediaPlatform = app.mediaPort,
                mediaContent = { state, modifier -> AndroidMediaContent(app.mediaPort, state, modifier) })
        } }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (formal) onBackPressedDispatcher.addCallback(this) {
            if (back.handler?.invoke() != true) {
                isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true
            }
        }
    }
    override fun onDestroy() {
        controls.close(); permissions.close()
        // 与正式入口相同，由所挂载根的销毁回调投递应用级清理。
        super.onDestroy()
    }
}
