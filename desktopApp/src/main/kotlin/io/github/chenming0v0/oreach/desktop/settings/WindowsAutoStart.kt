// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.settings

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import io.github.chenming0v0.oreach.ui.desktop.DesktopSettingValue
import java.nio.file.Files
import java.nio.file.Path

internal const val STARTUP_VALUE_NAME = "ChenovaOreachControl2"
internal const val STARTUP_RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
internal const val STARTUP_APPROVED_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run"

/** 遵循 Windows CommandLineToArgvW 的引号/尾部反斜杠规则。 */
internal fun quoteWindowsArgument(value: String): String = buildString {
    append('"')
    var slashes = 0
    for (char in value) {
        if (char == '\\') { slashes++; continue }
        repeat(if (char == '"') slashes * 2 + 1 else slashes) { append('\\') }
        slashes = 0
        append(char)
    }
    repeat(slashes * 2) { append('\\') }
    append('"')
}

internal fun packagedStartupCommand(executable: String?, dataDirectory: Path?): String? {
    if (executable == null) return null
    val launcher = Path.of(executable).toRealPath()
    if (!launcher.fileName.toString().equals("$STARTUP_VALUE_NAME.exe", ignoreCase = true) || !Files.isRegularFile(launcher)) return null
    val config = launcher.parent.resolve("app/$STARTUP_VALUE_NAME.cfg")
    if (!Files.isRegularFile(config) || Files.readAllLines(config).none {
        it.trim() == "app.mainclass=io.github.chenming0v0.oreach.desktop.MainKt"
    }) return null
    val command = quoteWindowsArgument(launcher.toString()) + (dataDirectory?.let {
        " --data-dir ${quoteWindowsArgument(it.toAbsolutePath().normalize().toString())}"
    } ?: "")
    // Run 的命令行有 260 字符限制，超长命令不能显示为成功。
    return command.takeIf { it.length <= 260 }
}

internal interface StartupEntryStore {
    fun read(): Any?
    fun write(command: String)
    fun delete()
    fun approval(): ByteArray?
}

internal class RegistryStartupEntry(
    private val runKey: String = STARTUP_RUN_KEY,
    private val approvedKey: String = STARTUP_APPROVED_KEY,
    private val valueName: String = STARTUP_VALUE_NAME,
) : StartupEntryStore {
    override fun read(): Any? = if (Advapi32Util.registryValueExists(HKEY_CURRENT_USER, runKey, valueName))
        Advapi32Util.registryGetStringValue(HKEY_CURRENT_USER, runKey, valueName) else null
    override fun write(command: String) {
        Advapi32Util.registryCreateKey(HKEY_CURRENT_USER, runKey)
        Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, runKey, valueName, command)
    }
    override fun delete() { Advapi32Util.registryDeleteValue(HKEY_CURRENT_USER, runKey, valueName) }
    override fun approval(): ByteArray? = if (Advapi32Util.registryValueExists(HKEY_CURRENT_USER, approvedKey, valueName))
        Advapi32Util.registryGetBinaryValue(HKEY_CURRENT_USER, approvedKey, valueName) else null
}

internal class WindowsAutoStart(
    private val command: String?,
    private val store: StartupEntryStore,
) {
    private fun approvalIssue(): String? {
        val bytes = store.approval() ?: return null
        // 只读取 Windows 的启动禁用标记；不改写系统管理的批准状态。
        val state = if (bytes.size >= 4) (bytes[0].toInt() and 255) or ((bytes[1].toInt() and 255) shl 8) or
            ((bytes[2].toInt() and 255) shl 16) or ((bytes[3].toInt() and 255) shl 24) else -1
        return when (state) {
            2, 6 -> null
            3, 7 -> "Windows 已禁用此启动项，请在系统的启动应用设置中启用后刷新"
            else -> "无法确认 Windows 对此启动项的批准状态，请检查系统启动应用设置"
        }
    }

    fun read(): DesktopSettingValue {
        if (command == null) return DesktopSettingValue.unavailable("仅支持已打包的桌面启动程序；当前没有可靠的启动命令")
        val registered = store.read() ?: return DesktopSettingValue(enabled = false)
        if (registered != command) return DesktopSettingValue.unavailable("此产品启动项已有其它路径或用户参数，请在系统中处理后刷新")
        approvalIssue()?.let { return DesktopSettingValue(enabled = false, unavailableReason = it) }
        return DesktopSettingValue(enabled = true)
    }

    fun set(enabled: Boolean): DesktopSettingValue {
        if (command == null) return read()
        val registered = store.read()
        if (registered != null && registered != command) return read()
        if (enabled) {
            // 系统保留禁用记录时也登记本项，让用户能在 Windows 启动应用中找到并启用它。
            if (registered == null) store.write(command)
        } else if (registered == command) {
            store.delete()
        }
        val actual = read()
        return if (actual.enabled == enabled && actual.unavailableReason == null) actual
            else actual.copy(error = "启动项写入后核验失败，请刷新系统状态")
    }
}
