// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import io.github.chenming0v0.oreach.ui.phone.PhoneApp
import io.github.chenming0v0.oreach.ui.phone.PhoneBackController
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var captureControls: io.github.chenming0v0.oreach.android.media.AndroidCaptureControls
    private lateinit var permissions: SessionPermissions
    private lateinit var noticeView: TextView
    private lateinit var noticeRow: LinearLayout
    private val applicationState get() = application as OreachApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissions = SessionPermissions(this, ::showNotice)
        val platformEngine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                if (requiresLocalNetwork(operation, payload)) permissions.requireNetworkPermission()
                if (operation in setOf("listen", "connect")) permissions.requestSessionNotification()
                val trusted = applicationState.platform.payload(operation, payload)
                return applicationState.sessions.request(operation, trusted).also {
                    applicationState.platform.completed(operation, payload)
                }
            }
            override fun shutdown() = applicationState.sessions.shutdown()
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        noticeRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        noticeView = TextView(this).apply { setPadding(24, 12, 24, 8) }
        noticeRow.addView(noticeView)
        noticeRow.addView(Button(this).apply {
            setText(R.string.app_settings)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        root.addView(noticeRow)
        captureControls = io.github.chenming0v0.oreach.android.media.AndroidCaptureControls(this, applicationState.media, permissions, ::showNotice)
        root.addView(captureControls.view)
        val phoneBack = PhoneBackController()
        val shared = ComposeView(this).apply {
            setContent {
                val remotePlatform = io.github.chenming0v0.oreach.android.media.rememberAndroidRemotePlatform(applicationState.mediaPort)
                androidx.compose.runtime.CompositionLocalProvider(
                    io.github.chenming0v0.oreach.ui.integration.LocalUiRemotePlatform provides remotePlatform,
                ) {
                    PhoneApp(
                        engine = platformEngine,
                        secrets = applicationState.secrets,
                        officialServer = applicationState.platform.officialServer,
                        localDevice = io.github.chenming0v0.oreach.domain.LocalDevice(android.os.Build.MODEL.take(64), "android"),
                        mediaPlatform = applicationState.mediaPort,
                        mediaContent = { state, modifier ->
                            io.github.chenming0v0.oreach.android.media.AndroidMediaContent(applicationState.mediaPort, state, modifier)
                        },
                        back = phoneBack,
                        scanner = { modifier, onResult, onError ->
                            io.github.chenming0v0.oreach.android.scan.AndroidQrCamera(this@MainActivity, modifier, onResult, onError)
                        },
                    )
                }
            }
        }
        root.addView(shared, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            if (phoneBack.handler?.invoke() != true) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                applicationState.sessions.notice.collect { message -> if (message != null) showNotice(message) }
            }
        }
    }

    private fun showNotice(message: String) {
        noticeView.text = message
        noticeRow.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        applicationState.mediaPort.attachWindow(this)
    }

    override fun onPause() {
        applicationState.mediaPort.detachWindow(this)
        super.onPause()
    }

    override fun onDestroy() {
        applicationState.mediaPort.detachWindow(this)
        captureControls.close()
        // 共享运行时的DisposableEffect把媒体与挂起连接回收交给Application所有者。
        permissions.close()
        super.onDestroy()
    }
}
