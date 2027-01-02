// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.R

class SessionService : Service() {
    private val app get() = application as OreachApplication
    private val controller get() = app.sessions
    private var token = -1L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            app.diagnostics.record("remote.stop_requested origin=notification", durable = true)
            app.runtimeOwner.disable(stopSession = true)
            return START_NOT_STICKY
        }
        val requested = intent?.getLongExtra(EXTRA_TOKEN, -1L) ?: -1L
        val restarting = intent == null && app.runtimeOwner.enabled
        if (!restarting && !controller.ownsService(requested)) {
            if (token < 0) {
                if (requested >= 0) enterForeground()
                leave(startId)
            }
            return START_NOT_STICKY
        }
        if (restarting && app.runtimeOwner.prerequisiteFailure() != null) {
            enterForeground()
            app.runtimeOwner.serviceLost()
            leave()
            return START_NOT_STICKY
        }
        if (requested >= 0) token = requested
        if (!enterForeground()) {
            controller.foregroundFailed(token)
            app.runtimeOwner.serviceLost()
            leave()
            return START_NOT_STICKY
        }
        if (restarting) {
            token = controller.adoptService()
            app.runtimeOwner.restore()
        } else {
            controller.foregroundReady(token)
        }
        return if (app.runtimeOwner.enabled) START_STICKY else START_NOT_STICKY
    }

    private fun enterForeground(): Boolean = try {
        ServiceCompat.startForeground(this, NOTIFICATION, notification(this, app.runtimeOwner.enabled),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun leave(startId: Int? = null) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (startId != null) stopSelf(startId) else stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val unexpected = controller.ownsService(token)
        controller.serviceDestroyed(token)
        if (unexpected) app.runtimeOwner.serviceLost()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.github.chenming0v0.oreach.control2.STOP_SESSION"
        const val EXTRA_TOKEN = "session_token"
        internal const val CHANNEL = "oreach-sessions"
        private const val NOTIFICATION = 42

        internal fun updateNotification(context: Context, background: Boolean) {
            context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(context, background))
        }

        private fun notification(context: Context, background: Boolean): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.session_channel), NotificationManager.IMPORTANCE_LOW),
            )
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(context, 1, Intent(context, SessionService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_oreach)
                .setContentTitle(context.getString(R.string.session_title))
                .setContentText(if (background) "后台接收连接已开启；点此查看授权状态" else context.getString(R.string.session_active))
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(R.drawable.ic_oreach, if (background) "停止并关闭开机恢复" else context.getString(R.string.disconnect), stop)
                .setCategory(NotificationCompat.CATEGORY_SERVICE).build()
        }
    }
}
