// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import io.github.chenming0v0.oreach.domain.APP_VERSION
import java.nio.file.Files
import java.nio.file.Path

internal const val DISPLAY_VERSION = APP_VERSION

internal data class DesktopPaths(val data: Path) {
    val secrets: Path = data.resolve("secrets")

    companion object {
        fun resolve(override: Path?): DesktopPaths {
            val root = override ?: Path.of(
                requireNotNull(System.getenv("LOCALAPPDATA")) { "缺少 LOCALAPPDATA 配置。" },
                "Chenova", "Oreach-Control",
            )
            require(root.isAbsolute) { "数据目录必须为绝对路径。" }
            return DesktopPaths(Files.createDirectories(root.normalize()))
        }
    }
}
