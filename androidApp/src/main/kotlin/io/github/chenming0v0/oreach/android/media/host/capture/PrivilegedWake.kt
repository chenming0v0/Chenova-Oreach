// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import android.os.SystemClock
import android.view.InputEvent
import android.view.KeyEvent

/** 已认证的会话开始时点亮屏幕；系统锁屏仍按设备自身规则处理。 */
internal object PrivilegedWake {
    fun wake() {
        val type = runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }
            .getOrElse { Class.forName("android.hardware.input.InputManager") }
        val manager = type.getMethod("getInstance").invoke(null)
        val inject = type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        val now = SystemClock.uptimeMillis()
        try {
            check(inject.invoke(manager, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_WAKEUP, 0), 1) == true)
        } finally {
            inject.invoke(manager, KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_WAKEUP, 0), 1)
        }
    }
}
