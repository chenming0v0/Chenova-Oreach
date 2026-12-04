// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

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
