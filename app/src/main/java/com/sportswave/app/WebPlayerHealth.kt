package com.sportswave.app

/** Observe terminal errors reported by the player. Only a bounded error code leaves the document. */
object WebPlayerHealth {
    const val SOURCE = "https://sportswave.invalid/jw-health.js"
    private val report = Regex("^SportsWaveJW:(library|protected|embed|stalled|media|[0-9]{6})$")

    fun code(message: String): String? = report.matchEntire(message)?.groupValues?.get(1)
    fun isPlaying(message: String): Boolean = message == "SportsWaveMedia:playing"

    fun message(code: String): String = when {
        code == "protected" -> "This provider could not play the protected broadcast"
        code == "embed" -> "This provider does not allow playback inside this player"
        code == "stalled" -> "The provider's video stopped advancing"
        code == "media" -> "The provider's video could not be played"
        code == "library" -> "The provider's JW Player library could not load"
        code in setOf("100011", "100012", "100013", "100014") -> "The provider's player licence is unavailable (JW $code)"
        code == "232403" -> "The provider denied access to this stream (JW $code)"
        else -> "The provider player failed (JW $code)"
    }

    fun next(choices: List<WebPlayerChoice>, attempted: Set<String>): Int? =
        choices.indices.firstOrNull { choices[it].url !in attempted }

    val script = """
        (function () {
          if (window.__sportswaveJWHealth) return;
          window.__sportswaveJWHealth = true;
          var reported = false, jwAttached = false, playing = false;
          var samples = new WeakMap();
          var reportCode = console.info.bind(console);
          var protectedError = /problem providing access to protected content|(?:DRM|licen[cs]e request) (?:error|failed|denied)/i;

          function emit(code) {
            if (reported || !/^(library|protected|embed|stalled|media|[0-9]{6})$/.test(String(code))) return;
            reported = true;
            reportCode('SportsWaveJW:' + code);
          }
          function jwError(error) {
            if (!error) return;
            if (protectedError.test(error.message || '')) emit('protected');
            else emit(error.code);
          }
          window.addEventListener('error', function (event) {
            var node = event.target;
            if (node && node.tagName === 'VIDEO' && node.error && node.error.code > 1) {
              var terminal = node.error;
              setTimeout(function () {
                if (node.isConnected && node.error === terminal && node.videoWidth === 0)
                  emit(protectedError.test(terminal.message || '') ? 'protected' : 'media');
              }, 2000);
            }
            if (node && node.tagName === 'SCRIPT') {
              try {
                var url = new URL(node.src);
                if (['ssl.p.jwpcdn.com', 'cdn.jwplayer.com'].includes(url.hostname) &&
                    /jwplayer|\/libraries\//i.test(url.pathname)) emit('library');
              } catch (ignore) {}
            }
          }, true);
          function scan() {
            if (reported) return;
            for (var video of document.querySelectorAll('video')) {
              if (video.paused || video.ended || video.seeking || !video.videoWidth) {
                samples.delete(video);
                continue;
              }
              var frames = typeof video.getVideoPlaybackQuality === 'function' ?
                video.getVideoPlaybackQuality().totalVideoFrames : video.webkitDecodedFrameCount;
              if (typeof frames !== 'number') continue;
              var prior = samples.get(video);
              var now = performance.now();
              var advancing = prior && frames > prior.frames && video.currentTime > prior.time;
              if (advancing && !playing) {
                playing = true;
                reportCode('SportsWaveMedia:playing');
              }
              var moved = prior && (prior.moved || advancing);
              var last = !prior || advancing ? now : prior.last;
              if (moved && video.readyState < 3 && now - last > 30000) emit('stalled');
              samples.set(video, {frames:frames, time:video.currentTime, last:last, moved:moved});
            }
            if (!jwAttached && typeof window.jwplayer === 'function') {
              try {
                var player = window.jwplayer();
                if (player && typeof player.on === 'function') {
                  player.on('setupError', jwError);
                  player.on('error', jwError);
                  jwAttached = true;
                }
              } catch (ignore) {}
            }
            var nodes = document.querySelectorAll('.jw-error-msg,.jw-error-text,.vjs-error-display,[role="alert"],#msg.show');
            for (var node of nodes) {
              if (!node.getClientRects().length || getComputedStyle(node).visibility === 'hidden') continue;
              var message = node.innerText || '';
              if (protectedError.test(message)) { emit('protected'); return; }
              var code = message.match(/Error\s*Code\s*:\s*([0-9]{6})/i);
              if (code) { emit(code[1]); return; }
            }
            if (document.body) {
              var text = document.body.innerText || '';
              if (/this stream cannot be played inside a sandboxed iframe on this site/i.test(text)) emit('embed');
              if (/jw\s*player failed to load/i.test(text)) emit('library');
            }
          }
          var tries = 0;
          function poll() {
            scan();
            if (!reported) setTimeout(poll, ++tries < 180 ? 500 : 5000);
          }
          poll();
        })();
        //# sourceURL=https://sportswave.invalid/jw-health.js
    """.trimIndent()
}
