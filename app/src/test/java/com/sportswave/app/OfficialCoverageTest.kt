package com.sportswave.app

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class OfficialCoverageTest {
    private val asset = listOf("src/main/assets/official-coverage.json", "app/src/main/assets/official-coverage.json").map(::File).first { it.exists() }
    private val rules = JSONArray(asset.readText())
    private val now = Instant.parse("2026-12-10T10:30:00Z")
    private val golf = Catalog.events.first().copy(sport = "Golf", home = "The AfrAsia Bank Mauritius Open", away = "",
        startUtc = "2026-12-10T08:30:00Z", demo = false)

    @Test fun publishedRoundAndRegionalGuideMatchActualListingVariants() {
        for (event in listOf(golf, golf.copy(home = "DP World Tour Mauritius Open 🇲🇺"), golf.copy(home = "DP World Tour", away = "Mauritius Open"),
            golf.copy(home = "AfrAsia Bank Mauritius Open", away = "Round 1"))) {
            val links = OfficialCoverage.links(event, rules, now)
            assertEquals(listOf("mauritius-2026-us-r1", "mauritius-2026-tv-guide"), links.map { it.id })
            assertEquals("https://www.golfchannel.com/watch/live/afrasia-bank-mauritius-open-rd-1", links.first().url)
        }
    }

    @Test fun unrelatedRoundsYearsAndSportsNeverReceiveRoundOnePlayback() {
        for (event in listOf(golf.copy(home = "Mauritius Open Qualifying"), golf.copy(home = "Mauritius Open · Round 2"),
            golf.copy(sport = "Tennis"), golf.copy(startUtc = "2025-12-10T08:30:00Z"))) {
            assertTrue(OfficialCoverage.links(event, rules, now).isEmpty())
        }
        val guide = listOf("mauritius-2026-tv-guide")
        assertEquals(guide, OfficialCoverage.links(golf.copy(startUtc = "2026-12-11T08:30:00Z"), rules, now).map { it.id })
        assertEquals(guide, OfficialCoverage.links(golf, rules, Instant.parse("2026-12-10T13:30:00Z")).map { it.id })
        assertTrue(OfficialCoverage.links(golf, rules, Instant.parse("2026-12-14T12:00:00Z")).isEmpty())
    }

    @Test fun eachPublishedRoundOpensOnlyItsOwnGolfChannelPage() {
        for (round in 1..4) {
            val start = if (round == 4) "08:00" else "08:30"
            val event = golf.copy(startUtc = "2026-12-${9+round}T${start}:00Z")
            val links = OfficialCoverage.links(event, rules, Instant.parse(event.startUtc).plusSeconds(1))
            val slug = if (round == 4) "final-rd" else "rd-$round"
            assertEquals(listOf("mauritius-2026-us-r$round", "mauritius-2026-tv-guide"), links.map { it.id })
            assertTrue(links.first().url.endsWith("mauritius-open-$slug"))
        }
    }

    @Test fun publishedWindowsConsolidateMatchingListingsAndTheirWatchChoices() {
        val day = LocalDate.of(2026,12,10)
        val events = OfficialCoverage.guide(emptyList(), day, rules, ZoneOffset.UTC)
        val round = events.single()
        assertEquals("AfrAsia Bank Mauritius Open · Round 1", round.home)
        assertEquals("2026-12-10T13:30:00Z", round.endUtc)
        assertFalse(EventSchedule.confirmedLive(round, now))
        val directory = golf.copy(id = "directory", watchPages = listOf(WatchPage("viprow-event", "https://www.viprow.lc/pga-tour/the-afrasia-bank-mauritius-open-online-stream")))
        val section = golf.copy(id = "section", home = "DP World Tour Mauritius Open 🇲🇺", startUtc = "2026-12-10T07:30:00Z",
            watchPages = listOf(WatchPage("viprow", "https://viprow.im/sports/golf/", "89185")))
        val match = OfficialCoverage.guide(listOf(directory, section), day, rules, ZoneOffset.UTC).single()
        assertEquals(round.id, match.id)
        assertEquals(round.startUtc, match.startUtc)
        assertEquals(directory.watchPages + section.watchPages, match.watchPages)
        assertEquals(2, OfficialCoverage.guide(listOf(section.copy(startUtc = "2026-12-10T16:00:00Z")), day, rules, ZoneOffset.UTC).size)
        assertEquals(2, OfficialCoverage.links(round, rules, now).size)
    }
}
