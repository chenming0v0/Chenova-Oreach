// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.service

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.domain.LocalDevice
import io.github.chenming0v0.oreach.ui.integration.UiRuntime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class BackgroundListeningState(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val busy: Boolean = false,
    val detail: String = "后台接收未开启；关闭界面后停止监听",
)

/** 一个应用只运行一组账号、Tailscale 和来访会话观察任务。所有入口在主线程调用。 */
class SessionRuntimeOwner(private val app: OreachApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences = app.getSharedPreferences("remote_background", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(BackgroundListeningState(enabled = enabled,
        detail = if (enabled) "等待恢复后台接收" else "后台接收未开启；关闭界面后停止监听"))
    internal val state = mutable.asStateFlow()
    val enabled: Boolean get() = preferences.getBoolean("enabled", false)
    private val windows = mutableSetOf<Any>()
    private val visibleWindows = mutableSetOf<Any>()
    private var foregroundPause: Job? = null
    private val currentRuntime = MutableStateFlow<UiRuntime?>(null)
    val runtimeState = currentRuntime.asStateFlow()
    private var runtime: UiRuntime?
        get() = currentRuntime.value
        set(value) { currentRuntime.value = value }
    private var retiringRuntime: UiRuntime? = null
    private var cleanup: Deferred<Unit>? = null
    private var startup: Job? = null
    private var accountWatch: Job? = null
    private var initialization: Deferred<Unit>? = null
    private var initializedRuntime: UiRuntime? = null
    private var detachJob: Job? = null
    private var revision = 0L

    fun attachUi(owner: Any): UiRuntime {
        windows += owner
        detachJob?.cancel()
        return obtainRuntime()
    }

    fun resumeUi(owner: Any) {
        visibleWindows += owner
        if (cleanup?.isCompleted == true) retiringRuntime?.let(::beginCleanup)
        scope.launch {
            foregroundPause?.join()
            if (visibleWindows.isEmpty()) return@launch
            foregroundPause = null
            runtime?.let { current ->
                startRuntime(current)
                initialization?.join()
                if (runtime === current && visibleWindows.isNotEmpty()) current.setAutomaticHostingEnabled(true)
            }
            if (enabled) {
                val blocked = prerequisiteFailure()
                if (blocked == null) restore() else {
                    if (state.value.running) serviceLost()
                    mutable.value = state.value.copy(detail = blocked)
                }
            }
        }
    }

    fun hideUi(owner: Any) {
        visibleWindows -= owner
        if (visibleWindows.isEmpty() && !state.value.running && !state.value.busy &&
            !app.media.state.value.active && runtime?.media?.state?.value?.retainsResources != true) {
            pauseForegroundHosting()
        }
    }

    private fun pauseForegroundHosting(force: Boolean = false) {
        val current = runtime
        if (!force && (app.media.state.value.active || current?.media?.state?.value?.retainsResources == true)) return
        current?.setAutomaticHostingEnabled(false)
        if (foregroundPause?.isActive == true || (!force && foregroundPause != null)) return
        // 暂停新的自动接入；已批准共享及系统录屏授权可以跨 Activity 离屏继续。
        foregroundPause = scope.launch {
            try { app.sessions.stopAndAwait { stopMedia(current) } }
            catch (error: Exception) { mutable.value = state.value.copy(detail = "会话回收失败，请重试停止：${error.message}") }
        }
    }

    fun detachUi(owner: Any, changingConfiguration: Boolean) {
        visibleWindows -= owner
        windows -= owner
        if (windows.isNotEmpty() || state.value.running || state.value.busy) return
        detachJob?.cancel()
        detachJob = scope.launch {
            // 重建窗口复用原运行时；真正退出仍完整回收。
            if (changingConfiguration) delay(1_000)
            if (windows.isEmpty() && !state.value.running && !state.value.busy) retireRuntime()
        }
    }

    suspend fun enable(): Boolean {
        if (enabled && state.value.running) return true
        val blocked = prerequisiteFailure()
        if (blocked != null) { mutable.value = state.value.copy(detail = blocked); return false }
        check(preferences.edit().putBoolean("enabled", true).commit()) { "后台接收设置保存失败" }
        mutable.value = state.value.copy(enabled = true)
        if (cleanup?.isCompleted == true) retiringRuntime?.let(::beginCleanup)
        restore()?.join()
        return state.value.running
    }

    fun deferBootRestore() {
        if (!enabled || state.value.running) return
        mutable.value = state.value.copy(enabled = true, busy = false, detail = "系统限制开机自动启动，请点通知或打开应用恢复后台接收")
    }

    /** Receiver 直接进入该方法，首次挂起前启动 FGS，保留开机/升级广播的启动资格。 */
    fun restore(): Job? {
        if (!enabled || state.value.running || startup?.isActive == true) return startup
        val blocked = prerequisiteFailure()
        if (blocked != null) {
            mutable.value = state.value.copy(enabled = true, running = false, busy = false, detail = blocked)
            return null
        }
        val ticket = ++revision
        mutable.value = state.value.copy(enabled = true, busy = true, detail = "正在恢复后台接收")
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                foregroundPause?.join()
                cleanup?.await()
                app.sessions.setBackgroundListening(true)
                if (ticket != revision || !enabled) return@launch
                val current = obtainRuntime()
                initialization?.await()
                if (ticket != revision || !enabled) return@launch
                current.setAutomaticHostingEnabled(true)
                mutable.value = BackgroundListeningState(true, true, false, "后台监听已开启；重启或更新后会尝试恢复")
                BootRecoveryNotice.cancel(app)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (ticket == revision) {
                    mutable.value = BackgroundListeningState(enabled, detail = "后台恢复失败，请打开应用重试：${error.message}")
                    app.sessions.setBackgroundListening(false)
                    if (windows.isEmpty()) retireRuntime()
                }
            } finally {
                if (ticket == revision) mutable.value = state.value.copy(busy = false)
            }
        }.also { startup = it }
    }

    fun disable(stopSession: Boolean = false) {
        ++revision
        startup?.cancel(); startup = null
        // 通知停止必须先落盘，避免进程退出后由 sticky/开机广播重新开启。
        val saved = preferences.edit().putBoolean("enabled", false).commit()
        mutable.value = BackgroundListeningState(detail = if (saved) "后台接收已停止；开机恢复已关闭" else "停止设置保存失败，请重新关闭后台接收")
        if (stopSession) runtime?.setAutomaticHostingEnabled(false)
        if (windows.isEmpty() && (runtime != null || retiringRuntime != null)) retireRuntime()
        else if (stopSession || visibleWindows.isEmpty()) pauseForegroundHosting(force = stopSession)
        else scope.launch { app.sessions.setBackgroundListening(false) }
    }

    fun serviceLost() {
        ++revision
        startup?.cancel(); startup = null
        mutable.value = BackgroundListeningState(enabled, detail = "后台服务已停止，请打开应用恢复监听")
        runtime?.setAutomaticHostingEnabled(false)
        if (windows.isEmpty() && (runtime != null || retiringRuntime != null)) retireRuntime()
        else app.sessions.stop()
    }

    /** 服务停止也要释放 MediaPort 的所有者，单停 Coordinator 会遗留下一次连接的占用。 */
    suspend fun stopMedia() {
        val current = withContext(Dispatchers.Main.immediate) { runtime ?: retiringRuntime }
        stopMedia(current)
    }

    private suspend fun stopMedia(current: UiRuntime?) {
        withContext(Dispatchers.Main.immediate) { current?.stopAutomaticHostingAndAwait() }
        val authorization = current?.media?.state?.value?.authorization ?: app.media.state.value.authorization
        if (authorization != null) {
            app.mediaPort.interrupt(authorization)
            app.mediaPort.release(authorization)
        } else app.media.stopAndAwait("service_stop")
    }

    private fun obtainRuntime(): UiRuntime {
        runtime?.let { startRuntime(it); return it }
        val next = UiRuntime(app.sessionEngine, app.secrets, scope, app.platform.officialServer,
            LocalDevice(Build.MODEL.take(64), "android"), app.mediaPort)
        runtime = next
        startRuntime(next)
        return next
    }

    private fun startRuntime(next: UiRuntime) {
        if (initializedRuntime === next || initialization?.isActive == true) return
        initialization = scope.async {
            try {
                cleanup?.await()
                if (runtime !== next) return@async
                withContext(Dispatchers.IO) { app.mediaBindings.configure() }
                if (runtime !== next) return@async
                next.start()
                initializedRuntime = next
                accountWatch = scope.launch {
                    next.state.collect { snapshot ->
                        val account = snapshot.account
                        val tunnel = snapshot.tailscale
                        if (visibleWindows.isEmpty() && windows.isNotEmpty() && !state.value.running && !state.value.busy &&
                            !snapshot.media.retainsResources) pauseForegroundHosting()
                        if (enabled && account.loaded && !account.busy && tunnel.identityKnown && !tunnel.busy &&
                            account.storedProfileIds.isEmpty() && !tunnel.loggedIn) disable(stopSession = true)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                mutable.value = state.value.copy(running = false, busy = false, detail = "监听初始化失败：${error.message}")
                next.setAutomaticHostingEnabled(false)
                if (windows.isEmpty()) retireRuntime()
                throw error
            }
        }
    }

    private fun retireRuntime() {
        val previous = runtime ?: retiringRuntime ?: return
        if (runtime == null && cleanup?.isActive == true) return
        runtime = null
        initializedRuntime = null
        initialization?.cancel(); initialization = null
        accountWatch?.cancel(); accountWatch = null
        previous.setAutomaticHostingEnabled(false)
        previous.dispose()
        beginCleanup(previous)
    }

    private fun beginCleanup(previous: UiRuntime) {
        val preceding = cleanup
        retiringRuntime = previous
        cleanup = scope.async {
            try {
                // 前次回收失败时，显式停止仍可重试相同所有者。
                preceding?.join()
                foregroundPause?.join()
                app.sessions.stopAndAwait { stopMedia(previous) }
                previous.awaitDisposed()
                // 原生同账号注册也有续租任务；关闭引擎后由下一次运行时从现有 secrets 恢复。
                app.native.close()
                if (retiringRuntime === previous) retiringRuntime = null
            } catch (error: Exception) {
                mutable.value = state.value.copy(running = false, busy = false, detail = "会话尚未完全回收，请重试停止：${error.message}")
                throw error
            }
        }
    }

    internal fun prerequisiteFailure(): String? {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return "请允许通知后开启后台接收，常驻通知提供停止入口"
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return "请在系统设置中允许通知后恢复后台接收"
        if (Build.VERSION.SDK_INT >= 26 && app.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(SessionService.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE)
            return "请在系统设置中开启远程连接通知频道后恢复后台接收"
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(app, SessionPermissions.LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)
            return "请打开应用并授予局域网权限后恢复后台接收"
        return null
    }
}
