package com.sportswave.app

import org.junit.Assert.*
import org.junit.Test

class WatchSitePolicyTest {
    private val channel = BeinChannelPage("freeshot-bein-1", "beIN SPORTS 1 Arabia", "https://freeshot.live/live-tv/bein-sports-arabia/197", "FreeShot")
    private val eventUrl = "https://www.viprow.lc/world-championship/snooker-shoot-out-online-stream"

    @Test fun packagedChannelPolicyPinsTheSelectedStationAndItsPlayer() {
        val p = WebProviders.sitePolicy(channel)!!
        assertTrue(p.allowsNavigation(channel.url, true))
        assertTrue(p.allowsNavigation("https://freeshot.live/embed/beINSPORTSAR.php", false))
        assertTrue(p.allowsResource("https://cdn.hdm1.net/beINAR/live/segment.ts?v=2"))
        assertTrue(p.allowsResource("https://cdn.hdm1.net/beINAR/playlist.m3u8"))
        assertTrue(p.allowsNavigation("https://wideiptv.top/player/beINAR", false))
        assertTrue(p.allowsResource("https://cdn.jsdelivr.net/npm/hls.js@latest"))
        assertFalse(p.allowsNavigation("https://wideiptv.top/player/beINAR", true))
        assertFalse(p.allowsNavigation("https://freeshot.live/embed/beINSPORTSAR2.php", false))
        assertFalse(p.allowsResource("https://cdn.hdm1.net/beINAR2/live/segment.ts"))
        assertFalse(p.allowsResource("https://cdn.hdm1.net/beINAR/%2e%2e/beINAR2/live.ts"))
        assertFalse(p.allowsResource("https://cdn.hdm1.net/beINAR/pop.js"))
        assertFalse(p.allowsResource("https://cdn.jsdelivr.net/npm/other-player"))
        assertFalse(p.allowsResource("https://freeshot.live/ads/popup"))
        assertFalse(p.allowsResource("https://tracker.example/metric"))
        assertFalse(p.allowsNavigation(channel.url+"?redirect=1", true))
        assertNull(WebProviders.sitePolicy(channel.copy(url = channel.url.replace("live/", "live.evil/"))))
        assertNull(WebProviders.sitePolicy(channel.copy(id="freeshot-bein-3")))
        assertFalse(WebProviders.validPage(WatchPage("freeshot", channel.url)))
    }

    @Test fun arabicNewsHasDistinctObservedWrapperAndMediaRoute() {
        val news = channel.copy(id="freeshot-bein-news", url="https://freeshot.live/live-tv/bein-sports-news-arabia/352")
        val p = WebProviders.sitePolicy(news)!!
        assertTrue(p.allowsNavigation("https://freeshot.live/embed/beINSPORTSNEWSAR.php", false))
        assertTrue(p.allowsNavigation("https://wideiptv.top/player/beINARNEWS", false))
        assertTrue(p.allowsResource("https://cdn.hdm1.net/beINARNEWS/news.m3u8"))
        assertFalse(p.allowsResource("https://cdn.hdm1.net/beINAR/segment.ts"))
    }

    @Test fun originalPlayerCanRenewItsOwnStreamWithoutOpeningTheApiAsAPage() {
        val p = WebProviders.sitePolicy(channel)!!
        val api = "https://wideiptv.top/api/refresh_token.php"
        val headers = mapOf("origin" to "https://wideiptv.top", "Referer" to "https://wideiptv.top/player/beINAR",
            "Sec-Fetch-Dest" to "empty", "Sec-Fetch-Site" to "same-origin")
        assertTrue(p.allowsRequest(api, "POST", false, headers))
        assertTrue(p.allowsRequest(api, "POST", false, mapOf("Referer" to "https://wideiptv.top/player/beINAR", "Accept" to "*/*")))
        assertFalse(p.allowsRequest(api, "POST", false, mapOf("Referer" to "https://wideiptv.top/player/beINAR", "Accept" to "text/html,*/*")))
        assertFalse(p.allowsRequest(api, "POST", false, mapOf("Accept" to "*/*")))
        assertFalse(p.allowsRequest(api, "POST", true, headers))
        assertFalse(p.allowsRequest(api, "POST", false, headers + ("Sec-Fetch-Dest" to "iframe")))
        assertFalse(p.allowsRequest(api, "POST", false, headers + ("Referer" to "https://wideiptv.top/player/beINAR2")))
        assertFalse(p.allowsRequest(api, "POST", false, headers + ("origin" to "https://other.example")))
        assertFalse(p.allowsRequest(api, "GET", false, headers))
        assertFalse(p.allowsRequest(api, "PUT", false, headers))
        assertFalse(p.allowsRequest("$api?other=1", "POST", false, headers))
        assertFalse(p.allowsRequest(api.replace("https:", "http:"), "POST", false, headers))
        assertFalse(p.allowsRequest(api.replace("refresh_token", "other"), "POST", false, headers))
        assertFalse(p.allowsRequest(channel.url, "POST", true, headers))
        assertFalse(p.allowsNavigation(api, false))
        assertFalse(WebProviders.validPage(WatchPage("direct", api)))
        val viprow = WebProviders.sitePolicy(WatchPage(ViprowGuide.eventProvider, eventUrl))!!
        assertFalse(viprow.allowsRequest(api, "POST", false, headers))
    }

    @Test fun viprowKeepsManualServerNavigationInsideTheSelectedFixture() {
        val p=WebProviders.sitePolicy(WatchPage(ViprowGuide.eventProvider,eventUrl))!!
        assertTrue(p.allowsNavigation(eventUrl, true))
        assertTrue(p.allowsNavigation("$eventUrl-2", true))
        assertTrue(p.allowsNavigation("https://ninguno.cc/vimpl/snooker", false))
        assertTrue(p.allowsResource("https://sts.lonpapil.eu/scripts/v2/embedv4.min.js"))
        assertFalse(p.allowsNavigation("https://www.viprow.lc/",true))
        assertFalse(p.allowsNavigation(eventUrl.replace("shoot-out", "championship"),true))
        assertFalse(p.allowsNavigation("https://ninguno.cc/vimpl/snooker", true))
        assertFalse(p.allowsNavigation("https://ninguno.cc/ads/pop", false))
        assertFalse(p.allowsResource("https://sts.lonpapil.eu/ads/script.js"))
        assertFalse(p.allowsResource("https://gripping-table.com/ad"))
    }

    @Test fun viprowSectionRequiresItsOwnPublishedEventBeforeOpening() {
        val section = WatchPage("viprow", "https://viprow.im/sports/football/", "123")
        val event = "https://viprow.im/sports/football/match-abc/123/"
        assertNull(WebProviders.sitePolicy(section))
        assertNull(WebProviders.sitePolicy(section,event.replace("123", "124")))
        val p = WebProviders.sitePolicy(section,event)!!
        assertTrue(p.allowsNavigation(event,true))
        assertTrue(p.allowsResource("https://viprow.im/assets/js/App.min.js?v=1"))
        assertTrue(p.allowsNavigation("https://todaystreams.cc/play/game-123",false))
        assertFalse(p.allowsNavigation("https://todaystreams.cc/play/game-123",true))
        assertFalse(p.allowsResource("https://viprow.im/count.js"))
    }
}
