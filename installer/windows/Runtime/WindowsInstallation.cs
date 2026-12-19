// SPDX-License-Identifier: AGPL-3.0-only
using System.IO;
using System.ComponentModel;
using Chenova.Installer.Core;
using Microsoft.Win32;

namespace Chenova.Installer;

internal static class WindowsInstallation
{
    private const string SettingsKey = @"Software\Chenova\Oreach\Installer";

    public static InstalledProduct? Read(InstallScope scope)
    {
        using var root = RegistryKey.OpenBaseKey(scope == InstallScope.Machine
            ? RegistryHive.LocalMachine : RegistryHive.CurrentUser, RegistryView.Registry64);
        using var key = root.OpenSubKey(SettingsKey);
        if (key?.GetValue("InstallFolder") is not string folder || string.IsNullOrWhiteSpace(folder)) return null;
        return new InstalledProduct(key.GetValue("DisplayVersion") as string ?? "", folder, scope,
            key.GetValue("DesktopShortcut") as string == "1", key.GetValue("AutoStart") as string == "1");
    }

    public static string BackgroundStatus(string folder)
    {
        try { return InstalledProcesses.IsRunning(folder) ? "运行中" : "未运行"; }
        catch (Win32Exception) { return "无法读取运行状态"; }
    }

    public static string? VerifyResult(InstallerState state)
    {
        var folder = state.Options.InstallDirectory;
        var launcher = Path.Combine(folder, InstallerPolicy.ExecutableName);
        try
        {
            var installed = Read(state.Options.Scope);
            if (state.Operation != InstallOperation.Uninstall)
            {
                if (installed is null || !File.Exists(launcher)) return "安装登记或主程序缺失，请重新运行安装包进行修复。";
                return null;
            }
            if (installed is not null) return "仍检测到安装登记，请从 Windows 的“已安装的应用”中卸载辰夕易达。";
            if (InstalledProcesses.IsRunning(folder)) return "安装目录中仍有进程运行，请退出客户端后重试。";
            if (File.Exists(launcher) || File.Exists(Path.Combine(folder, @"app\resources\media\sunshine\sunshine.exe")))
                return $"安装目录中仍有程序文件：{folder}";
            using var run = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run");
            if (run?.GetValue("ChenovaOreachControl") is string command &&
                command.TrimStart('"').StartsWith(launcher, StringComparison.OrdinalIgnoreCase))
                return "开机启动项仍指向已卸载的程序。";
            var data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), InstallerPolicy.DataDirectoryName);
            if (!state.Options.KeepData && Directory.Exists(data)) return $"仍有本地数据未移除：{data}";
            return null;
        }
        catch (Exception e) when (e is Win32Exception or IOException or UnauthorizedAccessException)
        {
            return $"无法确认维护结果：{e.Message}";
        }
    }

    public static bool HasDesktopShortcut(InstallScope scope)
    {
        var folder = Environment.GetFolderPath(scope == InstallScope.Machine
            ? Environment.SpecialFolder.CommonDesktopDirectory : Environment.SpecialFolder.DesktopDirectory);
        return File.Exists(Path.Combine(folder, "辰夕易达.lnk"));
    }
}
