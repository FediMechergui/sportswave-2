package com.sportswave.app

import java.time.LocalDate
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtraScheduleFeedsTest {
    @Test fun yallaPreservesPublishedLogosAndNonBeinFixtureLink() {
        val html="""<a class="AY_Match" data-match-id="45" data-kickoff-utc="2026-10-29T18:00:00Z" href="https://yallashootkoora.online/ar/match/a-b-45/"><div class="TM1"><div class="TM_Name">A</div><img src="https://example.com/a.webp"></div><div class="TM2"><div class="TM_Name">B</div><img src="https://example.com/b.webp"></div><div class="MT_Info"><li>SSC</li><li>Commentary</li><li>Saudi league</li></div></a>"""
        val event=ExtraScheduleFeeds.parseYalla(html).single()
        assertEquals("https://example.com/a.webp",event.homeCrest)
        assertEquals("SSC",event.description);assertEquals("yalla",event.watchPages.single().provider)
        assertTrue(event.broadcasts.isEmpty()) // A page label alone must not assign a catalog channel.
    }
    @Test fun expandedSportsAreNotMisclassifiedAsFootballOrOther() {
        assertEquals("Baseball",ScheduleFeeds.sport("MLB World Series"))
        assertEquals("Ice hockey",ScheduleFeeds.sport("Ice hockey NHL"))
        assertEquals("Horse racing",ScheduleFeeds.sport("Longines Global Champions Tour"))
        assertEquals("Aussie rules",ScheduleFeeds.sport("Australian Football"))
        assertEquals("Snooker",ScheduleFeeds.sport("Snooker championship"))
    }
    @Test fun emptyViprowSectionsUseAnArrayForTheirLeagueMap() {
        assertTrue(ExtraScheduleFeeds.parseViprow("<script>window.ftbPageData={schedule:[],league:[]}</script>","boxing","Combat").isEmpty())
    }
    @Test fun inlineDataHandlesEscapedQuotesAndBracketCharactersWithoutRunningCode() {
        val value="""[{"id":1,"name":"A [cup] vs B \"City\""}]"""
        val script="window.ftbPageData={schedule: $value,league:{}};evil()"
        assertEquals(value,ExtraScheduleFeeds.inlineValue(script,"schedule"))
        assertNull(ExtraScheduleFeeds.inlineValue(script,"unknown"))
    }
    @Test fun viprowKeepsActualEventIdAndDoesNotInventAnEventUrl() {
        val html="""<script>window.ftbPageData={schedule:[{"id":123,"name":"A vs B","start":1793230200,"end":1793241000,"league_id":7}],league:{"7":{"name":"League"}}}</script>"""
        val e=ExtraScheduleFeeds.parseViprow(html,"football","Football").single()
        assertEquals("A",e.home);assertEquals("B",e.away)
        assertEquals(WatchPage("viprow","https://viprow.im/sports/football/","123","VIPRow"),e.watchPages.single())
        assertEquals("League",e.competition)
    }
    @Test fun excludesChannelPostsFromRaceFixtures() {
        val html="""<script>window.ftbPageData={schedule:[{"id":1,"name":"Sky Sports F1 UK","start":1793230200},{"id":2,"name":"Mexico Grand Prix Practice 1","start":1793230200}],league:{}}</script>"""
        assertEquals("viprow-2",ExtraScheduleFeeds.parseViprow(html,"motorsports","Motorsport").single().id)
    }
    @Test fun streamcenterSoccerAndAmericanFootballAreDistinct() {
        fun row(id: String,category: String)=JSONObject().put("id",id).put("title","A vs B").put("category",category).put("date",1793230200000L).put("sources",JSONArray().put(JSONObject().put("source","iframe").put("id",id)))
        val events=ExtraScheduleFeeds.parseStreamCenter(JSONArray().put(row("soccer-a","soccer")).put(row("nfl-a","football"))
            .put(row("ice","hockey")).put(row("unclassified","emerging-sport")))
        assertEquals(listOf("Football","American football","Ice hockey","Other"),events.map { it.sport })
        assertTrue(events.all { it.home == "A" && it.away == "B" })
        assertTrue(events.all { it.watchPages.single().provider=="streamcenter" })
    }
    @Test fun webPagesSurvivePersistenceAndExactContestMerging() {
        val page=WatchPage("viprow","https://viprow.im/sports/football/","123","VIPRow")
        val e=Catalog.events.first().copy(id="web",home="A",away="B",startUtc="2026-10-29T18:00:00Z",demo=false,watchPages=listOf(page))
        assertEquals(e.watchPages,ScheduleFeeds.eventFromJson(ScheduleFeeds.eventJson(e)).watchPages)
        val native=e.copy(id="guide",watchPages=emptyList(),broadcasts=listOf(Broadcast(provider="beIN",channelName="beIN SPORTS 1")))
        val merged=EventSchedule.merge(listOf(native,e)).single()
        assertEquals(1,merged.broadcasts.size);assertEquals(listOf(page),merged.watchPages)
        assertTrue(EventSchedule.enrich(native,listOf(e.copy(away="C"))).watchPages.isEmpty())
    }
    @Test fun raceMeetingSpansDaysWithoutBeingAWatchableSession() {
        val e=Catalog.events.first().copy(listingSource="Raceweek",startUtc="2026-10-29T00:00:00Z",endUtc="2026-11-02T00:00:00Z",watchPages=emptyList())
        assertTrue(ExtraScheduleFeeds.onDate(e,LocalDate.of(2026,10,31),ZoneOffset.UTC))
        assertFalse(ExtraScheduleFeeds.onDate(e,LocalDate.of(2026,11,2),ZoneOffset.UTC))
    }
    @Test fun selectedDayIncludesOngoingOvernightGamesOnlyWithEvidence() {
        val now = java.time.Instant.parse("2026-10-30T00:18:00Z")
        val day = LocalDate.of(2026, 10, 30)
        val prior = Catalog.events.first().copy(startUtc = "2026-10-29T23:30:00Z", demo = false)
        assertFalse(ExtraScheduleFeeds.onDate(prior, day, ZoneOffset.UTC, now))
        assertTrue(ExtraScheduleFeeds.onDate(prior.copy(status = "Live", statusUpdatedAt = now.toEpochMilli()), day, ZoneOffset.UTC, now))
        assertTrue(ExtraScheduleFeeds.onDate(prior.copy(endUtc = "2026-10-30T01:00:00Z"), day, ZoneOffset.UTC, now))
        assertFalse(ExtraScheduleFeeds.onDate(prior.copy(status = "Final", endUtc = "2026-10-30T01:00:00Z"), day, ZoneOffset.UTC, now))
    }

    @Test fun overnightScoreKeepsItsMatchedWatchPageInTodaysGuide() {
        val now = java.time.Instant.parse("2026-10-30T00:18:00Z")
        val day = LocalDate.of(2026, 10, 30)
        val foot = Catalog.events.first().copy(startUtc = "2026-10-29T23:30:00Z", demo = false)
        val score = foot.copy(listingSource = "ESPN Football", status = "Live", statusUpdatedAt = now.toEpochMilli())
        val guide = foot.copy(id = "page", listingSource = "VIPRow", watchPages = listOf(WatchPage("viprow","https://viprow.im/sports/football/", "42", "VIPRow")))
        val unrelated = guide.copy(id = "other", away = "Unrelated team")
        val rows = ScheduleFeeds.listingsForDate(listOf(score, guide, unrelated), day, ZoneOffset.UTC, now)
        assertEquals(listOf(score, guide), rows)
        assertEquals(guide.watchPages, EventSchedule.merge(rows).single().watchPages)
    }

    @Test fun failedProviderRetainsOnlyItsOwnListingsAndSuccessfulEmptyClearsItsRows() {
        val base = Catalog.events.first().copy(demo = false, startUtc = "2026-10-29T18:00:00Z")
        val score = base.copy(id = "score", listingSource = "ESPN NBA", status = "Live", score = "9 – 8")
        val page = base.copy(id = "page", listingSource = "VIPRow", watchPages = listOf(WatchPage("viprow","https://viprow.im/sports/basketball/","318","VIPRow")))
        val cached = listOf(score, page)
        assertEquals(listOf(page), ScheduleResult(emptyList(), listOf("VIPRow / basketball")).retainedListings(cached))
        assertEquals(listOf(score), ScheduleResult(emptyList(), listOf("ESPN NBA")).retainedListings(cached))
        assertTrue(ScheduleResult(emptyList(), emptyList()).retainedListings(cached).isEmpty())
    }

    @Test fun aSlowDirectoryAndFailedAdjacentBoardKeepTheFirstHealthyScoreboard() {
        val day = LocalDate.of(2026, 10, 30)
        val score = Catalog.events.first().copy(id = "today", listingSource = "ESPN Football", demo = false,
            startUtc = "2026-10-30T12:00:00Z")
        val pending = java.util.concurrent.CountDownLatch(1)
        val tasks = listOf<Pair<String, () -> List<Event>>>(
            "Slow directory" to { pending.await(); emptyList() },
            "ESPN Football" to { listOf(score) },
            "ESPN Football" to { error("adjacent scoreboard offline") }
        )
        val early = mutableListOf<List<Event>>()
        val data = ScheduleFeeds.collect(day, tasks, { early.add(it) }, 1_000)
        assertEquals(listOf(listOf(score)), early)
        assertEquals(listOf(score), data.listings)
        assertEquals(setOf("Slow directory", "ESPN Football (partial)"), data.errors.toSet())
        val cached = listOf(score, score.copy(id = "missing"))
        assertEquals(listOf(cached.last()), data.retainedListings(cached))
    }

    @Test fun individualBoutsHaveTheirOwnParticipantsAndPostponedStatus() {
        val input = JSONObject("""{"events":[{"id":"815","name":"UFC card","competitions":[{"id":"5","date":"2026-10-30T01:00Z","competitors":[{"athlete":{"displayName":"Fighter A"}},{"athlete":{"displayName":"Fighter B"}}],"status":{"type":{"name":"STATUS_POSTPONED","state":"pre","completed":false}}}]}]}""")
        val bout = EspnCalendar.parseSessions(input, "ESPN UFC").single()
        assertEquals("Fighter A", bout.home)
        assertEquals("Fighter B", bout.away)
        assertEquals("Postponed", bout.status)
        assertEquals(AiringPhase.ENDED, EventSchedule.phase(bout, java.time.Instant.parse("2026-10-29T18:00:00Z")))
    }

    @Test fun filgoalRejectsAnotherDateRatherThanAttachingItsMatches() {
        assertTrue(runCatching { ExtraScheduleFeeds.parseFilGoal("<div id='match-list-viewer' data-current-date='2026-10-27'></div>",LocalDate.of(2026,10,28)) }.isFailure)
    }
}
