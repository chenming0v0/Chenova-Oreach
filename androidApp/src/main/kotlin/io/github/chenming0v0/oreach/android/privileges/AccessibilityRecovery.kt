// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RecoveryState(val enabled: Boolean = false, val permission: Boolean = false,
                                  val running: Boolean = false, val detail: String = "自动恢复未开启")

internal object AccessibilityRecovery {
    private lateinit var context: Context
    private val mutable = MutableStateFlow(RecoveryState())
    val state = mutable.asStateFlow()
    val component get() = ComponentName(context, RemoteAccessibilityService::class.java).flattenToString()
    val permission get() = context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED
    val enabled get() = context.getSharedPreferences("privileges", 0).getBoolean("accessibility_recovery", false)

    fun initialize(value: Context) { context = value.applicationContext; refresh() }
    fun refresh() {
        if (!::context.isInitialized) return
        mutable.value = state.value.copy(enabled = enabled, permission = permission)
    }
    fun enable(): Boolean {
        refresh()
        if (!permission) { report("请先授权写入安全设置，再开启自动恢复"); return false }
        context.getSharedPreferences("privileges", 0).edit().putBoolean("accessibility_recovery", true).apply()
        resume()
        return true
    }
    fun disable() {
        context.getSharedPreferences("privileges", 0).edit().putBoolean("accessibility_recovery", false).apply()
        context.stopService(Intent(context, AccessibilityKeeperService::class.java))
        mutable.value = RecoveryState(false, permission, false, "自动恢复已停止，无障碍仍可手动使用")
    }
    fun resume() {
        refresh()
        if (!enabled || state.value.running) return
        if (!permission) { report("写入安全设置权限已失效，自动恢复暂停"); return }
        try {
            val intent = Intent(context, AccessibilityKeeperService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        } catch (error: Exception) { report("后台启动受系统限制，请打开应用后恢复守护") }
    }
    fun report(detail: String, running: Boolean = state.value.running) {
        mutable.value = RecoveryState(enabled, permission, running, detail)
    }
}
