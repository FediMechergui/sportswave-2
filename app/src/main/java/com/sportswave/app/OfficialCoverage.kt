package com.sportswave.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

data class OfficialCoverageLink(val id: String, val label: String, val url: String)

object OfficialCoverage {
    private var catalog: JSONArray? = null
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val roundSuffix = Regex(" (?:round|rd|r) ?([1-4])$")

    @Synchronized private fun catalog(context: Context): JSONArray = catalog ?: context.assets.open("official-coverage.json")
        .bufferedReader().use { JSONArray(it.readText()) }.also { catalog = it }

    fun links(context: Context, event: Event): List<OfficialCoverageLink> =
        if (event.sport != "Golf" || event.demo) emptyList() else links(event, catalog(context), Instant.now())

    internal fun links(event: Event, rules: JSONArray, now: Instant): List<OfficialCoverageLink> = buildList {
        for (i in 0 until rules.length()) {
            val rule = rules.getJSONObject(i)
            val round = matchingRound(event, rule) ?: continue
            val window = rule.getJSONArray("rounds").getJSONObject(round - 1)
            val active = now >= Instant.parse(window.getString("startUtc")) && now < Instant.parse(window.getString("endUtc"))
            val links = rule.getJSONArray("links")
            for (j in 0 until links.length()) {
                val link = links.getJSONObject(j)
                if (link.has("round") && (!active || link.getInt("round") != round)) continue
                if (link.has("expiresUtc") && now >= Instant.parse(link.getString("expiresUtc"))) continue
                add(OfficialCoverageLink(link.getString("id"), link.getString("label"), link.getString("url")))
            }
        }
    }

    fun roundId(context: Context, event: Event): String? {
        if (event.sport != "Golf" || event.demo) return null
        val rules = catalog(context)
        for (i in 0 until rules.length()) {
            val rule = rules.getJSONObject(i)
            val round = matchingRound(event, rule) ?: continue
            return "${rule.getString("id")}-r$round"
        }
        return null
    }

    fun guide(context: Context, existing: List<Event>, day: LocalDate): List<Event> =
        guide(existing, day, catalog(context), ZoneId.systemDefault())

    internal fun guide(existing: List<Event>, day: LocalDate, rules: JSONArray, zone: ZoneId): List<Event> {
        val events = existing.toMutableList()
        for (i in 0 until rules.length()) {
            val rule = rules.getJSONObject(i)
            val windows = rule.getJSONArray("rounds")
            for (j in 0 until windows.length()) {
                val window = windows.getJSONObject(j)
                val start = window.getString("startUtc")
                if (Instant.parse(start).atZone(zone).toLocalDate() != day) continue
                val round = j + 1
                val matches = events.filter { matchingRound(it, rule) == round }
                val channels = matches.flatMap { event ->
                    event.broadcasts + listOfNotNull(event.sourceId.takeIf(String::isNotBlank)?.let { Broadcast(sourceId = it) })
                }.distinct()
                events.removeAll(matches.toSet())
                val sport = rule.getString("sport")
                val observed = matches.maxByOrNull { it.statusUpdatedAt }?.takeIf { it.statusUpdatedAt > 0 }
                events += Event("${rule.getString("id")}-r$round", sport, rule.getString("competition"),
                    "${rule.getString("title")} · Round $round", "", 0, 0, ScheduleFeeds.imageFor(sport),
                    startUtc = start, endUtc = window.getString("endUtc"), demo = false, listingSource = "DP World Tour",
                    status = observed?.status ?: "Scheduled TV coverage", statusUpdatedAt = observed?.statusUpdatedAt ?: 0,
                    statusSource = observed?.statusSource.orEmpty(), score = observed?.score.orEmpty(),
                    description = "Published world-feed TV coverage window.", broadcasts = channels,
                    watchPages = matches.flatMap { it.watchPages }.distinctBy { Triple(it.provider, it.url, it.eventId) })
            }
        }
        return events.sortedBy { it.startUtc }
    }

    private fun matchingRound(event: Event, rule: JSONObject): Int? {
        if (event.demo || event.sport != rule.getString("sport")) return null
        fun clean(text: String) = text.lowercase(Locale.ROOT).replace(punctuation, " ").trim()
        val title = clean(event.home + " " + event.away)
        val suffix = roundSuffix.find(title)
        val base = title.removeSuffix(suffix?.value.orEmpty())
        val aliases = rule.getJSONArray("aliases")
        if ((0 until aliases.length()).none { clean(aliases.getString(it)) == base }) return null
        val zone = ZoneId.of(rule.getString("zone"))
        val start = runCatching { Instant.parse(event.startUtc) }.getOrNull() ?: return null
        val day = start.atZone(zone).toLocalDate()
        val windows = rule.getJSONArray("rounds")
        val index = (0 until windows.length()).firstOrNull {
            val window = windows.getJSONObject(it)
            val broadcast = Instant.parse(window.getString("startUtc"))
            // Providers may list an earlier tee time. A later replay is a separate listing.
            broadcast.atZone(zone).toLocalDate() == day && start >= broadcast.minusSeconds(2 * 3600L) &&
                start < Instant.parse(window.getString("endUtc"))
        } ?: return null
        val round = index + 1
        return round.takeIf { suffix == null || suffix.groupValues[1].toInt() == it }
    }
}
