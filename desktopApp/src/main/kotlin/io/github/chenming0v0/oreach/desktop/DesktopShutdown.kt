// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 安装器按进程发送退出请求，隐藏到托盘后仍走完整的会话收尾流程。 */
internal suspend fun awaitInstallerExit(lifecycle: DesktopWindowLifecycle) {
    val kernel = Kernel32.INSTANCE
    val name = "Local\\Chenova.Oreach.Exit.${ProcessHandle.current().pid()}"
    val event = kernel.CreateEvent(null, false, false, name) ?: return
    try {
        val requested = withContext(Dispatchers.IO) {
            while (currentCoroutineContext().isActive) {
                when (kernel.WaitForSingleObject(event, 1000)) {
                    WinBase.WAIT_OBJECT_0 -> return@withContext true
                    WinError.WAIT_TIMEOUT -> continue
                    else -> break
                }
            }
            false
        }
        if (requested) lifecycle.exit()
    } finally {
        kernel.CloseHandle(event)
    }
}

internal suspend fun drainDesktopSession(cleanup: suspend () -> Unit) {
    withTimeoutOrNull(10_000) {
        while (true) {
            try {
                cleanup()
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                System.err.println("退出时重试回收：${DesktopDiagnostics.message(error)}")
                delay(200)
            }
        }
    }
}

internal fun armDesktopExitDeadline() {
    Thread({
        // JVM 无法取消卡住的原生调用。进程结束时 Windows 作业对象会一并回收采集子进程。
        Thread.sleep(15_000)
        System.err.println("退出超时，正在结束桌面进程。")
        Runtime.getRuntime().halt(1)
    }, "oreach-exit-deadline").apply {
        isDaemon = true
        start()
    }
}
