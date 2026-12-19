// SPDX-License-Identifier: AGPL-3.0-only
using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using Chenova.Installer.Core;
using WixToolset.BootstrapperApplicationApi;
using BurnResult = WixToolset.BootstrapperApplicationApi.Result;

namespace Chenova.Installer;

internal sealed partial class BurnApplication
{
    protected override void OnDetectPackageComplete(DetectPackageCompleteEventArgs args)
    {
        base.OnDetectPackageComplete(args);
        if ((args.PackageId is InstallPlan.MachinePackage or InstallPlan.UserPackage) && args.State == PackageState.Present)
        {
            packagePresent = true;
            detectedScope = args.PackageId == InstallPlan.MachinePackage ? InstallScope.Machine : InstallScope.User;
        }
    }

    protected override void OnDetectRelatedMsiPackage(DetectRelatedMsiPackageEventArgs args)
    {
        base.OnDetectRelatedMsiPackage(args);
        if (args.PackageId is not (InstallPlan.MachinePackage or InstallPlan.UserPackage)) return;
        legacyBundles.RecordProduct(args.ProductCode, args.Version, args.PerMachine);
        if (!packagePresent && (relatedVersion is null || Version.Parse(args.Version) >= Version.Parse(relatedVersion)))
        {
            relatedVersion = args.Version;
            detectedScope = args.PerMachine ? InstallScope.Machine : InstallScope.User;
        }
    }

    protected override void OnDetectRelatedBundle(DetectRelatedBundleEventArgs args)
    {
        base.OnDetectRelatedBundle(args);
        if (args.RelationType != RelationType.Upgrade) return;
        if (string.IsNullOrEmpty(args.BundleTag)) legacyBundles.RecordBundle(args.ProductCode);
        if (relatedVersion is null || Version.Parse(args.Version) > Version.Parse(relatedVersion))
            relatedVersion = args.Version;
    }

    protected override void OnDetectComplete(DetectCompleteEventArgs args)
    {
        base.OnDetectComplete(args);
        if (args.Status < 0) { Failed(args.Status, "无法检测本机安装状态，请查看执行日志。"); return; }
        var registered = engine.GetVariableNumeric("WixBundleInstalled") != 0;
        var mode = InstallPlan.DetectMode(packagePresent, GetString("ProductNumericVersion", "0.0.0"), relatedVersion);
        if (RemovingReplacedBundle)
        {
            // 新 MSI 已替换旧产品，此时 Burn 只需注销旧包和回收缓存。
            Update(s => s with { Mode = InstallMode.Maintenance, Operation = InstallOperation.Uninstall, Ready = true });
            Start();
            return;
        }
        if (mode == InstallMode.Install && registered) mode = InstallMode.Maintenance;
        if (command.Action == LaunchAction.Uninstall && !packagePresent && !registered)
        {
            Failed(1605, "请从 Windows 设置的“已安装的应用”中选择已安装的辰夕易达进行卸载。");
            return;
        }
        var scope = detectedScope ?? (GetString("InstallScope", "machine") == "user" ? InstallScope.User : InstallScope.Machine);
        var installed = WindowsInstallation.Read(scope);
        if (!packagePresent && mode == InstallMode.Upgrade && installed is null)
        {
            installed = WindowsInstallation.Read(InstallScope.User) ?? WindowsInstallation.Read(InstallScope.Machine);
            if (installed is not null) scope = installed.Scope;
        }
        var options = new InstallOptions
        {
            Scope = scope,
            InstallDirectory = installed?.Directory ?? GetString("InstallFolder", InstallerPolicy.DefaultDirectory(scope)),
            DesktopShortcut = installed?.DesktopShortcut ?? GetString("DesktopShortcut", "1") == "1",
            AutoStart = installed?.AutoStart ?? GetString("AutoStart", "1") == "1",
            LaunchAfter = Interactive,
        };
        if (string.IsNullOrWhiteSpace(options.InstallDirectory))
            options = options with { InstallDirectory = InstallerPolicy.DefaultDirectory(scope) };
        var operation = mode switch
        {
            InstallMode.Upgrade => InstallOperation.Upgrade,
            InstallMode.Maintenance => command.Action == LaunchAction.Uninstall ? InstallOperation.Uninstall : InstallOperation.Repair,
            _ => InstallOperation.Install,
        };
        var page = mode switch
        {
            InstallMode.Upgrade => InstallPage.Upgrade,
            InstallMode.Maintenance => InstallPage.Maintenance,
            _ => InstallPage.Welcome,
        };
        Update(s => s with
        {
            Mode = mode,
            Page = page,
            Operation = operation,
            Options = options,
            Ready = true,
            PreviousVersion = installed?.Version ?? relatedVersion ?? "",
            AvailableBytes = InstallerPolicy.GetAvailableBytes(options.InstallDirectory),
            InstalledBytes = InstallerPolicy.GetDirectoryBytes(options.InstallDirectory),
            BackgroundStatus = WindowsInstallation.BackgroundStatus(options.InstallDirectory),
            Error = mode == InstallMode.Downgrade ? "本机已有更新版本，请使用已安装版本的维护入口。" : "",
        });
        Log($"检测完成：{mode}；安装范围：{scope}；目录：{options.InstallDirectory}");
        if (!Interactive)
        {
            if (mode == InstallMode.Downgrade) { Failed(1638, State.Error); return; }
            if (command.Action == LaunchAction.Uninstall)
                Update(s => s with { Operation = InstallOperation.Uninstall });
            Start();
        }
    }

    protected override void OnPlanRelatedBundleType(PlanRelatedBundleTypeEventArgs args)
    {
        base.OnPlanRelatedBundleType(args);
        // 旧版静默卸载会把空窗口句柄传给 Apply，交由 MSI 的 MajorUpgrade 在事务内替换。
        if (args.Type == RelatedBundlePlanType.Upgrade && legacyBundles.Contains(args.BundleId))
            args.Type = RelatedBundlePlanType.None;
    }

    protected override void OnPlanPackageBegin(PlanPackageBeginEventArgs args)
    {
        base.OnPlanPackageBegin(args);
        if ((args.PackageId is InstallPlan.MachinePackage or InstallPlan.UserPackage) &&
            (RemovingReplacedBundle || args.PackageId != InstallPlan.PackageId(State.Options.Scope)))
            args.State = RequestState.None;
        args.Cancel |= CancelForwardExecution;
    }

    protected override void OnPlannedPackage(PlannedPackageEventArgs args)
    {
        base.OnPlannedPackage(args);
        if (args.PackageId != InstallPlan.PackageId(State.Options.Scope)) return;
        targetPlanned = State.Operation switch
        {
            InstallOperation.Uninstall => args.Execute == ActionState.Uninstall,
            InstallOperation.Repair => args.Execute is ActionState.Repair or ActionState.Install,
            _ => args.Execute is ActionState.Install or ActionState.MinorUpgrade,
        };
        Log($"目标包 {args.PackageId} 的执行计划：{args.Execute}");
    }

    protected override void OnPlanComplete(PlanCompleteEventArgs args)
    {
        base.OnPlanComplete(args);
        if (args.Status < 0 || cancelRequested)
        {
            Failed(cancelRequested ? 1602 : args.Status, cancelRequested ? "操作已取消，尚未开始写入。" : "无法生成安装计划。");
            return;
        }
        if (!targetPlanned && !RemovingReplacedBundle)
        {
            Failed(1603, "Windows Installer 未安排目标操作。请从 Windows 设置的“已安装的应用”中打开辰夕易达进行维护。");
            return;
        }
        try
        {
            if (State.Operation != InstallOperation.Install && !RemovingReplacedBundle)
            {
                Update(s => s with { Stage = "正在退出客户端并释放文件" });
                InstalledProcesses.Stop(State.Options);
            }
            if (cancelRequested) { Failed(1602, "操作已取消，尚未修改安装文件。"); return; }
            engine.Apply(parentWindow);
        }
        catch (COMException e) { Failed(e.HResult, $"无法执行安装计划：{e.Message}"); }
        catch (Win32Exception e) when (e.NativeErrorCode == 1223) { Failed(1602, "已取消关闭客户端的授权。"); }
        catch (Exception e) when (e is Win32Exception or IOException or UnauthorizedAccessException or InvalidOperationException)
        {
            Failed(1603, $"无法退出客户端：{e.Message}");
        }
    }

    protected override void OnCacheAcquireProgress(CacheAcquireProgressEventArgs args)
    {
        base.OnCacheAcquireProgress(args);
        args.Cancel |= CancelForwardExecution;
        Update(s => s with { Stage = cancelRequested ? s.Stage : "正在准备安装载荷", ActiveCharacter = "deepseek" });
    }

    protected override void OnProgress(ProgressEventArgs args)
    {
        base.OnProgress(args);
        args.Cancel |= CancelForwardExecution;
        Update(s => s with { Progress = Math.Clamp(args.OverallPercentage, 0, 100) });
    }

    protected override void OnExecuteProgress(ExecuteProgressEventArgs args)
    {
        base.OnExecuteProgress(args);
        args.Cancel |= CancelForwardExecution;
        Update(s => s with { Progress = Math.Clamp(args.OverallPercentage, 0, 100) });
    }

    protected override void OnExecutePackageBegin(ExecutePackageBeginEventArgs args)
    {
        base.OnExecutePackageBegin(args);
        rollingBack = !args.ShouldExecute;
        // 回滚阶段必须继续执行，取消请求只传递给正向事务。
        if (args.ShouldExecute) args.Cancel |= CancelForwardExecution;
        Log(args.ShouldExecute ? $"正在执行 MSI：{args.PackageId} ({args.Action})" : $"正在回滚 MSI：{args.PackageId}");
    }

    protected override void OnExecuteMsiMessage(ExecuteMsiMessageEventArgs args)
    {
        base.OnExecuteMsiMessage(args);
        if (CancelForwardExecution) args.Result = BurnResult.Cancel;
        if (args.MessageType == InstallMessage.ActionStart)
        {
            var action = args.Data.FirstOrDefault() ?? "";
            var character = action.Contains("Shortcut", StringComparison.OrdinalIgnoreCase) ? "claude" :
                action.Contains("Registry", StringComparison.OrdinalIgnoreCase) ? "glm" :
                action.Contains("File", StringComparison.OrdinalIgnoreCase) ? "deepseek" :
                action.Contains("Folder", StringComparison.OrdinalIgnoreCase) ? "qwen" : "gpt";
            Update(s => s with { Stage = s.Cancelling ? s.Stage : args.Message, ActiveCharacter = character });
        }
        if (!string.IsNullOrWhiteSpace(args.Message)) Log(args.Message);
    }

    protected override void OnExecuteFilesInUse(ExecuteFilesInUseEventArgs args)
    {
        base.OnExecuteFilesInUse(args);
        args.Result = BurnResult.Cancel;
        Log("客户端文件仍被占用，请从托盘退出客户端后重试。Windows Installer 将回滚本次事务。");
    }

    protected override void OnError(WixToolset.BootstrapperApplicationApi.ErrorEventArgs args)
    {
        base.OnError(args);
        Log($"Windows Installer 错误 {args.ErrorCode}：{args.ErrorMessage}");
        Update(s => s with { Error = args.ErrorMessage });
        args.Result = BurnResult.Cancel;
    }

    protected override void OnExecutePackageComplete(ExecutePackageCompleteEventArgs args)
    {
        base.OnExecutePackageComplete(args);
        if (!rollingBack && args.PackageId == InstallPlan.PackageId(State.Options.Scope))
            Update(s => s with { MsiResult = args.Status >= 0 && args.Restart != ApplyRestart.None ? 3010 : InstallPlan.ExitCode(args.Status) });
    }

    protected override void OnApplyComplete(ApplyCompleteEventArgs args)
    {
        base.OnApplyComplete(args);
        if (RemovingReplacedBundle)
        {
            exitCode = InstallPlan.ExitCode(args.Status);
            Update(s => s with { Running = false });
            Close();
            return;
        }
        exitCode = InstallPlan.CompletionCode(args.Status, State.MsiResult, args.Restart != ApplyRestart.None);
        var restart = exitCode == 3010;
        var options = State.Options;
        if (args.Status >= 0 && State.MsiResult is null)
        {
            Failed(exitCode, "目标 MSI 未执行，维护操作未完成。请从 Windows 设置的“已安装的应用”中重新打开辰夕易达。");
            return;
        }
        if (exitCode == 0)
        {
            var problem = WindowsInstallation.VerifyResult(State);
            if (problem is not null) { Failed(1603, problem); return; }
        }
        if ((exitCode is 0 or 3010) && State.Operation == InstallOperation.Upgrade)
        {
            try { legacyBundles.RemoveReplacedRegistrations(); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidOperationException)
            {
                Failed(1603, $"新版已安装，旧版维护信息清理失败：{e.Message}");
                return;
            }
        }
        if ((exitCode is 0 or 3010) && State.Operation != InstallOperation.Uninstall)
            options = options with { DesktopShortcut = WindowsInstallation.HasDesktopShortcut(options.Scope) };
        Update(s => s with
        {
            Running = false,
            Page = InstallPage.Complete,
            Result = exitCode,
            RestartRequired = restart,
            Progress = exitCode is 0 or 3010 ? 100 : s.Progress,
            Options = options,
            Stage = exitCode == 1602 ? "操作已取消，Windows Installer 已结束回滚" : s.Stage,
            Error = exitCode == 1602 ? "操作已取消，已回滚本次事务。" :
                exitCode is 0 or 3010 ? "" : exitCode == 1638 ? "检测到另一份安装包，请使用已安装应用的维护入口。" :
                string.IsNullOrEmpty(s.Error) ? $"操作失败，返回码 {exitCode}。" : s.Error,
        });
        Log($"Burn 执行结束：{exitCode}；MSI 返回：{State.MsiResult?.ToString() ?? "未执行"}");
        if (!Interactive) Close();
    }
}
