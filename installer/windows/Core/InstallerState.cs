// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.Core;

public enum InstallMode { Install, Upgrade, Maintenance, Downgrade }
public enum InstallPage { Welcome, Configure, Progress, Complete, Upgrade, Maintenance }
public enum InstallOperation { Install, Upgrade, Repair, Uninstall }
public enum InstallScope { Machine, User }

public sealed record InstallOptions
{
    public InstallScope Scope { get; init; } = InstallScope.Machine;
    public string InstallDirectory { get; init; } = InstallerPolicy.DefaultDirectory(InstallScope.Machine);
    public bool DesktopShortcut { get; init; } = true;
    public bool AutoStart { get; init; } = true;
    public bool LaunchAfter { get; init; } = true;
    public bool KeepData { get; init; } = true;
}

public sealed record InstalledProduct(string Version, string Directory, InstallScope Scope,
    bool DesktopShortcut, bool AutoStart);

public sealed record ReleaseNotesDocument
{
    public string Source { get; init; } = "默认版本说明";
    public string? Summary { get; init; }
    public string[] Changes { get; init; } = [];
}

public sealed record InstallerState
{
    public InstallMode Mode { get; init; } = InstallMode.Install;
    public InstallPage Page { get; init; } = InstallPage.Welcome;
    public InstallOperation Operation { get; init; } = InstallOperation.Install;
    public InstallOptions Options { get; init; } = new();
    public string Version { get; init; } = "0.0.0";
    public string PreviousVersion { get; init; } = "";
    public bool Ready { get; init; }
    public bool Running { get; init; }
    public bool Cancelling { get; init; }
    public bool LicenseAccepted { get; init; } = true;
    public int Progress { get; init; }
    public string Stage { get; init; } = "正在准备 Windows Installer 环境";
    public string ActiveCharacter { get; init; } = "gpt";
    public string Log { get; init; } = "";
    public long RequiredBytes { get; init; }
    public long AvailableBytes { get; init; }
    public long InstalledBytes { get; init; }
    public string BackgroundStatus { get; init; } = "未运行";
    public int? MsiResult { get; init; }
    public int? Result { get; init; }
    public bool RestartRequired { get; init; }
    public bool Succeeded => Result is 0 or 3010 or 1641;
    public string Error { get; init; } = "";
    public ReleaseNotesDocument ReleaseNotes { get; init; } = new();
}

public interface IInstallerController
{
    InstallerState State { get; }
    event Action? Changed;
    void Navigate(InstallPage page);
    void SetLicenseAccepted(bool accepted);
    void SetOptions(InstallOptions options);
    void SelectOperation(InstallOperation operation);
    void Start();
    void Cancel();
    void Finish(bool launch);
    void Close();
}
