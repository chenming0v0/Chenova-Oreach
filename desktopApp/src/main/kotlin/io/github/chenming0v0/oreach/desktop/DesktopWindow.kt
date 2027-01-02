// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.ui.window.WindowPlacement
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.LocalDevice
import io.github.chenming0v0.oreach.domain.StreamConfigurationOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import io.github.chenming0v0.oreach.desktop.media.app.MediaSessionController
import io.github.chenming0v0.oreach.desktop.media.app.NativeMediaBackend
import io.github.chenming0v0.oreach.desktop.media.app.MediaWindow
import io.github.chenming0v0.oreach.desktop.media.shared.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberWindowState
import io.github.chenming0v0.oreach.ui.theme.LocalOreachType
import io.github.chenming0v0.oreach.ui.theme.oreachBrandLogoPainter
import io.github.chenming0v0.oreach.ui.theme.rememberOreachType
import io.github.chenming0v0.oreach.ui.desktop.DesktopRoot
import io.github.chenming0v0.oreach.ui.desktop.DesktopSystemSettingsPort
import io.github.chenming0v0.oreach.ui.desktop.LocalDesktopVirtualDisplayStatus
import io.github.chenming0v0.oreach.desktop.settings.createWindowsSystemSettings
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import java.awt.Rectangle
import java.awt.Robot
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun showDesktopWindow(
    engine: DesktopEnginePort,
    secrets: DpapiSecretStore,
    args: DesktopArguments,
    singleInstance: DesktopSingleInstance? = null,
) {
    val failure = AtomicReference<Throwable?>()
    var closeRequested = false
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    val platform = WindowsMediaPlatformPort(NativeSharedMediaBackend(engine), WindowsSharedSurfaceFactory(engine.nativeLibrary),
        applicationScope, configurationError = engine.mediaConfigurationError, streamConfiguration = StreamConfigurationOwner(secrets))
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
            var driverStatus by remember { mutableStateOf("正在检查超级屏组件…") }
            val trayAvailable = remember { args.mode == LaunchMode.NORMAL && isTraySupported }
            LaunchedEffect(engine) {
                launch { platform.load() }
                driverStatus = try {
                    if (engine.prepareSuperScreen()) "已就绪，账号设备连接可使用超级屏"
                    else "当前安装未提供可用的超级屏组件"
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    "启动时未能准备超级屏：${DesktopDiagnostics.message(error)}"
                }
            }
            if (showMedia) MediaWindow(media, engine.mediaConfigurationError) {
                scope.launch { platform.useManual(false); showMedia = false }
            }
            val windowState = rememberWindowState(width = 1200.dp, height = 760.dp)
            val lifecycle = remember {
                DesktopWindowLifecycle(trayAvailable) {
                    closeRequested = true
                    armDesktopExitDeadline()
                    scope.launch {
                        try {
                            drainDesktopSession {
                                platform.shutdown()
                                media.stop()
                                withContext(Dispatchers.IO) { engine.shutdown() }
                            }
                        } finally {
                            exitApplication()
                        }
                    }
                }
            }
            val icon = oreachBrandLogoPainter()
            if (trayAvailable) {
                DesktopTray(icon, lifecycle)
                LaunchedEffect(lifecycle) { awaitInstallerExit(lifecycle) }
            }
            if (singleInstance != null) {
                LaunchedEffect(lifecycle, singleInstance) {
                    singleInstance.awaitActivation(lifecycle::restoreWindow)
                }
            }
            val windowActions = remember(windowState, lifecycle) { UiWindowActions { action ->
                when (action) {
                    UiWindowAction.Minimize -> { windowState.isMinimized = true; UiResult.Completed("窗口已最小化") }
                    UiWindowAction.ToggleMaximize -> {
                        windowState.placement = if (windowState.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
                        UiResult.Completed("窗口状态已更新")
                    }
                    UiWindowAction.Close -> {
                        lifecycle.closeWindow()
                        if (trayAvailable) UiResult.Completed("已收进系统托盘") else UiResult.Accepted("正在退出应用")
                    }
                }
            } }
            // 保留 Window 的组合与运行时，隐藏时仍持续监听远控请求。
            Window(
                onCloseRequest = lifecycle::closeWindow,
                visible = lifecycle.visible,
                undecorated = true,
                title = "辰夕易达 · $DISPLAY_VERSION",
                icon = icon,
                state = windowState,
            ) {
                LaunchedEffect(lifecycle.activationRequest) {
                    if (lifecycle.activationRequest > 0 && lifecycle.visible && !lifecycle.exiting) {
                        windowState.isMinimized = false
                        window.isMinimized = false
                        window.isVisible = true
                        window.toFront()
                        User32.INSTANCE.SetForegroundWindow(HWND(Native.getWindowPointer(window)))
                        window.requestFocus()
                        engine.resumeConnectivity()
                    }
                }
                Box(Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    firstDraw.complete(Unit)
                }) {
                    val remotePlatform = rememberWindowsRemotePlatform(platform, windowState)
                    val monospace = remember { desktopMonospace() }
                    val typography = rememberOreachType(monospace = monospace)
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalUiRemotePlatform provides remotePlatform,
                        LocalOreachType provides typography,
                        io.github.chenming0v0.oreach.ui.desktop.LocalDesktopQrEncoder provides ::encodeWindowsLoginQr,
                        LocalDesktopVirtualDisplayStatus provides driverStatus,
                    ) {
                        DesktopRoot(engine, secrets, officialServer = engine.officialServer,
                            localDevice = LocalDevice((System.getenv("COMPUTERNAME") ?: "Windows").take(64), "windows"),
                            mediaPlatform = platform, mediaContent = { state, modifier -> WindowsMediaContent(platform, state, modifier) },
                            windowActions = windowActions, titleDragArea = { content -> WindowDraggableArea { content() } },
                            systemSettingsPort = systemSettings ?: DesktopSystemSettingsPort.Unavailable,
                            openSettingsRequest = lifecycle.settingsRequest)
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
                            lifecycle.exit()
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
            try { if (!closeRequested) runBlocking { platform.shutdown() } } finally {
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
