// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.Native
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.ShellAPI.SHELLEXECUTEINFO
import com.sun.jna.platform.win32.WinError.ERROR_CANCELLED
import com.sun.jna.platform.win32.WinError.ERROR_SUCCESS
import com.sun.jna.platform.win32.WinError.RPC_E_CHANGED_MODE
import com.sun.jna.platform.win32.WinUser.SW_SHOWNORMAL
import io.github.chenming0v0.oreach.desktop.settings.STARTUP_VALUE_NAME
import io.github.chenming0v0.oreach.desktop.settings.quoteWindowsArgument
import java.nio.file.Path

private const val SEE_MASK_NOASYNC = 0x100
private const val SEE_MASK_FLAG_NO_UI = 0x400

internal fun shouldStartWindowsDesktopHere(
    args: DesktopArguments,
    executable: Path? = ProcessHandle.current().info().command().map { Path.of(it) }.orElse(null),
    isElevated: () -> Boolean = Advapi32Util::isCurrentProcessElevated,
    requestElevation: (Path, String) -> Int = ::requestWindowsElevation,
): Boolean {
    if (args.mode != LaunchMode.NORMAL) return true
    val launcher = checkNotNull(executable) { "无法定位当前桌面启动程序。" }
    // 只重启当前发行版的启动器，开发工具的 JVM 有自己的启动参数。
    if (!launcher.fileName.toString().equals("$STARTUP_VALUE_NAME.exe", ignoreCase = true)) return true
    if (isElevated()) return true
    check(!args.elevationRelaunch) { "Windows 未授予管理员权限，辰夕易达无法启动。" }

    val parameters = args.dataDirectory?.let { "$ELEVATION_RELAUNCH --data-dir ${quoteWindowsArgument(it.toString())}" }
        ?: ELEVATION_RELAUNCH
    val code = requestElevation(launcher, parameters)
    check(code == ERROR_SUCCESS || code == ERROR_CANCELLED) { "以管理员身份启动辰夕易达失败（Windows 错误 $code）。" }
    return false
}

private fun requestWindowsElevation(executable: Path, parameters: String): Int {
    val request = SHELLEXECUTEINFO().apply {
        // 等待 Shell 完成交接，启动错误由应用报告。系统仍负责显示 UAC。
        fMask = SEE_MASK_NOASYNC or SEE_MASK_FLAG_NO_UI
        lpVerb = "runas"
        lpFile = executable.toString()
        lpParameters = parameters
        lpDirectory = executable.parent.toString()
        nShow = SW_SHOWNORMAL
    }
    val com = Ole32.INSTANCE
    val initialized = com.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED or Ole32.COINIT_DISABLE_OLE1DDE)
    // 复用启动线程已有的 COM 单元，只释放本次成功取得的初始化引用。
    if (initialized.toInt() != RPC_E_CHANGED_MODE) COMUtils.checkRC(initialized)
    try {
        return if (Shell32.INSTANCE.ShellExecuteEx(request)) ERROR_SUCCESS else Native.getLastError()
    } finally {
        if (COMUtils.SUCCEEDED(initialized)) com.CoUninitialize()
    }
}
