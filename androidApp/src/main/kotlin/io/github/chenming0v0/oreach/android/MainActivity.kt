// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.android.media.AndroidSessionWindow
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import io.github.chenming0v0.oreach.ui.integration.UiMounts
import io.github.chenming0v0.oreach.ui.integration.UiPhoneRemoteMount
import io.github.chenming0v0.oreach.ui.phone.PhoneApp
import io.github.chenming0v0.oreach.ui.phone.PhoneBackController
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var captureControls: io.github.chenming0v0.oreach.android.media.AndroidCaptureControls
    private lateinit var permissions: SessionPermissions
    private lateinit var noticeView: TextView
    private lateinit var noticeRow: LinearLayout
    private val applicationState get() = application as OreachApplication
    private lateinit var pipWindow: io.github.chenming0v0.oreach.android.media.AndroidPipWindow
    internal lateinit var sessionWindow: AndroidSessionWindow
        private set
    private var pictureInPicture = false
    private var noticeVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applicationState.diagnostics.record("activity.create restored=${savedInstanceState != null}")
        enableEdgeToEdge()
        pipWindow = io.github.chenming0v0.oreach.android.media.AndroidPipWindow(this)
        applicationState.mediaPort.pip.attach(pipWindow)
        permissions = SessionPermissions(this, ::showNotice)
        val platformEngine = object : EnginePort {
            override val tailscaleConfigured = true
            override val connectivityRestored = applicationState.platform.connectivityRestored
            override suspend fun request(operation: String, payload: String): String {
                if (requiresLocalNetwork(operation, payload)) permissions.requireNetworkPermission()
                if (operation in setOf("listen", "connect")) permissions.requestSessionNotification()
                val trusted = applicationState.platform.payload(operation, payload)
                return applicationState.sessions.request(operation, trusted)
            }
            override fun shutdown() = applicationState.sessions.shutdown()
        }
        val root = FrameLayout(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sessionWindow = AndroidSessionWindow(window, root) { applicationState.mediaPort.state.value.fullscreen }
        val density = resources.displayMetrics.density
        noticeRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF0242424.toInt())
                cornerRadius = 18f * density
            }
        }
        noticeView = TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), 0)
        }
        noticeRow.addView(noticeView)
        val noticeActions = LinearLayout(this).apply { gravity = Gravity.END }
        noticeActions.addView(Button(this).apply {
            setText(R.string.app_settings)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        noticeActions.addView(Button(this).apply {
            text = "关闭"
            setOnClickListener { noticeVisible = false; noticeRow.visibility = View.GONE }
        })
        noticeRow.addView(noticeActions)
        captureControls = io.github.chenming0v0.oreach.android.media.AndroidCaptureControls(this, applicationState.media, ::showNotice)
        val phoneBack = PhoneBackController()
        val phoneMounts = UiMounts(phoneSession = { mount ->
            DisposableEffect(Unit) {
                val leave = enterRemoteSession()
                onDispose { leave() }
            }
            UiPhoneRemoteMount(mount)
        })
        val shared = ComposeView(this).apply {
            setContent {
                val remotePlatform = io.github.chenming0v0.oreach.android.media.rememberAndroidRemotePlatform(applicationState.mediaPort)
                val scanTools = io.github.chenming0v0.oreach.android.scan.rememberAndroidScanTools(this@MainActivity)
                val hostControl = io.github.chenming0v0.oreach.android.media.host.input.rememberAndroidHostControl(this@MainActivity, ::showNotice)
                val diagnostics = io.github.chenming0v0.oreach.android.diagnostics.rememberAndroidDiagnostics(applicationState.diagnostics)
                androidx.compose.runtime.CompositionLocalProvider(
                    io.github.chenming0v0.oreach.ui.integration.LocalUiHostControl provides hostControl,
                    io.github.chenming0v0.oreach.ui.integration.LocalUiDiagnostics provides diagnostics,
                    io.github.chenming0v0.oreach.ui.integration.LocalUiRemotePlatform provides remotePlatform,
                    io.github.chenming0v0.oreach.ui.scan.LocalScanTools provides scanTools,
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
                        mounts = phoneMounts,
                        scanner = { modifier, onResult, onError ->
                            io.github.chenming0v0.oreach.android.scan.AndroidQrCamera(this@MainActivity, modifier, onResult, onError)
                        },
                        onWindowAppearance = { dark, background ->
                            root.setBackgroundColor(background.toArgb())
                            WindowCompat.getInsetsController(window, root).apply {
                                isAppearanceLightStatusBars = !dark
                                isAppearanceLightNavigationBars = !dark
                            }
                        },
                    )
                }
            }
        }
        content.addView(shared, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(noticeRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            leftMargin = (16 * density).toInt(); rightMargin = leftMargin; bottomMargin = (84 * density).toInt()
        })
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            if (phoneBack.handler?.invoke() != true) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                applicationState.sessions.notice.collect { message -> if (message != null) showNotice(message) }
            }
        }
    }

    internal fun enterRemoteSession(): () -> Unit {
        val previousOrientation = requestedOrientation
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        applicationState.mediaPort.setRemoteSessionVisible(sessionWindow, true)
        return {
            applicationState.mediaPort.setRemoteSessionVisible(sessionWindow, false)
            if (!isFinishing && !isDestroyed) requestedOrientation = previousOrientation
        }
    }

    private fun showNotice(message: String) {
        noticeView.text = message
        noticeVisible = true
        noticeRow.visibility = if (pictureInPicture) View.GONE else View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        applicationState.diagnostics.record("activity.resume")
        applicationState.platform.resume()
        io.github.chenming0v0.oreach.android.privileges.AndroidPrivilegeManager.refresh()
        applicationState.mediaPort.attachWindow(sessionWindow)
        applicationState.mediaPort.pip.resumed(pipWindow)
    }

    override fun onPause() {
        applicationState.diagnostics.record("activity.pause")
        applicationState.mediaPort.pip.paused(pipWindow)
        if (!applicationState.mediaPort.pip.retainsWindow(pipWindow)) applicationState.mediaPort.detachWindow(sessionWindow)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::pipWindow.isInitialized) applicationState.mediaPort.pip.focusChanged(pipWindow, hasFocus)
        if (hasFocus && ::sessionWindow.isInitialized) sessionWindow.restoreImmersiveBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::sessionWindow.isInitialized) sessionWindow.refresh()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pictureInPicture = isInPictureInPictureMode
        applicationState.mediaPort.pip.modeChanged(pipWindow, pictureInPicture)
        noticeRow.visibility = if (!pictureInPicture && noticeVisible) View.VISIBLE else View.GONE
        sessionWindow.pictureInPictureChanged(pictureInPicture)
    }

    override fun onStop() {
        applicationState.diagnostics.record("activity.stop")
        // 系统 PiP 可见时只 pause；关闭小窗后的 stop 才回收本窗口捕获的会话。
        applicationState.mediaPort.pip.stopped(pipWindow)
        super.onStop()
    }

    override fun onDestroy() {
        applicationState.diagnostics.record("activity.destroy finishing=$isFinishing changingConfiguration=$isChangingConfigurations")
        applicationState.mediaPort.pip.destroyed(pipWindow)
        applicationState.mediaPort.detachWindow(sessionWindow)
        captureControls.close()
        // 共享运行时的DisposableEffect把媒体与挂起连接回收交给Application所有者。
        permissions.close()
        super.onDestroy()
    }
}
