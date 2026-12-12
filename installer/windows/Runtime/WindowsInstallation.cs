// SPDX-License-Identifier: AGPL-3.0-only
using System.IO;
using System.Diagnostics;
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
        foreach (var process in Process.GetProcessesByName("ChenovaOreachControl"))
        {
            using (process)
            {
                try
                {
                    if (process.MainModule?.FileName is string path &&
                        path.Equals(Path.Combine(folder, InstallerPolicy.ExecutableName), StringComparison.OrdinalIgnoreCase))
                        return "运行中";
                }
                catch (System.ComponentModel.Win32Exception) { return "正在其他会话运行"; }
                catch (InvalidOperationException) { }
            }
        }
        return "未运行";
    }

    public static bool HasDesktopShortcut(InstallScope scope)
    {
        var folder = Environment.GetFolderPath(scope == InstallScope.Machine
            ? Environment.SpecialFolder.CommonDesktopDirectory : Environment.SpecialFolder.DesktopDirectory);
        return File.Exists(Path.Combine(folder, "辰夕易达.lnk"));
    }
}
