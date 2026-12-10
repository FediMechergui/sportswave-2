package com.sportswave.app.tests

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import com.sportswave.app.BeinChannelPages
import com.sportswave.app.MainActivity
import com.sportswave.app.ScheduleFeeds
import com.sportswave.app.Store
import com.sportswave.app.WebPlaybackActivity
import org.json.JSONObject

/** Live device check. For VIPRow, supply a published, currently airing event in files/embedded-audit-event.json. */
object EmbeddedPlayerAudit {
    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun <T> Instrumentation.onUi(block: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun Activity.press(predicate: (View) -> Boolean) {
        var view = window.decorView.descendants().first(predicate)
        while (!view.isClickable) view = view.parent as? View ?: error("Control has no click action")
        check(view.performClick())
    }

    private fun adRequest(main: Boolean) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse("https://ads.invalid/advertisement")
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = true
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    fun run(test: Instrumentation, route: String) {
        val context = test.targetContext
        val store = Store(context)
        val event = if (route == "viprow") {
            val fixture = context.filesDir.resolve("embedded-audit-event.json")
            require(fixture.length() in 1..32_768)
            ScheduleFeeds.eventFromJson(JSONObject(fixture.readText())).also { row ->
                require(!row.demo && row.watchPages.any { it.provider in setOf("viprow", "viprow-event") })
            }
        } else null
        val page = if (event == null) BeinChannelPages.load(context).pages.single { it.id == route } else null
        val added = event != null && !store.isEventSaved(event)
        val activityMonitor = test.addMonitor(WebPlaybackActivity::class.java.name, null, false)
        val external = object : Instrumentation.ActivityMonitor() {
            var attempts = 0
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                attempts++
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        var main: Activity? = null
        var player: Activity? = null
        test.addMonitor(external)
        try {
            if (added) store.toggleEvent(requireNotNull(event))
            val home = test.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            main = home
            test.onUi {
                home.press { it.contentDescription == if (page != null) "Channels" else "Saved" }
                if (page != null) {
                    home.press { it is TextView && it.text.toString().lineSequence().first() == page.label }
                } else {
                    home.press { it is TextView && it.text.toString() == requireNotNull(event).home }
                }
            }
            val watch = test.waitForMonitorWithTimeout(activityMonitor, 100_000) as? WebPlaybackActivity
                ?: error("The selected listing did not open a SportsWave player (external attempts: ${external.attempts})")
            player = watch
            fun report(value: String) = test.sendStatus(0, Bundle().apply { putString("stream", "$value\n") })
            report("Opened SportsWave's player from ${if (event == null) "Channels" else "the saved provider event"}.")
            var restricted = false
            var state = ""
            val deadline = SystemClock.elapsedRealtime() + 180_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val texts = test.onUi {
                    val views = watch.window.decorView.descendants().toList()
                    val browser = views.filterIsInstance<WebView>().lastOrNull { it.width > 1 && it.height > 1 }
                    if (!restricted && browser != null) {
                        check(!requireNotNull(browser.webChromeClient).onCreateWindow(browser, false, true, Message.obtain()))
                        check(browser.webViewClient.shouldOverrideUrlLoading(browser, adRequest(true)))
                        check(browser.webViewClient.shouldInterceptRequest(browser, adRequest(false)) != null)
                        restricted = true
                    }
                    views.filterIsInstance<TextView>().map { it.text.toString() }
                }
                val status = texts.firstOrNull { it.contains("Video started") }
                if (restricted && status != null) {
                    check(external.attempts == 0)
                    test.finish(Activity.RESULT_OK, Bundle().apply {
                        putString("stream", "PASS: $status. Blocked ad request, unrelated navigation and popup. Player remained in SportsWave.\n")
                    })
                    return
                }
                val current = texts.joinToString(" | ").take(500)
                if (current != state) { state = current; report(state) }
                Thread.sleep(750)
            }
            error("No advancing video reported. Restricted WebView=$restricted, external attempts=${external.attempts}. $state")
        } finally {
            test.removeMonitor(external)
            test.removeMonitor(activityMonitor)
            test.onUi { player?.finish(); main?.finish() }
            if (added) store.toggleEvent(requireNotNull(event))
        }
    }
}
