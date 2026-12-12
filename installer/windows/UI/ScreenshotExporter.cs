// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI;

using System;
using System.Collections.Generic;
using System.Threading;
using System.IO;
using System.Text.Json;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

public static class ScreenshotExporter
{
    private static readonly string[] Scenarios =
        ["welcome", "configure", "progress", "complete", "upgrade", "maintenance", "uninstall", "license", "cancel", "error"];

    public static int Export(string outputDirectory)
    {
        if (string.IsNullOrWhiteSpace(outputDirectory)) throw new ArgumentException("截图输出目录不能为空。", nameof(outputDirectory));
        if (Thread.CurrentThread.GetApartmentState() != ApartmentState.STA)
            throw new InvalidOperationException("截图导出需要由 STA 入口调用。");

        Directory.CreateDirectory(outputDirectory);
        var manifest = new List<object>();
        foreach (var scenario in Scenarios)
        {
            var controller = new PreviewInstallerController(scenario);
            var window = new InstallerWindow(controller, preview: true);
            try
            {
                window.PrepareExport(scenario);
                var content = (FrameworkElement)window.Content;
                var size = new Size(1080, 700);
                content.Width = size.Width;
                content.Height = size.Height;
                content.Measure(size);
                content.Arrange(new Rect(size));
                content.UpdateLayout();
                content.Dispatcher.Invoke(DispatcherPriority.ContextIdle, new Action(() => { }));
                content.UpdateLayout();

                var bitmap = new RenderTargetBitmap(1080, 700, 96, 96, PixelFormats.Pbgra32);
                bitmap.Render(content);
                var encoder = new PngBitmapEncoder();
                encoder.Frames.Add(BitmapFrame.Create(bitmap));
                var fileName = $"{scenario}.png";
                using (var output = File.Create(Path.Combine(outputDirectory, fileName))) encoder.Save(output);
                var state = controller.State;
                manifest.Add(new
                {
                    file = fileName,
                    width = bitmap.PixelWidth,
                    height = bitmap.PixelHeight,
                    scene = scenario,
                    status = "captured",
                    page = state.Page.ToString(),
                    mode = state.Mode.ToString(),
                    operation = state.Operation.ToString(),
                    state.Version,
                    state.PreviousVersion,
                    state.Progress,
                    state.Running,
                    state.Stage,
                    state.MsiResult,
                    state.Result,
                    state.Succeeded,
                    state.RestartRequired,
                    state.LicenseAccepted,
                    state.Error,
                    state.Options,
                    state.RequiredBytes,
                    state.AvailableBytes,
                    state.InstalledBytes,
                    modal = scenario is "license" or "cancel" ? scenario : ""
                });
            }
            finally
            {
                window.ReleaseResources();
            }
        }
        File.WriteAllText(Path.Combine(outputDirectory, "manifest.json"), JsonSerializer.Serialize(new
        {
            width = 1080,
            height = 700,
            dpi = 96,
            scenes = manifest
        }, new JsonSerializerOptions { WriteIndented = true }));
        return 0;
    }
}
