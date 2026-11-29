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
                    System.load(dll.toAbsolutePath().toString())
                    return true
                } catch (_: UnsatisfiedLinkError) {
                    // 候选损坏或架构不符，继续尝试下一个
                }
            }
        }
        return try {
            System.loadLibrary("mofo_engine")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private fun candidateDirectories(): List<Path> = buildList {
        exeDirectory()?.let {
            add(it.resolve("bin"))
            add(it)
        }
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
