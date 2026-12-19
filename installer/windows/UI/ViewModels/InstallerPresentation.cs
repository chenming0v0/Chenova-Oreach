// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI.ViewModels;

using System;
using System.Globalization;
using Chenova.Installer.Core;

public sealed partial class InstallerViewModel
{
    public string RequiredSpaceLabel => FormatBytes(State.RequiredBytes, true);
    public string AvailableSpaceLabel => FormatBytes(State.AvailableBytes);
    public string InstalledSpaceLabel => FormatBytes(State.InstalledBytes);
    public string ActiveCharacterName => Credits.TryGetValue(State.ActiveCharacter, out var value) ? value.Name : "辰夕易达";
    public string InstalledVersion => string.IsNullOrWhiteSpace(State.PreviousVersion) ? State.Version : State.PreviousVersion;
    public string ProgressDescription => Credits.TryGetValue(State.ActiveCharacter, out var credit) ? credit.Text : State.Stage;
    public string OperationHeading => State.Cancelling ? "正在取消当前操作" : HasError && !State.Running ? "操作未完成" : State.Operation switch
    {
        InstallOperation.Upgrade => "正在更新 辰夕易达",
        InstallOperation.Repair => "正在修复 辰夕易达",
        InstallOperation.Uninstall => "正在卸载 辰夕易达",
        _ => "正在安装 辰夕易达"
    };
    public string DoneTitle => State.Result == 1602 ? "操作已取消" : State.Operation switch
    {
        InstallOperation.Uninstall when State.RestartRequired => "重启后完成卸载",
        InstallOperation.Uninstall when State.Succeeded => "辰夕易达 已从本机卸载",
        InstallOperation.Uninstall => "卸载未完成",
        InstallOperation.Repair when State.Succeeded => "辰夕易达 已修复完成",
        InstallOperation.Repair => "修复未完成",
        InstallOperation.Upgrade when State.Succeeded => $"辰夕易达 已更新至 v{State.Version}",
        _ when State.Succeeded => "辰夕易达 已安装完成",
        _ => "操作未完成"
    };
    public string DoneDescription => State.RestartRequired ? "操作已完成。请重新启动 Windows，使本次更改完全生效。"
        : State.Result == 1602 ? "安装控制器已结束取消操作。"
        : State.Succeeded
        ? State.Operation == InstallOperation.Uninstall
            ? State.Options.KeepData ? "程序文件已移除，已保留本地设备列表与连接偏好。" : "程序文件和本地数据已移除。"
            : "所有组件与所选设置均已处理完成，现在可以启动辰夕易达。"
        : "安装程序未能完成本次操作，请查看错误信息并重试。";
    public string ResultSummary => State.MsiResult is int msi ? $"MSI 返回 {msi} · {msi switch { 0 => "ERROR_SUCCESS", 1602 => "ERROR_INSTALL_USEREXIT", 3010 => "ERROR_SUCCESS_REBOOT_REQUIRED", _ => "ERROR_INSTALL_FAILURE" }}" : State.Result is int result ? $"安装返回 {result}" : "等待安装结果";
    public string ShortcutSummary => State.Options.DesktopShortcut ? "桌面与开始菜单入口" : "开始菜单入口";
    public string FirstStepLabel => State.Mode == InstallMode.Upgrade ? "检测到更新" : State.Mode == InstallMode.Maintenance ? "维护选项" : "欢迎与许可";
    public bool IsFirstStepDone => IsConfigure || IsProgress || IsComplete;
    public bool IsConfigureStepDone => IsProgress || IsComplete;
    public bool IsProgressStepDone => IsComplete;
    public string FirstStepBadge => IsFirstStepDone ? "✓" : State.Mode == InstallMode.Upgrade ? "更新" : State.Mode == InstallMode.Maintenance ? "维护" : "1/4";
    public string ConfigureStepBadge => IsConfigureStepDone ? "✓" : "2/4";
    public string ProgressStepBadge => IsProgressStepDone ? "✓" : "3/4";
    public string FirstStepAccent => IsFirstStepDone ? "#32C478" : IsFirstStepActive ? "#2F7CF6" : "#6E727C";
    public string ConfigureStepAccent => IsConfigureStepDone ? "#32C478" : IsConfigure ? "#2F7CF6" : "#6E727C";
    public string ProgressStepAccent => IsProgressStepDone ? "#32C478" : IsProgress ? "#2F7CF6" : "#6E727C";
    public string VersionFlowLabel => State.PreviousVersion == State.Version
        ? $"v{State.Version} · 同版本覆盖更新" : $"v{State.PreviousVersion} → v{State.Version}";
    public string ProgressStepLabel => State.Operation switch
    {
        InstallOperation.Upgrade => "正在更新",
        InstallOperation.Repair => "正在修复",
        InstallOperation.Uninstall => "正在卸载",
        _ => "正在安装"
    };
    public string CompleteStepLabel => IsComplete && !State.Succeeded ? State.Result == 1602 ? "操作已取消" : "操作结束" : State.Operation switch
    {
        InstallOperation.Upgrade => "更新完成",
        InstallOperation.Repair => "修复完成",
        InstallOperation.Uninstall => "卸载完成",
        _ => "安装完成"
    };
    public string PrimaryButtonText => IsTerminalFailure ? "关闭安装程序"
        : IsComplete
        ? State.Operation == InstallOperation.Uninstall || !State.Options.LaunchAfter || State.RestartRequired ? "完成并退出" : "立即启动 辰夕易达"
        : IsUpgrade ? "立即更新"
        : IsMaintenance ? State.Operation == InstallOperation.Uninstall ? "立即卸载" : "开始修复"
        : IsConfigure ? State.Mode == InstallMode.Downgrade ? "开始降级" : "开始安装"
        : "一键安装";
    public string CancelButtonText => State.Cancelling ? "正在取消…" : State.Operation switch
    {
        InstallOperation.Upgrade => "取消更新",
        InstallOperation.Repair => "取消修复",
        InstallOperation.Uninstall => "取消卸载",
        _ => "取消安装"
    };
    private static string FormatBytes(long bytes, bool decimals = false)
    {
        if (bytes < 1) return "—";
        var gib = bytes / 1024d / 1024d / 1024d;
        var mib = bytes / 1024d / 1024d;
        return gib >= 1 ? $"{gib.ToString("0.0", CultureInfo.InvariantCulture)} GB"
            : $"{mib.ToString(decimals ? "0.0" : "0.#", CultureInfo.InvariantCulture)} MB";
    }
}
