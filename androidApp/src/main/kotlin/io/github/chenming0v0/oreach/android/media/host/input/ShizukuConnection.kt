// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArraySet

internal data class HostControlPermissionState(
    val phase: String = "stopped", val detail: String = "Shizuku 尚未启动",
    val uid: Int? = null, val permissionPending: Boolean = false,
    val accessibilityReady: Boolean = false,
)

/** 应用进程只负责授权和绑定；隐藏 API 与系统输入均留在 UserService。 */
internal object ShizukuConnection {
    class Endpoint(val service: IHostInputService, val close: (Endpoint) -> Unit, val failed: (Endpoint, String) -> Unit) {
        val lost = CopyOnWriteArraySet<(String) -> Unit>()
        @Volatile var alive = true
        @Volatile var retiring = false
    }
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(HostControlPermissionState())
    val state = mutable.asStateFlow()
    private lateinit var context: Context
    private lateinit var args: Shizuku.UserServiceArgs
    private val owner = Binder()
    @Volatile private var endpoint: Endpoint? = null
    private var connection: ServiceConnection? = null
    private var serial = 0L
    private var denied = false
    val ready get() = endpoint?.let { it.alive && !it.retiring } == true && state.value.phase == "ready"
    fun acquire(): Endpoint? = endpoint?.takeIf { ready }

    fun initialize(value: Context) {
        if (::context.isInitialized) return
        context = value.applicationContext
        args = Shizuku.UserServiceArgs(ComponentName(context, InputUserService::class.java))
            .tag("oreach-input-${Process.myUid()}").version(1).daemon(false)
            .processNameSuffix("host_input").debuggable(false)
        Shizuku.addBinderReceivedListenerSticky({
            if (state.value.phase == "unavailable") mutable.value = permissionState("granted", "正在连接 Shizuku")
            refresh()
        }, main)
        Shizuku.addBinderDeadListener({ lost("Shizuku 已停止，远程输入已结束", "stopped") }, main)
        Shizuku.addRequestPermissionResultListener({ code, result ->
            if (code == REQUEST) {
                denied = result != PackageManager.PERMISSION_GRANTED
                mutable.value = state.value.copy(permissionPending = false)
                refresh()
            }
        }, main)
        refresh()
    }

    fun refresh() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!::context.isInitialized || state.value.permissionPending) return
        accessibilityChanged()
        try {
            if (!Shizuku.pingBinder()) {
                val installed = runCatching { context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0) }.isSuccess
                lost(if (installed) "请先在 Shizuku 中启动服务" else "安装并启动 Shizuku 后可启用多指和键盘控制", if (installed) "stopped" else "missing")
                return
            }
            if (Shizuku.getVersion() < 13) { lost("请更新至 Shizuku 13 或更新版本", "unavailable"); return }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                lost(if (denied) "Shizuku 授权已拒绝，可重新授权或使用无障碍" else "需要授予 Oreach Shizuku 权限", if (denied) "denied" else "permission")
                return
            }
            if (ready || connection != null || state.value.phase == "unavailable") return
            bind()
        } catch (error: Exception) { lost("Shizuku 状态读取失败：${error.message}", "unavailable") }
    }

    fun accessibilityChanged() {
        mutable.value = state.value.copy(accessibilityReady =
            io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService.current != null)
    }

    fun requestPermission() {
        if (state.value.permissionPending) return
        refresh()
        if (state.value.phase !in listOf("permission", "denied")) return
        try {
            mutable.value = state.value.copy(permissionPending = true, detail = "等待 Shizuku 授权")
            Shizuku.requestPermission(REQUEST)
        } catch (error: Exception) {
            mutable.value = permissionState("unavailable", "无法打开 Shizuku 授权：${error.message}")
        }
    }

    fun retry() {
        lost("正在重新连接 Shizuku", "granted")
        refresh()
    }

    /** 只等待已经授权的服务绑定，不自动弹出权限请求。 */
    suspend fun prepare() {
        state.first { !it.permissionPending }
        refresh()
        if (state.value.phase == "binding") withTimeoutOrNull(5000) { state.first { it.phase != "binding" } }
    }

    private fun bind() {
        val token = ++serial
        mutable.value = permissionState("binding", "正在连接 Shizuku 输入服务", Shizuku.getUid())
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (serial != token || connection !== this) return
                scope.launch {
                    val candidate = Endpoint(IHostInputService.Stub.asInterface(binder), ::close, ::failed)
                    val death = IBinder.DeathRecipient { main.post {
                        if (endpoint === candidate || serial == token) {
                            if (candidate.retiring) close(candidate)
                            else lost("Shizuku 输入服务已断开，请重新连接", "unavailable")
                        }
                    } }
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            binder.linkToDeath(death, 0)
                            candidate.service.attachOwner(owner).ifEmpty { candidate.service.probe() }
                        }.getOrElse { "输入服务初始化失败：${it.message}" }
                    }
                    if (serial != token || !binder.isBinderAlive) return@launch
                    if (error.isNotEmpty()) { lost(error, "unavailable"); return@launch }
                    endpoint = candidate
                    mutable.value = permissionState("ready", "Shizuku 已就绪，支持多指、鼠标和键盘控制", state.value.uid)
                }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                if (connection === this) {
                    val current = endpoint
                    if (current?.retiring == true) close(current)
                    else lost("Shizuku 输入服务已断开，请重新连接", "unavailable")
                }
            }
        }
        connection = next
        try { Shizuku.bindUserService(args, next) }
        catch (error: Exception) { lost("无法绑定 Shizuku 输入服务：${error.message}", "unavailable") }
        main.postDelayed({ if (serial == token && state.value.phase == "binding") lost("Shizuku 输入服务连接超时，请重试", "unavailable") }, 5000)
    }

    fun failed(value: Endpoint, detail: String) {
        main.post { if (endpoint === value) mutable.value = permissionState("unavailable", detail) }
    }

    /** 在输入后端完成释放后回收服务；下一次准备重新绑定。 */
    fun close(value: Endpoint) {
        main.post {
            if (endpoint !== value) return@post
            endpoint = null; value.alive = false
            disconnect()
            if (state.value.phase == "ready") mutable.value = permissionState("granted", "Shizuku 已授权，下次连接时启用")
        }
    }

    private fun lost(detail: String, phase: String) {
        val previous = endpoint
        endpoint = null
        previous?.alive = false
        disconnect()
        mutable.value = permissionState(phase, detail)
        previous?.lost?.forEach { it(detail) }
    }

    private fun disconnect() {
        serial++
        val previous = connection
        connection = null
        if (previous != null) runCatching { Shizuku.unbindUserService(args, previous, true) }
    }
    private fun permissionState(phase: String, detail: String, uid: Int? = null) =
        HostControlPermissionState(phase, detail, uid, accessibilityReady =
            io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService.current != null)
    private const val REQUEST = 5107
}
