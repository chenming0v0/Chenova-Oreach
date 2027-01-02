// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.Context
import io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService
import io.github.chenming0v0.oreach.android.media.host.input.HostInputKind
import io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection
import io.github.chenming0v0.oreach.ui.integration.UiHostControlState
import io.github.chenming0v0.oreach.ui.integration.UiPrivilegeItem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

/** 持久化用户选择，每次连接只使用选定且已就绪的输入方式。 */
internal object AndroidPrivilegeManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val busy = MutableStateFlow(false)
    private val choice = MutableStateFlow(PrivilegeChoice.ACCESSIBILITY)
    private lateinit var context: Context
    private val rootDetected = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/debug_ramdisk/su")
        .any { File(it).exists() }
    val state: StateFlow<UiHostControlState> = combine(
        ShizukuConnection.state, RootConnection.state, AccessibilityRecovery.state, choice, busy,
    ) { sh, root, recovery, selected, preparing ->
        val rootReady = RootConnection.ready
        val shizukuReady = ShizukuConnection.ready
        val actual = selected.input(rootReady, shizukuReady, sh.accessibilityReady)
        val items = listOf(
            UiPrivilegeItem(
                PrivilegeChoice.ROOT.id, PrivilegeChoice.ROOT.title, "key", root.detail,
                "使用 Root 直接控制输入与特权截屏，并可用于授予无障碍自动恢复权限。", "申请 Root 授权",
                detected = rootDetected || root.phase != "disabled", ready = rootReady,
                failed = root.phase == "denied" || root.phase == "unavailable",
            ),
            UiPrivilegeItem(
                PrivilegeChoice.SHIZUKU.id, PrivilegeChoice.SHIZUKU.title, "bolt", sh.detail,
                "使用 Shizuku 直接控制输入与特权截屏，并可用于授予无障碍自动恢复权限。",
                when (sh.phase) {
                    "missing" -> "安装 Shizuku"
                    "stopped" -> "启动 Shizuku"
                    "unavailable", "granted" -> "重新连接 Shizuku"
                    else -> "请求 Shizuku 授权"
                },
                detected = sh.phase != "missing", ready = shizukuReady,
                failed = sh.phase == "denied" || sh.phase == "unavailable",
            ),
            UiPrivilegeItem(
                PrivilegeChoice.ACCESSIBILITY.id, PrivilegeChoice.ACCESSIBILITY.title, "me",
                if (sh.accessibilityReady) "无障碍服务已连接" else "等待开启系统无障碍服务",
                "仅使用系统无障碍控制输入，连接时仍需系统录屏授权。", "打开无障碍设置",
                ready = sh.accessibilityReady,
            ),
        )
        UiHostControlState(
            selected = selected.id,
            summary = if (actual == HostInputKind.VIEW_ONLY) "当前仅可观看；如需远控操作，请启用${selected.title}。"
                else "已选择${selected.title} · 新连接使用${actual.label}输入",
            items = items, recoveryEnabled = recovery.enabled, recoveryPermission = recovery.permission,
            recoveryDetail = recovery.detail,
            busy = preparing || sh.permissionPending || root.busy || (selected == PrivilegeChoice.SHIZUKU && sh.phase == "binding"),
        )
    }.stateIn(scope, SharingStarted.Eagerly, UiHostControlState())

    fun initialize(value: Context) {
        if (::context.isInitialized) return
        context = value.applicationContext
        val preferences = context.getSharedPreferences("privileges", Context.MODE_PRIVATE)
        val saved = preferences.getString("selected", null)
        val selected = PrivilegeChoice.fromId(saved)
        if (saved != null && saved != selected.id) {
            preferences.edit().putString("selected", selected.id).apply()
        }
        choice.value = selected
        AccessibilityRecovery.initialize(context)
        ShizukuConnection.initialize(context)
        RootConnection.initialize(context)
    }

    fun select(id: String) {
        val selected = PrivilegeChoice.fromId(id)
        context.getSharedPreferences("privileges", 0).edit().putString("selected", selected.id).apply()
        choice.value = selected
    }
    fun refresh() {
        ShizukuConnection.refresh()
        RootConnection.refresh()
        AccessibilityRecovery.resume()
    }
    val usesPrivilegedCapture get() = choice.value in listOf(PrivilegeChoice.ROOT, PrivilegeChoice.SHIZUKU)
    fun inputKind() = choice.value.input(RootConnection.ready, ShizukuConnection.ready,
        RemoteAccessibilityService.current != null)
    fun acquireInput() = when (choice.value) {
        PrivilegeChoice.ROOT -> RootConnection.acquire()
        PrivilegeChoice.SHIZUKU -> ShizukuConnection.acquire()
        PrivilegeChoice.ACCESSIBILITY -> null
    }
    suspend fun prepareInput() {
        // 授权窗口完成后才显示系统录屏对话框，不因准备会话自动申请新权限。
        state.first { !it.busy }
        when (choice.value) {
            PrivilegeChoice.ROOT -> RootConnection.prepare()
            PrivilegeChoice.SHIZUKU -> ShizukuConnection.prepare()
            PrivilegeChoice.ACCESSIBILITY -> Unit
        }
    }
    fun grantRecoveryPermission(notice: (String) -> Unit) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                val endpoint = RootConnection.acquire() ?: ShizukuConnection.acquire()
                if (endpoint == null) {
                    notice("请先授权 Root 或 Shizuku；也可通过 ADB 授予 android.permission.WRITE_SECURE_SETTINGS")
                    return@launch
                }
                val result = withContext(Dispatchers.IO) { endpoint.service.grantAccessibilityRecovery() }
                AccessibilityRecovery.refresh()
                notice(if (result.isEmpty() && AccessibilityRecovery.permission) "写入安全设置已授权，可以开启自动恢复" else result.ifEmpty { "系统尚未授予写入安全设置权限" })
            } catch (error: Exception) { notice("授权自动恢复失败：${error.message}") }
            finally { busy.value = false }
        }
    }
}
