// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.nio.file.Files
import java.nio.file.Path

internal enum class LaunchMode { NORMAL, SELF_TEST, UI_SMOKE_TEST }

internal const val ELEVATION_RELAUNCH = "--elevation-relaunch"

internal data class DesktopArguments(
    val mode: LaunchMode,
    val output: Path?,
    val dataDirectory: Path?,
    val elevationRelaunch: Boolean = false,
) {
    val screenshot: Path? get() = output?.resolveSibling("${output.fileName.toString().substringBeforeLast('.')}.png")

    companion object {
        fun parse(args: Array<String>): DesktopArguments {
            var mode = LaunchMode.NORMAL
            var output: Path? = null
            var dataDirectory: Path? = null
            var elevationRelaunch = false
            var index = 0
            fun path(): Path {
                require(index < args.size) { "参数缺少路径。" }
                return Path.of(args[index++]).also { require(it.isAbsolute) { "参数路径必须为绝对路径。" } }
            }
            while (index < args.size) {
                when (val argument = args[index++]) {
                    "--self-test", "--ui-smoke-test" -> {
                        require(mode == LaunchMode.NORMAL) { "一次只能运行一种诊断。" }
                        mode = if (argument == "--self-test") LaunchMode.SELF_TEST else LaunchMode.UI_SMOKE_TEST
                    }
                    "--output" -> output = path()
                    "--data-dir" -> dataDirectory = path()
                    ELEVATION_RELAUNCH -> elevationRelaunch = true
                    else -> error("未知启动参数：$argument")
                }
            }
            require(output == null || mode != LaunchMode.NORMAL) { "--output 需要诊断模式。" }
            require(mode != LaunchMode.UI_SMOKE_TEST || output != null) { "UI 验收需要 --output 指定 JSON 报告。" }
            output?.let { check(!Files.exists(it)) { "诊断报告已存在，请使用新路径。" } }
            val result = DesktopArguments(mode, output, dataDirectory, elevationRelaunch)
            if (mode == LaunchMode.UI_SMOKE_TEST) {
                check(!Files.exists(result.screenshot!!)) { "截图已存在，请使用新路径。" }
            }
            return result
        }
    }
}
