// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop.engine

import java.nio.file.Files
import java.nio.file.Path

/**
 * 引擎原生库加载器。
 *
 * M1 阶段 engine dll 尚不存在：探测失败返回 false，由 UI 展示提示条降级。
 * 搜索顺序：
 *  1) <exe目录>/bin/mofo_engine.dll —— 约定布局
 *  2) <exe目录>/mofo_engine.dll     —— LoadLibrary 默认首选目录
 *  3) <工作目录>/bin/mofo_engine.dll —— 便携版兜底
 *  4) System.loadLibrary            —— 开发态（java.library.path / PATH）
 */
object EngineLoader {
    @Volatile
    private var attempted: Boolean = false

    @Volatile
    private var available: Boolean = false

    fun isEngineAvailable(): Boolean {
        if (!attempted) {
            synchronized(this) {
                if (!attempted) {
                    available = probe()
                    attempted = true
                }
            }
        }
        return available
    }

    private fun probe(): Boolean {
        for (dir in candidateDirectories()) {
            val dll = dir.resolve("mofo_engine.dll")
            if (Files.isRegularFile(dll)) {
                try {
                    // UniFFI 生成的 Kotlin 绑定通过 JNA 按库名加载；这里只设置搜索路径，
                    // 避免重复 LoadLibrary 造成 "already loaded in another classloader"。
                    System.setProperty("jna.library.path", dll.parent.toAbsolutePath().toString())
                    return true
                } catch (_: Throwable) {
                    // 候选不可用，继续尝试下一个
                }
            }
        }
        return false
    }

    private fun candidateDirectories(): List<Path> = buildList {
        exeDirectory()?.let {
            add(it.resolve("bin"))
            add(it)
        }
        System.getProperty("compose.application.resources.dir")?.let {
            add(Path.of(it))
            add(Path.of(it).resolve("bin"))
        }
        val cwd = Path.of("").toAbsolutePath()
        add(cwd.resolve("engine/target/release"))
        add(cwd.resolve("app/desktopApp/resources/common"))
        add(Path.of("").toAbsolutePath().resolve("bin"))
    }

    /** jpackage 启动器设置 APPDIR；否则用进程路径反查。 */
    private fun exeDirectory(): Path? {
        System.getenv("APPDIR")?.let { return Path.of(it) }
        return runCatching {
            Path.of(ProcessHandle.current().info().command().orElse("")).parent
        }.getOrNull()
    }
}
