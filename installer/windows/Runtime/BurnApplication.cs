// SPDX-License-Identifier: AGPL-3.0-only
using System.IO;
using System.Diagnostics;

using System.Windows;
using System.Windows.Interop;
using Chenova.Installer.Core;
using Chenova.Installer.UI;
using WixToolset.BootstrapperApplicationApi;
using BurnResult = WixToolset.BootstrapperApplicationApi.Result;

namespace Chenova.Installer;

internal sealed partial class BurnApplication : BootstrapperApplication, IInstallerController
{
    private readonly object gate = new();
    private InstallerState state = new();
    private IBootstrapperCommand command = null!;
    private Application application = null!;
    private Window? window;
    private volatile bool cancelRequested;
    private volatile bool rollingBack;
    private bool CancelForwardExecution => cancelRequested && !rollingBack;
    private bool packagePresent;
    private InstallScope? detectedScope;
    private string? relatedVersion;
    private readonly LegacyBundles legacyBundles = new();
    private bool targetPlanned;
    private bool RemovingReplacedBundle => command.Relation == RelationType.Upgrade &&
        command.Action == LaunchAction.Uninstall && !packagePresent;
    private int exitCode;
    private IntPtr parentWindow;

    public InstallerState State { get { lock (gate) return state; } }
    public event Action? Changed;

    protected override void OnCreate(CreateEventArgs args)
    {
        base.OnCreate(args);
        command = args.Command;
        state = new InstallerState
        {
            Version = GetString("DisplayVersion", "0.0.0"),
            RequiredBytes = long.Parse(GetString("PayloadBytes", "0"), System.Globalization.CultureInfo.InvariantCulture),
            ReleaseNotes = ReleaseNotesReader.Read(),
        };
    }

    protected override void Run()
    {
        application = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        if (command.Display is Display.Full or Display.Passive)
        {
            window = new InstallerWindow(this);
            window.Show();
        }
        else
        {
            // Burn 的 Apply 即使在静默模式下也需要有效的父窗口句柄。
            window = new Window { ShowInTaskbar = false };
        }
        parentWindow = new WindowInteropHelper(window).EnsureHandle();
        engine.Detect(parentWindow);
        application.Run();
        engine.Quit(exitCode);
    }

    private bool Interactive => command.Display == Display.Full;

    private void Update(Func<InstallerState, InstallerState> transform)
    {
        lock (gate) state = transform(state);
        Changed?.Invoke();
    }

    private void Log(string message)
    {
        engine.Log(LogLevel.Standard, message);
        Update(s => s with { Log = AppendLog(s.Log, message) });
    }

    private static string AppendLog(string log, string message)
    {
        var combined = log + $"[{DateTime.Now:HH:mm:ss}] {message}\n";
        return combined.Length > 64000 ? combined[^64000..] : combined;
    }

    private string GetString(string name, string fallback) =>
        engine.ContainsVariable(name) ? engine.GetVariableString(name) : fallback;


    public void Navigate(InstallPage page)
    {
        var current = State;
        if (!current.Running && current.Ready && current.Mode == InstallMode.Install && current.Result is null &&
            page is InstallPage.Welcome or InstallPage.Configure &&
            (page != InstallPage.Configure || current.LicenseAccepted))
            Update(s => s with { Page = page });
    }

    public void SetLicenseAccepted(bool accepted)
    {
        if (!State.Running) Update(s => s with { LicenseAccepted = accepted });
    }

    public void SetOptions(InstallOptions options)
    {
        var current = State;
        if (current.Running || current.Result is not null) return;
        if (current.Mode != InstallMode.Install)
            options = options with { Scope = current.Options.Scope, InstallDirectory = current.Options.InstallDirectory };
        try
        {
            var available = InstallerPolicy.GetAvailableBytes(options.InstallDirectory);
            Update(s => s with { Options = options, AvailableBytes = available, Error = "" });
        }
        catch (Exception e) when (e is IOException or ArgumentException or UnauthorizedAccessException)
        {
            Update(s => s with { Error = "无法读取目标磁盘：" + e.Message });
        }
    }

    public void SelectOperation(InstallOperation operation)
    {
        if (State.Mode == InstallMode.Maintenance && !State.Running &&
            operation is InstallOperation.Repair or InstallOperation.Uninstall)
            Update(s => s with { Operation = operation });
    }

    public void Start()
    {
        var current = State;
        if (!current.Ready || current.Running || current.Result is not null) return;
        if (current.Mode == InstallMode.Downgrade && !RemovingReplacedBundle) return;
        if (current.Mode == InstallMode.Install && !current.LicenseAccepted) return;
        var error = current.Operation == InstallOperation.Uninstall ? null :
            InstallPlan.Validate(current.Options, current.RequiredBytes, InstallerPolicy.GetAvailableBytes(current.Options.InstallDirectory));
        if (error is not null)
        {
            if (Interactive) Update(s => s with { Error = error });
            else Failed(1603, error);
            return;
        }

        cancelRequested = false;
        rollingBack = false;
        foreach (var pair in InstallPlan.Variables(current.Options,
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), InstallerPolicy.DataDirectoryName)))
            engine.SetVariableString(pair.Key, pair.Value, false);
        Update(s => s with { Running = true, Cancelling = false, Page = InstallPage.Progress, Error = "", Progress = 0 });
        Log("正在生成 Windows Installer 执行计划。");
        try
        {
            engine.Plan(current.Operation switch
            {
                InstallOperation.Repair => LaunchAction.Repair,
                InstallOperation.Uninstall => LaunchAction.Uninstall,
                _ => LaunchAction.Install,
            });
        }
        catch (System.Runtime.InteropServices.COMException e)
        {
            Failed(e.HResult, $"无法生成安装计划：{e.Message}");
        }
    }

    public void Cancel()
    {
        if (!State.Running) return;
        cancelRequested = true;
        Update(s => s with { Cancelling = true, Stage = "正在取消操作，等待 Windows Installer 回滚" });
        Log("用户请求取消；等待 Burn/MSI 完成回滚后退出。");
    }

    public void Finish(bool launch)
    {
        var current = State;
        if (current.Running) return;
        if (launch && current.Succeeded && !current.RestartRequired && current.Operation != InstallOperation.Uninstall)
        {
            try
            {
                Process.Start(new ProcessStartInfo(Path.Combine(current.Options.InstallDirectory, InstallerPolicy.ExecutableName))
                {
                    WorkingDirectory = current.Options.InstallDirectory,
                    UseShellExecute = true,
                });
            }
            catch (Exception e) when (e is IOException or System.ComponentModel.Win32Exception or InvalidOperationException)
            {
                Update(s => s with { Error = "安装已完成，启动客户端失败：" + e.Message });
                return;
            }
        }
        Close();
    }

    public void Close()
    {
        if (State.Running) return;
        application.Dispatcher.BeginInvoke(() => application.Shutdown());
    }

    private void Failed(int status, string message)
    {
        exitCode = InstallPlan.ExitCode(status);
        Update(s => s with { Running = false, Page = InstallPage.Complete, Result = exitCode, Error = message, Stage = message });
        Log(message);
        if (!Interactive) Close();
    }
}
