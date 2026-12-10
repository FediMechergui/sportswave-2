package com.sportswave.app

import java.net.URI

/** Navigation and subresources for one selected public watch page. */
class WatchSitePolicy private constructor(
    val entryUrl: String,
    private val kind: Kind,
    private val channelSuffix: String = ""
) {
    private enum class Kind { FREESHOT, VIPROW_LC, VIPROW_IM }
    private val entryPath = URI(entryUrl).rawPath
    private val freeWrapper = "/embed/beINSPORTS${if (channelSuffix == "NEWS") "NEWSAR" else "AR$channelSuffix"}.php"
    private val freePlayer = "/player/beINAR$channelSuffix"
    val documentOrigins: Set<String> = when (kind) {
        Kind.FREESHOT -> setOf("https://freeshot.live", "https://wideiptv.top")
        Kind.VIPROW_LC -> setOf("https://www.viprow.lc", "https://ninguno.cc")
        Kind.VIPROW_IM -> setOf("https://viprow.im") + WebProviders.viprowPlayerFamily.flatMap { rule -> rule.hosts.map { "https://$it" } }
    }

    companion object {
        private val freeId = Regex("freeshot-bein-([1-9]|news)")
        private val viprowScriptHosts = setOf("sts.ninguno.cc", "sts.lonpapil.eu", "sts.posamari.me")
        private val viprowServerPath = Regex("-[1-9][0-9]?")
        private val viprowFramePath = Regex("/vimpl/[A-Za-z0-9_-]+/?")
        private val encodedSeparator = Regex("%(?:2e|2f|5c)", RegexOption.IGNORE_CASE)
        private val mediaFile = Regex(".+\\.(?:m3u8|ts)$", RegexOption.IGNORE_CASE)

        // The Activity resolves this entry from the packaged channel registry by ID.
        fun forChannel(channel: BeinChannelPage): WatchSitePolicy? {
            val number = freeId.matchEntire(channel.id)?.groupValues?.get(1) ?: return null
            val url = WebProviders.uri(channel.url) ?: return null
            val slug = if (number == "1") "bein-sports-arabia" else "bein-sports-$number-arabia"
            if (channel.provider != "FreeShot" || url.host != "freeshot.live" || url.rawQuery != null ||
                url.rawFragment != null || !Regex("/live-tv/$slug/[0-9]+").matches(url.rawPath)) return null
            val suffix = when (number) { "1" -> ""; "news" -> "NEWS"; else -> number }
            return WatchSitePolicy(channel.url, Kind.FREESHOT, suffix)
        }

        fun forEvent(page: WatchPage, publishedUrl: String): WatchSitePolicy? {
            if (!WebProviders.validPage(page)) return null
            return when {
                page.provider == ViprowGuide.eventProvider && publishedUrl == page.url -> WatchSitePolicy(publishedUrl, Kind.VIPROW_LC)
                page.provider == "viprow" && WebProviders.viprowEvent(publishedUrl) &&
                    WebProviders.metadataUrl(page, publishedUrl) -> WatchSitePolicy(publishedUrl, Kind.VIPROW_IM)
                else -> null
            }
        }

        private fun checked(url: String): URI? = WebProviders.uri(url)?.takeIf {
            it.normalize().rawPath == it.rawPath && !encodedSeparator.containsMatchIn(it.rawPath)
        }
    }

    private fun freeChild(u: URI): Boolean = u.rawQuery == null && when (u.host) {
        "freeshot.live" -> u.rawPath == freeWrapper
        "wideiptv.top" -> u.rawPath == freePlayer
        else -> false
    }
    private fun viprowChild(u: URI): Boolean = u.host == "ninguno.cc" && viprowFramePath.matches(u.rawPath)

    fun allowsRequest(url: String, method: String, mainFrame: Boolean, headers: Map<String, String>): Boolean {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        val destination = header("Sec-Fetch-Dest")
        val document = mainFrame || destination in setOf("document", "frame", "iframe")
        if (kind == Kind.FREESHOT && method != "GET" && method != "HEAD") {
            if (document || method != "POST" || url != "https://wideiptv.top/api/refresh_token.php") return false
            // The original player owns renewal. Only its same-origin data request belongs here.
            val playerOrigin = "https://wideiptv.top"
            val origin = header("Origin")
            val referer = header("Referer")
            val site = header("Sec-Fetch-Site")
            if ((origin != null && origin != playerOrigin) || (site != null && site != "same-origin")) return false
            if (referer != null && referer != playerOrigin + freePlayer && referer != "$playerOrigin/") return false
            val sameOrigin = origin == playerOrigin || referer == playerOrigin + freePlayer || site == "same-origin"
            val dataRequest = if (destination != null) destination == "empty" else {
                // Older WebViews expose Accept even when Fetch Metadata is unavailable.
                val accept = header("Accept").orEmpty()
                !accept.contains("html", ignoreCase = true) && (accept == "*/*" || accept.contains("application/json", ignoreCase = true))
            }
            return sameOrigin && dataRequest
        }
        return if (document) allowsNavigation(url, mainFrame) else allowsResource(url)
    }

    fun allowsNavigation(url: String, mainFrame: Boolean): Boolean {
        val u = checked(url) ?: return false
        if (mainFrame) {
            if (url.substringBefore('#') == entryUrl) return true
            // The provider's own server buttons navigate to numbered variants of this exact fixture.
            return kind == Kind.VIPROW_LC && u.host == "www.viprow.lc" && u.rawQuery == null &&
                u.rawPath.startsWith(entryPath) && viprowServerPath.matches(u.rawPath.removePrefix(entryPath))
        }
        return when (kind) {
            Kind.FREESHOT -> freeChild(u)
            Kind.VIPROW_LC -> viprowChild(u)
            Kind.VIPROW_IM -> WebProviders.playerRule(url) in WebProviders.viprowPlayerFamily || WebProviders.turnstile(url, document = true)
        }
    }

    fun allowsResource(url: String): Boolean {
        val u = checked(url) ?: return false
        if (allowsNavigation(url, true) || allowsNavigation(url, false)) return true
        val path = u.rawPath
        return when (kind) {
            Kind.FREESHOT -> when (u.host) {
                "freeshot.live" -> path.startsWith("/site_assets/")
                "cdn.jsdelivr.net" -> path == "/npm/hls.js@latest"
                "cdn.tailwindcss.com" -> path == "/"
                "cdn.hdm1.net" -> path.startsWith("/beINAR$channelSuffix/") && mediaFile.matches(path)
                else -> false
            }
            Kind.VIPROW_LC -> when (u.host) {
                "static.viprow.lc" -> path.startsWith("/style/") || path.startsWith("/img/") || path.startsWith("/fav/")
                "cdn.viprow.lc" -> path == "/scripts/site.rest.min.js"
                "cdn.jsdelivr.net" -> path == "/npm/disable-devtool@0.3.9"
                else -> u.host in viprowScriptHosts && path == "/scripts/v2/embedv4.min.js"
            }
            Kind.VIPROW_IM -> (u.host == "viprow.im" && path.startsWith("/assets/")) || WebProviders.turnstile(url, document = false) ||
                WebProviders.viprowPlayerFamily.any { u.host in it.resources }
        }
    }
}
