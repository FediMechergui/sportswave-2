# SportsWave for Windows

This portable Windows x64 app bundles .NET and uses the Microsoft Edge WebView2 Runtime. [Install WebView2](https://developer.microsoft.com/microsoft-edge/webview2/).

**The guide** combines ESPN scores, VIPRow schedules and imported matches for the selected local date. ESPN coverage includes football, NBA, WNBA, men’s and women’s college basketball, NFL, college football, NHL, MLB, ATP, WTA, F1, UFC, AFL and Six Nations rugby. Today’s scores refresh every 30 seconds while the guide is visible. Open events from the previous local day stay in the guide while their provider reports live play. Unavailable feeds are identified, and retained scores show their last update time.

VIPRow’s live index refreshes every minute. The app discovers same-site sports sections through that index and refreshes their dated listings every ten minutes. Selecting a VIPRow viewing option opens the event’s published player inside SportsWave. Close the player to return to the match guide. The provider controls playback and regional availability. Fixtures with compatible squad qualifiers, the same two participants and kickoff times within five minutes share a row when the match is unambiguous. A provider schedule alone does not establish a live score.

In **Channels**, select an Arabic beIN SPORTS channel to watch it in the app. The player blocks pop-up windows and filters advertising on provider pages. Advertising carried in the video itself may still appear.

**Continuous sports channels** include Bahrain Sports 1 and 2, Kuwait Sport and Sport 2, Jordan Sports, Oman Sport and Red Bull TV (Europe/MENA) in the desktop player. beIN SPORTS XTRA (US) also opens inside SportsWave. A separate HLS sample is available for player checks. An interrupted direct stream gets one reconnect attempt. When a match has multiple exact catalog broadcasts, the player can move to the next linked direct source. Retry playback restarts the sequence.

**Catalog import** accepts direct HTTPS HLS/progressive sources as an array or an object with `sources` and `events`, as in `examples/catalog.json`. Event links use `sourceId` or explicit `broadcasts` references. Import replaces the imported catalog. DRM, custom headers, DASH and Android resolver playback require the Android app. Saved event IDs and imported data live under `%LOCALAPPDATA%\SportsWave\Desktop`.

Build with .NET SDK 10 from the repository root.

```powershell
dotnet publish desktop/SportsWave.csproj -c Release -r win-x64 --self-contained true -o artifacts/windows
```

The executable embeds its WebView UI and hls.js 1.6.13 (Apache-2.0, see `HLS-LICENSE`). It uses WebView2 1.0.4314.35 and is currently unsigned.

Run `node desktop/tests/ui.cjs` with the development dependency in `desktop/package.json` installed. Set `CHROMIUM_PATH` to use a locally installed Chromium. The mocked WebView bridge exercises merged schedules, event link routing, data refresh races, saves, filtering, catalog import and player failover. On Windows, run `node desktop/tests/native.cjs artifacts/windows/SportsWave.exe` to launch that exact executable with a test-only loopback debugging port. The test checks native catalog loading on a fresh profile, schedule and channel navigation, decoded HLS frames, playback progress, fullscreen and close. The synthetic video in `desktop/tests/fixture.ts` is a 15-second, 160 × 90 H.264 color pattern generated with FFmpeg. Independent observations for today’s ESPN and VIPRow data and the bundled continuous channels appear in `artifacts/windows-native-test.json`. The Windows playback workflow uploads the executable, its SHA-256 in the report and a player screenshot.
