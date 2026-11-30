// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.github.chenming0v0.oreach.android.media.host.ProjectionConsent
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

/** 71的host内容槽尚未调用mediaContent，系统权限操作固定挂在共享导航上方。 */
class AndroidCaptureControls(activity: ComponentActivity, private val coordinator: MediaCoordinator, permissions: SessionPermissions, notice: (String) -> Unit) {
    val view = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private val consent = ProjectionConsent(activity, coordinator, coordinator::projectionCallbacks)
    private var requesting = false
    private val audio = CheckBox(activity).apply { text = "共享系统播放音频"; contentDescription = "media-audio"; isEnabled = Build.VERSION.SDK_INT >= 29 }
    private val input = CheckBox(activity).apply { text = "允许映射到默认显示的无障碍输入"; contentDescription = "media-input" }
    private val status = TextView(activity)
    init {
        view.addView(TextView(activity).apply { text = "已批准的伙伴将看到本机屏幕；系统音频和输入均由你逐次选择。无法映射的捕获区域会自动关闭输入。" })
        view.addView(audio); view.addView(input); view.addView(status)
        view.addView(Button(activity).apply {
            text = "打开无障碍设置"; contentDescription = "media-accessibility"
            setOnClickListener { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        view.addView(Button(activity).apply {
            text = "授权本次屏幕共享"; contentDescription = "media-projection"
            setOnClickListener {
                if (requesting) return@setOnClickListener
                val auth = coordinator.state.value.authorization ?: return@setOnClickListener
                requesting = true
                val owner = coordinator.projectionCallbacks()
                val withAudio = audio.isChecked
                val withInput = input.isChecked
                activity.lifecycleScope.launch {
                    try {
                        val audioGranted = !withAudio || permissions.requestPlaybackCaptureAudio()
                        coordinator.configureCapture(auth, withAudio && audioGranted, withInput, withAudio && !audioGranted)
                        consent.request(owner)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        owner.onFailure("permission_denied", failure.message ?: "系统授权失败")
                        notice(failure.message.orEmpty())
                    } finally { requesting = false }
                }
            }
        })
        activity.lifecycleScope.launch { coordinator.state.collect { state ->
            view.visibility = if (state.host && state.phase == "awaiting_permission") View.VISIBLE else View.GONE
            status.text = state.detail
            if (!state.active || state.phase == "stopping") consent.cancel()
        } }
    }
    fun close() { consent.cancel() }
}
