package com.sportswave.app

import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

data class WatchPage(val provider: String, val url: String, val eventId: String = "", val label: String = "")
data class WebPlayerChoice(val url: String, val provider: String, val label: String)
data class WebProviderRule(val id: String, val hosts: Set<String>, val prefixes: List<String>, val resources: Set<String>, val children: Set<String> = emptySet())

object WebProviders {
    private val common=setOf("cdn.jsdelivr.net","ssl.p.jwpcdn.com","cdn.jwplayer.com","entitlements.jwplayer.com","code.jquery.com","cdnjs.cloudflare.com")
    val rules=listOf(
        WebProviderRule("todaystreams",setOf("todaystreams.cc"),listOf("/play/"),common+"todaystreams.cc",setOf("daddy","dembed","wikisport","xstream","embedsports")),
        WebProviderRule("daddy",setOf("thedaddy.pk","thedaddy.li","dlive.sx"),listOf("/watch.php","/stream/"),common+setOf("thedaddy.pk","thedaddy.li","dlive.sx"),setOf("dembed","wikisport","xstream","embedsports")),
        WebProviderRule("dembed",setOf("dembed.st"),listOf("/premiumtv/"),common+setOf("dembed.st","edge.wedd48c.top","edge.cowedd4855ws.sbs","p16-common-sign.tiktokcdn-us.com","p19-common-sign.tiktokcdn-us.com")),
        WebProviderRule("snrt",setOf("snrt.player.easybroadcast.io"),listOf("/events/"),setOf("snrt.player.easybroadcast.io","token.easybroadcast.io","libs.easybroadcast.io","cdn.live.easybroadcast.io","cdn.jsdelivr.net","fonts.googleapis.com","fonts.gstatic.com","imasdk.googleapis.com")),
        WebProviderRule("alba",setOf("pl.matchlivehd.com"),listOf("/albaplayer/"),common+setOf("pl.matchlivehd.com","pull.gosh6.app","www.gstatic.com"),setOf("snrt")),
        WebProviderRule("streamcenter",setOf("streamec.st","embedcenter.st"),listOf("/"),common+setOf("streamec.st","embedcenter.st","edgestream3.pro")),
        WebProviderRule("wikisport",setOf("wikisport.info"),listOf("/"),common+"wikisport.info",setOf("xstream")),
        WebProviderRule("xstream",setOf("xstream.st"),listOf("/"),common+setOf("xstream.st","edge.wedd48c.top","p16-common-sign.tiktokcdn-us.com","p19-common-sign.tiktokcdn-us.com")),
        WebProviderRule("embedsports",setOf("embedsports.me"),listOf("/"),common+"embedsports.me"),
        WebProviderRule("yasirtv",setOf("yasirtv.com"),listOf("/playerv5.php"),setOf("yasirtv.com"))
    )
    fun uri(url: String): URI? = runCatching { URI(url).takeIf { it.scheme=="https" && !it.host.isNullOrBlank() && it.userInfo==null && url.length<=4096 && it.port in listOf(-1,443) } }.getOrNull()
    fun playerRule(url: String): WebProviderRule? {
        val u=uri(url) ?: return null
        return rules.firstOrNull { u.host.lowercase(Locale.ROOT) in it.hosts && it.prefixes.any { prefix -> if(prefix.endsWith(".php")) u.path==prefix else u.path.startsWith(prefix) } }
    }
    fun validPage(page: WatchPage): Boolean {
        val u=uri(page.url) ?: return false
        return when(page.provider) {
            "direct" -> playerRule(page.url)!=null
            ViprowGuide.eventProvider -> ViprowGuide.validEventUrl(page.url)
            "viprow" -> u.host=="viprow.im" && Regex("^/sports/[a-z-]+/$").matches(u.path) && page.eventId.matches(Regex("[0-9]{1,20}"))
            "livekora" -> u.host in setOf("pl.koralive1.cc","pl.matchlivehd.com") && Regex("^/[a-zA-Z0-9_-]+/$").matches(u.path)
            "yalla" -> u.host=="yallashootkoora.online" && u.path.startsWith("/ar/match/")
            "streamcenter" -> page.url=="https://streamcenter.st/" && page.eventId.matches(Regex("[a-zA-Z0-9_-]{1,200}"))
            else -> false
        }
    }
    fun viprowEvent(url: String): Boolean = uri(url)?.let { it.host=="viprow.im" && Regex("^/sports/[^/]+/[^/]+/[0-9]+/$").matches(it.rawPath) } ?: false
    fun sitePolicy(page: WatchPage, publishedUrl: String = page.url): WatchSitePolicy? = WatchSitePolicy.forEvent(page, publishedUrl)
    fun sitePolicy(channel: BeinChannelPage): WatchSitePolicy? = WatchSitePolicy.forChannel(channel)
    fun metadataUrl(page: WatchPage,url: String): Boolean {
        val u=uri(url) ?: return false
        return when(page.provider) {
            "viprow" -> u.host=="viprow.im" && (url==page.url || (viprowEvent(url) &&
                u.rawPath.startsWith(URI(page.url).rawPath) && u.rawPath.endsWith("/${page.eventId}/") &&
                u.rawQuery==null && u.rawFragment==null))
            "livekora" -> u.host in setOf("pl.koralive1.cc","pl.matchlivehd.com")
            "yalla" -> u.host=="yallashootkoora.online"
            else -> false
        }
    }
    private fun family(rule: WebProviderRule): List<WebProviderRule> {
        val found=linkedMapOf(rule.id to rule)
        repeat(4) { found.values.toList().forEach { r -> r.children.forEach { id -> rules.firstOrNull { it.id==id }?.let { found[id]=it } } } }
        return found.values.toList()
    }
    internal val viprowPlayerFamily: List<WebProviderRule> by lazy { family(rules.first { it.id == "todaystreams" }) }
    private val turnstileScript = Regex("/turnstile/v0/(?:[A-Za-z0-9_-]+/)*api\\.js")
    private val escapedSeparator = Regex("%(?:2e|2f|5c)", RegexOption.IGNORE_CASE)
    internal fun turnstile(url: String, document: Boolean): Boolean {
        val u = uri(url) ?: return false
        val path = u.rawPath
        if (u.host != "challenges.cloudflare.com" || path != u.normalize().rawPath || escapedSeparator.containsMatchIn(path)) return false
        if (path.startsWith("/cdn-cgi/challenge-platform/")) return !document || "/turnstile/" in path
        return !document && turnstileScript.matches(path)
    }
    fun allowsPlayerNavigation(entry: String,url: String,mainFrame: Boolean): Boolean {
        val selected=playerRule(entry) ?: return false
        if (!mainFrame && turnstile(url, document = true)) return family(selected).any { it.id == "dembed" }
        val target=playerRule(url) ?: return false
        return if(mainFrame) target.id==selected.id else target in family(selected)
    }
    fun failedPlayerFrame(entry: String, url: String, status: Int, mime: String?, destination: String?,
                          observedFrameNavigation: Boolean): Boolean {
        if (status !in setOf(401, 403, 404, 410) && status !in 500..599) return false
        val type = mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (type !in setOf("text/html", "application/xhtml+xml")) return false
        // Older WebViews may omit Fetch Metadata. Require a frame navigation observed by this player in that case.
        val frameRequest = when (destination?.lowercase(Locale.ROOT)) {
            "iframe", "frame" -> true
            null, "" -> observedFrameNavigation
            else -> false
        }
        if (!frameRequest || !allowsPlayerNavigation(entry, url, false)) return false
        // A host-wide resource rule alone cannot distinguish a player document from an advertising frame.
        val target = playerRule(url) ?: return false
        return target.prefixes.any { it != "/" } || (target.id == "streamcenter" && uri(url)?.path?.startsWith("/embed/") == true)
    }
    fun allowsPlayerResource(entry: String,url: String): Boolean {
        val u=uri(url) ?: return false
        val selected=playerRule(entry) ?: return false
        val permitted = family(selected)
        return permitted.any { u.host.lowercase(Locale.ROOT) in it.resources } ||
            (turnstile(url, document = false) && permitted.any { it.id == "dembed" })
    }
    fun pagesJson(pages: List<WatchPage>)=JSONArray(pages.map { JSONObject().put("provider",it.provider).put("url",it.url).put("eventId",it.eventId).put("label",it.label) })
    fun parsePages(rows: JSONArray?): List<WatchPage> {
        if(rows==null) return emptyList()
        require(rows.length()<=12) { "An event can have up to twelve web providers." }
        return (0 until rows.length()).map { val o=rows.getJSONObject(it); WatchPage(o.getString("provider"),o.getString("url"),o.optString("eventId"),o.optString("label")).also { p -> require(validPage(p)) { "Unsupported web provider page." } } }.distinct()
    }
    val channels=listOf(
        Source("snrt-arryadia-web","Arryadia · SNRT","Multi-sport","https://snrt.player.easybroadcast.io/events/73_arryadia_k2tgcj0",provider="SNRT",integration="web",catalogCategory="Broadcaster web players")
    )
    // Older imported or saved broadcasts can still refer to these IDs explicitly.
    val legacyChannels=listOf(
        Source("daddy-bein9-candidate","beIN SPORTS 9 · Web candidate","Multi-sport","https://thedaddy.li/watch.php?id=99",provider="DaddyLive candidate",integration="web",catalogCategory="Web candidates · Programme unverified"),
        Source("daddy-xtra-candidate","beIN XTRA · Web candidate","Multi-sport","https://thedaddy.li/watch.php?id=100",provider="DaddyLive candidate",integration="web",catalogCategory="Web candidates · Language and number unverified")
    )
}
