// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import io.github.chenming0v0.oreach.android.media.host.input.IHostInputService
import io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

internal data class RootPermissionState(
    val phase: String = "disabled",
    val detail: String = "独立 Root 尚未启用",
    val busy: Boolean = false,
)

/** 启动只读取偏好；显式授权或已启用后的会话准备才会访问 su。 */
internal object RootConnection {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(RootPermissionState())
    val state: StateFlow<RootPermissionState> = mutable.asStateFlow()
    private lateinit var context: Context
    private val owner = Binder()
    private var enabled = false
    private var serial = 0L
    private var authorizing = false
    private var connection: Binding? = null
    private var timeout: Runnable? = null
    @Volatile private var endpoint: ShizukuConnection.Endpoint? = null
    val ready: Boolean get() = endpoint?.let { it.alive && !it.retiring } == true && state.value.phase == "ready"

    fun acquire(): ShizukuConnection.Endpoint? = endpoint?.takeIf { it.alive && !it.retiring && state.value.phase == "ready" }

    fun initialize(value: Context) {
        checkMainThread()
        if (::context.isInitialized) return
        context = value.applicationContext
        enabled = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(ENABLED, false)
        if (enabled) mutable.value = idleState()
    }

    /** 仅观察现有 Binder，不创建 shell，也不自动重新授权。 */
    fun refresh() {
        checkMainThread()
        val current = connection ?: return
        if (current.binder?.isBinderAlive == false) disconnected(current)
    }

    fun request() {
        checkMainThread()
        if (!::context.isInitialized) return
        enabled = true
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(ENABLED, true).apply()
        refresh()
        if (ready || state.value.busy || endpoint != null) return
        if (authorizing) {
            mutable.value = RootPermissionState("unavailable", "上一次 Root 授权尚未返回，请先处理授权窗口后重试")
            return
        }
        begin(explicit = true)
    }

    /** 仅恢复用户选择启用的后端；本次进程内的拒绝或故障需要显式重试。 */
    suspend fun prepare() = withContext(Dispatchers.Main.immediate) {
        if (!::context.isInitialized || !enabled) return@withContext
        refresh()
        if (state.value.phase == "idle" && !authorizing) begin(explicit = false)
        state.first { !it.busy }
        Unit
    }

    private fun begin(explicit: Boolean) {
        val token = ++serial
        authorizing = true
        mutable.value = RootPermissionState("authorizing", "正在请求 Root 授权，请在 Root 管理器中确认", true)
        armTimeout(token, 25_000, "Root 授权超时，请处理授权窗口后重试")
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                // libsu 会缓存普通 shell；仅用户重试时清除，避免一直复用拒绝后的结果。
                if (explicit) Shell.getCachedShell()?.takeIf { !it.isRoot }?.close()
                Shell.getShell().isRoot
            }
            withContext(Dispatchers.Main.immediate) {
                authorizing = false
                if (serial != token) return@withContext
                when {
                    result.isFailure -> lose("Root 授权失败：${result.exceptionOrNull()?.message}")
                    result.getOrDefault(false) -> bind(token)
                    else -> lose("未获得 Root 权限，请检查设备 Root 状态及 Root 管理器授权", "denied")
                }
            }
        }
    }

    private fun bind(token: Long) {
        val next = Binding(token)
        connection = next
        mutable.value = RootPermissionState("binding", "正在连接 Root 输入服务", true)
        armTimeout(token, 12_000, "Root 输入服务连接超时，请重启应用后重试")
        try { RootService.bind(Intent(context, RootInputService::class.java), next) }
        catch (error: Exception) { lose("无法绑定 Root 输入服务：${error.message}") }
    }

    private class Binding(val token: Long) : ServiceConnection {
        var binder: IBinder? = null
        var death: IBinder.DeathRecipient? = null
        var candidate: ShizukuConnection.Endpoint? = null
        override fun onServiceConnected(name: ComponentName, service: IBinder) { connected(this, service) }
        override fun onServiceDisconnected(name: ComponentName) { disconnected(this) }
        override fun onBindingDied(name: ComponentName) { disconnected(this) }
        override fun onNullBinding(name: ComponentName) {
            if (current(this)) lose("Root 输入服务未返回输入接口")
        }
    }

    private fun current(value: Binding) = connection === value && serial == value.token

    private fun connected(value: Binding, binder: IBinder) {
        if (!current(value)) {
            // libsu 6 的待绑定回调可能在超时后到达，必须回收对应的旧连接。
            runCatching { RootService.unbind(value) }
            return
        }
        if (value.binder != null) return
        val candidate = ShizukuConnection.Endpoint(IHostInputService.Stub.asInterface(binder), ::close, ::failed)
        val death = IBinder.DeathRecipient { main.post { disconnected(value) } }
        value.binder = binder
        value.death = death
        value.candidate = candidate
        try { binder.linkToDeath(death, 0) }
        catch (error: Exception) { lose("无法监听 Root 输入服务：${error.message}"); return }
        scope.launch(Dispatchers.IO) {
            val error = runCatching {
                candidate.service.attachOwner(owner).ifEmpty { candidate.service.probe() }
            }.getOrElse { "Root 输入服务初始化失败：${it.message}" }
            withContext(Dispatchers.Main.immediate) {
                if (!current(value)) return@withContext
                if (!binder.isBinderAlive) { disconnected(value); return@withContext }
                if (error.isNotEmpty()) { lose(error); return@withContext }
                clearTimeout()
                endpoint = candidate
                mutable.value = RootPermissionState("ready", "Root 已就绪，支持多指、鼠标和键盘控制")
            }
        }
    }

    private fun disconnected(value: Binding) {
        if (!current(value)) return
        val previous = endpoint
        if (previous?.retiring == true) closeOnMain(previous)
        else lose("Root 输入服务已断开，远程输入已结束，请重新授权连接")
    }

    private fun failed(value: ShizukuConnection.Endpoint, detail: String) {
        main.post {
            if (endpoint !== value) return@post
            mutable.value = RootPermissionState("unavailable", detail)
            // 保留 Binder 供后端释放按键和触点，完成释放后由 close 解绑。
            value.lost.forEach { it(detail) }
        }
    }

    private fun close(value: ShizukuConnection.Endpoint) { main.post { closeOnMain(value) } }

    private fun closeOnMain(value: ShizukuConnection.Endpoint) {
        if (endpoint !== value) return
        endpoint = null
        value.retiring = true
        value.alive = false
        disconnect()
        if (state.value.phase != "unavailable") mutable.value = idleState()
    }

    private fun lose(detail: String, phase: String = "unavailable") {
        val previous = endpoint
        endpoint = null
        previous?.alive = false
        disconnect()
        mutable.value = RootPermissionState(phase, detail)
        previous?.lost?.forEach { it(detail) }
    }

    private fun disconnect() {
        serial++
        clearTimeout()
        val previous = connection
        connection = null
        if (previous != null) {
            previous.candidate?.alive = false
            previous.death?.let { death -> runCatching { previous.binder?.unlinkToDeath(death, 0) } }
            runCatching { RootService.unbind(previous) }
        }
    }

    private fun armTimeout(token: Long, delay: Long, detail: String) {
        clearTimeout()
        timeout = Runnable { if (serial == token && state.value.busy) lose(detail) }.also { main.postDelayed(it, delay) }
    }

    private fun clearTimeout() { timeout?.let { main.removeCallbacks(it) }; timeout = null }
    private fun idleState() = RootPermissionState("idle", "独立 Root 已启用，下次远程连接时准备输入服务")
    private fun checkMainThread() { check(Looper.myLooper() == Looper.getMainLooper()) }
    private const val PREFERENCES = "oreach_root_input"
    private const val ENABLED = "enabled"
}
