using System.Reflection;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.Web.WebView2.Core;

namespace SportsWave;

internal enum WatchProvider { FreeShot, BeinXtra, Viprow }

internal sealed record ProviderWatch(WatchProvider Provider, string Title, Uri Entry, string Channel = "")
{
    internal static ProviderWatch Bein(string key)
    {
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("SportsWave.ui.bein-web-channels.json")!;
        using var pages = JsonDocument.Parse(stream);
        foreach (var page in pages.RootElement.EnumerateArray()) {
            if (page.GetProperty("id").GetString() != key) continue;
            var url = new Uri(page.GetProperty("url").GetString()!);
            var match = Regex.Match(key, @"\Afreeshot-bein-([1-9]|news)\z");
            if (match.Success && IsHttps(url) && url.IdnHost == "freeshot.live" && url.AbsolutePath.StartsWith("/live-tv/", StringComparison.Ordinal))
                return new(WatchProvider.FreeShot, page.GetProperty("label").GetString()!, url, match.Groups[1].Value);
        }
        throw new ArgumentException("Unknown beIN watch page.");
    }

    internal static ProviderWatch Xtra() =>
        new(WatchProvider.BeinXtra, "beIN SPORTS XTRA (US)", new Uri("https://www.beinsportsxtra.com/beinsportsxtra"));

    internal static ProviderWatch Viprow(string path)
    {
        if (!Regex.IsMatch(path, @"\A/[a-z0-9-]{1,100}/[a-z0-9-]{1,300}-online-stream\z"))
            throw new ArgumentException("Invalid VIPRow event link.");
        return new(WatchProvider.Viprow, "VIPRow event", new Uri("https://www.viprow.lc" + path));
    }

    static bool IsHttps(Uri uri) => uri.IsAbsoluteUri && uri.Scheme == Uri.UriSchemeHttps
        && uri.UserInfo.Length == 0 && uri.Port == 443;

    static bool InDomain(string host, string domain) =>
        host == domain || host.EndsWith("." + domain, StringComparison.Ordinal);

    internal bool AllowsTop(string value)
    {
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || !IsHttps(uri)
            || uri.IdnHost != Entry.IdnHost || uri.Query != Entry.Query) return false;
        if (uri.AbsolutePath == Entry.AbsolutePath) return true;
        return Provider == WatchProvider.Viprow && uri.AbsolutePath.StartsWith(Entry.AbsolutePath, StringComparison.Ordinal)
               && Regex.IsMatch(uri.AbsolutePath[Entry.AbsolutePath.Length..], @"\A-[1-9][0-9]?\z");
    }

    string PlayerId => Channel switch { "1" => "beINAR", "news" => "beINARNEWS", _ => "beINAR" + Channel };
    string EmbedPath => Channel switch {
        "1" => "/embed/beINSPORTSAR.php", "news" => "/embed/beINSPORTSNEWSAR.php", _ => "/embed/beINSPORTSAR" + Channel + ".php"
    };

    internal bool AllowsFrame(string value)
    {
        if (value is "about:blank" or "about:srcdoc") return true;
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || !IsHttps(uri)) return false;
        var host = uri.IdnHost;
        var path = uri.AbsolutePath;
        return Provider switch {
            WatchProvider.FreeShot => (host == "freeshot.live" && path == EmbedPath)
                || (host == "wideiptv.top" && path == "/player/" + PlayerId),
            WatchProvider.BeinXtra => (host == "vimeo.com" && Regex.IsMatch(path, @"\A/event/[0-9]+/embed/?\z"))
                || (host == "player.vimeo.com" && Regex.IsMatch(path, @"\A/video/[0-9]+/?\z")),
            WatchProvider.Viprow => (host is "ninguno.cc" or "lonpapil.eu" or "posamari.me")
                && Regex.IsMatch(path, @"\A/vimpl/[a-zA-Z0-9_-]+/?\z"),
            _ => false
        };
    }

    internal bool AllowsRenewal(string url, string method, CoreWebView2WebResourceContext context,
        CoreWebView2WebResourceRequestSourceKinds sourceKind, string from, string referrer, string site)
    {
        const string origin = "https://wideiptv.top";
        if (Provider != WatchProvider.FreeShot || url != origin + "/api/refresh_token.php" || method != "POST"
            || sourceKind != CoreWebView2WebResourceRequestSourceKinds.Document
            || context is not (CoreWebView2WebResourceContext.Fetch or CoreWebView2WebResourceContext.XmlHttpRequest)) return false;
        if ((from.Length > 0 && from != origin) || (site.Length > 0 && site != "same-origin")) return false;
        if (referrer.Length > 0) {
            if (!Uri.TryCreate(referrer, UriKind.Absolute, out var uri) || !IsHttps(uri) || uri.IdnHost != "wideiptv.top") return false;
            if (uri.AbsolutePath != "/") return uri.AbsolutePath == "/player/" + PlayerId;
        }
        // Some referrer policies omit the path. This session admits exactly one wideiptv.top player frame.
        return from == origin || site == "same-origin";
    }

    internal bool AllowsResource(CoreWebView2WebResourceRequestedEventArgs request)
    {
        var value = request.Request.Uri;
        var context = request.ResourceContext;
        if (context == CoreWebView2WebResourceContext.Document)
            return AllowsTop(value) || AllowsFrame(value);
        if (value.StartsWith("data:", StringComparison.OrdinalIgnoreCase))
            return context is CoreWebView2WebResourceContext.Image or CoreWebView2WebResourceContext.Font;
        bool blob = value.StartsWith("blob:", StringComparison.OrdinalIgnoreCase);
        if (blob) value = value[5..];
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || !IsHttps(uri)) return false;
        var host = uri.IdnHost;
        var path = uri.AbsolutePath;
        if (path == "/api/refresh_token.php") {
            // Read browser origin metadata only. The provider creates and consumes its own session.
            var headers = request.Request.Headers;
            string Header(string name) => headers.Contains(name) ? headers.GetHeader(name) : "";
            return AllowsRenewal(request.Request.Uri, request.Request.Method, context, request.RequestedSourceKind,
                Header("Origin"), Header("Referer"), Header("Sec-Fetch-Site"));
        }
        if (Provider == WatchProvider.FreeShot && request.Request.Method is not ("GET" or "HEAD")) return false;
        return Provider switch {
            WatchProvider.FreeShot => (host == "freeshot.live" && (path.StartsWith("/site_assets/", StringComparison.Ordinal) || path == EmbedPath))
                || (blob && host == "wideiptv.top") || (host == "cdn.jsdelivr.net" && path.StartsWith("/npm/hls.js", StringComparison.Ordinal))
                || host == "cdn.tailwindcss.com" || (host == "cdn.hdm1.net" && path.StartsWith("/" + PlayerId + "/", StringComparison.Ordinal)),
            WatchProvider.BeinXtra => host == Entry.IdnHost || InDomain(host, "vimeo.com") || InDomain(host, "vimeocdn.com")
                || InDomain(host, "akamaized.net") || InDomain(host, "bein.com") || InDomain(host, "beinsports.com"),
            WatchProvider.Viprow => host == Entry.IdnHost || host is "cdn.viprow.lc" or "static.viprow.lc"
                || (host is "sts.lonpapil.eu" or "sts.ninguno.cc" or "sts.posamari.me" && path == "/scripts/v2/embedv4.min.js")
                || (host is "ninguno.cc" or "lonpapil.eu" or "posamari.me" && path.StartsWith("/vimpl/", StringComparison.Ordinal))
                || (host == "cdn.jsdelivr.net" && path.StartsWith("/npm/disable-devtool@", StringComparison.Ordinal)),
            _ => false
        };
    }
}
