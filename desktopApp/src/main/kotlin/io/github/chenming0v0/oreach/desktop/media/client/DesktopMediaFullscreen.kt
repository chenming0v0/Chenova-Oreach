// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinUser.MONITORINFO
import java.awt.EventQueue
import java.awt.Rectangle
import java.awt.Window

/** 原 HWND 上切换无边框全屏，避免 AWT dispose/setUndecorated 重建活动 Surface。 */
class DesktopMediaFullscreen(private val window: Window) {
    private var previousBounds: Rectangle? = null
    private var previousStyle = 0
    fun setEnabled(enabled: Boolean) {
        check(EventQueue.isDispatchThread() && window.isDisplayable)
        if (enabled == (previousBounds != null)) return
        val hwnd = HWND(Native.getWindowPointer(window))
        val user = User32.INSTANCE
        if (enabled) {
            previousStyle = user.GetWindowLong(hwnd, -16)
            val current = RECT()
            check(user.GetWindowRect(hwnd, current))
            val monitor = user.MonitorFromWindow(hwnd, 2)
            val info = MONITORINFO()
            check(user.GetMonitorInfo(monitor, info).booleanValue())
            previousBounds = Rectangle(current.left, current.top, current.right - current.left, current.bottom - current.top)
            user.SetWindowLong(hwnd, -16, previousStyle and 0x00cf0000.inv())
            val target = info.rcMonitor
            check(user.SetWindowPos(hwnd, null, target.left, target.top, target.right - target.left, target.bottom - target.top, 0x0020 or 0x0004))
        } else {
            val bounds = requireNotNull(previousBounds)
            user.SetWindowLong(hwnd, -16, previousStyle)
            check(user.SetWindowPos(hwnd, null, bounds.x, bounds.y, bounds.width, bounds.height, 0x0020 or 0x0004))
            previousBounds = null
        }
    }
}
