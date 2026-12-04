// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.ui.window.WindowPlacement
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.LocalDevice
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
import io.github.chenming0v0.oreach.ui.theme.oreachBrandLogoPainter
import io.github.chenming0v0.oreach.OreachApp
import io.github.chenming0v0.oreach.ui.desktop.DesktopRoot
import io.github.chenming0v0.oreach.ui.desktop.DesktopSystemSettingsPort
import io.github.chenming0v0.oreach.ui.desktop.DesktopVirtualDisplaySetup
import io.github.chenming0v0.oreach.ui.desktop.LocalDesktopVirtualDisplaySetup
import io.github.chenming0v0.oreach.desktop.settings.createWindowsSystemSettings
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
    val systemSettings = createWindowsSystemSettings(args, secrets)
    val settingsHook = systemSettings?.let { owner -> Thread({
        try { owner.close() } catch (error: Throwable) {
            System.err.println("系统设置收尾失败：${DesktopDiagnostics.message(error)}")
        }
    }, "oreach-system-settings-shutdown") }
    try {
        settingsHook?.let { Runtime.getRuntime().addShutdownHook(it) }
        application(exitProcessOnExit = false) {
            val scope = rememberCoroutineScope()
            val firstDraw = remember { CompletableDeferred<Unit>() }
            val media = remember { MediaSessionController(NativeMediaBackend(engine), engine.nativeLibrary, scope) }
            var showMedia by remember { mutableStateOf(false) }
            var closeError by remember { mutableStateOf<String?>(null) }
            var driverStatus by remember { mutableStateOf("正在检查超级屏组件…") }
            var driverAvailable by remember { mutableStateOf(false) }
            var driverBusy by remember { mutableStateOf(false) }
            var closing by remember { mutableStateOf(false) }
            LaunchedEffect(platform) { platform.load() }
            LaunchedEffect(engine) {
                driverAvailable = runCatching { engine.virtualDisplayAssetsAvailable() }.getOrDefault(false)
                driverStatus = when {
                    !driverAvailable -> "此安装包未提供已签名的超级屏组件"
                    runCatching { engine.superScreenReady() }.getOrDefault(false) -> "已就绪，账号设备连接可使用超级屏"
                    else -> "安装驱动后，以管理员身份启动被控端以启用超级屏"
                }
            }
            if (showMedia) MediaWindow(media, engine.mediaConfigurationError) {
                scope.launch { platform.useManual(false); showMedia = false }
            }
            val windowState = rememberWindowState(width = 1200.dp, height = 760.dp)
            val closeWindow: () -> Unit = {
                    if (!closing) scope.launch {
                        closing = true
                        try {
                            platform.shutdown()
                            media.stop()
                            withContext(Dispatchers.IO) { engine.shutdown() }
                            withContext(Dispatchers.IO) { systemSettings?.close() }
                            showMedia = false
                            exitApplication()
                        } catch (error: Throwable) {
                            closeError = "关闭尚未完成，请重试：${DesktopDiagnostics.message(error)}"
                        } finally { closing = false }
                    }
            }
            val currentClose = androidx.compose.runtime.rememberUpdatedState(closeWindow)
            val windowActions = remember(windowState) { UiWindowActions { action ->
                when (action) {
                    UiWindowAction.Minimize -> { windowState.isMinimized = true; UiResult.Completed("窗口已最小化") }
                    UiWindowAction.ToggleMaximize -> {
                        windowState.placement = if (windowState.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
                        UiResult.Completed("窗口状态已更新")
                    }
                    UiWindowAction.Close -> { currentClose.value(); UiResult.Accepted("正在关闭连接与窗口") }
                }
            } }
            Window(
                onCloseRequest = closeWindow,
                undecorated = true,
                title = "辰夕易达 · $DISPLAY_VERSION",
                icon = oreachBrandLogoPainter(),
                state = windowState,
            ) {
                Box(Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    firstDraw.complete(Unit)
                }) {
                    val remotePlatform = rememberWindowsRemotePlatform(platform, windowState)
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalUiRemotePlatform provides remotePlatform,
                        io.github.chenming0v0.oreach.ui.desktop.LocalDesktopQrEncoder provides ::encodeWindowsLoginQr,
                        LocalDesktopVirtualDisplaySetup provides DesktopVirtualDisplaySetup(driverAvailable, driverBusy, driverStatus) {
                            if (!driverBusy) scope.launch {
                                driverBusy = true
                                driverStatus = "正在安装超级屏驱动…"
                                try {
                                    engine.manageVirtualDisplayDriver(install = true)
                                    platform.load()
                                    driverStatus = if (engine.superScreenReady()) "已就绪，账号设备连接可使用超级屏"
                                        else "已安装，请以管理员身份重新启动被控端"
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    driverStatus = DesktopDiagnostics.message(error)
                                } finally { driverBusy = false }
                            }
                        },
                    ) {
                        DesktopRoot(engine, secrets, officialServer = engine.officialServer,
                            localDevice = LocalDevice((System.getenv("COMPUTERNAME") ?: "Windows").take(64), "windows"),
                            mediaPlatform = platform, mediaContent = { state, modifier -> WindowsMediaContent(platform, state, modifier) },
                            windowActions = windowActions, titleDragArea = { content -> WindowDraggableArea { content() } },
                            systemSettingsPort = systemSettings ?: DesktopSystemSettingsPort.Unavailable)
                    }
                    closeError?.let { message ->
                        MiuixTheme { Text(message, Modifier.padding(16.dp)) }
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
    } finally {
        try {
            systemSettings?.close()
        } catch (error: Throwable) {
            failure.compareAndSet(null, error)
            System.err.println("系统设置收尾失败：${DesktopDiagnostics.message(error)}")
        } finally {
            // 应用级收尾不依赖已退出的 Compose scope；系统设置异常也必须释放媒体作用域。
            try { runBlocking { platform.shutdown() } } finally {
                applicationScope.cancel()
                if (systemSettings?.hasPendingHandle != true) settingsHook?.let {
                    try { Runtime.getRuntime().removeShutdownHook(it) } catch (_: IllegalStateException) { }
                }
            }
        }
    }
    failure.get()?.let { throw it }
    if (args.mode == LaunchMode.UI_SMOKE_TEST) {
        check(Files.isRegularFile(requireNotNull(args.output))) { "UI 在完成首帧验收前关闭。" }
    }
}
