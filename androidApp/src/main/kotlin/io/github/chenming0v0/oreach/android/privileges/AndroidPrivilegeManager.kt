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

/** 持久化用户选择，按实际能力接线；设备所有者授权不冒充输入注入权限。 */
internal object AndroidPrivilegeManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val busy = MutableStateFlow(false)
    private val choice = MutableStateFlow(PrivilegeChoice.ACCESSIBILITY)
    private lateinit var context: Context
    private var rootDetected = false
    private val providers = combine(ShizukuConnection.state, RootConnection.state, DhizukuConnection.state,
        AccessibilityRecovery.state) { sh, root, dh, recovery -> Providers(sh, root, dh, recovery) }
    val state: StateFlow<UiHostControlState> = combine(providers, choice, busy) { p, selected, preparing ->
        val accessible = p.sh.accessibilityReady
        val actual = selected.input(RootConnection.ready, ShizukuConnection.ready,
            DhizukuConnection.accessibilityReady, accessible)
        val items = listOf(
            UiPrivilegeItem("accessibility", "普通无障碍", "hand",
                if (accessible) "已连接 · 手势与系统导航" else "等待开启系统无障碍服务",
                "使用系统无障碍执行点击、滑动、返回、主页与普通文本操作。", "无障碍设置", true, accessible),
            UiPrivilegeItem("root", "Root", "bolt", p.root.detail,
                "直接以 Root 注入触摸和键盘，可授权无障碍自动恢复。", "授权 Root", rootDetected || p.root.phase != "disabled", RootConnection.ready),
            UiPrivilegeItem("shizuku", "Shizuku", "code", p.sh.detail + when (p.sh.uid) { 0 -> "（root）"; 2000 -> "（ADB）"; else -> "" },
                "直接注入多指、鼠标和键盘，无需开启无障碍。",
                when (p.sh.phase) { "missing" -> "安装 Shizuku"; "stopped" -> "启动 Shizuku"; "permission", "denied" -> "授予权限"; "ready" -> "打开 Shizuku"; else -> "重新连接" },
                p.sh.phase != "missing", ShizukuConnection.ready),
            UiPrivilegeItem("dhizuku", "Dhizuku", "shield", p.dh.detail,
                "借助设备所有者管理策略，远程操作由系统无障碍执行。",
                when { p.dh.canAllowAccessibility -> "允许本应用无障碍"; p.dh.phase == "missing" -> "安装 Dhizuku";
                    p.dh.phase in listOf("stopped", "inactive") -> "启动 Dhizuku"; p.dh.phase == "ready" -> "无障碍设置"; else -> "授予权限" },
                p.dh.phase != "missing", DhizukuConnection.accessibilityReady && accessible),
        )
        UiHostControlState(selected = selected.id, summary = if (actual == HostInputKind.VIEW_ONLY)
            "${selected.title}尚未就绪，当前可仅观看。完成下方授权后，新连接即可使用。"
            else "已选择${selected.title} · 新连接使用${actual.label}输入",
            items = items, recoveryEnabled = p.recovery.enabled, recoveryPermission = p.recovery.permission,
            recoveryDetail = p.recovery.detail,
            busy = preparing || p.sh.permissionPending || p.root.busy || p.dh.busy)
    }.stateIn(scope, SharingStarted.Eagerly, UiHostControlState())

    fun initialize(value: Context) {
        if (::context.isInitialized) return
        context = value.applicationContext
        choice.value = PrivilegeChoice.fromId(context.getSharedPreferences("privileges", 0).getString("selected", null))
        rootDetected = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/debug_ramdisk/su").any { File(it).exists() }
        AccessibilityRecovery.initialize(context)
        ShizukuConnection.initialize(context)
        RootConnection.initialize(context)
        DhizukuConnection.initialize(context)
    }
    fun select(id: String) {
        val selected = PrivilegeChoice.fromId(id)
        context.getSharedPreferences("privileges", 0).edit().putString("selected", selected.id).apply()
        choice.value = selected
    }
    fun refresh() {
        ShizukuConnection.refresh(); RootConnection.refresh(); DhizukuConnection.refresh(); AccessibilityRecovery.resume()
    }
    val usesPrivilegedCapture get() = choice.value in listOf(PrivilegeChoice.ROOT, PrivilegeChoice.SHIZUKU)
    fun inputKind() = choice.value.input(RootConnection.ready, ShizukuConnection.ready,
        DhizukuConnection.accessibilityReady,
        RemoteAccessibilityService.current != null)
    fun acquireInput() = when (choice.value) {
        PrivilegeChoice.ROOT -> RootConnection.acquire()
        PrivilegeChoice.SHIZUKU -> ShizukuConnection.acquire()
        else -> null
    }
    suspend fun prepareInput() {
        // 授权窗口完成后才显示系统录屏对话框，不因准备会话自动申请新权限。
        state.first { !it.busy }
        when (choice.value) {
            PrivilegeChoice.ROOT -> RootConnection.prepare()
            PrivilegeChoice.SHIZUKU -> ShizukuConnection.prepare()
            PrivilegeChoice.DHIZUKU -> { DhizukuConnection.refresh(); withTimeoutOrNull(16_000) { DhizukuConnection.state.first { !it.busy } } }
            else -> Unit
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
    private data class Providers(
        val sh: io.github.chenming0v0.oreach.android.media.host.input.HostControlPermissionState,
        val root: RootPermissionState, val dh: DeviceOwnerState, val recovery: RecoveryState,
    )
}
