// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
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
    application(exitProcessOnExit = false) {
        val scope = rememberCoroutineScope()
        val firstDraw = remember { CompletableDeferred<Unit>() }
        Window(
            onCloseRequest = {
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { engine.shutdown() }
                    } catch (error: Throwable) {
                        failure.set(error)
                    } finally {
                        exitApplication()
                    }
                }
            },
            title = "辰夕易达 · $DISPLAY_VERSION · 连接诊断预览",
            state = rememberWindowState(width = 1120.dp, height = 760.dp),
        ) {
            Box(Modifier.fillMaxSize().drawWithContent {
                drawContent()
                firstDraw.complete(Unit)
            }) {
                OreachApp(engine, secrets)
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
    failure.get()?.let { throw it }
    if (args.mode == LaunchMode.UI_SMOKE_TEST) {
        check(Files.isRegularFile(requireNotNull(args.output))) { "UI 在完成首帧验收前关闭。" }
    }
}
