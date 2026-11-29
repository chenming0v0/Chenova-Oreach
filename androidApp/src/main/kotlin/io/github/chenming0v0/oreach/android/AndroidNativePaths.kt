// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.content.Context
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** 路径全部从本应用 ClassLoader/安装清单取得，不读取 Intent 或远端配置。 */
object AndroidNativePaths {
    private fun library(context: Context, name: String): String =
        (context.classLoader as BaseDexClassLoader).findLibrary(name)
            ?: error("library_missing: 安装包缺少 $name")

    fun mediaDirectory(context: Context): String {
        val media = library(context, "oreach_android_media")
        val directory = media.substringBeforeLast('/')
        check(library(context, "oreach_media_client").substringBeforeLast('/') == directory) { "媒体库不在同一安装包目录" }
        return directory
    }

    /** tsnet 的 Rust 加载器要求 canonicalize；只将随包 TS 库复制到私有只读文件。 */
    @Synchronized fun tailscale(context: Context): String {
        val path = library(context, "oreach_tsnet")
        if (!path.contains("!/")) return File(path).canonicalPath
        val apk = path.substringBefore("!/")
        check(apk in listOf(context.applicationInfo.sourceDir) + context.applicationInfo.splitSourceDirs.orEmpty())
        val entryName = path.substringAfter("!/")
        check(entryName.startsWith("lib/") && entryName.endsWith("/liboreach_tsnet.so"))
        ZipFile(apk).use { archive ->
            val entry = requireNotNull(archive.getEntry(entryName))
            fun digest(input: java.io.InputStream): String = input.use {
                val hash = MessageDigest.getInstance("SHA-256"); val chunk = ByteArray(65536)
                while (true) { val count = it.read(chunk); if (count < 0) break; hash.update(chunk, 0, count) }
                hash.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
            }
            val hash = digest(archive.getInputStream(entry))
            val directory = File(context.noBackupFilesDir, "native-tsnet/$hash").apply { check(isDirectory || mkdirs()) }
            val target = File(directory, "liboreach_tsnet.so")
            if (target.exists()) check(digest(target.inputStream()) == hash) { "随包 TS 库校验失败" }
            else {
                val temporary = File(directory, "liboreach_tsnet.tmp")
                temporary.outputStream().use { output -> archive.getInputStream(entry).use { it.copyTo(output) } }
                check(digest(temporary.inputStream()) == hash && temporary.setReadOnly() && temporary.renameTo(target))
            }
            return target.canonicalPath
        }
    }
}
