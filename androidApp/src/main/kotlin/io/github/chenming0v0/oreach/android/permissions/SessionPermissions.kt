// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.permissions

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SessionPermissions(private val activity: ComponentActivity, internal val permissionNotice: (String) -> Unit) {
    private val mutex = Mutex()
    private var pending: CompletableDeferred<Boolean>? = null
    private var notificationAsked = false
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending?.complete(granted)
    }

    suspend fun requireNetworkPermission() {
        if (!requestNetworkPermission()) throw SecurityException("unavailable: $NETWORK_DENIED")
    }

    internal suspend fun requestNetworkPermission(): Boolean = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                "unavailable: 请回到应用页面后发起连接"
            }
            val granted = Build.VERSION.SDK_INT < 37 || request(LOCAL_NETWORK)
            if (!granted) permissionNotice(NETWORK_DENIED)
            granted
        }
    }

    suspend fun requestSessionNotification(forBackground: Boolean = false): Boolean = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            val firstRequest = !notificationAsked
            val granted = when {
                Build.VERSION.SDK_INT < 33 -> true
                firstRequest -> {
                    notificationAsked = true
                    request(Manifest.permission.POST_NOTIFICATIONS)
                }
                else -> ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }
            if (!granted && (firstRequest || forBackground)) {
                permissionNotice(if (forBackground) "请允许通知后开启后台接收，常驻通知提供停止入口。"
                    else "通知权限未授予；控制通道仍可连接，请使用页面的断开按钮停止会话。")
            }
            granted
        }
    }

    suspend fun requestPlaybackCaptureAudio(): Boolean = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            check(Build.VERSION.SDK_INT >= 29) { "系统播放音频捕获需要 Android 10 及以上，请取消声音选项后重试。" }
            val granted = request(Manifest.permission.RECORD_AUDIO)
            if (!granted) permissionNotice("录音权限未授予；本次共享继续静音，画面仍可观看。")
            granted
        }
    }

    private suspend fun request(permission: String): Boolean {
        if (ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED) return true
        val result = CompletableDeferred<Boolean>()
        pending = result
        return try {
            launcher.launch(permission)
            result.await()
        } finally { if (pending === result) pending = null }
    }

    fun close() { pending?.cancel(); pending = null }

    companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val NETWORK_DENIED = "未获得局域网权限，已停止连接。请在系统权限设置中允许附近设备访问后重试。"
    }
}
