// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.EventQueue
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.UIManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 使用产品菜单组件的实际绘制结果；回调只记录命令，不锁屏、打开浏览器或退出应用。 */
fun main(args: Array<String>) {
    val output = Files.createDirectories(Path.of(args.single()))
    EventQueue.invokeAndWait {
        val calls = mutableListOf<DesktopTrayCommand>()
        val actions = DesktopTrayActions(
            showWindow = { calls += DesktopTrayCommand.SHOW_WINDOW },
            openSettings = { calls += DesktopTrayCommand.OPEN_SETTINGS },
            lockWorkstation = { calls += DesktopTrayCommand.LOCK_WORKSTATION },
            help = { calls += DesktopTrayCommand.HELP },
            releases = { calls += DesktopTrayCommand.RELEASES },
            exit = { calls += DesktopTrayCommand.EXIT },
        )
        var exiting = false
        val menu = DesktopTrayMenu(actions, isExiting = { exiting })
        val items = menu.popup.components.filterIsInstance<JMenuItem>()
        check(items.map { it.text } == DesktopTrayCommand.entries.map { it.label })
        check(menu.popup.componentCount == 8) { "托盘菜单应有六项操作和两处分隔线" }
        check((items.map { it.text } + TRAY_EXITING_LABEL).all { menu.popup.font.canDisplayUpTo(it) == -1 }) {
            "菜单字体缺少中文字形：${menu.popup.font}"
        }
        renderTrayPopup(menu.popup, output.resolve("tray-menu-screenshot.png"))
        items.forEach { it.doClick(0) }
        check(calls == DesktopTrayCommand.entries) { "六项菜单回调未按预期执行：$calls" }
        exiting = true
        menu.update()
        check(items.none { it.isEnabled } && items.last().text == TRAY_EXITING_LABEL)
        items.forEach { it.doClick(0) }
        check(calls.size == 6) { "退出期间仍触发了菜单操作" }
        renderTrayPopup(menu.popup, output.resolve("tray-menu-exiting-screenshot.png"))
        val report = buildJsonObject {
            put("renderer", "DesktopTrayMenu JPopupMenu.printAll (2x)")
            put("os", System.getProperty("os.name"))
            put("java", System.getProperty("java.version"))
            put("look_and_feel", UIManager.getLookAndFeel().javaClass.name)
            put("font", menu.popup.font.getFontName(Locale.ENGLISH))
            put("font_size", menu.popup.font.size2D)
            put("source", System.getenv("GITHUB_SHA").orEmpty())
            put("workflow_run", System.getenv("GITHUB_RUN_ID").orEmpty())
            putJsonArray("labels") { DesktopTrayCommand.entries.forEach { add(it.label) } }
            putJsonArray("actions") { calls.forEach { add(it.name) } }
            put("all_glyphs_present", true)
            put("exit_disables_all_actions", true)
        }
        Files.writeString(output.resolve("tray-menu-rendering.json"), Json { prettyPrint = true }.encodeToString(report) + "\n")
        println("Tray menu screenshots and six-action report: $output")
    }
}

private fun renderTrayPopup(popup: JPopupMenu, output: Path) {
    popup.size = popup.preferredSize
    popup.doLayout()
    val image = BufferedImage(popup.width * 2, popup.height * 2, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
        graphics.scale(2.0, 2.0)
        popup.printAll(graphics)
    } finally {
        graphics.dispose()
    }
    check(ImageIO.write(image, "png", output.toFile())) { "无法写入菜单截图：$output" }
}
