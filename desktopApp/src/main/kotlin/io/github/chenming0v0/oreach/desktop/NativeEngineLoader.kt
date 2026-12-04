// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.nio.file.Files
import java.nio.file.Path

internal object NativeEngineLoader {
    private var loadedPath: Path? = null

    @Synchronized
    fun configure(): Path {
        loadedPath?.let { return it }
        check(System.getProperty("os.name").startsWith("Windows")) { "桌面发行仅支持 Windows。" }
        check(System.getProperty("os.arch") in setOf("amd64", "x86_64")) { "需要 Windows x64 运行时。" }
        val developmentDirectory = System.getProperty("oreach.native.dir")
        val directory = if (developmentDirectory != null) {
            Path.of(developmentDirectory)
        } else {
            val resources = requireNotNull(System.getProperty("compose.application.resources.dir")) {
                "缺少 compose.application.resources.dir；开发启动需显式设置 oreach.native.dir。"
            }
            Path.of(resources).resolve("native")
        }
        require(directory.isAbsolute) { "原生库目录必须为绝对路径。" }
        val library = directory.resolve("oreach_engine.dll").normalize()
        check(Files.isRegularFile(library)) { "缺少引擎文件：$library" }
        val canonical = library.toRealPath()
        // 必须在首次访问生成绑定之前设置，禁止回退到工作目录或系统搜索路径。
        System.setProperty("uniffi.component.oreach_engine.libraryOverride", canonical.toString())
        loadedPath = canonical
        return canonical
    }
}
