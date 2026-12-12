// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI.ViewModels;

using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.IO;
using System.Runtime.CompilerServices;
using System.Windows.Threading;
using System.Windows;
using Microsoft.Win32;
using Chenova.Installer.Core;

public sealed partial class InstallerViewModel : INotifyPropertyChanged, IDisposable
{
    private static readonly IReadOnlyDictionary<string, (string Name, string Text, string Role)> Credits =
        new Dictionary<string, (string, string, string)>(StringComparer.OrdinalIgnoreCase)
        {
            ["gpt"] = ("GPT", "主导软件整体架构、核心远程传输协议与绝大部分代码实现。", "Lead Architect"),
            ["claude"] = ("Claude", "小克！你最好了！贵是我的错不是你的", "UX & Review"),
            ["deepseek"] = ("DeepSeek", "本项目的内阁，子代理大王", "Systems & Perf"),
            ["glm"] = ("GLM", "毒鸡蛋之王，大厂云端备份最强", "Engineering"),
            ["qwen"] = ("Qwen", "千问大小姐帮我！阿里巴巴是个内行", "UI & Tooling")
        };

    private readonly IInstallerController _controller;
    private readonly bool _preview;
    private readonly DispatcherTimer _toastTimer;
    private string _selectedCreditCharacter = "gpt";
    private string _modalKind = "";
    private bool _logVisible = true;
    private bool _disposed;

    private string _toastText = "";

    public InstallerViewModel(IInstallerController controller, bool preview)
    {
        _controller = controller;
        State = _controller.State;
        _preview = preview;
        _toastTimer = new DispatcherTimer(DispatcherPriority.Background)
        {
            Interval = TimeSpan.FromSeconds(2.2)
        };
        _toastTimer.Tick += (_, _) =>
        {
            _toastTimer.Stop();
            IsToastVisible = false;
            OnPropertyChanged(nameof(IsToastVisible));
        };

        NavigateWelcomeCommand = new RelayCommand(_ => _controller.Navigate(InstallPage.Welcome), _ => CanNavigateWelcome);
        NavigateConfigureCommand = new RelayCommand(_ => _controller.Navigate(InstallPage.Configure), _ => CanNavigateConfigure);
        PreviewModeCommand = new RelayCommand(SelectPreviewMode, _ => IsPreview && !HasModal);
        PreviewSceneCommand = new RelayCommand(parameter => SelectPreviewPage(parameter?.ToString() ?? "welcome"), _ => IsPreview);
        SelectCreditCommand = new RelayCommand(parameter => SelectCredit(parameter?.ToString()));
        ShowLicenseCommand = new RelayCommand(_ => ShowModal("license"));
        FolderPicker = new FolderPickerViewModel(preview);
        ShowFolderCommand = new RelayCommand(_ => BrowseFolder());
        ShowAuthorCommand = new RelayCommand(_ => ShowToast("由 辰林 发起 · 5 位 AI 开发者共同编写"));
        ToggleLogCommand = new RelayCommand(_ => IsLogVisible = !IsLogVisible);
        RequestCloseCommand = new RelayCommand(_ => RequestClose());
        DismissModalCommand = new RelayCommand(_ => DismissModal());
        ConfirmModalCommand = new RelayCommand(_ => ConfirmModal());
        PrimaryCommand = new RelayCommand(_ => RunPrimaryAction(), _ => CanRunPrimaryAction);
    }

    public event PropertyChangedEventHandler? PropertyChanged;
    public event EventHandler? CloseRequested;

    public InstallerState State { get; private set; }
    public bool IsPreview => _preview;
    public bool IsPreviewInstall => State.Mode == InstallMode.Install;
    public bool IsPreviewUpgrade => State.Mode == InstallMode.Upgrade;
    public bool IsPreviewMaintenance => State.Mode == InstallMode.Maintenance;
    public bool IsWelcome => State.Page == InstallPage.Welcome;
    public bool IsConfigure => State.Page == InstallPage.Configure;
    public bool IsProgress => State.Page == InstallPage.Progress;
    public bool IsComplete => State.Page == InstallPage.Complete;
    public bool IsUpgrade => State.Page == InstallPage.Upgrade;
    public bool IsMaintenance => State.Page == InstallPage.Maintenance;
    public bool IsRunning => State.Running;
    public bool IsFailure => HasError || IsComplete && !State.Succeeded && State.Result is not 1602;
    public bool IsTerminalFailure => !State.Running && (IsComplete && !State.Succeeded || IsProgress && HasError || State.Mode == InstallMode.Downgrade);
    public bool ShowInlineError => HasError && !IsProgress && !IsComplete;
    public bool IsFirstStepActive => IsWelcome || IsUpgrade || IsMaintenance;
    public bool HasError => !string.IsNullOrWhiteSpace(State.Error);
    public bool IsInstallResult => State.Operation != InstallOperation.Uninstall && State.Succeeded;
    public bool CanCancel => State.Running && !State.Cancelling;
    public bool CanNavigateWelcome => State.Ready && !HasModal && !State.Running && State.Mode == InstallMode.Install && State.Page is (InstallPage.Configure or InstallPage.Welcome);
    public bool CanNavigateConfigure => State.Ready && !HasModal && !State.Running && LicenseAccepted && State.Mode == InstallMode.Install && State.Page is (InstallPage.Configure or InstallPage.Welcome);
    public bool IsPrimaryVisible => !State.Running && (IsWelcome || IsConfigure || IsUpgrade || IsMaintenance || IsComplete || HasError);
    public bool CanUsePage => !HasModal;
    public bool IsDestructiveAction => IsMaintenance && State.Operation == InstallOperation.Uninstall;
    public bool IsMachineScope
    {
        get => State.Options.Scope == InstallScope.Machine;
        set { if (value) SetInstallScope(InstallScope.Machine); }
    }
    public bool IsUserScope
    {
        get => State.Options.Scope == InstallScope.User;
        set { if (value) SetInstallScope(InstallScope.User); }
    }
    public bool IsRepairSelected
    {
        get => State.Operation == InstallOperation.Repair;
        set { if (value && State.Operation != InstallOperation.Repair) { _controller.SelectOperation(InstallOperation.Repair); Refresh(); } }
    }
    public bool IsUninstallSelected
    {
        get => State.Operation == InstallOperation.Uninstall;
        set { if (value && State.Operation != InstallOperation.Uninstall) { _controller.SelectOperation(InstallOperation.Uninstall); Refresh(); } }
    }
    public bool DesktopShortcut { get => State.Options.DesktopShortcut; set => UpdateOptions(options => options with { DesktopShortcut = value }); }
    public bool AutoStart { get => State.Options.AutoStart; set => UpdateOptions(options => options with { AutoStart = value }); }
    public bool LaunchAfter { get => State.Options.LaunchAfter; set => UpdateOptions(options => options with { LaunchAfter = value }); }
    public bool KeepData { get => State.Options.KeepData; set => UpdateOptions(options => options with { KeepData = value }); }
    public bool LicenseAccepted
    {
        get => State.LicenseAccepted;
        set
        {
            if (State.LicenseAccepted == value) return;
            _controller.SetLicenseAccepted(value);
            Refresh();
        }
    }

    public string InstallDirectory
    {
        get => State.Options.InstallDirectory;
        set
        {
            if (string.Equals(State.Options.InstallDirectory, value, StringComparison.Ordinal)) return;
            UpdateOptions(options => options with { InstallDirectory = value });
        }
    }

    public string SelectedCreditCharacter => _selectedCreditCharacter;
    public string SelectedCreditName => Credits[_selectedCreditCharacter].Name;
    public string SelectedCreditText => Credits[_selectedCreditCharacter].Text;
    public string SelectedCreditRole => Credits[_selectedCreditCharacter].Role;
    public string LogToggleText => IsLogVisible ? "收起日志" : "展开日志";
    public bool IsLogVisible { get => _logVisible; private set { if (_logVisible == value) return; _logVisible = value; OnPropertyChanged(); OnPropertyChanged(nameof(LogToggleText)); } }

    public string ModalTitle => _modalKind switch
    {
        "license" => "辰夕易达最终用户许可协议",
        "folder" => "选择安装文件夹",
        "cancel" => "取消当前操作",
        _ => "退出安装程序"
    };
    public bool ShowModalDescription => _modalKind != "license";
    public string ModalDescription => _modalKind switch
    {
        "license" => "",
        "folder" => "选择文件夹，或直接输入完整安装路径。默认会创建 ChenXi Remote 子文件夹。",
        "cancel" => "安装尚未完成，现在取消将自动回滚已写入的文件并恢复系统状态。确定要取消吗？",
        _ => "确定要退出辰夕易达安装向导吗？"
    };
    public string ModalStayText => _modalKind == "license" ? "我知道了" : _modalKind == "folder" ? "取消" : "继续安装";
    public string ModalConfirmText => _modalKind == "folder" ? "选择此目录" : _modalKind == "cancel" ? "确认取消并回滚" : "确认退出";
    public bool HasModal => _modalKind.Length > 0;
    public bool HasModalConfirm => _modalKind is "cancel" or "exit" or "folder";
    public bool IsLicenseModal => _modalKind == "license";
    public bool IsFolderModal => _modalKind == "folder";
    public bool IsExitModal => _modalKind is "exit" or "cancel";
    public FolderPickerViewModel FolderPicker { get; }
    public bool IsToastVisible { get; private set; }
    public string ToastText { get => _toastText; private set { if (_toastText == value) return; _toastText = value; OnPropertyChanged(); } }

    public RelayCommand NavigateWelcomeCommand { get; }
    public RelayCommand NavigateConfigureCommand { get; }
    public RelayCommand PreviewModeCommand { get; }
    public RelayCommand PreviewSceneCommand { get; }
    public RelayCommand SelectCreditCommand { get; }
    public RelayCommand ShowLicenseCommand { get; }
    public RelayCommand ShowFolderCommand { get; }
    public RelayCommand ShowAuthorCommand { get; }
    public RelayCommand ToggleLogCommand { get; }
    public RelayCommand RequestCloseCommand { get; }
    public RelayCommand DismissModalCommand { get; }
    public RelayCommand ConfirmModalCommand { get; }
    public RelayCommand PrimaryCommand { get; }

    private bool CanRunPrimaryAction => !HasModal && !State.Running &&
        (IsComplete || IsTerminalFailure || State.Ready && (State.Operation != InstallOperation.Install || LicenseAccepted));

    public void SetInstallScope(InstallScope scope)
    {
        if (State.Options.Scope == scope) return;
        var directory = _preview && scope == InstallScope.Machine
            ? @"C:\Program Files\ChenXi Remote"
            : InstallerPolicy.DefaultDirectory(scope);
        UpdateOptions(options => options with { Scope = scope, InstallDirectory = directory });
    }

    private void BrowseFolder()
    {
        if (_preview)
        {
            FolderPicker.Reset(InstallDirectory);
            ShowModal("folder");
            return;
        }
        var picker = new OpenFolderDialog
        {
            Title = "选择辰夕易达安装目录",
            InitialDirectory = Directory.Exists(InstallDirectory) ? InstallDirectory : Path.GetDirectoryName(InstallDirectory),
            Multiselect = false,
        };
        if (picker.ShowDialog(Application.Current.MainWindow) == true)
        {
            InstallDirectory = string.Equals(Path.GetFileName(picker.FolderName), "ChenXi Remote", StringComparison.OrdinalIgnoreCase)
                ? picker.FolderName : Path.Combine(picker.FolderName, "ChenXi Remote");
            ShowToast("已更新安装目录");
        }
    }

    public void ShowToast(string message)
    {
        ToastText = message;
        IsToastVisible = true;
        OnPropertyChanged(nameof(IsToastVisible));
        _toastTimer.Stop();
        _toastTimer.Start();
    }

    public void SetPreviewModal(string kind)
    {
        if (!_preview) return;
        ShowModal(kind);
    }

    public void SelectPreviewPage(string page)
    {
        if (!_preview || _controller is not PreviewInstallerController previewController) return;
        _modalKind = "";
        previewController.SelectPage(page);
        if (page is "license" or "cancel") _modalKind = page;
        Refresh();
    }

    public void SelectCredit(string? key)
    {
        if (key is null || !Credits.ContainsKey(key) || _selectedCreditCharacter == key) return;
        _selectedCreditCharacter = key;
        OnPropertyChanged(nameof(SelectedCreditCharacter));
        OnPropertyChanged(nameof(SelectedCreditName));
        OnPropertyChanged(nameof(SelectedCreditText));
        OnPropertyChanged(nameof(SelectedCreditRole));
    }

    public void RequestClose()
    {
        if (State.Running && State.Cancelling) { ShowToast("正在取消，请等待当前操作结束"); return; }
        ShowModal(State.Running ? "cancel" : "exit");
    }

    public void DismissModal()
    {
        if (!HasModal) return;
        _modalKind = "";
        Refresh();
    }

    public void ConfirmModal()
    {
        if (_modalKind == "folder" && !Path.IsPathFullyQualified(FolderPicker.TargetPath))
        {
            ShowToast("请输入完整的本地安装路径");
            return;
        }
        var action = _modalKind;
        _modalKind = "";
        Refresh();
        if (action == "cancel")
        {
            if (State.Running && !State.Cancelling) _controller.Cancel();
            Refresh();
            ShowToast("已向安装控制器发送取消请求");
        }
        else if (action == "folder")
        {
            InstallDirectory = FolderPicker.TargetPath;
            ShowToast("已更新安装目录");
        }
        else if (action == "exit")
        {
            if (State.Running) { RequestClose(); return; }
            _controller.Close();
            RequestWindowClose();
        }
    }

    public void RunPrimaryAction()
    {
        if (!CanRunPrimaryAction) return;
        if (IsTerminalFailure)
        {
            _controller.Close();
            RequestWindowClose();
            return;
        }
        if (IsComplete && _preview)
        {
            _controller.Finish(false);
            SelectPreviewPage("welcome");
            ShowToast("预览模式：不会启动客户端");
            return;
        }
        if (IsComplete)
        {
            _controller.Finish(State.Succeeded && !State.RestartRequired && State.Options.LaunchAfter && State.Operation != InstallOperation.Uninstall);
            Refresh();
            if (HasError) return;
            RequestWindowClose();
            return;
        }
        if (IsUpgrade) _controller.SelectOperation(InstallOperation.Upgrade);
        else if (IsMaintenance) _controller.SelectOperation(State.Operation);
        _controller.Start();
        Refresh();
    }

    public void Refresh()
    {
        State = _controller.State;
        if (_modalKind == "cancel" && !State.Running) _modalKind = "";
        OnPropertyChanged(nameof(State));
        OnPropertyChanged(nameof(IsPreviewInstall));
        OnPropertyChanged(nameof(IsPreviewUpgrade));
        OnPropertyChanged(nameof(IsPreviewMaintenance));
        OnPropertyChanged(nameof(IsWelcome));
        OnPropertyChanged(nameof(IsConfigure));
        OnPropertyChanged(nameof(IsProgress));
        OnPropertyChanged(nameof(IsComplete));
        OnPropertyChanged(nameof(IsUpgrade));
        OnPropertyChanged(nameof(IsMaintenance));
        OnPropertyChanged(nameof(IsRunning));
        OnPropertyChanged(nameof(IsFailure));
        OnPropertyChanged(nameof(IsTerminalFailure));
        OnPropertyChanged(nameof(ShowInlineError));
        OnPropertyChanged(nameof(IsFirstStepActive));
        OnPropertyChanged(nameof(HasError));
        OnPropertyChanged(nameof(IsInstallResult));
        OnPropertyChanged(nameof(CanCancel));
        OnPropertyChanged(nameof(CanNavigateWelcome));
        OnPropertyChanged(nameof(CanNavigateConfigure));
        OnPropertyChanged(nameof(IsPrimaryVisible));
        OnPropertyChanged(nameof(IsDestructiveAction));
        OnPropertyChanged(nameof(CanUsePage));
        OnPropertyChanged(nameof(InstalledVersion));
        OnPropertyChanged(nameof(IsMachineScope));
        OnPropertyChanged(nameof(IsUserScope));
        OnPropertyChanged(nameof(IsRepairSelected));
        OnPropertyChanged(nameof(IsUninstallSelected));
        OnPropertyChanged(nameof(DesktopShortcut));
        OnPropertyChanged(nameof(AutoStart));
        OnPropertyChanged(nameof(LaunchAfter));
        OnPropertyChanged(nameof(KeepData));
        OnPropertyChanged(nameof(LicenseAccepted));
        OnPropertyChanged(nameof(InstallDirectory));
        OnPropertyChanged(nameof(RequiredSpaceLabel));
        OnPropertyChanged(nameof(AvailableSpaceLabel));
        OnPropertyChanged(nameof(InstalledSpaceLabel));
        OnPropertyChanged(nameof(ActiveCharacterName));
        OnPropertyChanged(nameof(OperationHeading));
        OnPropertyChanged(nameof(ProgressDescription));
        OnPropertyChanged(nameof(DoneTitle));
        OnPropertyChanged(nameof(DoneDescription));
        OnPropertyChanged(nameof(ResultSummary));
        OnPropertyChanged(nameof(ShortcutSummary));
        OnPropertyChanged(nameof(FirstStepLabel));
        OnPropertyChanged(nameof(FirstStepBadge));
        OnPropertyChanged(nameof(IsFirstStepDone));
        OnPropertyChanged(nameof(IsConfigureStepDone));
        OnPropertyChanged(nameof(IsProgressStepDone));
        OnPropertyChanged(nameof(ConfigureStepBadge));
        OnPropertyChanged(nameof(ProgressStepBadge));
        OnPropertyChanged(nameof(FirstStepAccent));
        OnPropertyChanged(nameof(ConfigureStepAccent));
        OnPropertyChanged(nameof(ProgressStepAccent));
        OnPropertyChanged(nameof(VersionFlowLabel));
        OnPropertyChanged(nameof(ProgressStepLabel));
        OnPropertyChanged(nameof(CompleteStepLabel));
        OnPropertyChanged(nameof(PrimaryButtonText));
        OnPropertyChanged(nameof(CancelButtonText));
        OnPropertyChanged(nameof(ModalTitle));
        OnPropertyChanged(nameof(ShowModalDescription));
        OnPropertyChanged(nameof(ModalDescription));
        OnPropertyChanged(nameof(ModalStayText));
        OnPropertyChanged(nameof(ModalConfirmText));
        OnPropertyChanged(nameof(HasModal));
        OnPropertyChanged(nameof(HasModalConfirm));
        OnPropertyChanged(nameof(IsLicenseModal));
        OnPropertyChanged(nameof(IsFolderModal));
        OnPropertyChanged(nameof(IsExitModal));
        PrimaryCommand.Refresh();
    }

    private void UpdateOptions(Func<InstallOptions, InstallOptions> update)
    {
        var options = update(State.Options);
        if (options == State.Options) return;
        _controller.SetOptions(options);
        Refresh();
    }

    private void ShowModal(string kind)
    {
        _modalKind = kind;
        Refresh();
    }

    private void RunPreviewMode(string scenario)
    {
        if (!_preview) return;
        SelectPreviewPage(scenario);
    }

    private void SelectPreviewMode(object? parameter)
    {
        var mode = parameter?.ToString();
        RunPreviewMode(mode switch { "upgrade" => "upgrade", "maintenance" => "maintenance", _ => "install" });
    }



    private void RequestWindowClose() => CloseRequested?.Invoke(this, EventArgs.Empty);

    private void OnPropertyChanged([CallerMemberName] string? propertyName = null) =>
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(propertyName));

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _toastTimer.Stop();
    }
}
