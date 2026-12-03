// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import io.github.chenming0v0.oreach.android.BuildConfig
import io.github.chenming0v0.oreach.ui.integration.UiDiagnosticsState
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class AndroidDiagnostics(private val context: Context) {
    private val preferences = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
    private val files = DiagnosticFiles(File(context.noBackupFilesDir, "diagnostics"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(UiDiagnosticsState(
        enabled = preferences.getBoolean("enabled", false), hasLogs = files.hasLogs()))
    val state = mutable.asStateFlow()
    @Volatile private var logcat: java.lang.Process? = null

    fun initialize() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            try { record("crash.uncaught thread=${thread.name}\n${failure.stackTraceToString()}", durable = true) }
            finally {
                if (previous != null) previous.uncaughtException(thread, failure)
                else Process.killProcess(Process.myPid())
            }
        }
        if (state.value.enabled) startRecording()
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled == state.value.enabled) return
        if (!preferences.edit().putBoolean("enabled", enabled).commit()) {
            mutable.update { it.copy(message = "无法保存日志开关，请重试") }
            return
        }
        if (!enabled) record("diagnostics.disabled", durable = true)
        mutable.update { it.copy(enabled = enabled, message = if (enabled) "日志记录已开启，请复现问题后导出" else "日志记录已关闭，已有日志仍可导出") }
        if (enabled) startRecording() else stopLogcat()
    }

    fun record(event: String, durable: Boolean = false) {
        if (!state.value.enabled) return
        try {
            files.append(event, durable)
            if (!state.value.hasLogs) mutable.update { it.copy(hasLogs = true) }
        } catch (_: Exception) {
            mutable.update { it.copy(message = "日志写入失败，请检查手机存储空间") }
        }
    }

    private fun startRecording() {
        record("diagnostics.started\n${description()}", durable = true)
        scope.launch { collectPreviousExit() }
        startLogcat()
    }

    @Synchronized private fun startLogcat() {
        if (logcat != null) return
        try {
            val process = ProcessBuilder("logcat", "--pid=${Process.myPid()}", "-b", "main", "-b", "system", "-b", "crash", "-v", "threadtime", "-T", "1")
                .redirectErrorStream(true).start()
            logcat = process
            thread(name = "oreach-diagnostic-logcat", isDaemon = true) {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> if (logcat === process) record("logcat $line") }
                    }
                } catch (_: Exception) {
                    if (logcat === process) record("logcat.capture_stopped")
                } finally {
                    synchronized(this) { if (logcat === process) logcat = null }
                    process.destroy()
                }
            }
        } catch (failure: Exception) { record("logcat.unavailable ${failure.javaClass.simpleName}") }
    }

    @Synchronized private fun stopLogcat() {
        val process = logcat
        logcat = null
        process?.destroy()
    }

    private fun collectPreviousExit() {
        if (Build.VERSION.SDK_INT < 30 || !state.value.enabled) return
        try {
            val manager = context.getSystemService(ActivityManager::class.java)
            val last = manager.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return
            if (last.timestamp <= preferences.getLong("last_exit", 0)) return
            record("process.previous_exit time=${last.timestamp} reason=${last.reason} status=${last.status} description=${last.description}", durable = true)
            // Android 11 提供 ANR trace；Android 12 起还可能提供原生崩溃 tombstone。
            last.traceInputStream?.use { input ->
                val bytes = ByteArray(512 * 1024)
                var size = 0
                while (size < bytes.size) {
                    val read = input.read(bytes, size, bytes.size - size)
                    if (read < 0) break
                    size += read
                }
                if (state.value.enabled && size > 0) files.saveExitTrace(bytes.copyOf(size))
            }
            preferences.edit().putLong("last_exit", last.timestamp).apply()
        } catch (failure: Exception) { record("process.exit_info_unavailable ${failure.javaClass.simpleName}") }
    }

    fun export(uri: Uri) {
        if (state.value.exporting) return
        mutable.update { it.copy(exporting = true, message = null) }
        scope.launch {
            try {
                record("diagnostics.export")
                val output = checkNotNull(context.contentResolver.openOutputStream(uri)) { "无法打开保存位置" }
                output.use { files.export(it, description()) }
                mutable.update { it.copy(message = "日志已保存，可以把 ZIP 文件发来排查") }
            } catch (_: Exception) {
                mutable.update { it.copy(message = "日志导出失败，请重新选择保存位置") }
            } finally { mutable.update { it.copy(exporting = false) } }
        }
    }

    fun exportUnavailable() { mutable.update { it.copy(message = "无法打开文件保存窗口，请检查系统文件管理器") } }

    private fun description() = """
        app=${context.packageName}
        version=${BuildConfig.VERSION_NAME}
        build=${BuildConfig.DIAGNOSTIC_BUILD}
        android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT}
        device=${Build.MANUFACTURER} ${Build.MODEL}
        abi=${Build.SUPPORTED_ABIS.joinToString()}
        pid=${Process.myPid()}
    """.trimIndent()
}
