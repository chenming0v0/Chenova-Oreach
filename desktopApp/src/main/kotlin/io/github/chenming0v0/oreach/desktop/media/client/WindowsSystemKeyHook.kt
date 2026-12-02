// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WH_KEYBOARD_LL 只捕获本机 shell 会先消费的系统组合键。
 *
 * 普通按键仍交给 AWT/输入法，避免文字模式重复发送；回调里的任何异常都放行，
 * 保证钩子失效时用户仍能使用本机键盘。安装线程自带消息循环，关闭时必须唤醒并解挂。
 */
internal class WindowsSystemKeyHook(
    private val active: () -> Boolean,
    private val dispatch: (virtualKey: Int, down: Boolean, modifiers: Int, extended: Boolean) -> Unit,
) {
    private val captureState = SystemKeyCaptureState()
    private val procedure = object : WinUser.LowLevelKeyboardProc {
        override fun callback(code: Int, wParam: WPARAM, info: WinUser.KBDLLHOOKSTRUCT): LRESULT {
            val down = when (wParam.longValue().toInt()) {
                WM_KEYDOWN, WM_SYSKEYDOWN -> true
                WM_KEYUP, WM_SYSKEYUP -> false
                else -> null
            }
            if (code == HC_ACTION && down != null && enabled) {
                try {
                    val virtualKey = info.vkCode
                    val modifiers = modifiers()
                    if (active() && captureState.capture(virtualKey, down,
                            alt = (modifiers and MOD_ALT) != 0, ctrl = (modifiers and MOD_CONTROL) != 0,
                            shift = (modifiers and MOD_SHIFT) != 0)) {
                        dispatch(virtualKey, down, modifiers, (info.flags and LLKHF_EXTENDED) != 0)
                        return LRESULT(1)
                    }
                } catch (_: Throwable) {
                    // 放行：不能让钩子在本机异常时吞掉输入。
                }
            }
            val raw = info.pointer?.let { LPARAM(Pointer.nativeValue(it)) } ?: LPARAM(0)
            return User32.INSTANCE.CallNextHookEx(hook, code, wParam, raw)
        }
    }

    @Volatile private var enabled = false
    @Volatile private var hook: WinUser.HHOOK? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var threadId = 0
    private var shutdownHook: Thread? = null

    @Synchronized
    fun setEnabled(value: Boolean) {
        if (value) {
            if (enabled) return
            if (install()) enabled = true
        } else {
            if (!enabled && hook == null) return
            enabled = false
            uninstall()
        }
    }

    @Synchronized
    fun close() {
        enabled = false
        captureState.reset()
        uninstall()
    }

    private fun install(): Boolean {
        if (hook != null) return true
        captureState.reset()
        val ready = CountDownLatch(1)
        val worker = Thread({ messageLoop(ready) }, "oreach-system-key-hook").apply {
            isDaemon = true
            start()
        }
        thread = worker
        if (!ready.await(2, TimeUnit.SECONDS) || hook == null) {
            uninstall()
            return false
        }
        shutdownHook = Thread({ close() }, "oreach-system-key-hook-close").also {
            runCatching { Runtime.getRuntime().addShutdownHook(it) }
        }
        return true
    }

    private fun messageLoop(ready: CountDownLatch) {
        try {
            val module = Kernel32.INSTANCE.GetModuleHandle(null)
            val installed = User32.INSTANCE.SetWindowsHookEx(WH_KEYBOARD_LL, procedure, module, 0)
                ?: return
            hook = installed
            threadId = Kernel32.INSTANCE.GetCurrentThreadId()
            ready.countDown()
            val message = WinUser.MSG()
            while (User32.INSTANCE.GetMessage(message, null, 0, 0) > 0) {
                User32.INSTANCE.TranslateMessage(message)
                User32.INSTANCE.DispatchMessage(message)
            }
        } catch (_: Throwable) {
            // 安装失败时保持 hook 为空，调用方会退化为普通 AWT 键盘。
        } finally {
            ready.countDown()
            val installed = hook
            hook = null
            threadId = 0
            if (installed != null) runCatching { User32.INSTANCE.UnhookWindowsHookEx(installed) }
        }
    }

    private fun uninstall() {
        val id = threadId
        if (id != 0) runCatching { User32.INSTANCE.PostThreadMessage(id, WM_QUIT, WPARAM(0), LPARAM(0)) }
        val worker = thread
        if (worker != null && worker !== Thread.currentThread()) runCatching { worker.join(750) }
        val installed = hook
        hook = null
        if (installed != null) runCatching { User32.INSTANCE.UnhookWindowsHookEx(installed) }
        thread = null
        threadId = 0
        shutdownHook?.let { runCatching { Runtime.getRuntime().removeShutdownHook(it) } }
        shutdownHook = null
    }

    private fun modifiers(): Int {
        var value = 0
        if (pressed(VK_SHIFT)) value = value or MOD_SHIFT
        if (pressed(VK_CONTROL)) value = value or MOD_CONTROL
        if (pressed(VK_MENU)) value = value or MOD_ALT
        if (pressed(VK_LWIN) || pressed(VK_RWIN)) value = value or MOD_META
        return value
    }

    private fun pressed(virtualKey: Int): Boolean =
        (User32.INSTANCE.GetAsyncKeyState(virtualKey).toInt() and 0x8000) != 0

    private companion object {
        const val WH_KEYBOARD_LL = 13
        const val HC_ACTION = 0
        const val WM_KEYDOWN = 0x0100
        const val WM_KEYUP = 0x0101
        const val WM_SYSKEYDOWN = 0x0104
        const val WM_SYSKEYUP = 0x0105
        const val WM_QUIT = 0x0012
        const val LLKHF_EXTENDED = 0x01
        const val MOD_ALT = 4
        const val MOD_CONTROL = 2
        const val MOD_SHIFT = 1
        const val MOD_META = 8
        const val VK_SHIFT = 0x10
        const val VK_CONTROL = 0x11
        const val VK_MENU = 0x12
        const val VK_LWIN = 0x5B
        const val VK_RWIN = 0x5C
    }
}

/** 纯状态机，便于在无 Windows 的云端 JVM 上验证抓取范围。 */
internal class SystemKeyCaptureState {
    private var winDown = false

    fun reset() { winDown = false }

    fun capture(virtualKey: Int, down: Boolean, alt: Boolean, ctrl: Boolean, shift: Boolean): Boolean {
        // Ctrl+Alt+Del 是 SAS，用户态钩子收不到也不应承诺。
        if (virtualKey == VK_DELETE && ctrl && alt) return false
        val winKey = virtualKey == VK_LWIN || virtualKey == VK_RWIN
        val capture = winKey || winDown ||
            (virtualKey == VK_TAB && alt) ||
            (virtualKey == VK_F4 && alt) ||
            (virtualKey == VK_ESCAPE && (alt || ctrl || (ctrl && shift))) ||
            (virtualKey == VK_SPACE && alt) ||
            virtualKey == VK_APPS ||
            virtualKey == VK_SNAPSHOT
        if (winKey) winDown = down
        return capture
    }

    private companion object {
        const val VK_DELETE = 0x2E
        const val VK_TAB = 0x09
        const val VK_F4 = 0x73
        const val VK_ESCAPE = 0x1B
        const val VK_SPACE = 0x20
        const val VK_APPS = 0x5D
        const val VK_SNAPSHOT = 0x2C
        const val VK_LWIN = 0x5B
        const val VK_RWIN = 0x5C
    }
}
