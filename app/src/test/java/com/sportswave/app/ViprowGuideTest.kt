package com.sportswave.app

import org.junit.Assert.*
import org.junit.Test

class ViprowGuideTest {
    private val gamePath = "/australia-nbl/illawarra-hawks-vs-tasmania-jackjumpers-online-stream"
    @Test fun playerChoicesUseOnlyPublishedServerButtonsForTheSelectedFixture() {
        val page = WatchPage(ViprowGuide.eventProvider, "https://www.viprow.lc$gamePath")
        val html = """
            <div class="stream-links-menu">
                <button data-uri="$gamePath-1">Server 1</button><button data-uri="$gamePath-1">Duplicate</button>
                <button data-uri="$gamePath-2">Server 2 HD</button>
                <button data-uri="https://other.example$gamePath-3">Sponsor</button>
                <button data-uri="/basketball/other-online-stream-4">Other game</button>
            </div><button data-uri="$gamePath-3">Outside the server menu</button>
        """.trimIndent()
        val servers = ViprowGuide.serverChoices(page, html)
        assertEquals(listOf("${page.url}-1","${page.url}-2"),servers.map { it.url })
        assertEquals(listOf("Server 1", "Server 2 HD"),servers.map { it.label })
    }
    private fun row(path: String, title: String, time: String) = """
        <summary class="event-summary"><a href="$path" title="$title">
        <i class="vip-row-icon australia"></i><time content="$time">08:30</time>$title</a></summary>
    """.trimIndent()

    @Test fun publishedPagesKeepTheirEventIdentityAndTimestamp() {
        val game = row(gamePath, "Illawarra Hawks v Tasmania JackJumpers", "2026-12-10T11:30+03:00")
        val document = game + game + row("https://other.example$gamePath", "Wrong site", "2026-12-10T08:30Z") +
            row(gamePath, "Missing time", "") + "<a href='$gamePath'>Navigation</a>"
        val event = ViprowGuide.parseDirectory(document, live = true).single()
        assertEquals("Illawarra Hawks", event.home)
        assertEquals("Tasmania JackJumpers", event.away)
        assertEquals("Basketball", event.sport)
        assertEquals("2026-12-10T08:30:00Z", event.startUtc)
        assertEquals(ViprowGuide.liveSource, event.listingSource)
        assertTrue(event.score.isBlank())
        val page = event.watchPages.single()
        assertEquals("https://www.viprow.lc$gamePath", page.url)
        assertEquals(page, WebProviders.parsePages(WebProviders.pagesJson(listOf(page))).single())
        val featured = ViprowGuide.parseDirectory(game, live = false).single()
        assertEquals(ViprowGuide.upcomingSource, featured.listingSource)
        assertEquals(listOf(page), EventSchedule.merge(listOf(featured, event)).single().watchPages)
    }

    @Test fun onlyExactMatchPagesCanOpenInTheBrowser() {
        for (url in listOf(
            "https://viprow.nu$gamePath", "https://www.viprow.lc.evil.example$gamePath",
            "https://www.viprow.lc:8443$gamePath", "https://name@www.viprow.lc$gamePath",
            "https://www.viprow.lc$gamePath?redirect=1", "https://www.viprow.lc/sports-live-now",
            "https://www.viprow.lc/redirect/%2Fevent-online-stream"
        )) {
            assertFalse(url, WebProviders.validPage(WatchPage(ViprowGuide.eventProvider, url)))
        }
        val section = WatchPage("viprow", "https://viprow.im/sports/football/", "123")
        assertFalse(WebProviders.metadataUrl(section, "https://viprow.im/sports/tennis/team-a-team-b/123/"))
        assertFalse(WebProviders.metadataUrl(section, "https://viprow.im/sports/football/team-a-team-b/123/?jump=1"))
    }

    @Test fun parserDistinguishesAnEmptyDirectoryFromAnUnrelatedPage() {
        assertTrue(ViprowGuide.parseDirectory("<title>All Events That Are Live Now</title>", live = true).isEmpty())
        assertTrue(runCatching { ViprowGuide.parseDirectory("<title>Unavailable</title>", live = true) }.isFailure)
        assertTrue(runCatching { ViprowGuide.parseDirectory(row(gamePath, "Teams", ""), live = true) }.isFailure)
    }

    @Test fun keepsFightOpponentsAndNamedTennisTournaments() {
        fun section(name: String) = """<script>window.ftbPageData={schedule:[{"id":1,"name":"$name","start":1796947200}],league:{}}</script>"""
        val fight = ExtraScheduleFeeds.parseViprow(section("Fighter A vs Fighter B"), "boxing", "Combat").single()
        assertEquals("Fighter B", fight.away)
        assertEquals("VIPRow / boxing", ViprowGuide.sectionSource(fight))
        val tournament = ExtraScheduleFeeds.parseViprow(section("2026 Next Gen ATP Finals"), "tennis", "Tennis").single()
        assertEquals("2026 Next Gen ATP Finals", tournament.home)
        assertTrue(tournament.away.isBlank())
    }
}
