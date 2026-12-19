// SPDX-License-Identifier: AGPL-3.0-only
using System.IO;
using System.Windows;
using Chenova.Installer.UI;
using WixToolset.BootstrapperApplicationApi;

namespace Chenova.Installer;

internal static class Program
{
    // WiX 在入口线程以 MTA 初始化 COM，并为安装窗口创建独立的 STA 线程。
    [MTAThread]
    private static int Main(string[] args)
    {
        if (args.Length == 2 && args[0] == "--stop-installed-client")
            return InstalledProcesses.StopElevated(args[1]);
        if (args.Length == 2 && args[0] == "--export-screenshots")
            return ExportScreenshots(args[1]);

        var bootstrapper = new BurnApplication();
        ManagedBootstrapperApplication.Run(bootstrapper);
        return 0;
    }

    private static int ExportScreenshots(string outputDirectory)
    {
        var exitCode = 1;
        Exception? exportError = null;
        var thread = new Thread(() =>
        {
            try
            {
                _ = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
                exitCode = ScreenshotExporter.Export(Path.GetFullPath(outputDirectory));
            }
            catch (Exception error)
            {
                exportError = error;
            }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        thread.Join();

        if (exportError is not null)
        {
            Directory.CreateDirectory(outputDirectory);
            File.WriteAllText(Path.Combine(outputDirectory, "export-error.txt"), exportError.ToString());
        }
        return exitCode;
    }
}
