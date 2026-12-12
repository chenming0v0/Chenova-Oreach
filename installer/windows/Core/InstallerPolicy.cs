// SPDX-License-Identifier: AGPL-3.0-only
using System.Globalization;
using System.Text.RegularExpressions;

namespace Chenova.Installer.Core;

public static partial class InstallerPolicy
{
    public const string ProductName = "辰夕易达";
    public const string ExecutableName = "ChenovaOreachControl.exe";
    public const string DataDirectoryName = "Chenova\\Oreach-Control";

    [GeneratedRegex(@"^(?<major>\d+)\.(?<minor>\d+)(?:\.(?<patch>\d+))?(?:-(?<stage>alpha|beta|rc)\.(?<number>\d+))?(?:\+[0-9A-Za-z.-]+)?$")]
    private static partial Regex VersionPattern();

    public static string DefaultDirectory(InstallScope scope)
    {
        var baseDirectory = scope == InstallScope.Machine
            ? Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles)
            : Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        return Path.Combine(baseDirectory, "ChenXi Remote");
    }

    public static string ToWindowsInstallerVersion(string version)
    {
        var match = VersionPattern().Match(version.Trim().TrimStart('v', 'V'));
        if (!match.Success)
            throw new FormatException($"无法将版本“{version}”映射为 Windows Installer 版本。");

        var major = int.Parse(match.Groups["major"].Value, CultureInfo.InvariantCulture);
        var minor = int.Parse(match.Groups["minor"].Value, CultureInfo.InvariantCulture);
        var patch = match.Groups["patch"].Success
            ? int.Parse(match.Groups["patch"].Value, CultureInfo.InvariantCulture)
            : 0;
        var stage = match.Groups["stage"].Value;
        var number = match.Groups["number"].Success ? int.Parse(match.Groups["number"].Value, CultureInfo.InvariantCulture) : 0;
        if (number > 199) throw new FormatException("预发布序号必须在 0 到 199 之间。");
        patch = checked(patch * 1000 + (stage switch { "alpha" => 0, "beta" => 200, "rc" => 400, _ => 999 }) + number);
        if (major > 255 || minor > 255 || patch > 65535)
            throw new FormatException($"版本“{version}”超出 Windows Installer 的版本范围。");
        return $"{major}.{minor}.{patch}";
    }

    public static bool IsNewer(string candidate, string installed)
    {
        return Version.Parse(ToWindowsInstallerVersion(candidate)) > Version.Parse(ToWindowsInstallerVersion(installed));
    }

    public static long GetAvailableBytes(string directory)
    {
        var root = Path.GetPathRoot(Path.GetFullPath(directory));
        return root is null ? 0 : new DriveInfo(root).AvailableFreeSpace;
    }

    public static long GetDirectoryBytes(string directory)
    {
        if (!Directory.Exists(directory)) return 0;
        long total = 0;
        try
        {
            foreach (var file in Directory.EnumerateFiles(directory, "*", SearchOption.AllDirectories))
            {
                try { total = checked(total + new FileInfo(file).Length); }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        return total;
    }

    public static string FormatMegabytes(long bytes)
    {
        return $"{bytes / 1024d / 1024d:N0} MB";
    }

}
