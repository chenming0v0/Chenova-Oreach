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
                privilege.copy(
                    backgroundEnabled = background.enabled, backgroundRunning = background.running,
                    backgroundBusy = background.busy, backgroundDetail = background.detail,
                )
            }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), AndroidPrivilegeManager.state.value.copy(
                backgroundEnabled = owner.state.value.enabled, backgroundRunning = owner.state.value.running,
                backgroundBusy = owner.state.value.busy, backgroundDetail = owner.state.value.detail))
            override fun select(id: String) {
                if (!editable()) return
                AndroidPrivilegeManager.select(id)
                val selected = PrivilegeChoice.fromId(id)
                val ready = AndroidPrivilegeManager.state.value.items.firstOrNull { it.id == selected.id }?.ready == true
                notice(if (ready) "已应用 ${selected.title}" else "已应用 ${selected.title}，完成授权后生效")
            }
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
                    "root" -> if (RootConnection.ready) {
                        notice("Root 已授权，请在设备的 Root 管理器中调整本应用授权")
                    } else RootConnection.request()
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
                        if (!permissions.requestSessionNotification(forBackground = true)) return@launch
                        activity.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                        if (!permissions.requestNetworkPermission()) return@launch
                        activity.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                        if (!owner.enable()) {
                            val blocked = owner.prerequisiteFailure()
                            if (blocked != null) permissions.permissionNotice(blocked) else notice(owner.state.value.detail)
                        }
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
