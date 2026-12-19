// SPDX-License-Identifier: AGPL-3.0-only
using Chenova.Installer.Core;

var checks = 0;
void Equal<T>(T expected, T actual, string name)
{
    if (!Equals(expected, actual)) throw new InvalidOperationException($"{name}: expected {expected}, actual {actual}");
    checks++;
}

Equal("0.5.204", InstallerPolicy.ToWindowsInstallerVersion("0.5-beta.4"), "当前预发布版本映射");
Equal("1.8.2999", InstallerPolicy.ToWindowsInstallerVersion("1.8.2"), "正式版本映射");
Equal(true, InstallerPolicy.IsNewer("0.5-beta.5", "0.5-beta.4"), "预发布升级有序");
Equal(true, InstallerPolicy.IsNewer("0.5", "0.5-rc.199"), "正式版晚于预发布");
Equal(true, InstallerPolicy.IsNewer("0.5.1-alpha.0", "0.5.0"), "下一补丁版本有序");
Equal(InstallMode.Install, InstallPlan.DetectMode(false, "0.5.204", null), "新安装检测");
Equal(InstallMode.Maintenance, InstallPlan.DetectMode(true, "0.5.204", null), "同版本维护检测");
Equal(InstallMode.Upgrade, InstallPlan.DetectMode(false, "0.5.204", "0.5.203"), "旧 MSI 升级检测");
Equal(InstallMode.Maintenance, InstallPlan.DetectMode(true, "0.5.204", "0.5.204.0"), "Burn 四段版本等价");
Equal(InstallMode.Downgrade, InstallPlan.DetectMode(false, "0.5.204", "0.5.205"), "禁止降级检测");
Equal(InstallMode.Upgrade, InstallPlan.DetectMode(false, "0.5.206", "0.5.206"), "同版本不同 MSI 应覆盖更新");
Equal(1603, InstallPlan.CompletionCode(0, null, false), "未执行 MSI 的卸载不得报告成功");
Equal(1638, InstallPlan.CompletionCode(0, 1638, false), "保留目标 MSI 修复失败的返回码");
Equal(1602, InstallPlan.CompletionCode(unchecked((int)0x80070642), 0, false), "回滚成功不能掩盖取消");
Equal(3010, InstallPlan.CompletionCode(0, 0, true), "重启后完成");
Equal(0, InstallPlan.CompletionCode(0, 0, false), "实际执行成功");
Equal(InstallPlan.UserPackage, InstallPlan.PackageId(InstallScope.User), "用户 MSI 选择");
Equal(InstallPlan.MachinePackage, InstallPlan.PackageId(InstallScope.Machine), "机器 MSI 选择");
var options = new InstallOptions
{
    Scope = InstallScope.User,
    InstallDirectory = InstallerPolicy.DefaultDirectory(InstallScope.User),
    DesktopShortcut = false,
    AutoStart = false,
    KeepData = false,
};
var variables = InstallPlan.Variables(options, "current-user-data");
Equal("user", variables["InstallScope"], "Burn 范围映射");
Equal(options.InstallDirectory, variables["InstallFolder"], "安装路径不做转义替换");
Equal("0", variables["DesktopShortcut"], "桌面选项映射");
Equal("0", variables["AutoStart"], "启动项映射");
Equal("0", variables["KeepUserData"], "数据保留映射");
Equal("current-user-data", variables["UserDataFolder"], "原始用户数据目录映射");
Equal<string?>(null, InstallPlan.Validate(options, 100, 101), "有效路径及空间");
Equal(true, InstallPlan.Validate(options, 102, 101) is not null, "空间不足阻止执行");
Equal(true, InstallPlan.Validate(options with { InstallDirectory = "relative" }, 0, 1) is not null, "相对路径拒绝");
Equal(true, InstallPlan.Validate(options with { InstallDirectory = Path.GetPathRoot(options.InstallDirectory)! }, 0, 1) is not null, "磁盘根目录拒绝");
Equal(1602, InstallPlan.ExitCode(unchecked((int)0x80070642)), "MSI 取消返回码");
Equal(0, InstallPlan.ExitCode(0), "MSI 成功返回码");
Equal(false, new InstallerState { Result = 1602 }.Succeeded, "取消不能显示成功");
Equal(true, new InstallerState { Result = 3010 }.Succeeded, "需要重启视为安装成功");
Console.WriteLine($"PASS: {checks} headless installer checks");
