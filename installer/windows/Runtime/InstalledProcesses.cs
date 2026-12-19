// SPDX-License-Identifier: AGPL-3.0-only
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using Chenova.Installer.Core;
using Microsoft.Win32.SafeHandles;

namespace Chenova.Installer;

internal static class InstalledProcesses
{
    private static readonly string[] Programs =
    [
        InstallerPolicy.ExecutableName,
        @"app\resources\media\sunshine\sunshine.exe",
        @"app\resources\media\sunshine\tools\audio-info.exe",
        @"app\resources\media\sunshine\tools\dxgi-info.exe",
        @"app\resources\media\sunshine\tools\sunshinesvc.exe",
        @"app\resources\media\virtual-display\oreach-vdd.exe",
    ];

    // 普通用户安装器需要读取已提权客户端的路径，查询路径只申请有限查询权限。
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern SafeProcessHandle OpenProcess(uint access, bool inherit, int id);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool QueryFullProcessImageName(SafeProcessHandle process, int flags, StringBuilder path, ref int size);

    private static IEnumerable<Process> Running(string folder)
    {
        foreach (var relative in Programs)
        {
            var expected = Path.GetFullPath(Path.Combine(folder, relative));
            foreach (var process in Process.GetProcessesByName(Path.GetFileNameWithoutExtension(relative)))
            {
                using (process)
                using (var handle = OpenProcess(0x1000, false, process.Id))
                {
                    if (handle.IsInvalid)
                    {
                        if (Marshal.GetLastWin32Error() == 87) continue;
                        throw new Win32Exception();
                    }
                    var size = 32768;
                    var path = new StringBuilder(size);
                    if (!QueryFullProcessImageName(handle, 0, path, ref size)) throw new Win32Exception();
                    if (string.Equals(path.ToString(), expected, StringComparison.OrdinalIgnoreCase)) yield return process;
                }
            }
        }
    }

    public static bool IsRunning(string folder) => Running(folder).Any();

    public static void Stop(InstallOptions options)
    {
        try
        {
            StopLocal(options.InstallDirectory);
        }
        catch (Exception error) when (error is UnauthorizedAccessException or Win32Exception { NativeErrorCode: 5 })
        {
            // 提权子进程自行读取安装登记，只接受安装范围。
            var start = new ProcessStartInfo(Environment.ProcessPath!) { UseShellExecute = true, Verb = "runas" };
            start.ArgumentList.Add("--stop-installed-client");
            start.ArgumentList.Add(options.Scope.ToString());
            using var helper = Process.Start(start) ?? throw new IOException("无法启动退出助手。");
            helper.WaitForExit();
            if (helper.ExitCode != 0) throw new IOException("无法关闭客户端，请从托盘退出后重试。");
        }
        if (IsRunning(options.InstallDirectory)) throw new IOException("客户端仍在运行，请退出后重试。");
    }

    public static int StopElevated(string scope)
    {
        if (!Enum.TryParse<InstallScope>(scope, out var target) || !Enum.IsDefined(target)) return 1;
        try
        {
            var product = WindowsInstallation.Read(target);
            if (product is null) return 1;
            StopLocal(product.Directory);
            return 0;
        }
        catch (Exception e) when (e is Win32Exception or IOException or UnauthorizedAccessException or InvalidOperationException)
        {
            return 1;
        }
    }

    private static void StopLocal(string folder)
    {
        foreach (var process in Running(folder))
        {
            try
            {
                if (EventWaitHandle.TryOpenExisting($@"Local\Chenova.Oreach.Exit.{process.Id}", out var signal))
                {
                    using (signal) signal.Set();
                    if (process.WaitForExit(15000)) continue;
                }
                else if (process.CloseMainWindow() && process.WaitForExit(2000)) continue;

                process.Kill();
                if (!process.WaitForExit(5000)) throw new IOException($"等待 {process.ProcessName} 退出超时。");
            }
            catch (InvalidOperationException) when (process.HasExited) { }
        }
    }
}
