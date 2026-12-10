using System.Reflection;
using System.Text.Json;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace SportsWave;

internal sealed class ProviderPlayer : UserControl
{
    readonly ProviderWatch watch;
    readonly WebView2 web = new() { Dock = DockStyle.Fill, DefaultBackgroundColor = Color.Black, AccessibleName = "Provider video" };
    readonly Label status = new() { Dock = DockStyle.Bottom, Height = 30, TextAlign = ContentAlignment.MiddleLeft, Padding = new Padding(12, 0, 0, 0) };
    readonly ComboBox options = new() { DropDownStyle = ComboBoxStyle.DropDownList, Width = 126, Visible = false, AccessibleName = "Provider player sources" };
    readonly Button fullButton;
    readonly Action close;
    readonly Action<bool> setWindowFullscreen;
    readonly System.Windows.Forms.Timer health = new() { Interval = 1800 };
    readonly HashSet<CoreWebView2Frame> frames = [];
    readonly HashSet<string> optionUris = new(StringComparer.Ordinal);
    bool fullscreen, sampling, documentFailed;
    DateTime lastProgress;
    double priorTime = -1;
    int generation;
    string selectedUri;

    internal ProviderPlayer(ProviderWatch watch, Action close, Action<bool> setWindowFullscreen)
    {
        this.watch = watch;
        this.close = close;
        this.setWindowFullscreen = setWindowFullscreen;
        selectedUri = watch.Entry.AbsoluteUri;
        Dock = DockStyle.Fill;
        BackColor = Color.FromArgb(12, 16, 20);
        ForeColor = Color.WhiteSmoke;
        AccessibleName = "SportsWave provider player";

        var bar = new TableLayoutPanel { Dock = DockStyle.Top, Height = 56, ColumnCount = 6, RowCount = 1, Padding = new Padding(8, 5, 8, 5) };
        bar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        bar.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        for (int i = 0; i < 4; i++) bar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        var title = new Label { Text = watch.Title, AutoEllipsis = true, Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft };
        fullButton = Command("Fullscreen", "Provider player fullscreen", ToggleFullscreen);
        bar.Controls.Add(Command("Back", "Provider player back", Back), 0, 0);
        bar.Controls.Add(title, 1, 0);
        options.Anchor = AnchorStyles.Left;
        options.SelectionChangeCommitted += (_, _) => {
            if (options.SelectedItem is Choice choice) Navigate(choice.Url);
        };
        bar.Controls.Add(options, 2, 0);
        bar.Controls.Add(Command("Retry", "Provider player retry", () => Navigate(selectedUri)), 3, 0);
        bar.Controls.Add(fullButton, 4, 0);
        bar.Controls.Add(Command("Close", "Close provider player", close), 5, 0);
        Controls.Add(web); Controls.Add(status); Controls.Add(bar);
        status.Text = "Opening player…";
        health.Tick += async (_, _) => await CheckVideo();
    }

    static Button Command(string label, string accessibleName, Action action)
    {
        var button = new Button { Text = label, AccessibleName = accessibleName, AutoSize = true, Dock = DockStyle.Fill,
            FlatStyle = FlatStyle.Flat, BackColor = Color.FromArgb(32, 40, 46), ForeColor = Color.White,
            Margin = new Padding(3), Padding = new Padding(6, 0, 6, 0) };
        button.FlatAppearance.BorderSize = 0;
        button.Click += (_, _) => action();
        return button;
    }

    internal async Task Start(CoreWebView2Environment environment)
    {
        var profile = environment.CreateCoreWebView2ControllerOptions();
        profile.ProfileName = "SportsWaveProvider";
        profile.IsInPrivateModeEnabled = true;
        await web.EnsureCoreWebView2Async(environment, profile);
        if (IsDisposed) return;
        var core = web.CoreWebView2;
        var settings = core.Settings;
        settings.IsWebMessageEnabled = false;
        settings.AreHostObjectsAllowed = false;
        settings.AreDevToolsEnabled = false;
        settings.AreDefaultContextMenusEnabled = false;
        settings.AreDefaultScriptDialogsEnabled = false;
        settings.AreBrowserAcceleratorKeysEnabled = false;
        settings.IsStatusBarEnabled = false;
        settings.IsGeneralAutofillEnabled = false;
        settings.IsPasswordAutosaveEnabled = false;

        core.NewWindowRequested += (_, e) => e.Handled = true;
        core.DownloadStarting += (_, e) => { e.Cancel = true; e.Handled = true; };
        core.PermissionRequested += (_, e) => { e.State = CoreWebView2PermissionState.Deny; e.Handled = true; };
        core.LaunchingExternalUriScheme += (_, e) => e.Cancel = true;
        core.NavigationStarting += (_, e) => {
            if (!watch.AllowsTop(e.Uri)) {
                e.Cancel = true;
                if (watch.Provider == WatchProvider.Viprow && Uri.TryCreate(e.Uri, UriKind.Absolute, out var dest)
                    && dest.IdnHost == watch.Entry.IdnHost && dest.AbsolutePath == "/") {
                    documentFailed = true;
                    status.Text = "VIPRow returned to its homepage. Choose another listed option or retry.";
                }
                return;
            }
            generation++;
            selectedUri = e.Uri;
            documentFailed = false;
            lastProgress = DateTime.UtcNow;
            priorTime = -1;
            status.Text = "Loading " + watch.Title + "…";
        };
        core.FrameNavigationStarting += (_, e) => e.Cancel = !watch.AllowsFrame(e.Uri);
        core.FrameCreated += (_, e) => ObserveFrame(e.Frame);
        core.AddWebResourceRequestedFilter("*", CoreWebView2WebResourceContext.All, CoreWebView2WebResourceRequestSourceKinds.All);
        core.WebResourceRequested += (_, e) => {
            if (!watch.AllowsResource(e.Request.Uri, e.ResourceContext))
                e.Response = environment.CreateWebResourceResponse(null, 403, "Blocked", "Content-Type: text/plain\r\nCache-Control: no-store");
        };
        core.DOMContentLoaded += async (_, _) => await ReadOptions();
        core.NavigationCompleted += (_, e) => {
            if (e.IsSuccess || e.WebErrorStatus == CoreWebView2WebErrorStatus.OperationCanceled) return;
            documentFailed = true;
            status.Text = "The provider could not load (" + e.WebErrorStatus + "). Choose another option or retry.";
        };
        core.ProcessFailed += (_, _) => { documentFailed = true; status.Text = "The player process stopped. Close and reopen the channel."; };
        core.ContainsFullScreenElementChanged += (_, _) => Fullscreen(core.ContainsFullScreenElement);
        using var script = Assembly.GetExecutingAssembly().GetManifestResourceStream("SportsWave.ProviderPlayer.js")!;
        using var reader = new StreamReader(script);
        await core.AddScriptToExecuteOnDocumentCreatedAsync(await reader.ReadToEndAsync());
        if (IsDisposed) return;
        health.Start();
        Navigate(watch.Entry.AbsoluteUri);
        web.Focus();
    }

    void ObserveFrame(CoreWebView2Frame frame)
    {
        frames.Add(frame);
        frame.Destroyed += (_, _) => frames.Remove(frame);
        frame.FrameCreated += (_, e) => ObserveFrame(e.Frame);
    }

    sealed record Choice(string Label, string Url) { public override string ToString() => Label; }

    async Task ReadOptions()
    {
        if (watch.Provider != WatchProvider.Viprow || IsDisposed) return;
        var epoch = generation;
        const string script = "Array.from(document.querySelectorAll('.stream-links-menu .stream-dropdown-item[data-uri]'), b => b.getAttribute('data-uri')).slice(0, 25)";
        try {
            var paths = JsonSerializer.Deserialize<string[]>(await web.CoreWebView2.ExecuteScriptAsync(script)) ?? [];
            if (IsDisposed || generation != epoch) return;
            foreach (var path in paths) {
                if (!Uri.TryCreate(watch.Entry, path, out var uri) || !watch.AllowsTop(uri.AbsoluteUri) || !optionUris.Add(uri.AbsoluteUri)) continue;
                options.Items.Add(new Choice("Option " + (options.Items.Count + 1), uri.AbsoluteUri));
            }
            options.Visible = options.Items.Count > 0;
            var selected = options.Items.OfType<Choice>().FirstOrDefault(item => item.Url == selectedUri);
            options.SelectedItem = selected;
        } catch (Exception ex) when (ex is InvalidOperationException or JsonException or System.Runtime.InteropServices.COMException) {
            // A player can replace a document before the option list is read.
        }
    }

    async Task CheckVideo()
    {
        if (sampling || IsDisposed || documentFailed) return;
        sampling = true;
        var epoch = generation;
        try {
            const string script = "Array.from(document.querySelectorAll('video'), v => [v.videoWidth, Number.isFinite(v.currentTime) ? v.currentTime : 0, v.paused ? 1 : 0, v.error ? 1 : 0])";
            var video = new List<double[]>();
            async Task Sample(Func<string, Task<string>> execute) {
                try {
                    var result = JsonSerializer.Deserialize<double[][]>(await execute(script));
                    if (result != null) video.AddRange(result.Where(v => v.Length == 4));
                } catch (Exception ex) when (ex is InvalidOperationException or JsonException or System.Runtime.InteropServices.COMException) { }
            }
            await Sample(web.CoreWebView2.ExecuteScriptAsync);
            foreach (var frame in frames.Take(16).ToArray()) {
                if (IsDisposed || generation != epoch) return;
                await Sample(frame.ExecuteScriptAsync);
            }
            if (IsDisposed || documentFailed || generation != epoch) return;
            var playing = video.FirstOrDefault(v => v[0] > 0 && v[2] == 0 && v[3] == 0);
            if (playing != null && playing[1] > 0 && playing[1] != priorTime) {
                priorTime = playing[1]; lastProgress = DateTime.UtcNow;
                status.Text = "Playing · " + watch.Title;
            } else if (video.Any(v => v[3] != 0)) {
                status.Text = "The provider reported a media error. Choose another option or retry.";
            } else if (video.Any(v => v[2] != 0)) {
                status.Text = "Press Play in the video controls to continue.";
            } else if ((DateTime.UtcNow - lastProgress).TotalSeconds >= 20) {
                status.Text = "The provider has not started video. Choose another listed option or retry.";
            }
        } finally { sampling = false; }
    }

    void Navigate(string uri)
    {
        if (web.CoreWebView2 == null || !watch.AllowsTop(uri)) return;
        web.CoreWebView2.Navigate(uri);
    }

    void Back()
    {
        if (web.CoreWebView2?.CanGoBack == true) web.CoreWebView2.GoBack();
        else close();
    }

    void ToggleFullscreen()
    {
        if (fullscreen && web.CoreWebView2?.ContainsFullScreenElement == true)
            _ = web.CoreWebView2.ExecuteScriptAsync("if (document.fullscreenElement) document.exitFullscreen()");
        Fullscreen(!fullscreen);
    }

    void Fullscreen(bool value)
    {
        if (fullscreen == value || IsDisposed) return;
        fullscreen = value;
        fullButton.Text = value ? "Exit fullscreen" : "Fullscreen";
        setWindowFullscreen(value);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) { health.Dispose(); frames.Clear(); }
        base.Dispose(disposing);
    }
}
