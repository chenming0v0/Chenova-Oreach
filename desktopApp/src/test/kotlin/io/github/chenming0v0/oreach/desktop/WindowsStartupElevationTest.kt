// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.platform.win32.WinError.ERROR_ACCESS_DENIED
import com.sun.jna.platform.win32.WinError.ERROR_CANCELLED
import com.sun.jna.platform.win32.WinError.ERROR_SUCCESS
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsStartupElevationTest {
    private val launcher = Path.of("便携 目录", "ChenovaOreachControl2.exe").toAbsolutePath()
    private val normal = DesktopArguments.parse(emptyArray())

    @Test fun normalLaunchHandsOffOnceAndKeepsTheDataDirectory() {
        val data = Path.of("中文 数据").toAbsolutePath()
        val args = DesktopArguments.parse(arrayOf("--data-dir", data.toString()))
        var requests = 0
        assertFalse(shouldStartWindowsDesktopHere(args, launcher, { false }) { exe, parameters ->
            requests++
            assertEquals(launcher, exe)
            assertEquals("$ELEVATION_RELAUNCH --data-dir \"$data\"", parameters)
            ERROR_SUCCESS
        })
        val child = DesktopArguments.parse(arrayOf(ELEVATION_RELAUNCH, "--data-dir", data.toString()))
        assertTrue(shouldStartWindowsDesktopHere(child, launcher, { true }) { _, _ -> error("意外请求提权") })
        assertEquals(data, child.dataDirectory)
        assertEquals(1, requests)
    }

    @Test fun elevationDeniedToRelaunchedProcessDoesNotPromptAgain() {
        val child = DesktopArguments.parse(arrayOf(ELEVATION_RELAUNCH))
        assertFailsWith<IllegalStateException> {
            shouldStartWindowsDesktopHere(child, launcher, { false }) { _, _ -> throw AssertionError("重复请求提权") }
        }
    }

    @Test fun cancellationStopsNormalLaunchAndOtherFailuresReportTheWindowsError() {
        var requests = 0
        assertFalse(shouldStartWindowsDesktopHere(normal, launcher, { false }) { _, parameters ->
            requests++
            assertEquals(ELEVATION_RELAUNCH, parameters)
            ERROR_CANCELLED
        })
        assertEquals(1, requests)
        val failure = assertFailsWith<IllegalStateException> {
            shouldStartWindowsDesktopHere(normal, launcher, { false }) { _, _ -> ERROR_ACCESS_DENIED }
        }
        assertTrue(failure.message.orEmpty().contains("Windows 错误 $ERROR_ACCESS_DENIED"))
    }

    @Test fun elevatedLauncherStartsImmediately() {
        assertTrue(shouldStartWindowsDesktopHere(normal, launcher, { true }) { _, _ -> error("意外请求提权") })
    }

    @Test fun diagnosticsAndDevelopmentJvmDoNotTouchWindowsElevation() {
        val selfTest = DesktopArguments.parse(arrayOf("--self-test"))
        val smokeTest = normal.copy(mode = LaunchMode.UI_SMOKE_TEST)
        val java = launcher.resolveSibling("java.exe")
        for ((args, exe) in listOf(selfTest to launcher, smokeTest to launcher, normal to java)) {
            assertTrue(shouldStartWindowsDesktopHere(args, exe, { error("意外查询进程令牌") }) { _, _ -> error("意外请求提权") })
        }
    }
}
