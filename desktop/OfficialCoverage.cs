using System.Reflection;
using System.Text.Json;

namespace SportsWave;

internal static class OfficialCoverage
{
    // Only keys in the bundled publisher catalog can be opened by the WebView bridge.
    internal static string UrlFor(string key)
    {
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("SportsWave.ui.official-coverage.json")!;
        using var rules = JsonDocument.Parse(stream);
        foreach (var rule in rules.RootElement.EnumerateArray())
            foreach (var link in rule.GetProperty("links").EnumerateArray())
                if (link.GetProperty("id").GetString() == key)
                    return link.GetProperty("url").GetString()!;
        throw new ArgumentException("Unknown official coverage link.");
    }
}
