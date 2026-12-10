package com.sportswave.app

import org.json.JSONObject
import java.time.LocalDate
import java.time.OffsetDateTime

/** ESPN's team scoreboards and nested tennis, race and fight competitions share the same calendar. */
object EspnCalendar {
    private val teamLeagues = listOf(
        "All football", "NBA", "NFL", "NHL", "MLB", "ATP tennis", "WTA tennis", "WNBA",
        "Six Nations", "AFL", "NCAA Men's Basketball", "NCAA Women's Basketball", "College football"
    )

    fun tasks(day: LocalDate): List<Pair<String, () -> List<Event>>> {
        val ttl = if (day in LocalDate.now().minusDays(1)..LocalDate.now().plusDays(1)) 25_000L else 300_000L
        val teams = teamLeagues.map { league ->
            val provider = if (league == "All football") "ESPN Football" else "ESPN $league"
            provider to {
                SportsFeeds.scoreboardDay(league, SportsFeeds.leagues.getValue(league), day).map { it.asEvent(provider) }
            }
        }
        val sessions = listOf("ESPN F1" to "racing/f1", "ESPN UFC" to "mma/ufc").map { (provider, route) ->
            provider to {
                ExtraScheduleFeeds.cached("$provider-$day", ttl) {
                    parseSessions(SportsFeeds.espnBoard(route, day), provider)
                }
            }
        }
        return teams + sessions
    }

    internal fun parseSessions(data: JSONObject, provider: String): List<Event> = buildList {
        val races = provider == "ESPN F1"
        val sport = if (races) "Motorsport" else "Combat"
        val events = data.getJSONArray("events")
        for (i in 0 until events.length()) {
            val meeting = events.optJSONObject(i) ?: continue
            val competitions = meeting.optJSONArray("competitions") ?: continue
            for (j in 0 until competitions.length()) {
                val session = competitions.optJSONObject(j) ?: continue
                val id = session.optString("id")
                val start = runCatching { OffsetDateTime.parse(session.getString("date")).toInstant() }.getOrNull() ?: continue
                if (id.isBlank()) continue
                val category = session.optJSONObject("type")?.optString("abbreviation").orEmpty()
                val competitors = session.optJSONArray("competitors")
                val home: String
                val away: String
                if (races) {
                    home = listOf(meeting.optString("name"), category).filter(String::isNotBlank).joinToString(" · ")
                    away = ""
                } else {
                    if (competitors?.length() != 2) continue
                    fun fighter(index: Int) = competitors.optJSONObject(index)?.optJSONObject("athlete")?.optString("displayName").orEmpty()
                    home = fighter(0)
                    away = fighter(1)
                    if (home.isBlank() || away.isBlank()) continue
                }
                val status = session.optJSONObject("status") ?: JSONObject()
                add(Event("${provider.replace(' ', '-')}-${meeting.optString("id")}-$id", sport, meeting.optString("name"),
                    home, away, 0, 0, ScheduleFeeds.imageFor(sport), startUtc = start.toString(), demo = false,
                    listingSource = provider, status = SportsFeeds.statusText(status), statusUpdatedAt = System.currentTimeMillis()))
            }
        }
    }
}
