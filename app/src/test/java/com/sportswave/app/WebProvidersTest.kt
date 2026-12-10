package com.sportswave.app

import org.junit.Assert.*
import org.junit.Test

class WebProvidersTest {
    private val entry="https://todaystreams.cc/play/game-123"
    @Test fun rejectsUntrustedSchemesHostsCredentialsAndPorts() {
        for(url in listOf("http://todaystreams.cc/play/a","https://todaystreams.cc.evil.com/play/a","https://user:pass@todaystreams.cc/play/a","file:///player","javascript:alert(1)","https://todaystreams.cc:8443/play/a")) assertNull(url,WebProviders.playerRule(url))
        assertNull(WebProviders.playerRule("https://yasirtv.com/playerv5.php.other"))
    }
    @Test fun separatesTopLevelNavigationFramesAndMediaResources() {
        assertTrue(WebProviders.allowsPlayerNavigation(entry,"https://thedaddy.pk/stream/stream-99.php",false))
        assertTrue(WebProviders.allowsPlayerNavigation(entry,"https://thedaddy.li/stream/stream-318.php",false))
        assertFalse(WebProviders.allowsPlayerNavigation(entry,"https://thedaddy.li/stream/stream-318.php",true))
        assertFalse(WebProviders.allowsPlayerNavigation(entry,"https://thedaddy.pk/stream/stream-99.php",true))
        assertTrue(WebProviders.allowsPlayerResource(entry,"https://edge.wedd48c.top/segment.ts"))
        assertFalse(WebProviders.allowsPlayerNavigation(entry,"https://edge.wedd48c.top/segment.ts",false))
        assertFalse(WebProviders.allowsPlayerResource(entry,"https://ad-network.example/track.js"))
        assertTrue(WebProviders.allowsPlayerResource("https://streamec.st/embed/example","https://edgestream3.pro/media.m3u8"))
        assertFalse(WebProviders.allowsPlayerNavigation("https://streamec.st/embed/example","https://edgestream3.pro/media.m3u8",true))
    }
    @Test fun eventDiscoveryCannotSwitchToAnotherFixture() {
        val page=WatchPage("viprow","https://viprow.im/sports/football/","123")
        assertTrue(WebProviders.validPage(page))
        assertTrue(WebProviders.metadataUrl(page,"https://viprow.im/sports/football/team-a-team-b/123/"))
        assertFalse(WebProviders.metadataUrl(page,"https://viprow.im/sports/football/other-match/124/"))
        assertFalse(WebProviders.metadataUrl(page,"https://evil.example/sports/football/a/123/"))
        assertFalse(WebProviders.validPage(page.copy(eventId="../123")))
    }
    @Test fun candidatesCannotAutomaticallyReplaceGuideBroadcasts() {
        val candidate=WebProviders.legacyChannels.single { it.id=="daddy-bein9-candidate" }
        assertTrue(Catalog.channels.none { it.id==candidate.id })
        val event=Catalog.events.first().copy(broadcasts=listOf(Broadcast(provider="beIN",channelName="beIN SPORTS 9")))
        assertTrue(BroadcastRouting.matches(event,listOf(candidate)).isEmpty())
        assertEquals(listOf(candidate),BroadcastRouting.matches(event.copy(sourceId=candidate.id),listOf(candidate)))
    }
    @Test fun permitsInteractiveVerificationOnlyForTheReviewedNestedPlayer() {
        val widget = "https://challenges.cloudflare.com/cdn-cgi/challenge-platform/h/g/turnstile/f/ov2/example"
        val script = "https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit"
        assertTrue(WebProviders.allowsPlayerNavigation(entry, widget, false))
        assertTrue(WebProviders.allowsPlayerResource(entry, script))
        assertTrue(WebProviders.allowsPlayerResource("https://dembed.st/premiumtv/example", widget))
        assertFalse(WebProviders.allowsPlayerNavigation(entry, widget, true))
        assertFalse(WebProviders.allowsPlayerNavigation(entry, script, false))
        assertNull(WebProviders.playerRule(widget))
        assertFalse(WebProviders.allowsPlayerResource("https://snrt.player.easybroadcast.io/events/test", widget))
        for (url in listOf("https://challenges.cloudflare.com/other", widget.replace(".com/", ".com.evil/"),
                widget + "/../../../../../../../oops", widget + "/%2e%2e/x")) {
            assertFalse(WebProviders.allowsPlayerResource(entry, url))
        }
    }
    @Test fun onlyTerminalResponsesFromReviewedPlayerDocumentsTriggerFailover() {
        val child = "https://thedaddy.li/stream/stream-318.php"
        for (code in listOf(401, 403, 404, 410, 502)) {
            assertTrue(WebProviders.failedPlayerFrame(entry, child, code, "text/html; charset=UTF-8", "iframe", false))
        }
        assertTrue(WebProviders.failedPlayerFrame(entry, child, 403, "text/html", null, true))
        assertFalse(WebProviders.failedPlayerFrame(entry, child, 403, "text/html", null, false))
        assertFalse(WebProviders.failedPlayerFrame(entry, child, 403, "text/html", "empty", true))
        assertFalse(WebProviders.failedPlayerFrame(entry, child, 403, "application/json", "iframe", true))
        assertFalse(WebProviders.failedPlayerFrame(entry, child, 429, "text/html", "iframe", true))
        for (url in listOf("https://thedaddy.li/ads/sponsor", "https://edge.wedd48c.top/segment.ts",
                "https://xstream.st/advertising", "https://unreviewed.example/player")) {
            assertFalse(url, WebProviders.failedPlayerFrame(entry, url, 403, "text/html", "iframe", true))
        }
    }
}
