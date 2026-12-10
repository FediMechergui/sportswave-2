package com.sportswave.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

data class FootballMatch(val id: String, val home: String, val away: String, val homeCrest: String, val awayCrest: String, val start: String, val score: String, val status: String, val sport: String = "Football", val competition: String = "Bundesliga", val scoreDetail: String = "", val updatedAt: Long = System.currentTimeMillis()) {
    fun asEvent(provider: String = "Public scores") = Event(
        if (provider == "Public scores") "openliga-$id" else "$provider-$id", sport, competition, home, away, 0, 0, ScheduleFeeds.imageFor(sport),
        startUtc = start, demo = false, homeCrest = homeCrest, awayCrest = awayCrest, score = score,
        status = status, listingSource = provider, description = scoreDetail, statusUpdatedAt = updatedAt
    )
}
data class RacePosition(val position: Int, val driver: String, val team: String, val gap: String, val laps: Int)
data class RaceResult(val title: String, val date: String, val rows: List<RacePosition>)

object SportsFeeds {
    val leagues = linkedMapOf(
        "Champions League" to "soccer/uefa.champions", "All football" to "soccer/all",
        "Premier League" to "soccer/eng.1", "LaLiga" to "soccer/esp.1", "Ligue 1" to "soccer/fra.1",
        "Serie A" to "soccer/ita.1", "Bundesliga" to "openliga",
        "NBA" to "basketball/nba", "WNBA" to "basketball/wnba",
        "NCAA Men's Basketball" to "basketball/mens-college-basketball",
        "NCAA Women's Basketball" to "basketball/womens-college-basketball",
        "NFL" to "football/nfl", "College football" to "football/college-football",
        "NHL" to "hockey/nhl", "MLB" to "baseball/mlb", "Six Nations" to "rugby/180659",
        "AFL" to "australian-football/afl", "ATP tennis" to "tennis/atp", "WTA tennis" to "tennis/wta"
    )
    private val east = java.time.ZoneId.of("America/New_York")

    // ESPN labels scoreboards by US Eastern date. Include yesterday when a game can carry into today.
    internal fun boardDates(date: java.time.LocalDate, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<java.time.LocalDate> {
        val today = java.time.LocalDate.now(zone)
        val start = date.atStartOfDay(zone).withZoneSameInstant(east).toLocalDate()
        val last = date.plusDays(1).atStartOfDay(zone).minusNanos(1).withZoneSameInstant(east).toLocalDate()
        return listOfNotNull(date, start, last, start.minusDays(1).takeIf { date == today }).distinct()
    }
    private fun read(url: String): String {
        val c = URL(url).openConnection() as HttpsURLConnection
        c.connectTimeout = 12000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/json")
        try {
            check(c.responseCode in 200..299) { "Data provider unavailable (${c.responseCode})." }
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while(true) { val count = input.read(buffer); if(count<0) break; out.write(buffer,0,count); check(out.size()<=4_000_000) { "Data response too large." } }
                out.toByteArray()
            }
            check(bytes.size <= 4_000_000) { "Data response too large." }
            return bytes.toString(Charsets.UTF_8)
        } finally { c.disconnect() }
    }
    private fun get(url: String) = JSONArray(read(url))
    fun scoreboard(league: String, date: java.time.LocalDate = java.time.LocalDate.now()): List<FootballMatch> {
        val route = requireNotNull(leagues[league])
        if(route == "openliga") {
            val season=if(date.monthValue>=7) date.year else date.year-1
            return onDate(parseFootball(get("https://api.openligadb.de/getmatchdata/bl1/$season")),date)
        }
        return onDate(espnMatches(league, route, date), date)
    }

    private data class BoardSnapshot(val expiresAt: Long, val matches: List<FootballMatch>)
    private val boards = java.util.concurrent.ConcurrentHashMap<String, BoardSnapshot>()

    internal fun espnMatches(league: String, route: String, date: java.time.LocalDate): List<FootballMatch> {
        val results = boardDates(date).map { day -> runCatching { scoreboardDay(league, route, day) } }
        val healthy = results.mapNotNull { it.getOrNull() }
        if (healthy.isEmpty()) throw results.first().exceptionOrNull()!!
        return healthy.flatten().distinctBy { it.id }
    }

    internal fun scoreboardDay(league: String, route: String, day: java.time.LocalDate): List<FootballMatch> {
        val sport = when (route.substringBefore('/')) {
            "basketball" -> "Basketball"
            "football" -> "American football"
            "hockey" -> "Ice hockey"
            "baseball" -> "Baseball"
            "rugby" -> "Rugby"
            "australian-football" -> "Aussie rules"
            "tennis" -> "Tennis"
            else -> "Football"
        }
        val key = "$route/$day"
        val now = System.currentTimeMillis()
        boards[key]?.takeIf { now < it.expiresAt }?.let { return it.matches }
        val data = espnBoard(route, day)
        val matches = if (sport == "Tennis") parseTennis(data, league) else parseScoreboard(data, league, sport)
        val active = matches.any { match ->
            val sinceKickoff = now - Instant.parse(match.start).toEpochMilli()
            match.status.startsWith("Live") || (match.score == "—" && sinceKickoff in -300_000L..21_600_000L)
        }
        val ttl = if (active) 25_000L else 300_000L
        if (boards.size >= 256) boards.entries.removeIf { it.value.expiresAt <= now }
        boards[key] = BoardSnapshot(now + ttl, matches)
        return matches
    }
    internal fun espnBoard(route: String, date: java.time.LocalDate): JSONObject {
        val key = date.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
        val groups = when (route) {
            "basketball/mens-college-basketball", "basketball/womens-college-basketball" -> "&groups=50"
            "football/college-football" -> "&groups=80"
            else -> ""
        }
        return JSONObject(ExtraScheduleFeeds.get("https://site.api.espn.com/apis/site/v2/sports/$route/scoreboard?dates=$key&limit=1000$groups"))
    }
    fun parseTennis(data: JSONObject, league: String): List<FootballMatch> {
        val matches=mutableListOf<FootballMatch>()
        fun visit(value: Any?) {
            if(value is JSONObject) {
                val competitors=value.optJSONArray("competitors")
                val status=value.optJSONObject("status")
                if(competitors!=null && competitors.length()==2 && status!=null) {
                    val players=competitors.objects()
                    val home=players.firstOrNull { it.optString("homeAway")=="home" } ?: players[0]
                    val away=players.firstOrNull { it.optString("homeAway")=="away" } ?: players[1]
                    fun name(p:JSONObject)=p.optJSONObject("athlete")?.optString("displayName") ?: p.optJSONObject("roster")?.optString("displayName") ?: "Unknown player"
                    fun flag(p:JSONObject)=p.optJSONObject("athlete")?.optJSONObject("flag")?.optString("href") ?: ""
                    val h=home.optJSONArray("linescores") ?: JSONArray(); val a=away.optJSONArray("linescores") ?: JSONArray()
                    val count=minOf(h.length(),a.length())
                    val sets=(0 until count).map { "${h.getJSONObject(it).optInt("value")}–${a.getJSONObject(it).optInt("value")}" }
                    val type = status.optJSONObject("type") ?: return
                    val phase = statusText(status)
                    val venue = value.optJSONObject("venue")?.optString("fullName").orEmpty()
                    val id = value.optString("id")
                    val start = runCatching { java.time.OffsetDateTime.parse(value.optString("date")).toInstant().toString() }.getOrNull()
                    if (id.isNotBlank() && start != null) matches.add(FootballMatch("espn-tennis-$id",name(home),name(away),flag(home),flag(away),start,
                        if(type.optString("state")=="pre" || sets.isEmpty()) "—" else sets.last(),phase,"Tennis",listOf(league,venue).filter { it.isNotBlank() }.joinToString(" · "),if(sets.isEmpty()) "" else "Sets: ${sets.joinToString("  ")}"))
                } else value.keys().asSequence().forEach { visit(value.opt(it)) }
            } else if(value is JSONArray) for(i in 0 until value.length()) visit(value.opt(i))
        }
        visit(data)
        return matches.distinctBy { it.id }.sortedWith(compareBy<FootballMatch> { if(it.status.startsWith("Live")) 0 else if(it.score=="—") 1 else 2 }.thenBy { it.start })
    }
    internal fun statusText(status: JSONObject): String {
        val type = status.optJSONObject("type") ?: return ""
        val detail = type.optString("detail").ifBlank { type.optString("description") }
        return when (type.optString("name")) {
            "STATUS_POSTPONED" -> "Postponed"
            "STATUS_CANCELED", "STATUS_CANCELLED" -> "Cancelled"
            "STATUS_ABANDONED" -> "Abandoned"
            "STATUS_SUSPENDED" -> "Suspended"
            "STATUS_DELAYED" -> "Delayed"
            else -> when {
                type.optBoolean("completed") || type.optString("state") == "post" -> "Final"
                type.optString("state") == "in" -> listOf("Live", status.optString("displayClock").takeUnless { it == "0:00" }.orEmpty(), detail)
                    .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                else -> type.optString("description").ifBlank { "Scheduled" }
            }
        }
    }

    fun parseScoreboard(data: JSONObject, league: String, sport: String): List<FootballMatch> {
        return data.getJSONArray("events").objects().flatMap { event ->
            (event.optJSONArray("competitions") ?: JSONArray()).objects().mapNotNull { competition ->
                val teams = (competition.optJSONArray("competitors") ?: JSONArray()).objects()
                val home = teams.firstOrNull { it.optString("homeAway") == "home" } ?: return@mapNotNull null
                val away = teams.firstOrNull { it.optString("homeAway") == "away" } ?: return@mapNotNull null
                val h = home.optJSONObject("team") ?: return@mapNotNull null
                val a = away.optJSONObject("team") ?: return@mapNotNull null
                val start = runCatching { java.time.OffsetDateTime.parse(competition.getString("date")).toInstant().toString() }.getOrNull() ?: return@mapNotNull null
                val status = competition.optJSONObject("status") ?: event.optJSONObject("status") ?: JSONObject()
                val state = status.optJSONObject("type")?.optString("state")
                val hScore = home.optString("score")
                val aScore = away.optString("score")
                val score = if (state in setOf("in", "post") && hScore.toIntOrNull() != null && aScore.toIntOrNull() != null) "$hScore – $aScore" else "—"
                val id = competition.optString("id")
                val homeName = h.optString("displayName")
                val awayName = a.optString("displayName")
                if (id.isBlank() || homeName.isBlank() || awayName.isBlank()) return@mapNotNull null
                FootballMatch("espn-$id",homeName,awayName,h.optString("logo"),a.optString("logo"),start,
                    score,statusText(status),sport,league)
            }
        }
    }
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
    fun football(): List<FootballMatch> = parseFootball(get("https://api.openligadb.de/getmatchdata/bl1"))
    fun onDate(matches: List<FootballMatch>, date: java.time.LocalDate, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()) =
        matches.filter { runCatching { Instant.parse(it.start).atZone(zone).toLocalDate()==date }.getOrDefault(false) }
    fun parseFootball(data: JSONArray, now: Instant = Instant.now()): List<FootballMatch> = data.objects().map { o ->
        val home = o.getJSONObject("team1"); val away = o.getJSONObject("team2")
        val result = o.getJSONArray("matchResults").objects().lastOrNull { it.optInt("resultTypeID") == 2 }
            ?: o.getJSONArray("matchResults").objects().lastOrNull()
        val finished = o.optBoolean("matchIsFinished")
        val start = Instant.parse(o.getString("matchDateTimeUTC"))
        val started = !start.isAfter(now)
        val canBeLive = started && now.isBefore(start.plusSeconds(3 * 3600L))
        FootballMatch(o.getInt("matchID").toString(),home.getString("teamName"),away.getString("teamName"),home.optString("teamIconUrl"),away.optString("teamIconUrl"),o.getString("matchDateTimeUTC"),
            if(result == null) "—" else "${result.getInt("pointsTeam1")} – ${result.getInt("pointsTeam2")}",
            if(finished) "Full time" else if(canBeLive && result != null) "In progress · provider score" else if(started) "Awaiting provider update" else "Scheduled")
    }
    fun race(): RaceResult {
        val session = get("https://api.openf1.org/v1/sessions?session_key=latest").getJSONObject(0)
        val key = session.getInt("session_key")
        return parseRace(session,get("https://api.openf1.org/v1/drivers?session_key=$key"),get("https://api.openf1.org/v1/session_result?session_key=$key"))
    }
    fun parseRace(session: JSONObject, driverData: JSONArray, resultData: JSONArray): RaceResult {
        val drivers = driverData.objects().associateBy { it.getInt("driver_number") }
        val result = resultData.objects()
        val rows = result.map { r ->
            val driver = drivers[r.getInt("driver_number")]
            val gap = when { r.optBoolean("dsq") -> "DSQ"; r.optBoolean("dns") -> "DNS"; r.optBoolean("dnf") -> "DNF"; r.optInt("position") == 1 -> "Leader"; else -> "+${r.opt("gap_to_leader") ?: "—"}" }
            RacePosition(r.optInt("position",99),driver?.optString("full_name") ?: "#${r.getInt("driver_number")}",driver?.optString("team_name") ?: "",gap,r.optInt("number_of_laps"))
        }.sortedBy { it.position }
        return RaceResult("${session.getString("country_name")} · ${session.getString("session_name")}",session.getString("date_start"),rows)
    }
}
