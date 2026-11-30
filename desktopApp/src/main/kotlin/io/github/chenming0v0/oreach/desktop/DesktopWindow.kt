// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import io.github.chenming0v0.oreach.desktop.media.app.MediaSessionController
import io.github.chenming0v0.oreach.desktop.media.app.NativeMediaBackend
import io.github.chenming0v0.oreach.desktop.media.app.MediaWindow
import io.github.chenming0v0.oreach.desktop.media.app.MediaButton
import io.github.chenming0v0.oreach.desktop.media.shared.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.github.chenming0v0.oreach.OreachApp
import java.awt.Rectangle
import java.awt.Robot
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun showDesktopWindow(engine: DesktopEnginePort, secrets: DpapiSecretStore, args: DesktopArguments) {
    val failure = AtomicReference<Throwable?>()
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    val platform = WindowsMediaPlatformPort(NativeSharedMediaBackend(engine), WindowsSharedSurfaceFactory(engine.nativeLibrary),
        applicationScope, configurationError = engine.mediaConfigurationError)
    application(exitProcessOnExit = false) {
        val scope = rememberCoroutineScope()
        val firstDraw = remember { CompletableDeferred<Unit>() }
        val media = remember { MediaSessionController(NativeMediaBackend(engine), engine.nativeLibrary, scope) }
        var showMedia by remember { mutableStateOf(false) }
        var closeError by remember { mutableStateOf<String?>(null) }
        var driverStatus by remember { mutableStateOf<String?>(null) }
        var closing by remember { mutableStateOf(false) }
        LaunchedEffect(platform) { platform.load() }
        if (showMedia) MediaWindow(media, engine.mediaConfigurationError) {
            scope.launch { platform.useManual(false); showMedia = false }
        }
        Window(
            onCloseRequest = {
                if (!closing) scope.launch {
                    closing = true
                    try {
                        platform.shutdown()
                        media.stop()
                        withContext(Dispatchers.IO) { engine.shutdown() }
                        showMedia = false
                        exitApplication()
                    } catch (error: Throwable) {
                        closeError = "关闭尚未完成，请重试：${DesktopDiagnostics.message(error)}"
                    } finally { closing = false }
                }
            },
            title = "辰夕易达 · $DISPLAY_VERSION",
            state = rememberWindowState(width = 1120.dp, height = 760.dp),
        ) {
            Box(Modifier.fillMaxSize().drawWithContent {
                drawContent()
                firstDraw.complete(Unit)
            }) {
                Column {
                    MiuixTheme(colors = darkColorScheme()) {
                        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            MediaButton("安装虚拟副屏驱动…", "virtual-display-driver-install", !closing) {
                                if (JOptionPane.showConfirmDialog(window,
                                        "仅在 Windows 设置中明确确认后请求管理员权限。当前驱动包是否通过 Windows 信任和设备验收，以安装结果为准。",
                                        "安装虚拟副屏驱动", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) {
                                    scope.launch {
                                        driverStatus = "正在请求 Windows 管理员确认…"
                                        runCatching { engine.manageVirtualDisplayDriver(install = true) }
                                            .onSuccess { driverStatus = "副屏驱动已由 Windows 安装程序接受；设备可用状态会在本次共享时检查。" }
                                            .onFailure { driverStatus = "副屏驱动未安装：${DesktopDiagnostics.message(it)}" }
                                    }
                                }
                            }
                            MediaButton("卸载虚拟副屏驱动…", "virtual-display-driver-uninstall", !closing) {
                                if (JOptionPane.showConfirmDialog(window,
                                        "将只移除与固定副屏包 hash 匹配的唯一驱动包。是否请求 Windows 管理员权限继续？",
                                        "卸载虚拟副屏驱动", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) {
                                    scope.launch {
                                        driverStatus = "正在请求 Windows 管理员确认…"
                                        runCatching { engine.manageVirtualDisplayDriver(install = false) }
                                            .onSuccess { driverStatus = "固定副屏驱动包已从 Windows 驱动库移除。" }
                                            .onFailure { driverStatus = "副屏驱动未卸载：${DesktopDiagnostics.message(it)}" }
                                    }
                                }
                            }
                            MediaButton("高级 · 手动媒体邀请", "open-remote-media", !closing && !showMedia) {
                                scope.launch {
                                    try { platform.useManual(true); showMedia = true }
                                    catch (error: Exception) { closeError = DesktopDiagnostics.message(error) }
                                }
                            }
                            if (closing) Text("正在关闭连接…")
                            driverStatus?.let { Text(it) }
                            closeError?.let { Text(it) }
                            engine.platformNotices.firstOrNull()?.let { Text(it) }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        OreachApp(engine, secrets, officialServer = engine.officialServer,
                            localDevice = System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }?.let {
                                io.github.chenming0v0.oreach.domain.LocalDevice(it, "windows")
                            }, mediaPlatform = platform,
                            mediaContent = { state, modifier -> WindowsMediaContent(platform, state, modifier) })
                    }
                }
            }
            if (args.mode == LaunchMode.UI_SMOKE_TEST) {
                LaunchedEffect(Unit) {
                    try {
                        withTimeout(30_000) {
                            firstDraw.await()
                            withFrameNanos { }
                            window.toFront()
                            delay(750)
                            val bounds = Rectangle(window.locationOnScreen, window.size)
                            check(bounds.width > 0 && bounds.height > 0) { "窗口没有有效尺寸。" }
                            withContext(Dispatchers.IO) {
                                val robot = Robot()
                                robot.waitForIdle()
                                val screenshot = robot.createScreenCapture(bounds)
                                val destination = requireNotNull(args.screenshot)
                                Files.createDirectories(destination.parent)
                                check(ImageIO.write(screenshot, "png", destination.toFile())) { "无法写入 PNG 截图。" }
                                DesktopDiagnostics.write(args.output, buildJsonObject {
                                    put("ok", true)
                                    put("status", "passed")
                                    put("mode", "ui-smoke-test")
                                    put("version", DISPLAY_VERSION)
                                    put("firstFrameRendered", true)
                                    put("screenshot", destination.toString())
                                    put("nativeLibrary", engine.nativeLibrary.toString())
                                    put("javaHome", System.getProperty("java.home"))
                                })
                            }
                        }
                    } catch (error: Throwable) {
                        failure.set(error)
                    } finally {
                        exitApplication()
                    }
                }
            }
        }
    }
    // Application级收尾不依赖已退出的Compose scope；成功前保留所有者。
    runBlocking { platform.shutdown() }
    applicationScope.cancel()
    failure.get()?.let { throw it }
    if (args.mode == LaunchMode.UI_SMOKE_TEST) {
        check(Files.isRegularFile(requireNotNull(args.output))) { "UI 在完成首帧验收前关闭。" }
    }
}
