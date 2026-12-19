// SPDX-License-Identifier: AGPL-3.0-only
using System.IO;
using System.Runtime.InteropServices;
using Chenova.Installer.Core;
using Microsoft.Win32;

namespace Chenova.Installer;

/** 兼容尚未支持静默注销的旧版安装器。仅处理 Burn 检测到的同系列产品。 */
internal sealed class LegacyBundles
{
    private const string Uninstall = @"Software\Microsoft\Windows\CurrentVersion\Uninstall";
    private const string Dependencies = @"Software\Classes\Installer\Dependencies";
    private readonly HashSet<Guid> bundles = [];
    private readonly HashSet<(Guid Code, Version Version, bool Machine)> products = [];

    [DllImport("msi.dll", CharSet = CharSet.Unicode)]
    private static extern int MsiQueryProductState(string productCode);

    public void RecordBundle(string id) => bundles.Add(Guid.Parse(id));
    public bool Contains(string id) => Guid.TryParse(id, out var code) && bundles.Contains(code);
    public void RecordProduct(string id, string version, bool machine) =>
        products.Add((Guid.Parse(id), Version.Parse(version), machine));

    public void RemoveReplacedRegistrations()
    {
        if (bundles.Count == 0) return;
        foreach (var (code, version, machine) in products)
        {
            var product = code.ToString("B").ToUpperInvariant();
            if (MsiQueryProductState(product) is not (-1 or 2))
                throw new InvalidOperationException("旧版 MSI 仍在本机登记。");
            if (machine) continue;
            var cache = $"{product}v{version.ToString(3)}";
            RemoveProvider($"{product}_v{version.ToString(3)}");
            RemoveCache(cache, name => name == "Chenova-Oreach-perUser.msi" ||
                (name.StartsWith("application", StringComparison.OrdinalIgnoreCase) && name.EndsWith(".cab", StringComparison.OrdinalIgnoreCase)));
        }
        foreach (var code in bundles)
        {
            var id = code.ToString("B").ToUpperInvariant();
            var path = $@"{Uninstall}\{id}";
            using var key = Registry.CurrentUser.OpenSubKey(path);
            if (key is null) continue;
            if (key.GetValue("DisplayName") as string != InstallerPolicy.ProductName ||
                key.GetValue("BundleUpgradeCode") is not string[] upgrades ||
                !upgrades.Contains("{FCF97D64-EC0B-4468-9D7F-61D2A6037F36}", StringComparer.OrdinalIgnoreCase))
                throw new InvalidOperationException("无法确认旧版安装器的登记信息。");
            RemoveProvider(id);
            Registry.CurrentUser.DeleteSubKeyTree(path, false);
            RemoveCache(id, name => name == "state.rsm" ||
                (name.StartsWith("Chenova-Oreach-", StringComparison.OrdinalIgnoreCase) && name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)));
        }
    }

    private void RemoveProvider(string provider)
    {
        var path = $@"{Dependencies}\{provider}";
        using var key = Registry.CurrentUser.OpenSubKey(path);
        if (key is null) return;
        using var references = key.OpenSubKey("Dependents");
        if (key.GetValue("DisplayName") as string != InstallerPolicy.ProductName ||
            references?.GetSubKeyNames().Any(id => !Contains(id)) == true)
            throw new InvalidOperationException("旧版安装缓存仍被其他产品引用。");
        Registry.CurrentUser.DeleteSubKeyTree(path, false);
    }

    private static void RemoveCache(string name, Func<string, bool> belongsToProduct)
    {
        var root = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Package Cache");
        var folder = new DirectoryInfo(Path.Combine(root, name));
        if (!folder.Exists || folder.Attributes.HasFlag(FileAttributes.ReparsePoint)) return;
        foreach (var file in folder.EnumerateFiles())
            if (belongsToProduct(file.Name)) file.Delete();
        if (!folder.EnumerateFileSystemInfos().Any()) folder.Delete();
    }
}
