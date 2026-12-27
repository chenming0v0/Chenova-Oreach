// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 同步落盘，崩溃时不依赖仍未执行的协程；滚动文件限制磁盘占用。 */
internal class DiagnosticFiles(private val directory: File, private val limit: Long = 2 * 1024 * 1024) {

    private val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.ROOT)

    @Synchronized fun hasLogs(): Boolean = directory.listFiles()?.any { it.isFile && it.length() > 0 } == true

    @Synchronized fun append(event: String, durable: Boolean = false) {
        directory.mkdirs()
        val name = if (event.startsWith("remote.")) "remote-session" else "events"
        val active = File(directory, "$name.log")
        val previous = File(directory, "$name-previous.log")
        if (active.length() >= limit) {
            check(!previous.exists() || previous.delete()) { "无法轮转旧日志" }
            check(active.renameTo(previous)) { "无法轮转当前日志" }
        }
        val line = "${timestamp.format(Date())} ${redactDiagnostic(event).take(64 * 1024)}\n"
        FileOutputStream(active, true).use {
            it.write(line.toByteArray(Charsets.UTF_8))
            if (durable) it.fd.sync()
        }
    }

    @Synchronized fun saveExitTrace(bytes: ByteArray) {
        directory.mkdirs()
        File(directory, "previous-exit.trace").writeBytes(bytes)
    }

    @Synchronized fun export(output: OutputStream, description: String) {
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("device.txt"))
            zip.write(description.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write("""
                排查远控退出请发送整个 ZIP，保留同一时间段的所有文件。
                remote-session.log：建连、输入失败、媒体错误、保活状态与停止原因。
                remote-session-previous.log：轮转前的远控记录（存在时）。
                events.log / events-previous.log：系统日志、Activity 生命周期与 Tailscale 登录状态。
                device.txt：设备、版本与构建信息。
                previous-exit.trace：系统提供的上次进程退出记录（存在时）。
                请按日志时间对照远控文件与系统文件；仅 events.log 不包含远控停止原因。
            """.trimIndent().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            directory.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { file ->
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}

/** 授权 URL、密钥和凭据不进入文本日志；保留堆栈类名与行号。 */
internal fun redactDiagnostic(value: String): String = value
    .replace(Regex("https?://[^\\s<>\\\"']+", RegexOption.IGNORE_CASE), "[URL]")
    .replace(Regex("tskey-[A-Za-z0-9_-]+"), "[AUTH_KEY]")
    .replace(Regex("(?i)(Bearer\\s+)[A-Za-z0-9._~+/-]+=*"), "$1[REDACTED]")
    .replace(Regex("(?i)(password|passwd|token|auth_key|secret|authorization)([\\\"']?\\s*[:=]\\s*[\\\"']?)[^\\s,}\\\"']+"), "$1$2[REDACTED]")
