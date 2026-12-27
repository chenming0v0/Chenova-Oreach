// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class PrivilegeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        AccessibilityRecovery.initialize(context)
        AccessibilityRecovery.resume()
        (context.applicationContext as io.github.chenming0v0.oreach.android.OreachApplication).runtimeOwner.restore()
    }
}
