// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.service.BootRecoveryNotice

class PrivilegeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        AccessibilityRecovery.initialize(context)
        AccessibilityRecovery.resume()
        val owner = (context.applicationContext as OreachApplication).runtimeOwner
        if (!owner.enabled) return
        if (action == Intent.ACTION_BOOT_COMPLETED && Build.VERSION.SDK_INT >= 35) {
            // Android 15+ 收紧 BOOT_COMPLETED 启动前台服务；交给用户点通知后在前台恢复（resumeUi 会调 restore）。
            owner.deferBootRestore()
            BootRecoveryNotice.show(context)
            return
        }
        val job = try { owner.restore() } catch (_: RuntimeException) { null }
        if (job == null) {
            if (!owner.state.value.running) BootRecoveryNotice.show(context)
            return
        }
        job.invokeOnCompletion { if (!owner.state.value.running) BootRecoveryNotice.show(context) }
    }
}
