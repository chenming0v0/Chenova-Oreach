// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService

/** 可见、可停止的本机守护；不承接网络输入，只恢复本应用的无障碍组件。 */
class AccessibilityKeeperService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val policy = AccessibilityRecoveryPolicy()
    private var restoring = false
    private var started = false
    private var lastWritten: String? = null
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) != lastWritten) {
                policy.settingsChanged()
                schedule(500)
            }
        }
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { schedule(500) }
    }
    private val poll = Runnable { checkService() }
    private val restore = Runnable { finishRestore() }

    override fun onCreate() {
        super.onCreate()
        AccessibilityRecovery.initialize(this)
        try {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "无障碍自动恢复", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, 1, Intent(this, AccessibilityKeeperService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
            val notification = builder.setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Oreach 无障碍自动恢复")
                .setContentText("正在守护本机远程输入服务，可随时停止")
                .setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "停止守护", stop).build()).build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION, notification)
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, observer)
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(screen, filter)
            started = true
        } catch (error: Exception) {
            AccessibilityRecovery.report("无障碍守护启动失败：${error.message}", false)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { AccessibilityRecovery.disable(); stopSelf(); return START_NOT_STICKY }
        if (!started || !AccessibilityRecovery.enabled) { stopSelf(); return START_NOT_STICKY }
        AccessibilityRecovery.report("正在检查无障碍连接", true)
        schedule(0)
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    private fun schedule(delay: Long) { main.removeCallbacks(poll); main.postDelayed(poll, delay) }

    private fun checkService() {
        if (!AccessibilityRecovery.enabled) { stopSelf(); return }
        if (!AccessibilityRecovery.permission) {
            AccessibilityRecovery.report("写入安全设置权限已失效，自动恢复暂停", true)
            schedule(30_000); return
        }
        if (restoring) return
        try {
            val listed = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val enabled = AccessibilityServiceList.contains(listed, AccessibilityRecovery.component) &&
                Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            val connected = RemoteAccessibilityService.current != null
            when (policy.next(enabled, connected, SystemClock.elapsedRealtime())) {
                AccessibilityRecoveryPolicy.Action.ENABLE -> {
                    writeOwn(true)
                    AccessibilityRecovery.report("已恢复无障碍开关，正在等待系统连接", true)
                }
                AccessibilityRecoveryPolicy.Action.REBIND -> {
                    restoring = true
                    writeOwn(false)
                    main.postDelayed(restore, 500)
                    AccessibilityRecovery.report("无障碍连接已失效，正在重新绑定", true)
                }
                AccessibilityRecoveryPolicy.Action.NONE -> AccessibilityRecovery.report(
                    if (connected) "无障碍已连接，自动恢复守护中" else "等待系统恢复无障碍连接", true)
            }
        } catch (error: Exception) { AccessibilityRecovery.report("无障碍恢复失败：${error.message}", true) }
        schedule(15_000)
    }

    private fun writeOwn(enabled: Boolean) {
        // 每次写前重新读取；重绑等待期间其他应用的设置变化必须保留。
        val before = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val next = AccessibilityServiceList.update(before, AccessibilityRecovery.component, enabled)
        if (next != before) {
            check(Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next)) { "系统拒绝更新无障碍启用列表" }
            lastWritten = next
        }
        if (enabled) check(Settings.Secure.putInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)) { "系统拒绝开启无障碍" }
    }
    private fun finishRestore() {
        if (!restoring) return
        try { writeOwn(true) }
        catch (error: Exception) { AccessibilityRecovery.report("无障碍重绑失败：${error.message}", started) }
        finally { restoring = false }
        if (started && AccessibilityRecovery.enabled) schedule(1000)
    }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        // 停止守护不应把重绑中暂时移除的服务留在关闭状态。
        val wasStarted = started
        started = false
        if (restoring && AccessibilityRecovery.permission) finishRestore()
        if (wasStarted) {
            contentResolver.unregisterContentObserver(observer)
            unregisterReceiver(screen)
        }
        started = false
        AccessibilityRecovery.report(if (AccessibilityRecovery.enabled) "守护已停止，打开应用可恢复" else "自动恢复已停止", false)
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "oreach-accessibility-recovery"
        private const val NOTIFICATION = 5108
        private const val STOP = "io.github.chenming0v0.oreach.STOP_ACCESSIBILITY_RECOVERY"
    }
}
