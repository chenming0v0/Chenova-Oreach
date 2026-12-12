// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.EventQueue
import javax.swing.JMenuItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopTrayMenuTest {
    // 只创建未显示的 Swing 菜单，不注册托盘、不弹窗，外部操作全部使用回调记录。
    private fun onEventThread(block: () -> Unit) {
        EventQueue.invokeAndWait(block)
    }

    private fun click(item: JMenuItem) {
        item.doClick(0)
    }

    private fun DesktopTrayMenu.item(index: Int) = popup.getComponent(index) as JMenuItem

    private fun recordingActions(calls: MutableList<String>) = DesktopTrayActions(
        showWindow = { calls += "show" }, openSettings = { calls += "settings" },
        lockWorkstation = { calls += "lock" }, help = { calls += "help" },
        releases = { calls += "releases" }, exit = { calls += "exit" },
    )

    @Test fun swingMenuKeepsSixLabelsTwoSeparatorsAndExplicitChineseFonts() = onEventThread {
        val calls = mutableListOf<String>()
        val menu = DesktopTrayMenu(recordingActions(calls), isExiting = { false })
        val expected = listOf("显示主界面", "打开设置", "-", "锁定本机", "帮助与反馈", "查看新版本", "-", "退出")
        assertEquals(expected, menu.popup.components.map { (it as? JMenuItem)?.text ?: "-" })
        expected.indices.filter { expected[it] != "-" }.forEach { index ->
            val item = menu.item(index)
            assertEquals(menu.popup.font, item.font)
            assertEquals(-1, item.font.canDisplayUpTo(item.text))
            assertTrue(item.isEnabled)
            click(item)
        }
        assertEquals(listOf("show", "settings", "lock", "help", "releases", "exit"), calls)
    }

    @Test fun menuActionsRestoreNavigateAndExitTheActualWindowLifecycle() = onEventThread {
        var shutdowns = 0
        val lifecycle = DesktopWindowLifecycle(trayAvailable = true) { shutdowns++ }
        val calls = mutableListOf<String>()
        val menu = DesktopTrayMenu(
            DesktopTrayActions(lifecycle::restoreWindow, lifecycle::openSettings,
                { calls += "lock" }, { calls += "help" }, { calls += "releases" }, lifecycle::exit),
            isExiting = { lifecycle.exiting },
        )
        lifecycle.closeWindow()
        click(menu.item(0))
        assertTrue(lifecycle.visible)
        assertEquals(1, lifecycle.activationRequest)
        lifecycle.closeWindow()
        click(menu.item(1))
        assertTrue(lifecycle.visible)
        assertEquals(1, lifecycle.settingsRequest)
        assertEquals(2, lifecycle.activationRequest)
        listOf(3, 4, 5).forEach { click(menu.item(it)) }
        assertEquals(listOf("lock", "help", "releases"), calls)
        click(menu.item(7))
        assertTrue(lifecycle.exiting)
        assertEquals(1, shutdowns)
        // 退出后排队的点击即使早于重组更新到达，也不应触发外部操作。
        listOf(0, 1, 3, 4, 5, 7).forEach { click(menu.item(it)) }
        assertEquals(1, shutdowns)
        assertEquals(2, lifecycle.activationRequest)
        assertEquals(3, calls.size)
        menu.update()
        assertEquals("正在退出…", menu.item(7).text)
        listOf(0, 1, 3, 4, 5, 7).forEach { assertFalse(menu.item(it).isEnabled) }
    }

    @Test fun menuCreatedDuringExitStartsDisabled() = onEventThread {
        val calls = mutableListOf<String>()
        val menu = DesktopTrayMenu(recordingActions(calls), isExiting = { true })
        listOf(0, 1, 3, 4, 5, 7).forEach { index ->
            assertFalse(menu.item(index).isEnabled)
            click(menu.item(index))
        }
        assertEquals("正在退出…", menu.item(7).text)
        assertTrue(calls.isEmpty())
    }
}
