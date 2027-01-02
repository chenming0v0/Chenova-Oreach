// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.GraphicsEnvironment
import javax.swing.JOptionPane
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

fun main(arguments: Array<String>) {
    var args: DesktopArguments? = null
    var engine: DesktopEnginePort? = null
    var singleInstance: DesktopSingleInstance? = null
    var shutdownHook: Thread? = null
    var exitCode = 0
    try {
        val options = DesktopArguments.parse(arguments)
        args = options
        if (!shouldStartWindowsDesktopHere(options)) return
        if (options.mode == LaunchMode.UI_SMOKE_TEST) {
            System.setProperty("skiko.renderApi", "SOFTWARE")
            if (GraphicsEnvironment.isHeadless()) {
                DesktopDiagnostics.write(options.output, buildJsonObject {
                    put("ok", false)
                    put("status", "skipped")
                    put("reason", "headless")
                    put("mode", "ui-smoke-test")
                    put("version", DISPLAY_VERSION)
                })
                return
            }
        }
        val paths = DesktopPaths.resolve(options.dataDirectory)
        if (options.mode == LaunchMode.NORMAL) {
            singleInstance = DesktopSingleInstance.tryAcquire(paths.data) ?: return
        }
        val secrets = DpapiSecretStore(paths.secrets)
        val activeEngine = runBlocking { DesktopEnginePort.open(secrets, paths) }
        engine = activeEngine
        val hook = Thread({ activeEngine.shutdown() }, "oreach-engine-shutdown")
        shutdownHook = hook
        Runtime.getRuntime().addShutdownHook(hook)
        when (options.mode) {
            LaunchMode.SELF_TEST -> runBlocking {
                DesktopDiagnostics.write(options.output, DesktopDiagnostics.selfTest(activeEngine, secrets, paths))
            }
            LaunchMode.NORMAL, LaunchMode.UI_SMOKE_TEST -> showDesktopWindow(activeEngine, secrets, options, singleInstance)
        }
    } catch (error: Throwable) {
        exitCode = 1
        val message = DesktopDiagnostics.message(error)
        System.err.println(message)
        try {
            DesktopDiagnostics.write(args?.output, DesktopDiagnostics.failure(error))
        } catch (reportError: Exception) {
            System.err.println("诊断报告写入失败：${DesktopDiagnostics.message(reportError)}")
        }
        if (args?.mode == LaunchMode.NORMAL && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, message, "辰夕易达启动失败", JOptionPane.ERROR_MESSAGE)
        }
    } finally {
        try {
            engine?.shutdown()
        } catch (error: Throwable) {
            exitCode = 1
            System.err.println("引擎关闭失败：${DesktopDiagnostics.message(error)}")
        }
        shutdownHook?.let { Runtime.getRuntime().removeShutdownHook(it) }
        singleInstance?.close()
    }
    exitProcess(exitCode)
}
