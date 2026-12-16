package com.example.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

private const val GLOBAL_PROVIDERS_TAG = "GlobalFixtures"
private const val PROVIDER_CONNECT_TIMEOUT_MS = 12_000
private const val PROVIDER_READ_TIMEOUT_MS = 15_000
private const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

internal object ProviderHttpClient {
    fun get(urlString: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = PROVIDER_CONNECT_TIMEOUT_MS
            readTimeout = PROVIDER_READ_TIMEOUT_MS
            setRequestProperty("User-Agent", BROWSER_USER_AGENT)
            setRequestProperty("Accept", "application/json, text/plain, */*")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it)).use { reader -> reader.readText() }
            }.orEmpty()
            code to body
        } finally {
            connection.disconnect()
        }
    }
}

class EspnSoccerClient(
    private val timeZone: TimeZone = TimeZone.getDefault(),
) {
    suspend fun fetchMatchesForDate(
        dateIso: String,
        excludeNonPlayable: Boolean,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        val queryDates = buildUtcBoundaryDates(dateIso, timeZone)
        val merged = mutableListOf<RealFootballFixture>()
        val seenIds = mutableSetOf<String>()

        coroutineScope {
            val payloads = queryDates.map { targetIso ->
                async {
                    val yyyymmdd = targetIso.replace("-", "")
                    val url = "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=$yyyymmdd&limit=500"
                    runCatching { ProviderHttpClient.get(url) }
                        .onFailure { Log.w(GLOBAL_PROVIDERS_TAG, "ESPN scoreboard fetch failed for $yyyymmdd: ${it.message}") }
                        .getOrNull()
                }
            }.awaitAll()

            for (result in payloads) {
                if (result == null) continue
                val (code, body) = result
                if (code !in 200..299 || body.isBlank()) continue
                val parsed = runCatching { EspnSoccerParser.parseScoreboardJson(body, timeZone) }
                    .onFailure { Log.w(GLOBAL_PROVIDERS_TAG, "ESPN scoreboard parse error: ${it.message}") }
                    .getOrDefault(emptyList())
                for (fixture in parsed) {
                    if (fixture.localDateIso == dateIso &&
                        (!excludeNonPlayable || !FootballDataParser.isNonPlayableStatus(fixture.status)) &&
                        seenIds.add(fixture.predictionId)
                    ) {
                        merged.add(fixture)
                    }
                }
            }
        }
        merged
    }

    suspend fun fetchStandings(leagueSlug: String): Map<Int, RealTeamStanding> = withContext(Dispatchers.IO) {
        if (leagueSlug.isBlank()) return@withContext emptyMap()
        val url = "https://site.api.espn.com/apis/v2/sports/soccer/$leagueSlug/standings"
        val (code, body) = runCatching { ProviderHttpClient.get(url) }.getOrNull() ?: return@withContext emptyMap()
        if (code !in 200..299 || body.isBlank()) return@withContext emptyMap()
        runCatching { EspnSoccerParser.parseStandingsJson(body) }.getOrDefault(emptyMap())
    }

    suspend fun fetchMatchSummary(
        leagueSlug: String,
        eventId: String,
        homeTeamId: Int,
        awayTeamId: Int,
    ): EspnMatchEnrichment = withContext(Dispatchers.IO) {
        if (eventId.isBlank()) return@withContext EspnMatchEnrichment()
        val slug = leagueSlug.ifBlank { "all" }
        val url = "https://site.api.espn.com/apis/site/v2/sports/soccer/$slug/summary?event=$eventId"
        val (code, body) = runCatching { ProviderHttpClient.get(url) }.getOrNull() ?: return@withContext EspnMatchEnrichment()
        if (code !in 200..299 || body.isBlank()) return@withContext EspnMatchEnrichment()
        runCatching {
            EspnSoccerParser.parseMatchSummaryJson(
                rawJson = body,
                homeTeamId = homeTeamId,
                awayTeamId = awayTeamId,
            )
        }.getOrDefault(EspnMatchEnrichment())
    }

    private fun buildUtcBoundaryDates(dateIso: String, tz: TimeZone): List<String> {
        val offsetMs = tz.rawOffset
        return when {
            offsetMs > 0 -> listOf(FootballDataParser.shiftIsoDate(dateIso, -1), dateIso)
            offsetMs < 0 -> listOf(dateIso, FootballDataParser.shiftIsoDate(dateIso, 1))
            else -> listOf(dateIso)
        }
    }
}

data class EspnMatchEnrichment(
    val h2hMatches: List<RealHeadToHeadMatch> = emptyList(),
    val homeFormRaw: String = "",
    val awayFormRaw: String = "",
)

object EspnSoccerParser {

    fun parseScoreboardJson(
        rawJson: String,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<RealFootballFixture> {
        val root = JSONObject(rawJson)
        val rootLeagues = root.optJSONArray("leagues")
        val leagueById = mutableMapOf<String, Pair<String, String>>()
        if (rootLeagues != null) {
            for (i in 0 until rootLeagues.length()) {
                val lObj = rootLeagues.optJSONObject(i) ?: continue
                val id = lObj.optString("id").trim()
                val name = lObj.optString("name").ifBlank { lObj.optString("shortName") }.trim()
                val slug = lObj.optString("abbreviation").ifBlank { lObj.optString("slug") }
                    .trim().lowercase(Locale.US)
                if (id.isNotBlank() && name.isNotBlank()) {
                    leagueById[id] = name to slug
                }
            }
        }

        val events = root.optJSONArray("events") ?: return emptyList()
        return buildList {
            for (i in 0 until events.length()) {
                val event = events.optJSONObject(i) ?: continue
                val eventId = event.optString("id").trim()
                if (eventId.isBlank()) continue
                val comp = event.optJSONArray("competitions")?.optJSONObject(0) ?: continue

                // Skip provisional/unconfirmed cup placeholders (e.g. timeValid=false before federation sets date)
                if (comp.has("timeValid") && !comp.optBoolean("timeValid", true)) continue

                val utcDate = event.optString("date").ifBlank { comp.optString("date") }.trim()
                val (localDate, kickoffDisplay) = FootballDataParser.formatUtcToLocalStrict(utcDate, timeZone) ?: continue

                val eventLeagueObj = event.optJSONArray("leagues")?.optJSONObject(0)
                    ?: comp.optJSONObject("league")
                val uidLeagueId = Regex("~l:(\\d+)").find(event.optString("uid"))?.groupValues?.get(1)
                val mappedLeague = uidLeagueId?.let { leagueById[it] }

                val leagueName = eventLeagueObj?.optString("name")
                    ?.ifBlank { eventLeagueObj.optString("shortName") }
                    ?.ifBlank { mappedLeague?.first.orEmpty() }
                    ?: mappedLeague?.first
                    ?: "Global Soccer"
                val leagueSlug = eventLeagueObj?.optString("abbreviation")
                    ?.ifBlank { eventLeagueObj.optString("slug") }
                    ?.trim()?.lowercase(Locale.US)
                    ?.ifBlank { mappedLeague?.second.orEmpty() }
                    ?: mappedLeague?.second.orEmpty()

                val competitors = comp.optJSONArray("competitors") ?: continue
                var homeObj: JSONObject? = null
                var awayObj: JSONObject? = null
                for (c in 0 until competitors.length()) {
                    val item = competitors.optJSONObject(c) ?: continue
                    when (item.optString("homeAway").lowercase(Locale.US)) {
                        "home" -> homeObj = item
                        "away" -> awayObj = item
                    }
                }
                if (homeObj == null || awayObj == null) continue

                val homeTeamObj = homeObj.optJSONObject("team") ?: continue
                val awayTeamObj = awayObj.optJSONObject("team") ?: continue
                val homeName = homeTeamObj.optString("displayName").ifBlank { homeTeamObj.optString("name") }.trim()
                val awayName = awayTeamObj.optString("displayName").ifBlank { awayTeamObj.optString("name") }.trim()
                if (homeName.isBlank() || awayName.isBlank()) continue

                if (!FootballDataStatistics.isMainstreamSeniorMenCompetition(leagueName, leagueSlug, homeName, awayName)) {
                    continue
                }

                val homeShort = homeTeamObj.optString("shortDisplayName").ifBlank { homeName }.trim()
                val awayShort = awayTeamObj.optString("shortDisplayName").ifBlank { awayName }.trim()

                val homeTeamId = homeTeamObj.optString("id").toIntOrNull() ?: abs(homeName.hashCode())
                val awayTeamId = awayTeamObj.optString("id").toIntOrNull() ?: abs(awayName.hashCode())

                val statusObj = comp.optJSONObject("status")?.optJSONObject("type")
                    ?: event.optJSONObject("status")?.optJSONObject("type")
                val statusName = statusObj?.optString("name").orEmpty().uppercase(Locale.US)
                val statusState = statusObj?.optString("state").orEmpty().lowercase(Locale.US)
                val statusDetail = statusObj?.optString("detail").orEmpty().uppercase(Locale.US)
                val shortDetail = statusObj?.optString("shortDetail").orEmpty().uppercase(Locale.US)
                val completed = statusObj?.optBoolean("completed", false) == true

                if ("TBD" in statusName || "TBD" in statusDetail || "TBD" in shortDetail) {
                    continue
                }

                val normalizedStatus = when {
                    "POSTP" in statusName -> "POSTPONED"
                    "CANCEL" in statusName -> "CANCELLED"
                    "SUSP" in statusName -> "SUSPENDED"
                    completed || statusState == "post" || "FINAL" in statusName || "FULL_TIME" in statusName -> "FINISHED"
                    statusState == "in" || "PROGRESS" in statusName || "HALFTIME" in statusName -> "IN_PLAY"
                    else -> "SCHEDULED"
                }

                val homeScore = if (normalizedStatus == "FINISHED" || normalizedStatus == "IN_PLAY") {
                    homeObj.optString("score").trim().toIntOrNull()
                } else {
                    null
                }
                val awayScore = if (normalizedStatus == "FINISHED" || normalizedStatus == "IN_PLAY") {
                    awayObj.optString("score").trim().toIntOrNull()
                } else {
                    null
                }

                val inlineHomeStanding = parseInlineCompetitorStanding(homeObj, homeTeamId, homeShort)
                val inlineAwayStanding = parseInlineCompetitorStanding(awayObj, awayTeamId, awayShort)

                add(
                    RealFootballFixture(
                        matchId = eventId.toIntOrNull() ?: abs(eventId.hashCode()),
                        competitionCode = leagueSlug.uppercase(Locale.US),
                        competitionName = leagueName,
                        utcDateIso = utcDate,
                        localDateIso = localDate,
                        kickoffDisplay = kickoffDisplay,
                        status = normalizedStatus,
                        homeTeamId = homeTeamId,
                        homeTeamName = homeName,
                        homeShortName = homeShort,
                        awayTeamId = awayTeamId,
                        awayTeamName = awayName,
                        awayShortName = awayShort,
                        fullTimeHomeGoals = homeScore,
                        fullTimeAwayGoals = awayScore,
                        homeStanding = inlineHomeStanding,
                        awayStanding = inlineAwayStanding,
                        idPrefix = "espn",
                        externalMatchId = eventId,
                        leagueSlug = leagueSlug,
                        source = ESPN_SOCCER_SOURCE,
                    )
                )
            }
        }
    }

    private fun parseInlineCompetitorStanding(
        competitor: JSONObject,
        teamId: Int,
        teamName: String,
    ): RealTeamStanding? {
        val formNormalized = normalizeCompactForm(competitor.optString("form"))
        val records = competitor.optJSONArray("records")
        var wins = 0
        var draws = 0
        var losses = 0
        var hasRecord = false

        if (records != null && records.length() > 0) {
            for (r in 0 until records.length()) {
                val rec = records.optJSONObject(r) ?: continue
                val type = rec.optString("type").lowercase(Locale.US)
                val summary = rec.optString("summary").trim()
                val parts = summary.split("-").mapNotNull { it.trim().toIntOrNull() }
                if (parts.size == 3 && (type == "total" || !hasRecord)) {
                    wins = parts[0]
                    draws = parts[1]
                    losses = parts[2]
                    hasRecord = true
                    if (type == "total") break
                }
            }
        }

        if (formNormalized.isBlank() && !hasRecord) return null
        val played = wins + draws + losses
        val points = (wins * 3) + draws
        return RealTeamStanding(
            teamId = teamId,
            teamName = teamName,
            position = 0,
            playedGames = played,
            won = wins,
            draw = draws,
            lost = losses,
            points = points,
            goalsFor = 0,
            goalsAgainst = 0,
            goalDifference = 0,
            formRaw = formNormalized,
        )
    }

    fun parseStandingsJson(rawJson: String): Map<Int, RealTeamStanding> {
        val root = JSONObject(rawJson)
        val result = mutableMapOf<Int, RealTeamStanding>()
        val children = root.optJSONArray("children")
        if (children != null && children.length() > 0) {
            for (i in 0 until children.length()) {
                val entries = children.optJSONObject(i)
                    ?.optJSONObject("standings")
                    ?.optJSONArray("entries")
                    ?: continue
                parseStandingsEntries(entries, result)
            }
        } else {
            val entries = root.optJSONObject("standings")?.optJSONArray("entries")
            if (entries != null) {
                parseStandingsEntries(entries, result)
            }
        }
        return result
    }

    private fun parseStandingsEntries(
        entries: JSONArray,
        out: MutableMap<Int, RealTeamStanding>,
    ) {
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val teamObj = entry.optJSONObject("team") ?: continue
            val teamId = teamObj.optString("id").toIntOrNull() ?: continue
            val teamName = teamObj.optString("shortDisplayName")
                .ifBlank { teamObj.optString("displayName") }
                .trim()
            val statsArr = entry.optJSONArray("stats") ?: JSONArray()
            val statsMap = mutableMapOf<String, Double>()
            for (s in 0 until statsArr.length()) {
                val stat = statsArr.optJSONObject(s) ?: continue
                val key = stat.optString("name").trim()
                if (key.isNotBlank() && stat.has("value") && !stat.isNull("value")) {
                    statsMap[key] = stat.optDouble("value", 0.0)
                }
            }
            val pos = statsMap["rank"]?.toInt()?.takeIf { it > 0 } ?: (i + 1)
            val played = statsMap["gamesPlayed"]?.toInt() ?: 0
            val won = statsMap["wins"]?.toInt() ?: 0
            val draw = (statsMap["ties"] ?: statsMap["draws"])?.toInt() ?: 0
            val lost = statsMap["losses"]?.toInt() ?: 0
            val points = statsMap["points"]?.toInt() ?: ((won * 3) + draw)
            val gf = statsMap["pointsFor"]?.toInt() ?: 0
            val ga = statsMap["pointsAgainst"]?.toInt() ?: 0
            val gd = statsMap["pointDifferential"]?.toInt() ?: (gf - ga)

            out[teamId] = RealTeamStanding(
                teamId = teamId,
                teamName = teamName,
                position = pos,
                playedGames = played,
                won = won,
                draw = draw,
                lost = lost,
                points = points,
                goalsFor = gf,
                goalsAgainst = ga,
                goalDifference = gd,
                formRaw = "",
            )
        }
    }

    fun parseMatchSummaryJson(
        rawJson: String,
        homeTeamId: Int,
        awayTeamId: Int,
    ): EspnMatchEnrichment {
        val root = JSONObject(rawJson)
        val h2hList = mutableListOf<RealHeadToHeadMatch>()

        val h2hContainer = root.optJSONArray("headToHeadGames")
        if (h2hContainer != null) {
            for (i in 0 until h2hContainer.length()) {
                val block = h2hContainer.optJSONObject(i) ?: continue
                val events = block.optJSONArray("events")
                if (events != null) {
                    for (j in 0 until events.length()) {
                        val ev = events.optJSONObject(j) ?: continue
                        parseSummaryH2hEvent(ev)?.let { h2hList.add(it) }
                    }
                } else {
                    parseSummaryH2hEvent(block)?.let { h2hList.add(it) }
                }
            }
        }

        var homeFormRaw = ""
        var awayFormRaw = ""
        val formArr = root.optJSONArray("form")
        if (formArr != null) {
            for (i in 0 until formArr.length()) {
                val formObj = formArr.optJSONObject(i) ?: continue
                val teamId = formObj.optJSONObject("team")?.optString("id")?.toIntOrNull()
                val events = formObj.optJSONArray("events") ?: continue
                val letters = buildList {
                    for (j in 0 until events.length()) {
                        val ev = events.optJSONObject(j) ?: continue
                        val res = ev.optString("gameResult").trim().uppercase(Locale.US)
                        if (res in setOf("W", "D", "L")) add(res)
                    }
                }.take(5).reversed().joinToString(",")
                if (letters.isNotBlank()) {
                    when {
                        teamId == homeTeamId -> homeFormRaw = letters
                        teamId == awayTeamId -> awayFormRaw = letters
                        i == 0 && homeFormRaw.isBlank() -> homeFormRaw = letters
                        i == 1 && awayFormRaw.isBlank() -> awayFormRaw = letters
                    }
                }
            }
        }

        return EspnMatchEnrichment(
            h2hMatches = h2hList.distinctBy { "${it.utcDateIso}_${it.homeTeamName}_${it.awayTeamName}" }
                .sortedByDescending { it.utcDateIso }
                .take(5),
            homeFormRaw = homeFormRaw,
            awayFormRaw = awayFormRaw,
        )
    }

    private fun parseSummaryH2hEvent(ev: JSONObject): RealHeadToHeadMatch? {
        val dateIso = ev.optString("gameDate").ifBlank { ev.optString("date") }.trim()
        val homeName = ev.optString("homeTeamName").ifBlank {
            ev.optJSONObject("homeTeam")?.optString("displayName").orEmpty()
        }.trim()
        val awayName = ev.optString("awayTeamName").ifBlank {
            ev.optJSONObject("awayTeam")?.optString("displayName").orEmpty()
        }.trim()
        val homeGoals = ev.optString("homeTeamScore").toIntOrNull()
            ?: ev.optString("homeScore").toIntOrNull()
        val awayGoals = ev.optString("awayTeamScore").toIntOrNull()
            ?: ev.optString("awayScore").toIntOrNull()

        if (homeName.isNotBlank() && awayName.isNotBlank() && homeGoals != null && awayGoals != null) {
            return RealHeadToHeadMatch(
                utcDateIso = dateIso,
                dateDisplay = FootballDataParser.formatUtcShortDate(dateIso),
                homeTeamName = homeName,
                awayTeamName = awayName,
                homeGoals = homeGoals,
                awayGoals = awayGoals,
            )
        }

        val competitors = ev.optJSONArray("competitors") ?: return null
        var hName = ""
        var aName = ""
        var hGoals: Int? = null
        var aGoals: Int? = null
        for (c in 0 until competitors.length()) {
            val comp = competitors.optJSONObject(c) ?: continue
            val tName = comp.optJSONObject("team")?.optString("shortDisplayName")
                ?.ifBlank { comp.optJSONObject("team")?.optString("displayName").orEmpty() }
                .orEmpty().trim()
            val goals = comp.optString("score").trim().toIntOrNull()
            when (comp.optString("homeAway").lowercase(Locale.US)) {
                "home" -> {
                    hName = tName
                    hGoals = goals
                }
                "away" -> {
                    aName = tName
                    aGoals = goals
                }
            }
        }
        if (hName.isBlank() || aName.isBlank() || hGoals == null || aGoals == null) return null
        return RealHeadToHeadMatch(
            utcDateIso = dateIso,
            dateDisplay = FootballDataParser.formatUtcShortDate(dateIso),
            homeTeamName = hName,
            awayTeamName = aName,
            homeGoals = hGoals,
            awayGoals = aGoals,
        )
    }

    fun normalizeCompactForm(raw: String): String {
        val trimmed = raw.trim().uppercase(Locale.US)
        if (trimmed.isBlank()) return ""
        val letters = if (',' in trimmed || '-' in trimmed || ' ' in trimmed) {
            trimmed.split(',', '-', ' ').map { it.trim() }.filter { it in setOf("W", "D", "L") }
        } else {
            trimmed.map { it.toString() }.filter { it in setOf("W", "D", "L") }
        }
        return letters.takeLast(5).joinToString(",")
    }
}

class FotMobClient(
    private val timeZone: TimeZone = TimeZone.getDefault(),
) {
    suspend fun fetchMatchesForDate(
        dateIso: String,
        excludeNonPlayable: Boolean,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        val compactDate = dateIso.replace("-", "")
        val apiUrl = "https://www.fotmob.com/api/data/matches?date=$compactDate"
        val headers = mapOf(
            "Referer" to "https://www.fotmob.com/",
            "Accept-Language" to "en-US,en;q=0.9",
        )
        val apiResp = runCatching { ProviderHttpClient.get(apiUrl, headers) }.getOrNull()
        val parsed = if (apiResp != null && apiResp.first in 200..299 && apiResp.second.trimStart().startsWith("{")) {
            runCatching { FotMobParser.parseMatchesApiJson(apiResp.second, timeZone) }
                .onFailure { Log.w(GLOBAL_PROVIDERS_TAG, "FotMob API parse error: ${it.message}") }
                .getOrDefault(emptyList())
        } else {
            val htmlUrl = "https://www.fotmob.com/matches?date=$dateIso"
            val htmlResp = runCatching {
                ProviderHttpClient.get(htmlUrl, mapOf("Accept" to "text/html,application/xhtml+xml"))
            }.getOrNull()
            if (htmlResp != null && htmlResp.first in 200..299 && htmlResp.second.isNotBlank()) {
                runCatching { FotMobParser.parseNextDataHtml(htmlResp.second, timeZone) }
                    .onFailure { Log.w(GLOBAL_PROVIDERS_TAG, "FotMob HTML parse error: ${it.message}") }
                    .getOrDefault(emptyList())
            } else {
                Log.d(GLOBAL_PROVIDERS_TAG, "FotMob unavailable (status=${apiResp?.first ?: -1}); skipping.")
                emptyList()
            }
        }

        parsed.filter { fixture ->
            fixture.localDateIso == dateIso &&
                (!excludeNonPlayable || !FootballDataParser.isNonPlayableStatus(fixture.status))
        }
    }
}

object FotMobParser {

    private val NEXT_DATA_REGEX = Regex(
        """<script[^>]*id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    fun parseNextDataHtml(
        html: String,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<RealFootballFixture> {
        val jsonPayload = NEXT_DATA_REGEX.find(html)?.groupValues?.get(1)?.trim() ?: return emptyList()
        val root = JSONObject(jsonPayload)
        val pageProps = root.optJSONObject("props")?.optJSONObject("pageProps") ?: return emptyList()
        val leaguesArr = pageProps.optJSONObject("initialState")
            ?.optJSONObject("matches")
            ?.optJSONArray("leagues")
            ?: pageProps.optJSONArray("leagues")
            ?: return emptyList()
        return parseLeaguesArray(leaguesArr, timeZone)
    }

    fun parseMatchesApiJson(
        rawJson: String,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<RealFootballFixture> {
        val root = JSONObject(rawJson)
        val leaguesArr = root.optJSONArray("leagues") ?: return emptyList()
        return parseLeaguesArray(leaguesArr, timeZone)
    }

    private fun parseLeaguesArray(
        leaguesArr: JSONArray,
        timeZone: TimeZone,
    ): List<RealFootballFixture> {
        return buildList {
            for (i in 0 until leaguesArr.length()) {
                val leagueObj = leaguesArr.optJSONObject(i) ?: continue
                val ccode = leagueObj.optString("ccode").trim()
                val rawLeagueName = leagueObj.optString("name").ifBlank { "League Match" }.trim()
                val displayLeague = if (ccode.isNotBlank() && !rawLeagueName.contains(ccode, ignoreCase = true) && ccode != "INT") {
                    "$ccode $rawLeagueName"
                } else {
                    rawLeagueName
                }
                val matchesArr = leagueObj.optJSONArray("matches") ?: continue
                for (m in 0 until matchesArr.length()) {
                    val matchObj = matchesArr.optJSONObject(m) ?: continue
                    val matchIdInt = matchObj.optInt("id", 0)
                    val matchIdStr = if (matchIdInt > 0) matchIdInt.toString() else matchObj.optString("id").trim()
                    if (matchIdStr.isBlank()) continue

                    val homeObj = matchObj.optJSONObject("home") ?: continue
                    val awayObj = matchObj.optJSONObject("away") ?: continue
                    val homeName = homeObj.optString("name").trim()
                    val awayName = awayObj.optString("name").trim()
                    if (homeName.isBlank() || awayName.isBlank()) continue
                    if (!FootballDataStatistics.isMainstreamSeniorMenCompetition(displayLeague, ccode, homeName, awayName)) {
                        continue
                    }
                    val homeShort = homeObj.optString("shortName").ifBlank { homeName }.trim()
                    val awayShort = awayObj.optString("shortName").ifBlank { awayName }.trim()

                    val statusObj = matchObj.optJSONObject("status")
                    val reasonShort = statusObj?.optJSONObject("reason")?.optString("short").orEmpty().uppercase(Locale.US)
                    if (reasonShort == "TBD") continue

                    val utcTime = statusObj?.optString("utcTime").orEmpty().trim()
                    val (localDate, kickoffDisplay) = FootballDataParser.formatUtcToLocalStrict(utcTime, timeZone) ?: continue

                    val cancelled = statusObj?.optBoolean("cancelled", false) == true
                    val finished = statusObj?.optBoolean("finished", false) == true
                    val started = statusObj?.optBoolean("started", false) == true
                    val normalizedStatus = when {
                        cancelled || reasonShort in setOf("CANC", "ABAN") -> "CANCELLED"
                        reasonShort in setOf("PPD", "PST", "SUSP") -> "POSTPONED"
                        finished -> "FINISHED"
                        started -> "IN_PLAY"
                        else -> "SCHEDULED"
                    }

                    var hScore = if (homeObj.has("score") && !homeObj.isNull("score")) homeObj.optInt("score", -1).takeIf { it >= 0 } else null
                    var aScore = if (awayObj.has("score") && !awayObj.isNull("score")) awayObj.optInt("score", -1).takeIf { it >= 0 } else null
                    if ((hScore == null || aScore == null) && (finished || started)) {
                        val scoreMatch = Regex("(\\d+)\\s*[-:]\\s*(\\d+)").find(statusObj?.optString("scoreStr").orEmpty())
                        if (scoreMatch != null) {
                            hScore = scoreMatch.groupValues[1].toIntOrNull()
                            aScore = scoreMatch.groupValues[2].toIntOrNull()
                        }
                    }

                    add(
                        RealFootballFixture(
                            matchId = matchIdStr.toIntOrNull() ?: abs(matchIdStr.hashCode()),
                            competitionCode = ccode,
                            competitionName = displayLeague,
                            utcDateIso = utcTime,
                            localDateIso = localDate,
                            kickoffDisplay = kickoffDisplay,
                            status = normalizedStatus,
                            homeTeamId = homeObj.optInt("id", abs(homeName.hashCode())),
                            homeTeamName = homeName,
                            homeShortName = homeShort,
                            awayTeamId = awayObj.optInt("id", abs(awayName.hashCode())),
                            awayTeamName = awayName,
                            awayShortName = awayShort,
                            fullTimeHomeGoals = hScore,
                            fullTimeAwayGoals = aScore,
                            idPrefix = "fm",
                            externalMatchId = matchIdStr,
                            source = FOTMOB_SOURCE,
                        )
                    )
                }
            }
        }
    }
}

class TheSportsDBClient(
    private val timeZone: TimeZone = TimeZone.getDefault(),
) {
    suspend fun fetchMatchesForDate(
        dateIso: String,
        excludeNonPlayable: Boolean,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        val prevIso = FootballDataParser.shiftIsoDate(dateIso, -1)
        val datesToFetch = if (timeZone.rawOffset > 0) listOf(prevIso, dateIso) else listOf(dateIso)
        val merged = mutableListOf<RealFootballFixture>()
        val seen = mutableSetOf<String>()

        coroutineScope {
            val responses = datesToFetch.map { d ->
                async {
                    val url = "https://www.thesportsdb.com/api/v1/json/3/eventsday.php?d=$d&s=Soccer"
                    runCatching { ProviderHttpClient.get(url) }.getOrNull()
                }
            }.awaitAll()

            for (resp in responses) {
                if (resp == null || resp.first !in 200..299 || resp.second.isBlank()) continue
                val parsed = runCatching { TheSportsDBParser.parseEventsDayJson(resp.second, timeZone) }
                    .getOrDefault(emptyList())
                for (fixture in parsed) {
                    if (fixture.localDateIso == dateIso &&
                        (!excludeNonPlayable || !FootballDataParser.isNonPlayableStatus(fixture.status)) &&
                        seen.add(fixture.predictionId)
                    ) {
                        merged.add(fixture)
                    }
                }
            }
        }
        merged
    }
}

object TheSportsDBParser {

    fun parseEventsDayJson(
        rawJson: String,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<RealFootballFixture> {
        val root = JSONObject(rawJson)
        val events = root.optJSONArray("events") ?: return emptyList()
        return buildList {
            for (i in 0 until events.length()) {
                val obj = events.optJSONObject(i) ?: continue
                val sport = obj.optString("strSport").trim()
                if (sport.isNotBlank() && !sport.equals("Soccer", ignoreCase = true)) continue

                val eventId = obj.optString("idEvent").trim()
                if (eventId.isBlank()) continue
                val homeName = obj.optString("strHomeTeam").trim()
                val awayName = obj.optString("strAwayTeam").trim()
                if (homeName.isBlank() || awayName.isBlank()) continue

                val dateEvent = obj.optString("dateEvent").trim()
                val strTime = obj.optString("strTime").trim().ifBlank { "12:00:00" }
                val utcStamp = obj.optString("strTimestamp").trim()
                    .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    ?: if (dateEvent.isNotBlank()) "${dateEvent}T${strTime}Z" else ""
                val (localDate, kickoffDisplay) = FootballDataParser.formatUtcToLocal(utcStamp, timeZone)

                val rawStatus = obj.optString("strStatus").trim().uppercase(Locale.US)
                val normalizedStatus = when {
                    "POSTP" in rawStatus -> "POSTPONED"
                    "CANCEL" in rawStatus || "ABAND" in rawStatus -> "CANCELLED"
                    rawStatus in setOf("FT", "AET", "AP", "MATCH FINISHED", "FINISHED") -> "FINISHED"
                    rawStatus in setOf("1H", "2H", "HT", "ET", "LIVE", "IN PLAY") -> "IN_PLAY"
                    else -> "SCHEDULED"
                }

                val hScore = if (!obj.isNull("intHomeScore")) obj.optString("intHomeScore").trim().toIntOrNull() else null
                val aScore = if (!obj.isNull("intAwayScore")) obj.optString("intAwayScore").trim().toIntOrNull() else null

                add(
                    RealFootballFixture(
                        matchId = eventId.toIntOrNull() ?: abs(eventId.hashCode()),
                        competitionCode = obj.optString("idLeague").trim(),
                        competitionName = obj.optString("strLeague").ifBlank { "Global League" }.trim(),
                        utcDateIso = utcStamp,
                        localDateIso = localDate,
                        kickoffDisplay = kickoffDisplay,
                        status = normalizedStatus,
                        homeTeamId = obj.optString("idHomeTeam").toIntOrNull() ?: abs(homeName.hashCode()),
                        homeTeamName = homeName,
                        homeShortName = homeName,
                        awayTeamId = obj.optString("idAwayTeam").toIntOrNull() ?: abs(awayName.hashCode()),
                        awayTeamName = awayName,
                        awayShortName = awayName,
                        fullTimeHomeGoals = hScore,
                        fullTimeAwayGoals = aScore,
                        idPrefix = "tsdb",
                        externalMatchId = eventId,
                        source = THESPORTSDB_SOURCE,
                    )
                )
            }
        }
    }
}
