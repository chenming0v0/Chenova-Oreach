// SPDX-License-Identifier: AGPL-3.0-only
using System.IO;
using System.Windows;
using Chenova.Installer.UI;
using WixToolset.BootstrapperApplicationApi;

namespace Chenova.Installer;

internal static class Program
{
    [STAThread]
    private static int Main(string[] args)
    {
        if (args.Length == 2 && args[0] == "--export-screenshots")
        {
            try
            {
                _ = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
                return ScreenshotExporter.Export(Path.GetFullPath(args[1]));
            }
            catch (Exception error)
            {
                Directory.CreateDirectory(args[1]);
                File.WriteAllText(Path.Combine(args[1], "export-error.txt"), error.ToString());
                return 1;
            }
        }
        var bootstrapper = new BurnApplication();
        ManagedBootstrapperApplication.Run(bootstrapper);
        return 0;
    }
}
