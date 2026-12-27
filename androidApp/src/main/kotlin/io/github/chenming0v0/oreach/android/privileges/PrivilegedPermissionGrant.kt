// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock

/** 只授予当前 APK 的固定权限；授权由本机设置页触发，不接受远端命令或包名。 */
internal object PrivilegedPermissionGrant {
    fun grant(context: Context): String {
        val permission = "android.permission.WRITE_SECURE_SETTINGS"
        val app = context.applicationInfo
        val process = ProcessBuilder("/system/bin/pm", "grant", "--user", (app.uid / 100_000).toString(),
            app.packageName, permission).redirectErrorStream(true).start()
        return try {
            val deadline = SystemClock.elapsedRealtime() + 5000
            var exit: Int? = null
            while (exit == null && SystemClock.elapsedRealtime() < deadline) {
                exit = try { process.exitValue() } catch (_: IllegalThreadStateException) { null }
                if (exit == null) Thread.sleep(50)
            }
            if (exit == null) {
                process.destroy()
                "授予写入安全设置超时，请重试"
            } else if (process.exitValue() != 0) {
                "系统拒绝写入安全设置授权：" + process.inputStream.bufferedReader().readText().take(300)
            } else if (context.packageManager.checkPermission(permission, app.packageName) != PackageManager.PERMISSION_GRANTED) {
                "系统未确认写入安全设置授权"
            } else ""
        } finally { process.inputStream.close() }
    }
}
