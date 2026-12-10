package com.sportswave.app

import org.jsoup.Jsoup
import java.net.URI
import java.time.OffsetDateTime

object ViprowGuide {
    const val liveUrl = "https://www.viprow.lc/sports-live-now"
    const val liveSource = "VIPRow live listings"
    const val upcomingUrl = "https://www.viprow.lc/sports-big-games"
    const val upcomingSource = "VIPRow featured events"
    const val eventProvider = "viprow-event"
    private val eventPath = Regex("/[a-z0-9-]+/[a-z0-9-]+-online-stream")
    private val teamSeparator = Regex("""\s+(?:vs?\.?|[-–])\s+""", RegexOption.IGNORE_CASE)

    fun sectionSource(event: Event): String? {
        if (event.listingSource != "VIPRow") return null
        val section = event.watchPages.firstOrNull { it.provider == "viprow" } ?: return null
        return "VIPRow / " + URI(section.url).path.trimEnd('/').substringAfterLast('/')
    }

    fun validEventUrl(url: String): Boolean {
        val uri = WebProviders.uri(url) ?: return false
        return uri.host == "www.viprow.lc" && uri.rawQuery == null && uri.rawFragment == null &&
            eventPath.matches(uri.rawPath)
    }

    fun serverChoices(page: WatchPage, html: String): List<WebPlayerChoice> {
        if (page.provider != eventProvider) return emptyList()
        val policy = WebProviders.sitePolicy(page) ?: return emptyList()
        return Jsoup.parse(html, page.url).select(".stream-links-menu [data-uri]").mapNotNull { button ->
            val url = button.absUrl("data-uri")
            if (url == page.url || !policy.allowsNavigation(url, true) || URI(url).rawFragment != null) return@mapNotNull null
            val label = button.text().ifBlank { "VIPRow server" }.take(80)
            WebPlayerChoice(url, eventProvider, label)
        }.distinctBy { it.url }.take(29)
    }

    fun parseDirectory(html: String, live: Boolean): List<Event> {
        val document = Jsoup.parse(html, if (live) liveUrl else upcomingUrl)
        val rows = document.select("summary.event-summary a[href]")
        val titleMarker = if (live) "live now" else "events that are coming up"
        check(rows.isNotEmpty() || document.title().contains(titleMarker, ignoreCase = true)) {
            "VIPRow directory unavailable"
        }
        val events = rows.mapNotNull { link ->
            val url = link.absUrl("href")
            if (!validEventUrl(url)) return@mapNotNull null
            val title = link.attr("title").trim()
            if (title.isBlank()) return@mapNotNull null
            val timestamp = link.selectFirst("time[content]")?.attr("content") ?: return@mapNotNull null
            val start = runCatching { OffsetDateTime.parse(timestamp).toInstant() }.getOrNull() ?: return@mapNotNull null
            val path = URI(url).path
            val league = path.split('/')[1].replace('-', ' ')
            val sport = when (league) {
                "australia nbl", "south korea kbl", "euroleague", "wnba" -> "Basketball"
                "pga tour", "lpga tour" -> "Golf"
                "epl", "saudi arabia pro league", "europa league", "australia a league" -> "Football"
                "europe ehf" -> "Handball"
                "international hockey" -> "Ice hockey"
                else -> ScheduleFeeds.sport(league + " " + link.select("i").attr("class"))
            }
            val participants = title.split(teamSeparator, limit = 2)
            Event(
                id = "viprow-lc-${start.epochSecond}-$path",
                sport = sport, competition = league, home = participants.first(), away = participants.getOrNull(1).orEmpty(),
                hour = 0, minute = 0, image = ScheduleFeeds.imageFor(sport), startUtc = start.toString(),
                demo = false, listingSource = if (live) liveSource else upcomingSource, status = "Schedule time only",
                watchPages = listOf(WatchPage(eventProvider, url, label = "VIPRow"))
            )
        }
        check(rows.isEmpty() || events.isNotEmpty()) { "VIPRow event markup unavailable" }
        return events.distinctBy { it.id }
    }
}
