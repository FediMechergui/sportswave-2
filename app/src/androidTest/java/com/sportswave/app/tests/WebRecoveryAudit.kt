package com.sportswave.app.tests

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.webkit.WebView
import android.widget.TextView
import com.sportswave.app.*
import org.json.JSONArray

/** A synthetic error checks recovery independently of volatile upstream availability. */
object WebRecoveryAudit {
    fun run(test:Instrumentation) {
        val rows=JSONArray(java.io.File(test.targetContext.filesDir,"jw-recovery-fixture.json").readText())
        require(rows.length()==2)
        val choices=(0 until rows.length()).map { i ->
            val url=rows.getJSONObject(i).getString("url")
            WebPlayerChoice(url,requireNotNull(WebProviders.playerRule(url)).id,"Recovery fixture $i")
        }
        val intent=Intent(test.targetContext,WebPlaybackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("watchPage",WebProviders.pagesJson(listOf(WatchPage("direct",choices[0].url,label="Recovery fixture"))).toString())
            .putExtra("otherEventOptions", true).putExtra("title","Synthetic provider recovery test")
        val activity=test.startActivitySync(intent)
        fun field(name:String)=activity.javaClass.getDeclaredField(name).apply { isAccessible=true }
        var sawReason=false;var selected=0
        try {
            test.runOnMainSync {
                field("choices").set(activity,choices)
                val view=field("browser").get(activity) as WebView
                view.stopLoading()
                view.loadDataWithBaseURL(choices[0].url,"<html><body><div class='jw-error-msg'>Error Code: 232403</div></body></html>","text/html","UTF-8",choices[0].url)
            }
            val started=android.os.SystemClock.elapsedRealtime()
            while(selected==0 && android.os.SystemClock.elapsedRealtime()-started<12_000) {
                Thread.sleep(200)
                test.runOnMainSync {
                    selected=field("selected").getInt(activity)
                    sawReason=sawReason || (field("status").get(activity) as TextView).text.contains("232403")
                }
            }
            check(sawReason && selected==1) { "JW recovery did not select the second server: reason=$sawReason selected=$selected" }
            val protectedMessage = "Playback error: There was a problem providing access to protected content."
            test.runOnMainSync {
                val view = field("browser").get(activity) as WebView
                view.stopLoading()
                view.loadDataWithBaseURL(choices[1].url, "<html><body><div id='msg' class='show'>$protectedMessage</div></body></html>",
                    "text/html", "UTF-8", choices[1].url)
            }
            var exhausted = false
            val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
            while (!exhausted && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(200)
                test.runOnMainSync {
                    val status = (field("status").get(activity) as TextView).text.toString()
                    exhausted = status.contains("protected broadcast") && status.contains("Other viewing options") &&
                        field("selected").getInt(activity) == 1
                }
            }
            check(exhausted) { "Protected-content error did not expose the event alternatives after exhausting published servers" }
            test.finish(Activity.RESULT_OK,Bundle().apply { putString("stream","PASS: JW error selected the second event server. Its protected-content error exhausted the list and offered other event viewing options. Synthetic Android WebView fixture.\n") })
        } finally { test.runOnMainSync { activity.finish() } }
    }
}
