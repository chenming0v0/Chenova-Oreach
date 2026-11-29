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
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.OreachApp
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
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
                return applicationState.sessions.request(operation, payload)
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
        root.addView(ComposeView(this).apply {
            setContent { OreachApp(platformEngine, applicationState.secrets) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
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

    override fun onDestroy() {
        permissions.close()
        super.onDestroy()
    }
}
