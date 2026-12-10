package com.sportswave.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors

/** Public provider webpages remain in their own browser engine, separate from native HLS. */
class WebPlaybackActivity: Activity() {
    private lateinit var page: WatchPage
    private var channel: BeinChannelPage? = null
    private var sitePolicy: WatchSitePolicy? = null
    private val siteLayoutScript by lazy { assets.open("provider-player.js").bufferedReader().use { it.readText() } }
    private lateinit var root: FrameLayout
    private lateinit var layout: LinearLayout
    private lateinit var surface: FrameLayout
    private lateinit var status: TextView
    private lateinit var loading: ProgressBar
    private lateinit var providerPage: TextView
    private var browser: WebView?=null
    private var metadata: WebView?=null
    private var choices=emptyList<WebPlayerChoice>()
    private var selected=0
    private var generation=0
    private var stopped=false
    private var customView: View?=null
    private var customCallback: WebChromeClient.CustomViewCallback?=null
    private var previousOrientation=ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private val worker=Executors.newSingleThreadExecutor()
    private val blocked=java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val attemptedPlayers=mutableSetOf<String>()

    companion object {
        const val EVENT_OPTIONS_REQUEST = 4103

        fun open(activity: Activity,page: WatchPage,title: String, otherEventOptions: Boolean = false) {
            require(WebProviders.validPage(page))
            launch(activity, Intent(activity, WebPlaybackActivity::class.java)
                .putExtra("watchPage", WebProviders.pagesJson(listOf(page)).toString())
                .putExtra("title", title), otherEventOptions)
        }

        fun openChannel(activity: Activity, channel: BeinChannelPage, otherEventOptions: Boolean = false) {
            launch(activity, Intent(activity, WebPlaybackActivity::class.java)
                .putExtra("beinChannelId", channel.id).putExtra("title", channel.label), otherEventOptions)
        }

        private fun launch(activity: Activity, intent: Intent, otherEventOptions: Boolean) {
            intent.putExtra("otherEventOptions", otherEventOptions)
            if (otherEventOptions) activity.startActivityForResult(intent, EVENT_OPTIONS_REQUEST) else activity.startActivity(intent)
        }
    }
    private fun dp(value: Int)=(value*resources.displayMetrics.density).toInt()
    private fun label(value: String,size: Float=13f)=TextView(this).apply { text=value;textSize=size;setTextColor(Color.WHITE);setPadding(dp(12),dp(10),dp(12),dp(10)) }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val channelId = intent.getStringExtra("beinChannelId")
        page = if (channelId != null) {
            val selected = BeinChannelPages.load(this).pages.singleOrNull { it.id == channelId } ?: run { finish(); return }
            channel = selected
            WatchPage("freeshot", selected.url, label=selected.label)
        } else {
            runCatching { WebProviders.parsePages(JSONArray(intent.getStringExtra("watchPage"))).single() }.getOrElse { finish(); return }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor=Color.rgb(12,15,20);window.navigationBarColor=Color.BLACK
        root=FrameLayout(this).apply { setBackgroundColor(Color.BLACK);fitsSystemWindows=true }
        layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(12,15,20)) }
        val bar=LinearLayout(this)
        bar.addView(label("‹ Back").apply { setOnClickListener { finish() } })
        bar.addView(label(intent.getStringExtra("title").orEmpty(),15f).apply { maxLines=2 },LinearLayout.LayoutParams(0,-2,1f))
        layout.addView(bar)
        status=label("Finding published provider players…",12f).apply { setTextColor(Color.LTGRAY);accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE }
        layout.addView(status)
        providerPage = label("View VIPRow event").apply { visibility = View.GONE }
        layout.addView(providerPage)
        if (intent.getBooleanExtra("otherEventOptions", false)) {
            layout.addView(label("Other viewing options").apply {
                setOnClickListener { setResult(RESULT_OK, Intent().putExtra("previousChannelId", channel?.id)); finish() }
            })
        }
        surface=FrameLayout(this);layout.addView(surface,LinearLayout.LayoutParams(-1,0,1f))
        loading=ProgressBar(this);surface.addView(loading,FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER))
        val controls=LinearLayout(this)
        val singlePage = channel != null
        fun control(name: String, action: () -> Unit) {
            controls.addView(label(name).apply {
                setTextColor(Color.rgb(255,77,67)); isFocusable=true; setOnClickListener { action() }
            },LinearLayout.LayoutParams(0,dp(52),1f))
        }
        if (!singlePage) control("Servers") { showChoices() }
        control("Retry") { attemptedPlayers.clear(); if(choices.isEmpty()) discover() else play(selected) }
        if (!singlePage) control("Refresh servers") { discover() }
        layout.addView(controls);root.addView(layout,FrameLayout.LayoutParams(-1,-1));setContentView(root)
        discover()
    }
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun newBrowser(): WebView = WebView(this).apply {
        settings.javaScriptEnabled=true;settings.domStorageEnabled=true
        settings.allowFileAccess=false;settings.allowContentAccess=false
        settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.mediaPlaybackRequiresUserGesture=false;settings.javaScriptCanOpenWindowsAutomatically=false;settings.setSupportMultipleWindows(true)
        settings.cacheMode=android.webkit.WebSettings.LOAD_NO_CACHE
        settings.setGeolocationEnabled(false)
        setDownloadListener { _, _, _, _, _ -> }
        webChromeClient = RestrictedChromeClient()
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this,false)
        if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0) WebView.setWebContentsDebuggingEnabled(true)
    }
    private open class RestrictedChromeClient : WebChromeClient() {
        override fun onCreateWindow(v: WebView?, dialog: Boolean, gesture: Boolean, result: android.os.Message?) = false
        override fun onJsAlert(v: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
            result.cancel(); return true
        }
        override fun onJsConfirm(v: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
            result.cancel(); return true
        }
        override fun onJsPrompt(v: WebView?, url: String?, message: String?, value: String?, result: android.webkit.JsPromptResult): Boolean {
            result.cancel(); return true
        }
        override fun onPermissionRequest(request: android.webkit.PermissionRequest) { request.deny() }
    }

    private fun emptyResponse()=WebResourceResponse("text/plain","UTF-8",ByteArrayInputStream(ByteArray(0)))
    private fun disposeMetadata() { val old=metadata;metadata=null;old?.let { root.removeView(it);runCatching { it.stopLoading() };it.destroy() } }
    private fun disposePlayer() { hideFullscreen();val old=browser;browser=null;old?.let { surface.removeView(it);runCatching { it.stopLoading();it.loadUrl("about:blank") };it.destroy() } }
    private fun error(message: String) { loading.visibility=View.GONE;status.text=message }
    private fun discover() {
        generation++;val request=generation;selected=0;choices=emptyList();blocked.clear();attemptedPlayers.clear();disposeMetadata();disposePlayer()
        providerPage.visibility = View.GONE
        sitePolicy = channel?.let { WebProviders.sitePolicy(it) } ?: WebProviders.sitePolicy(page)
        if (channel != null || page.provider == ViprowGuide.eventProvider) {
            val site = sitePolicy
            if (site == null) { error("No supported player is available for this page."); return }
            val label = channel?.label ?: "VIPRow"
            found(listOf(WebPlayerChoice(site.entryUrl, page.provider, label)))
            if (page.provider == ViprowGuide.eventProvider) worker.execute {
                val servers = runCatching {
                    val html = ExtraScheduleFeeds.get(site.entryUrl, allowedUrl={ site.allowsNavigation(it,true) })
                    ViprowGuide.serverChoices(page, html)
                }.getOrDefault(emptyList())
                runOnUiThread {
                    if (!stopped && !isFinishing && !isDestroyed && sitePolicy === site && servers.isNotEmpty()) {
                        val published = servers.associateBy { it.url }
                        choices = (choices.map { published[it.url] ?: it } + servers).distinctBy { it.url }.take(30)
                    }
                }
            }
            return
        }
        loading.visibility=View.VISIBLE;status.text="Finding published players · ${page.label.ifBlank { page.provider }}…"
        if(page.provider=="direct" && WebProviders.playerRule(page.url)?.id!="daddy") { choices=listOf(WebPlayerChoice(page.url,WebProviders.playerRule(page.url)!!.id,page.label));play(0);return }
        if(page.provider in setOf("streamcenter","direct")) {
            worker.execute {
                val result=runCatching { if(page.provider=="direct") ExtraScheduleFeeds.channelPlayers(page.url).map { it.copy(label=page.label.ifBlank { it.label }) } else ExtraScheduleFeeds.streamCenterPlayers(page.eventId) }
                runOnUiThread { if(request!=generation || isFinishing || isDestroyed || stopped) return@runOnUiThread
                    result.onSuccess { found(it) }.onFailure { error("Provider discovery unavailable. Refresh servers to retry.") }
                }
            };return
        }
        val view=newBrowser();metadata=view
        root.addView(view,FrameLayout.LayoutParams(1,1))
        view.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        var eventLoaded=page.provider!="viprow";var documentGeneration=0
        view.webViewClient=object: WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView,r: WebResourceRequest)=!WebProviders.metadataUrl(page,r.url.toString())
            override fun shouldInterceptRequest(v: WebView,r: WebResourceRequest): WebResourceResponse? {
                val allowed=if(r.isForMainFrame) WebProviders.metadataUrl(page,r.url.toString()) else WebProviders.uri(r.url.toString())?.host in when(page.provider) { "viprow"->setOf("viprow.im");"livekora"->setOf("pl.koralive1.cc","pl.matchlivehd.com");else->setOf("yallashootkoora.online") }
                return if(allowed) null else emptyResponse()
            }
            override fun onPageStarted(v: WebView,url: String,icon: android.graphics.Bitmap?) { documentGeneration++ }
            override fun onPageFinished(v: WebView,url: String) {
                if(metadata!==v || request!=generation || !WebProviders.metadataUrl(page,url)) return
                val document=documentGeneration
                fun scan(attempt: Int) {
                    if(metadata!==v || request!=generation || document!=documentGeneration || isDestroyed) return
                    val script=if(!eventLoaded) """(function(){const id=${JSONObject.quote(page.eventId)};const a=[...document.querySelectorAll('a[href]')].find(a=>{try{return new URL(a.href).pathname.split('/').filter(Boolean).pop()===id}catch(e){return false}});return a?a.href:''})()"""
                    else """(function(){return JSON.stringify([...document.querySelectorAll('a[href],a[data-href],a[data-url],iframe[src],iframe[data-src]')].map(x=>{try{return {url:new URL(x.getAttribute('href')||x.dataset.href||x.dataset.url||x.getAttribute('src')||x.dataset.src||'',document.baseURI).href,label:(x.getAttribute('title')||x.getAttribute('aria-label')||x.innerText||'').replace(/open_in_new/g,'').trim().slice(0,100)}}catch(e){return null}}).filter(Boolean))})()"""
                    v.evaluateJavascript(script) { raw ->
                        if(metadata!==v || request!=generation || document!=documentGeneration) return@evaluateJavascript
                        val decoded=runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
                        if(!eventLoaded) {
                            if(WebProviders.viprowEvent(decoded) && WebProviders.metadataUrl(page,decoded)) {
                                sitePolicy = WebProviders.sitePolicy(page, decoded)
                                sitePolicy?.let { site ->
                                    providerPage.setOnClickListener {
                                        disposeMetadata()
                                        val link = WebPlayerChoice(site.entryUrl, page.provider, "VIPRow event")
                                        choices = (choices + link).distinctBy { it.url }
                                        play(choices.indexOfFirst { it.url == link.url })
                                    }
                                    providerPage.visibility = View.VISIBLE
                                }
                                eventLoaded=true;v.loadUrl(decoded);return@evaluateJavascript
                            }
                        } else {
                            val rows=runCatching { JSONArray(decoded) }.getOrNull()
                            val players=if(rows==null) emptyList() else (0 until minOf(rows.length(),5000)).mapNotNull { i ->
                                val o=rows.optJSONObject(i) ?: return@mapNotNull null;val link=o.optString("url");val rule=WebProviders.playerRule(link) ?: return@mapNotNull null
                                WebPlayerChoice(link,rule.id,o.optString("label").ifBlank { rule.id }.take(100))
                            }.distinctBy { it.url }.take(30)
                            if(players.isNotEmpty()) { disposeMetadata();found(players);return@evaluateJavascript }
                        }
                        if(attempt<8) v.postDelayed({ scan(attempt+1) },400) else { disposeMetadata();error(if(eventLoaded) "No compatible published players for this event. Try another listed provider." else "This event is no longer listed. Refresh the calendar.") }
                    }
                }
                scan(0)
            }
            override fun onReceivedError(v: WebView,r: WebResourceRequest,e: android.webkit.WebResourceError) { if(r.isForMainFrame && metadata===v) { disposeMetadata();error("Provider page could not load. Refresh servers to retry.") } }
            override fun onReceivedHttpError(v: WebView,r: WebResourceRequest,e: WebResourceResponse) { if(r.isForMainFrame && metadata===v) { disposeMetadata();error("Provider page returned HTTP ${e.statusCode}.") } }
            override fun onRenderProcessGone(v: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (metadata === v) { disposeMetadata(); error("Provider discovery stopped. Refresh servers to retry.") }
                return true
            }
        }
        view.loadUrl(page.url)
        view.postDelayed({ if(metadata===view && request==generation) { disposeMetadata();error("Provider discovery timed out. Refresh servers to retry.") } },25000)
    }
    private fun found(players: List<WebPlayerChoice>) {
        choices=players.distinctBy { it.url }.take(30)
        if(choices.isEmpty()) error("No reviewed player is available for this event.") else play(0)
    }
    private fun showChoices() {
        if(choices.isEmpty()) { error("No players loaded. Use Refresh servers.");return }
        AlertDialog.Builder(this).setTitle("Published servers · language may be unverified").setItems(choices.map { "${it.label} · ${it.provider}" }.toTypedArray()) { _,i -> attemptedPlayers.clear();play(i) }.setNegativeButton("Cancel",null).show()
    }
    private fun play(index: Int) {
        val attempt = ++generation
        selected=index;disposePlayer();blocked.clear()
        val choice=choices.getOrNull(index) ?: return
        val entry = choice.url
        val site = sitePolicy?.takeIf { it.allowsNavigation(entry, true) }
        check(site != null || WebProviders.playerRule(entry) != null)
        attemptedPlayers.add(entry)
        var failed=false
        var playedVideo=false
        loading.visibility=View.VISIBLE
        status.text="Loading ${choice.label}…"
        val view=newBrowser();browser=view;surface.addView(view,0,FrameLayout.LayoutParams(-1,-1))
        val frameNavigations = mutableSetOf<String>()
        fun selectedSiteFrame(url: String, destination: String?): Boolean =
            site != null && (destination in setOf("frame","iframe") || (destination.isNullOrEmpty() && url in frameNavigations)) &&
                site.allowsNavigation(url, false) && !WebProviders.turnstile(url, document=false)
        fun destination(request: WebResourceRequest): String? =
            request.requestHeaders.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest",true) }?.value
        fun recover(reason: String, endAttempt: Boolean = false) {
            if (browser !== view || stopped || failed) return
            failed = true
            loading.visibility = View.GONE
            if (endAttempt) disposePlayer()
            val next = if (endAttempt && site != null) null else WebPlayerHealth.next(choices, attemptedPlayers)
            if (next == null) {
                val action = when {
                    intent.getBooleanExtra("otherEventOptions", false) -> "Choose Other viewing options."
                    providerPage.visibility == View.VISIBLE && site == null -> "View the VIPRow event for more options."
                    page.provider == ViprowGuide.eventProvider -> "Use Servers or Retry."
                    else -> "Use Retry to check again."
                }
                error(if (site == null) "$reason. No untried published servers remain. $action" else "$reason. $action")
                return
            }
            status.text = "$reason. Trying another published server…"
            root.postDelayed({
                if (generation == attempt && !stopped && !isDestroyed && !isFinishing) play(next)
            }, 1200)
        }
        val earlyScripts=androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)
        val applySiteLayout = site != null || page.provider == "viprow" || choice.provider == "todaystreams"
        if (earlyScripts) {
            val origins = site?.documentOrigins ?: WebProviders.rules.flatMap { it.hosts }.map { "https://$it" }.toSet()
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(view, WebPlayerHealth.script, origins)
            if (applySiteLayout) androidx.webkit.WebViewCompat.addDocumentStartJavaScript(view, siteLayoutScript, origins)
        }
        if(choice.provider=="alba" && androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(view,"if(typeof window.chrome==='undefined')window.chrome={};",setOf("https://pl.matchlivehd.com"))
        }
        view.webViewClient=object: WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView,r: WebResourceRequest): Boolean {
                val url = r.url.toString()
                val allowed = site?.allowsNavigation(url, r.isForMainFrame) ?: WebProviders.allowsPlayerNavigation(entry, url, r.isForMainFrame)
                if (!allowed && site != null && r.isForMainFrame && (r.isRedirect || !r.hasGesture()) &&
                    r.url.host == android.net.Uri.parse(site.entryUrl).host) {
                    recover("The provider redirected away from the selected broadcast", endAttempt=true)
                }
                if (allowed && !r.isForMainFrame && frameNavigations.size < 64) frameNavigations.add(url)
                return !allowed
            }
            override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (browser !== v || site == null) return
                if (!site.allowsNavigation(url, true)) {
                    v.stopLoading()
                    recover("The provider redirected away from the selected broadcast", endAttempt=true)
                    return
                }
                // The website's own server buttons can change the current broadcast URI within this event.
                if (page.provider == ViprowGuide.eventProvider) {
                    val currentUrl = url.substringBefore('#')
                    var current = choices.indexOfFirst { it.url == currentUrl }
                    if (current < 0 && choices.size < 30) {
                        choices = choices + WebPlayerChoice(currentUrl, page.provider, "VIPRow server")
                        current = choices.lastIndex
                    }
                    if (current >= 0) selected = current
                    attemptedPlayers.add(currentUrl)
                }
                failed = false
                playedVideo = false
                loading.visibility = View.VISIBLE
            }
            override fun shouldInterceptRequest(v: WebView,r: WebResourceRequest): WebResourceResponse? {
                val url = r.url.toString()
                val allowed = if (site != null) {
                    val dest = destination(r)
                    if (r.isForMainFrame || dest in setOf("iframe","frame","document"))
                        site.allowsNavigation(url, r.isForMainFrame) else site.allowsResource(url)
                } else if(r.isForMainFrame) WebProviders.allowsPlayerNavigation(entry,url,true) else WebProviders.allowsPlayerResource(entry,url)
                if(!allowed && blocked.add(r.url.host.orEmpty()) && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0) android.util.Log.i("SportsWaveWeb","Blocked host=${r.url.host} main=${r.isForMainFrame}")
                return if(allowed) null else emptyResponse()
            }
            override fun onPageFinished(v: WebView,url: String) {
                if (browser !== v || failed) return
                loading.visibility = View.GONE
                if (!earlyScripts) {
                    v.evaluateJavascript(WebPlayerHealth.script,null)
                    if (applySiteLayout) v.evaluateJavascript(siteLayoutScript,null)
                }
                if (!playedVideo) status.text = "${choice.label} · Tap the player if playback hasn’t started."
            }
            override fun onReceivedError(v: WebView,r: WebResourceRequest,e: android.webkit.WebResourceError) {
                if (r.isForMainFrame) recover("Player page unavailable")
                else if (selectedSiteFrame(r.url.toString(), destination(r)) &&
                    e.errorCode in setOf(ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_TIMEOUT)) recover("The provider’s player could not connect")
            }
            override fun onReceivedHttpError(v: WebView,r: WebResourceRequest,e: WebResourceResponse) {
                if(browser !== v || failed) return
                if(r.isForMainFrame) recover("Player page returned HTTP ${e.statusCode}")
                else {
                    val url = r.url.toString()
                    val destination = destination(r)
                    val failedFrame = if (site != null) {
                        selectedSiteFrame(url, destination) && e.statusCode >= 400
                    } else WebProviders.failedPlayerFrame(entry, url, e.statusCode, e.mimeType, destination, url in frameNavigations)
                    if (failedFrame) {
                        recover("Embedded player returned HTTP ${e.statusCode}")
                    }
                }
            }
            override fun onRenderProcessGone(v: WebView,detail: android.webkit.RenderProcessGoneDetail): Boolean { if(browser===v) { disposePlayer();error("Web player stopped. Use Retry to reopen it.") };return true }
        }
        view.webChromeClient=object: RestrictedChromeClient() {
            override fun onConsoleMessage(message:android.webkit.ConsoleMessage):Boolean {
                if (browser !== view || stopped) return false
                val origin = message.sourceId().orEmpty()
                if (origin != WebPlayerHealth.SOURCE &&
                    !(site?.allowsResource(origin) ?: WebProviders.allowsPlayerResource(entry,origin))) return false
                if (WebPlayerHealth.isPlaying(message.message())) {
                    if (failed && site == null) return false
                    failed = false
                    playedVideo = true
                    loading.visibility = View.GONE
                    status.text = "${choice.label} · Video started"
                    return true
                }
                if (failed) return false
                val code=WebPlayerHealth.code(message.message()) ?: return false
                if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0) android.util.Log.i("SportsWaveWeb","Player error=$code")
                recover(WebPlayerHealth.message(code), endAttempt=code in setOf("protected","embed"))
                return true
            }
            override fun onShowCustomView(v: View,callback: CustomViewCallback) {
                if(customView!=null) { callback.onCustomViewHidden();return }
                previousOrientation=requestedOrientation;requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;customView=v;customCallback=callback;layout.visibility=View.GONE;root.addView(v,FrameLayout.LayoutParams(-1,-1))
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
            override fun onHideCustomView() { hideFullscreen() }
        }
        view.loadUrl(entry)
        view.postDelayed({
            if (browser === view && !failed && !playedVideo) {
                loading.visibility = View.GONE
                status.text = "${choice.label} · Tap Play or use Retry if the player is blank."
            }
        },25000)
    }
    private fun hideFullscreen() {
        customView?.let { root.removeView(it);requestedOrientation=previousOrientation };customView=null;val callback=customCallback;customCallback=null;callback?.onCustomViewHidden()
        if(::layout.isInitialized) layout.visibility=View.VISIBLE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility=0
    }
    @Deprecated("Back leaves fullscreen first")
    override fun onBackPressed() { if(customView!=null) hideFullscreen() else super.onBackPressed() }
    override fun onStop() { super.onStop();stopped=true;generation++;disposeMetadata();disposePlayer() }
    override fun onStart() { super.onStart();if(stopped) { stopped=false;discover() } }
    override fun onDestroy() { generation++;disposeMetadata();disposePlayer();worker.shutdownNow();super.onDestroy() }
}
