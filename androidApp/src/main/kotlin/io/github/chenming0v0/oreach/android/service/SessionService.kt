// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
    private val controller get() = (application as OreachApplication).sessions
    private var token = -1L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            (application as OreachApplication).diagnostics.record("remote.stop_requested origin=notification", durable = true)
            controller.stop()
            return START_NOT_STICKY
        }
        token = intent?.getLongExtra(EXTRA_TOKEN, -1L) ?: -1L
        if (token < 0) { stopSelf(); return START_NOT_STICKY }
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.session_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_oreach)
            .setContentTitle(getString(R.string.session_title))
            .setContentText(getString(R.string.session_active))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_oreach, getString(R.string.disconnect), stop)
            .setCategory(NotificationCompat.CATEGORY_SERVICE).build()
        try {
            ServiceCompat.startForeground(this, 42, notification,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
            controller.foregroundReady(token)
        } catch (_: RuntimeException) {
            controller.foregroundFailed(token)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        controller.serviceDestroyed(token)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.github.chenming0v0.oreach.control2.STOP_SESSION"
        const val EXTRA_TOKEN = "session_token"
        private const val CHANNEL = "oreach-sessions"
    }
}
