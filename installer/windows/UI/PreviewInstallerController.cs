// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI;

using System;
using System.Threading;
using Chenova.Installer.Core;

public sealed class PreviewInstallerController : IInstallerController
{
    private InstallerState _state;

    public PreviewInstallerController(string scenario = "install")
    {
        _state = CreateState(scenario);
    }

    public InstallerState State => Volatile.Read(ref _state);
    public event Action? Changed;
    public bool IsClosed { get; private set; }
    public bool LastFinishRequestedLaunch { get; private set; }

    public void Navigate(InstallPage page)
    {
        if (State.Running) return;
        Update(state => state with { Page = page });
    }

    public void SetLicenseAccepted(bool accepted) =>
        Update(state => state with { LicenseAccepted = accepted });

    public void SetOptions(InstallOptions options) =>
        Update(state => state with { Options = options });

    public void SelectOperation(InstallOperation operation)
    {
        var mode = operation switch
        {
            InstallOperation.Upgrade => InstallMode.Upgrade,
            InstallOperation.Repair or InstallOperation.Uninstall => InstallMode.Maintenance,
            _ => InstallMode.Install
        };
        Update(state => state with { Operation = operation, Mode = mode });
    }

    public void Start()
    {
        var operation = State.Operation;
        Update(state => state with
        {
            Page = InstallPage.Progress,
            Running = true,
            Cancelling = false,
            Progress = 50,
            Stage = $"正在{OperationVerb(operation)}桌面端组件",
            ActiveCharacter = "deepseek",
            Log = $"[预览快照] {OperationVerb(operation)}画面\n[预览模式] 未启动 Windows Installer",
            Error = "",
            Result = null,
            MsiResult = null
        });
    }

    public void Cancel()
    {
        Update(state => state with
        {
            Running = false,
            Cancelling = false,
            Progress = 0,
            Stage = "预览已取消",
            Page = state.Mode == InstallMode.Maintenance ? InstallPage.Maintenance :
                state.Mode == InstallMode.Upgrade ? InstallPage.Upgrade : InstallPage.Welcome
        });
    }

    public void Finish(bool launch)
    {
        LastFinishRequestedLaunch = launch;
        IsClosed = true;
    }

    public void Close() => IsClosed = true;

    public void SelectPage(string scenario) => Update(state => CreateScenarioState(scenario, state.Options));

    private void Update(Func<InstallerState, InstallerState> change)
    {
        var current = State;
        var next = change(current);
        Interlocked.Exchange(ref _state, next);
        Changed?.Invoke();
    }

    private static InstallerState CreateState(string scenario) => CreateScenarioState(scenario, new InstallOptions
    {
        Scope = InstallScope.Machine,
        InstallDirectory = @"C:\Program Files\ChenXi Remote",
        DesktopShortcut = true,
        AutoStart = true,
        LaunchAfter = true,
        KeepData = true
    });

    private static InstallerState CreateScenarioState(string scenario, InstallOptions options)
    {
        const long required = 148L * 1024 * 1024;
        const long available = (long)(124.6 * 1024 * 1024 * 1024);
        const long installed = 148L * 1024 * 1024;
        var common = new InstallerState
        {
            Version = "1.8.2",
            PreviousVersion = "1.7.5",
            Options = options,
            Ready = true,
            LicenseAccepted = true,
            RequiredBytes = required,
            AvailableBytes = available,
            InstalledBytes = installed,
            BackgroundStatus = "运行中",
            ReleaseNotes = ReleaseNotesReader.Read()
        };

        return scenario.ToLowerInvariant() switch
        {
            "configure" => common with { Page = InstallPage.Configure },
            "progress" => common with
            {
                Page = InstallPage.Progress,
                Running = true,
                Operation = InstallOperation.Install,
                Progress = 50,
                Stage = "写入主程序与核心协议模块",
                ActiveCharacter = "gpt",
                Log = "[MSI] Initializing Windows Installer session\n[EXTRACT] C:\\Program Files\\ChenXi Remote\\core\\chenxi_transport.dll\n[EXTRACT] C:\\Program Files\\ChenXi Remote\\ChenXiRemote.exe"
            },
            "complete" => common with
            {
                Page = InstallPage.Complete,
                Operation = InstallOperation.Install,
                Progress = 100,
                Stage = "安装完成",
                Result = 0,
                MsiResult = 0,
                Log = "[完成] 控制器报告安装成功"
            },
            "upgrade" => common with
            {
                Mode = InstallMode.Upgrade,
                Page = InstallPage.Upgrade,
                Operation = InstallOperation.Upgrade,
                PreviousVersion = "1.7.5"
            },
            "maintenance" => common with
            {
                Mode = InstallMode.Maintenance,
                Page = InstallPage.Maintenance,
                Operation = InstallOperation.Repair,
                PreviousVersion = "1.8.2"
            },
            "uninstall" => common with
            {
                Mode = InstallMode.Maintenance,
                Page = InstallPage.Maintenance,
                Operation = InstallOperation.Uninstall
            },
            "license" => common with { Page = InstallPage.Welcome },
            "cancel" => common with
            {
                Page = InstallPage.Progress,
                Running = true,
                Progress = 50,
                Stage = "写入主程序与核心协议模块",
                ActiveCharacter = "gpt",
                Log = "[MSI] Initializing Windows Installer session\n[EXTRACT] C:\\Program Files\\ChenXi Remote\\core\\chenxi_transport.dll\n[EXTRACT] C:\\Program Files\\ChenXi Remote\\ChenXiRemote.exe"
            },
            "error" => common with
            {
                Page = InstallPage.Progress,
                Running = false,
                Progress = 34,
                Stage = "安装未能继续",
                Error = "Windows Installer 返回错误。请检查日志后重试。",
                Result = 1603,
                MsiResult = 1603,
                Log = "[错误] 预览示例：操作未能完成"
            },
            _ => common with { Page = InstallPage.Welcome }
        };
    }

    private static string OperationVerb(InstallOperation operation) => operation switch
    {
        InstallOperation.Upgrade => "更新",
        InstallOperation.Repair => "修复",
        InstallOperation.Uninstall => "卸载",
        _ => "安装"
    };
}
