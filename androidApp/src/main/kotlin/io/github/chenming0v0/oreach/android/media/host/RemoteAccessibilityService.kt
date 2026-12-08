// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** 只能由用户在系统无障碍设置中启用。 */
class RemoteAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { current = this; io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection.accessibilityChanged() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { AccessibilityInputBridge.serviceLost() }
    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection.accessibilityChanged()
        AccessibilityInputBridge.serviceLost()
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        if (current === this) current = null
        io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection.accessibilityChanged()
        AccessibilityInputBridge.serviceLost()
        super.onDestroy()
    }
    companion object {
        @Volatile internal var current: RemoteAccessibilityService? = null
            private set
    }
}
