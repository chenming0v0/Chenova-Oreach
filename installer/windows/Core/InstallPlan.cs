// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.Core;

public static class InstallPlan
{
    public const string MachinePackage = "ApplicationMachine";
    public const string UserPackage = "ApplicationUser";

    public static string PackageId(InstallScope scope) =>
        scope == InstallScope.Machine ? MachinePackage : UserPackage;

    public static IReadOnlyDictionary<string, string> Variables(InstallOptions options, string userDataDirectory)
    {
        return new Dictionary<string, string>
        {
            ["InstallScope"] = options.Scope == InstallScope.Machine ? "machine" : "user",
            ["InstallFolder"] = options.InstallDirectory,
            ["DesktopShortcut"] = options.DesktopShortcut ? "1" : "0",
            ["AutoStart"] = options.AutoStart ? "1" : "0",
            ["KeepUserData"] = options.KeepData ? "1" : "0",
            ["UserDataFolder"] = userDataDirectory,
        };
    }

    public static InstallMode DetectMode(bool packagePresent, string currentNumericVersion, string? relatedNumericVersion)
    {
        if (relatedNumericVersion is not null)
        {
            var current = Version.Parse(currentNumericVersion);
            var related = Version.Parse(relatedNumericVersion);
            var comparison = new Version(current.Major, current.Minor, Math.Max(0, current.Build))
                .CompareTo(new Version(related.Major, related.Minor, Math.Max(0, related.Build)));
            if (comparison < 0) return InstallMode.Downgrade;
            if (!packagePresent) return InstallMode.Upgrade;
        }
        return packagePresent ? InstallMode.Maintenance : InstallMode.Install;
    }

    public static int CompletionCode(int burnStatus, int? msiResult, bool restartRequired)
    {
        if (burnStatus < 0) return ExitCode(burnStatus);
        if (msiResult is null) return 1603;
        if (msiResult is not (0 or 3010 or 1641)) return msiResult.Value;
        return restartRequired || msiResult != 0 ? 3010 : 0;
    }

    public static string? Validate(InstallOptions options, long required, long available)
    {
        if (!Path.IsPathFullyQualified(options.InstallDirectory) || options.InstallDirectory.Contains('"'))
            return "请选择有效的绝对安装路径。";
        if (Path.GetFullPath(options.InstallDirectory).TrimEnd(Path.DirectorySeparatorChar)
            .Equals(Path.GetPathRoot(options.InstallDirectory)?.TrimEnd(Path.DirectorySeparatorChar), StringComparison.OrdinalIgnoreCase))
            return "请选择磁盘中的应用文件夹。";
        if (required > available) return "目标磁盘空间不足，请选择其他目录。";
        return null;
    }

    public static int ExitCode(int status) => (unchecked((uint)status) & 0xFFFF0000u) == 0x80070000u ? status & 0xFFFF : status;
}
