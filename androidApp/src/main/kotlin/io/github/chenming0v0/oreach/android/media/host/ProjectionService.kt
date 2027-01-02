// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import io.github.chenming0v0.oreach.android.media.host.capture.PrivilegedCapture
import io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 系统录屏或显式选择的特权镜像共用可见共享服务；每个请求票据只消费一次。 */
class ProjectionService : Service() {
    interface Callbacks {
        /** 交给本机 registry 登记 CaptureId，然后在管理线程 prepare。 */
        fun onAuthorized(bridge: HostCaptureBridge)
        /** 线程安全读取当前本机租约；每次输入和 launch 前调用，禁止在此等待主线程。 */
        fun isSessionAuthorized(bridge: HostCaptureBridge, mediaId: Long, generation: Long): Boolean
        /** 必须使 CaptureId 失效并调度统一媒体 stop；不在此回调等待 join。 */
        fun onRevoked(bridge: HostCaptureBridge, reason: String)
        /** 捕获区域几何变化只关闭无法映射的输入，仍保留用户已批准的观看会话。 */
        fun onInputMappingChanged(bridge: HostCaptureBridge, available: Boolean, detail: String) = Unit
        fun onFailure(code: String, detail: String)
    }
    private var bridge: HostCaptureBridge? = null
    private var consumed = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            bridge?.revoke("user")
            if (bridge == null) stopSelf()
            return START_NOT_STICKY
        }
        val ticket = intent?.getLongExtra("ticket", 0) ?: 0
        val request = callbacks.remove(ticket)
        if (request == null) { if (bridge == null) stopSelf(); return START_NOT_STICKY }
        val callback = request.callback
        if (consumed) {
            callback.onFailure("busy", "已有录屏授权会话，请停止后重新授权")
            return START_NOT_STICKY
        }
        consumed = true
        val trace = ProjectionTrace(this)
        var acquired: android.media.projection.MediaProjection? = null
        try {
            val notificationManager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) notificationManager.createNotificationChannel(
                NotificationChannel(CHANNEL, "远程屏幕共享", NotificationManager.IMPORTANCE_LOW),
            )
            val stop = PendingIntent.getService(this, 5601, Intent(this, ProjectionService::class.java).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
            val notification = builder.setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("正在共享屏幕")
                .setContentText("点击停止以结束本次共享").setOngoing(true).addAction(android.R.drawable.ic_media_pause, "停止", stop).build()
            if (request.endpoint != null) {
                if (Build.VERSION.SDK_INT >= 34) startForeground(5601, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                else startForeground(5601, notification)
                val created = HostCaptureBridge(this, null, callback, trace, PrivilegedCapture(request.endpoint))
                bridge = created
                created.registerCallback()
                callback.onAuthorized(created)
                return START_NOT_STICKY
            }
            if (Build.VERSION.SDK_INT >= 29) startForeground(5601, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(5601, notification)
            @Suppress("DEPRECATION")
            val data = intent!!.getParcelableExtra<Intent>("projection") ?: error("授权数据已失效")
            intent.removeExtra("projection")
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            trace.record("get_media_projection_call")
            val projection = manager.getMediaProjection(intent.getIntExtra("result", 0), data) ?: error("系统未创建录屏会话")
            acquired = projection
            trace.record("get_media_projection_return", org.json.JSONObject().put("projection_identity", System.identityHashCode(projection)))
            val created = HostCaptureBridge(this, projection, callback, trace)
            bridge = created
            created.registerCallback()
            callback.onAuthorized(created)
        } catch (error: Exception) {
            callback.onFailure("capture_unavailable", "无法启动屏幕共享：${error.cause?.message ?: error.message}")
            if (bridge == null) { acquired?.stop(); consumed = false } else bridge?.revoke("failed")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }
    internal fun finished(owner: HostCaptureBridge) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (bridge === owner) {
            bridge = null
            consumed = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
    override fun onDestroy() {
        bridge?.revoke("capture_revoked")
        bridge = null
        consumed = false
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "oreach_media_projection"
        private const val STOP = "io.github.chenming0v0.oreach.STOP_PROJECTION"
        private val ids = AtomicLong(1)
        private data class Request(val callback: Callbacks, val endpoint: ShizukuConnection.Endpoint? = null)
        private val callbacks = ConcurrentHashMap<Long, Request>()
        internal fun startPrivileged(context: Context, endpoint: ShizukuConnection.Endpoint, callback: Callbacks) {
            val ticket = ids.getAndIncrement()
            callbacks[ticket] = Request(callback, endpoint)
            val intent = Intent(context, ProjectionService::class.java).putExtra("ticket", ticket)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (error: RuntimeException) {
                callbacks.remove(ticket)
                callback.onFailure("capture_unavailable", "无法启动特权屏幕共享服务：${error.message}")
            }
        }
        fun startApproved(context: Context, result: Int, data: Intent, callback: Callbacks) {
            val ticket = ids.getAndIncrement()
            callbacks[ticket] = Request(callback)
            val intent = Intent(context, ProjectionService::class.java).putExtra("ticket", ticket)
                .putExtra("result", result).putExtra("projection", data)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (error: RuntimeException) {
                callbacks.remove(ticket)
                callback.onFailure("capture_unavailable", "无法启动录屏前台服务")
            }
        }
    }
}

/** 只观察真实系统调用。独立锁内仅保存事件，不调度主线程或改变授权。 */
internal class ProjectionTrace(context: Context) {
    val id: String = java.util.UUID.randomUUID().toString()
    private val events = org.json.JSONArray()
    private val file = if (io.github.chenming0v0.oreach.android.BuildConfig.DEBUG)
        java.io.File(context.filesDir, "media-evidence/app/capture-system-$id.jsonl") else null

    @Synchronized fun record(event: String, values: org.json.JSONObject = org.json.JSONObject()) {
        val entry = org.json.JSONObject(values.toString()).put("trace_id", id).put("event", event)
            .put("sequence", events.length() + 1).put("monotonic_ns", android.os.SystemClock.elapsedRealtimeNanos())
        events.put(entry)
        // 文件失败保留logcat证据；诊断写入不能改变媒体生命周期。
        file?.let { traceFile ->
            android.util.Log.i("OreachCaptureTrace", entry.toString())
            runCatching { traceFile.parentFile?.mkdirs(); traceFile.appendText(entry.toString() + "\n") }
                .onFailure { android.util.Log.e("OreachCaptureTrace", "捕获trace写入失败", it) }
        }
    }
    @Synchronized fun snapshot(): org.json.JSONArray = org.json.JSONArray(events.toString())
}
