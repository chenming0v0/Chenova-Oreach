// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.privileges.*
import io.github.chenming0v0.oreach.ui.integration.UiHostControl

@Composable
internal fun rememberAndroidHostControl(activity: ComponentActivity, permissions: SessionPermissions, notice: (String) -> Unit): UiHostControl {
    val scope = rememberCoroutineScope()
    return remember(activity, permissions) {
        val owner = (activity.application as OreachApplication).runtimeOwner
        object : UiHostControl {
            private var backgroundRequest: Job? = null
            override val state = combine(AndroidPrivilegeManager.state, owner.state) { privilege, background ->
                val detail = when (privilege.selected) {
                    "root" -> "Root 需仍有 su 授权；首次授权或授权失效时需要在本机处理。"
                    "shizuku" -> if (ShizukuConnection.ready) "Shizuku 当前已连接；设备重启后需重新启动 Shizuku。"
                        else "Shizuku 当前未就绪，暂不能远程操作；请先在本机启动并授权 Shizuku。"
                    "dhizuku" -> "Dhizuku 需要系统无障碍服务可用；无障碍恢复由下方独立开关控制。"
                    else -> "普通无障碍需要服务保持可用；屏幕共享仍需本机同意系统录屏。"
                }
                privilege.copy(backgroundEnabled = background.enabled, backgroundRunning = background.running,
                    backgroundBusy = background.busy, backgroundDetail = "${background.detail}。$detail")
            }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), AndroidPrivilegeManager.state.value.copy(
                backgroundEnabled = owner.state.value.enabled, backgroundRunning = owner.state.value.running,
                backgroundBusy = owner.state.value.busy, backgroundDetail = owner.state.value.detail))
            override fun select(id: String) { if (editable()) AndroidPrivilegeManager.select(id) }
            override fun refresh() = AndroidPrivilegeManager.refresh()
            private fun editable(): Boolean {
                if (!(activity.application as OreachApplication).media.state.value.active) return true
                notice("请在本次共享结束后调整输入权限，新权限会在下一次连接时使用")
                return false
            }
            override fun action(id: String) {
                if (!editable()) return
                when (id) {
                    "copy_adb" -> {
                        val clipboard = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("无障碍恢复授权", "adb shell pm grant ${activity.packageName} android.permission.WRITE_SECURE_SETTINGS"))
                        notice("ADB 授权命令已复制")
                    }
                    "accessibility" -> open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    "shizuku" -> when (ShizukuConnection.state.value.phase) {
                        "missing" -> web("https://shizuku.rikka.app/download/")
                        "stopped", "ready" -> launch("moe.shizuku.privileged.api", "https://shizuku.rikka.app/download/")
                        "permission", "denied" -> ShizukuConnection.requestPermission()
                        else -> ShizukuConnection.retry()
                    }
                    "root" -> RootConnection.request()
                    "dhizuku" -> with(DhizukuConnection.state.value) {
                        when {
                            canAllowAccessibility -> DhizukuConnection.allowAccessibility()
                            phase == "missing" -> web("https://github.com/iamr0s/Dhizuku/releases")
                            phase in listOf("stopped", "inactive") -> launch("com.rosan.dhizuku", "https://github.com/iamr0s/Dhizuku")
                            phase == "ready" -> open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            else -> DhizukuConnection.request()
                        }
                    }
                }
            }
            override fun grantRecoveryPermission() { if (editable()) AndroidPrivilegeManager.grantRecoveryPermission(notice) }
            override fun setRecoveryEnabled(enabled: Boolean) {
                if (!enabled) { AccessibilityRecovery.disable(); return }
                if (!editable()) return
                if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 5108)
                if (!AccessibilityRecovery.enable()) notice(AccessibilityRecovery.state.value.detail)
            }
            override fun setBackgroundEnabled(enabled: Boolean) {
                if (!enabled) { backgroundRequest?.cancel(); owner.disable(); return }
                if (backgroundRequest?.isActive == true) return
                backgroundRequest = activity.lifecycleScope.launch {
                    try {
                        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                        permissions.requestSessionNotification()
                        activity.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                        permissions.requireNetworkPermission()
                        activity.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                        if (!owner.enable()) notice(owner.state.value.detail)
                    } catch (cancelled: CancellationException) { throw cancelled
                    } catch (error: Exception) { notice(error.message ?: "后台接收开启失败，请重试") }
                }
            }
            override fun openBackgroundSettings() {
                notice("请允许本应用后台运行，并在设备支持时开启自启动")
                open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            private fun launch(pkg: String, fallback: String) = open(activity.packageManager.getLaunchIntentForPackage(pkg) ?: Intent(Intent.ACTION_VIEW, Uri.parse(fallback)))
            private fun web(url: String) = open(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            private fun open(intent: Intent) {
                try { activity.startActivity(intent) }
                catch (_: Exception) { notice("无法打开系统页面，请从设置中手动打开") }
            }
        }
    }
}
