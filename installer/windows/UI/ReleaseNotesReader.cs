// SPDX-License-Identifier: AGPL-3.0-only
using System.Reflection;
using System.Text.Json;
using Chenova.Installer.Core;

namespace Chenova.Installer.UI;

internal static class ReleaseNotesReader
{
    public static ReleaseNotesDocument Read()
    {
        var assembly = Assembly.GetExecutingAssembly();
        var resourceName = assembly.GetManifestResourceNames()
            .Single(name => name.EndsWith("release-notes.json", StringComparison.Ordinal));
        using var resource = assembly.GetManifestResourceStream(resourceName)!;
        return JsonSerializer.Deserialize<ReleaseNotesDocument>(resource, new JsonSerializerOptions
        {
            PropertyNameCaseInsensitive = true
        }) ?? new ReleaseNotesDocument();
    }
}
