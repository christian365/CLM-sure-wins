package com.example.data

import android.util.Log
import com.example.BuildConfig
import com.example.model.ConfidenceBreakdown
import com.example.model.GroundingSource
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MatchResultUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private const val TAG = "FootballDataService"
private const val BASE_URL = "https://api.football-data.org/v4"
private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 15_000
private const val MAX_REQUESTS_PER_SCAN = 9
const val FOOTBALL_DATA_DEFAULT_PLACEHOLDER = "FOOTBALL_DATA_API_KEY_DEFAULT_VALUE"

val FOOTBALL_DATA_SOURCE = GroundingSource(
    title = "football-data.org (Live Match Data)",
    uri = "https://www.football-data.org",
)

val ESPN_SOCCER_SOURCE = GroundingSource(
    title = "ESPN Global Soccer (All Leagues)",
    uri = "https://www.espn.com/soccer/scoreboard",
)

val FOTMOB_SOURCE = GroundingSource(
    title = "FotMob (Global Leagues)",
    uri = "https://www.fotmob.com",
)

val THESPORTSDB_SOURCE = GroundingSource(
    title = "TheSportsDB (Global Fixtures)",
    uri = "https://www.thesportsdb.com",
)

data class RealTeamStanding(
    val teamId: Int,
    val teamName: String,
    val position: Int,
    val playedGames: Int,
    val won: Int,
    val draw: Int,
    val lost: Int,
    val points: Int,
    val goalsFor: Int,
    val goalsAgainst: Int,
    val goalDifference: Int,
    val formRaw: String,
)

data class RealHeadToHeadMatch(
    val utcDateIso: String,
    val dateDisplay: String,
    val homeTeamName: String,
    val awayTeamName: String,
    val homeGoals: Int,
    val awayGoals: Int,
)

data class RealFootballFixture(
    val matchId: Int,
    val competitionCode: String,
    val competitionName: String,
    val utcDateIso: String,
    val localDateIso: String,
    val kickoffDisplay: String,
    val status: String,
    val homeTeamId: Int,
    val homeTeamName: String,
    val homeShortName: String,
    val awayTeamId: Int,
    val awayTeamName: String,
    val awayShortName: String,
    val fullTimeHomeGoals: Int?,
    val fullTimeAwayGoals: Int?,
    val homeStanding: RealTeamStanding? = null,
    val awayStanding: RealTeamStanding? = null,
    val h2hMatches: List<RealHeadToHeadMatch> = emptyList(),
    val idPrefix: String = "fd",
    val externalMatchId: String = "",
    val leagueSlug: String = "",
    val source: GroundingSource = FOOTBALL_DATA_SOURCE,
) {
    val predictionId: String
        get() = if (externalMatchId.isNotBlank()) {
            "${idPrefix}_$externalMatchId"
        } else {
            "${idPrefix}_$matchId"
        }
}

interface FootballDataSource {
    suspend fun fetchMatchesForDate(
        dateIso: String,
        excludeNonPlayable: Boolean,
    ): List<RealFootballFixture>

    suspend fun enrichWithStandingsAndH2h(
        fixtures: List<RealFootballFixture>,
        dateIso: String,
    ): List<RealFootballFixture>
}

class FootballDataApiClient(
    private val apiKeyProvider: () -> String = { BuildConfig.FOOTBALL_DATA_API_KEY },
    private val timeZone: TimeZone = TimeZone.getDefault(),
) : FootballDataSource {

    private val rateLimiter = FootballDataRateLimiter()

    override suspend fun fetchMatchesForDate(
        dateIso: String,
        excludeNonPlayable: Boolean,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        val apiKey = requireConfiguredApiKey()
        // dateFrom is inclusive and dateTo is exclusive in football-data.org v4.
        // Fetch [date - 1, date + 2) so UTC kickoffs map accurately into local calendar dates.
        val dateFrom = FootballDataParser.shiftIsoDate(dateIso, -1)
        val dateTo = FootballDataParser.shiftIsoDate(dateIso, 2)
        val url = "$BASE_URL/matches?dateFrom=$dateFrom&dateTo=$dateTo"
        val json = executeGetWithThrottle(url, apiKey, maxWaitBeforeBreakMs = 15_000L)
        val parsed = FootballDataParser.parseMatchesJson(json, timeZone)
        parsed.filter { fixture ->
            fixture.localDateIso == dateIso &&
                (!excludeNonPlayable || !FootballDataParser.isNonPlayableStatus(fixture.status))
        }
    }

    override suspend fun enrichWithStandingsAndH2h(
        fixtures: List<RealFootballFixture>,
        dateIso: String,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        if (fixtures.isEmpty()) return@withContext emptyList()
        val apiKey = requireConfiguredApiKey()
        var requestsUsed = 1 // Initial /matches call already counted

        // 1. Fetch league standings for up to 4 unique competitions to get real form & goals data
        val standingsByCompetition = mutableMapOf<String, Map<Int, RealTeamStanding>>()
        val competitionCodes = fixtures
            .map { it.competitionCode }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)

        for (code in competitionCodes) {
            if (requestsUsed >= MAX_REQUESTS_PER_SCAN - 2) break
            try {
                requestsUsed++
                val standingsJson = executeGetWithThrottle(
                    "$BASE_URL/competitions/$code/standings",
                    apiKey,
                    maxWaitBeforeBreakMs = 8_000L,
                )
                val tableMap = FootballDataParser.parseStandingsJson(standingsJson)
                if (tableMap.isNotEmpty()) {
                    standingsByCompetition[code] = tableMap
                }
            } catch (e: FootballDataRateLimitException) {
                Log.w(TAG, "Throttle/rate limit reached while fetching standings for $code; continuing.", e)
                break
            } catch (e: Exception) {
                Log.w(TAG, "Standings unavailable for competition $code: ${e.message}")
            }
        }

        // Attach standings first so we can rank the strongest home favorites for H2H calls
        val withStandings = fixtures.map { fixture ->
            val table = standingsByCompetition[fixture.competitionCode].orEmpty()
            fixture.copy(
                homeStanding = table[fixture.homeTeamId],
                awayStanding = table[fixture.awayTeamId],
            )
        }

        val rankedForH2h = withStandings
            .sortedByDescending { FootballDataStatistics.computeThreeZeroStrengthScore(it) }
            .take(5)
            .map { it.matchId }
            .toSet()

        // 2. Fetch actual Head-to-Head results for top candidates within the response-header quota
        val h2hByMatchId = mutableMapOf<Int, List<RealHeadToHeadMatch>>()
        for (fixture in withStandings) {
            if (fixture.matchId !in rankedForH2h) continue
            if (requestsUsed >= MAX_REQUESTS_PER_SCAN) break
            try {
                requestsUsed++
                val h2hJson = executeGetWithThrottle(
                    "$BASE_URL/matches/${fixture.matchId}/head2head?limit=6",
                    apiKey,
                    maxWaitBeforeBreakMs = 6_000L,
                )
                h2hByMatchId[fixture.matchId] = FootballDataParser.parseHeadToHeadJson(h2hJson)
            } catch (e: FootballDataRateLimitException) {
                Log.w(TAG, "Throttle/rate limit reached while fetching H2H for match ${fixture.matchId}; using fetched data.", e)
                break
            } catch (e: Exception) {
                Log.w(TAG, "H2H unavailable for match ${fixture.matchId}: ${e.message}")
            }
        }

        withStandings.map { fixture ->
            fixture.copy(h2hMatches = h2hByMatchId[fixture.matchId].orEmpty())
        }
    }

    fun isApiKeyConfigured(): Boolean {
        val key = apiKeyProvider().trim()
        return key.isNotBlank() && key != FOOTBALL_DATA_DEFAULT_PLACEHOLDER
    }

    private fun requireConfiguredApiKey(): String {
        val key = apiKeyProvider().trim()
        if (key.isBlank() || key == FOOTBALL_DATA_DEFAULT_PLACEHOLDER) {
            throw IllegalStateException(
                "Football API key is not configured. Register for a free token at football-data.org and add FOOTBALL_DATA_API_KEY in AI Studio Secrets / GitHub Secrets, then rebuild."
            )
        }
        return key
    }

    private suspend fun executeGetWithThrottle(
        urlString: String,
        apiKey: String,
        maxWaitBeforeBreakMs: Long,
    ): String {
        val preWaitMs = rateLimiter.computePreRequestDelayMs()
        if (preWaitMs > 0L) {
            if (preWaitMs <= maxWaitBeforeBreakMs) {
                Log.d(TAG, "Throttling request for ${preWaitMs}ms per football-data.org headers")
                delay(preWaitMs)
            } else {
                throw FootballDataRateLimitException(
                    "Football API minute quota paused (${preWaitMs / 1000L}s until reset)."
                )
            }
        }

        return try {
            executeGet(urlString, apiKey)
        } catch (e: FootballDataRateLimitException) {
            val retryWaitMs = rateLimiter.computePreRequestDelayMs().coerceAtLeast(1_500L)
            if (retryWaitMs <= maxWaitBeforeBreakMs) {
                delay(retryWaitMs)
                executeGet(urlString, apiKey)
            } else {
                throw e
            }
        }
    }

    private suspend fun executeGet(urlString: String, apiKey: String): String {
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("X-Auth-Token", apiKey)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            val remaining = connection.getHeaderField("X-Requests-Available-Minute")?.toIntOrNull()
            val resetSeconds = connection.getHeaderField("X-RequestCounter-Reset")?.toIntOrNull()
            rateLimiter.updateFromHeaders(remaining, resetSeconds)

            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it)).use { reader -> reader.readText() }
            }.orEmpty()

            when {
                code in 200..299 -> body
                code == 401 || code == 403 -> throw IllegalStateException(
                    "Invalid or unauthorized FOOTBALL_DATA_API_KEY (HTTP $code). Verify your free token from football-data.org."
                )
                code == 429 -> throw FootballDataRateLimitException(
                    "Football API free-tier limit (10 requests/min) reached. Please wait a few seconds and tap Retry."
                )
                else -> {
                    val serverMsg = runCatching { JSONObject(body).optString("message") }.getOrNull().orEmpty()
                    throw IllegalStateException(
                        "Football API request failed (HTTP $code)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
                    )
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}

class FootballDataRateLimiter(
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private var availableMinute: Int? = null
    private var resetAtEpochMillis: Long = 0L

    suspend fun updateFromHeaders(
        requestsAvailableMinute: Int?,
        requestCounterResetSeconds: Int?,
    ) {
        mutex.withLock {
            val now = nowProvider()
            if (requestsAvailableMinute != null) {
                availableMinute = requestsAvailableMinute
            }
            if (requestCounterResetSeconds != null && requestCounterResetSeconds >= 0) {
                resetAtEpochMillis = now + (requestCounterResetSeconds * 1000L)
            }
        }
    }

    suspend fun computePreRequestDelayMs(): Long {
        return mutex.withLock {
            val remaining = availableMinute ?: return@withLock 0L
            val now = nowProvider()
            if (now >= resetAtEpochMillis) {
                // Window already reset on server
                availableMinute = null
                return@withLock 0L
            }
            val msUntilReset = (resetAtEpochMillis - now + 250L).coerceAtLeast(0L)
            when {
                remaining <= 0 -> msUntilReset
                remaining <= 2 -> (msUntilReset / (remaining + 1)).coerceIn(350L, 2_500L)
                else -> 0L
            }
        }
    }
}

class FootballDataRateLimitException(message: String) : IllegalStateException(message)

object FootballDataParser {

    fun shiftIsoDate(dateIso: String, deltaDays: Int): String {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val date = parser.parse(dateIso) ?: return dateIso
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            time = date
            add(Calendar.DAY_OF_YEAR, deltaDays)
        }
        return parser.format(cal.time)
    }

    fun isNonPlayableStatus(status: String): Boolean {
        return status.uppercase(Locale.US) in setOf("CANCELLED", "POSTPONED", "SUSPENDED", "AWARDED")
    }

    fun parseMatchesJson(
        rawJson: String,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<RealFootballFixture> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("matches") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val matchId = obj.optInt("id", 0)
                if (matchId <= 0) continue

                val competition = obj.optJSONObject("competition")
                val competitionCode = competition?.optString("code").orEmpty().trim()
                val competitionName = competition?.optString("name").orEmpty().ifBlank { "League Match" }
                val utcDate = obj.optString("utcDate").trim()
                val (localDate, kickoffDisplay) = formatUtcToLocalStrict(utcDate, timeZone) ?: continue

                val homeObj = obj.optJSONObject("homeTeam") ?: continue
                val awayObj = obj.optJSONObject("awayTeam") ?: continue
                val homeId = homeObj.optInt("id", 0)
                val awayId = awayObj.optInt("id", 0)
                val homeName = homeObj.optString("name").trim()
                val awayName = awayObj.optString("name").trim()
                if (homeName.isBlank() || awayName.isBlank()) continue
                val homeShort = homeObj.optString("shortName").trim().ifBlank { homeName }
                val awayShort = awayObj.optString("shortName").trim().ifBlank { awayName }

                val fullTime = obj.optJSONObject("score")?.optJSONObject("fullTime")
                val (homeGoals, awayGoals) = parseScorePair(fullTime)

                add(
                    RealFootballFixture(
                        matchId = matchId,
                        competitionCode = competitionCode,
                        competitionName = competitionName,
                        utcDateIso = utcDate,
                        localDateIso = localDate,
                        kickoffDisplay = kickoffDisplay,
                        status = obj.optString("status", "SCHEDULED").trim().uppercase(Locale.US),
                        homeTeamId = homeId,
                        homeTeamName = homeName,
                        homeShortName = homeShort,
                        awayTeamId = awayId,
                        awayTeamName = awayName,
                        awayShortName = awayShort,
                        fullTimeHomeGoals = homeGoals,
                        fullTimeAwayGoals = awayGoals,
                    )
                )
            }
        }
    }

    fun parseStandingsJson(rawJson: String): Map<Int, RealTeamStanding> {
        val root = JSONObject(rawJson)
        val standings = root.optJSONArray("standings") ?: return emptyMap()
        if (standings.length() == 0) return emptyMap()

        var chosenTable: JSONArray? = null
        for (i in 0 until standings.length()) {
            val item = standings.optJSONObject(i) ?: continue
            if (item.optString("type").equals("TOTAL", ignoreCase = true)) {
                chosenTable = item.optJSONArray("table")
                break
            }
            if (chosenTable == null) {
                chosenTable = item.optJSONArray("table")
            }
        }
        val table = chosenTable ?: return emptyMap()

        val result = mutableMapOf<Int, RealTeamStanding>()
        for (i in 0 until table.length()) {
            val row = table.optJSONObject(i) ?: continue
            val team = row.optJSONObject("team") ?: continue
            val teamId = team.optInt("id", 0)
            if (teamId <= 0) continue

            result[teamId] = RealTeamStanding(
                teamId = teamId,
                teamName = team.optString("shortName").ifBlank { team.optString("name") },
                position = row.optInt("position", 0),
                playedGames = row.optInt("playedGames", 0),
                won = row.optInt("won", 0),
                draw = row.optInt("draw", 0),
                lost = row.optInt("lost", 0),
                points = row.optInt("points", 0),
                goalsFor = row.optInt("goalsFor", 0),
                goalsAgainst = row.optInt("goalsAgainst", 0),
                goalDifference = row.optInt("goalDifference", 0),
                formRaw = if (row.isNull("form")) "" else row.optString("form").trim(),
            )
        }
        return result
    }

    fun parseHeadToHeadJson(rawJson: String): List<RealHeadToHeadMatch> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("matches") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                if (!obj.optString("status").equals("FINISHED", ignoreCase = true)) continue
                val homeObj = obj.optJSONObject("homeTeam") ?: continue
                val awayObj = obj.optJSONObject("awayTeam") ?: continue
                val fullTime = obj.optJSONObject("score")?.optJSONObject("fullTime") ?: continue
                val (homeGoals, awayGoals) = parseScorePair(fullTime)
                if (homeGoals == null || awayGoals == null) continue

                val utcDate = obj.optString("utcDate").trim()
                val homeName = homeObj.optString("shortName").ifBlank { homeObj.optString("name") }.trim()
                val awayName = awayObj.optString("shortName").ifBlank { awayObj.optString("name") }.trim()
                if (homeName.isBlank() || awayName.isBlank()) continue

                add(
                    RealHeadToHeadMatch(
                        utcDateIso = utcDate,
                        dateDisplay = formatUtcShortDate(utcDate),
                        homeTeamName = homeName,
                        awayTeamName = awayName,
                        homeGoals = homeGoals,
                        awayGoals = awayGoals,
                    )
                )
            }
        }.sortedByDescending { it.utcDateIso }.take(5)
    }

    private fun parseScorePair(fullTime: JSONObject?): Pair<Int?, Int?> {
        if (fullTime == null) return null to null
        val homeKey = when {
            fullTime.has("home") && !fullTime.isNull("home") -> "home"
            fullTime.has("homeTeam") && !fullTime.isNull("homeTeam") -> "homeTeam"
            else -> null
        }
        val awayKey = when {
            fullTime.has("away") && !fullTime.isNull("away") -> "away"
            fullTime.has("awayTeam") && !fullTime.isNull("awayTeam") -> "awayTeam"
            else -> null
        }
        val homeGoals = homeKey?.let { fullTime.optInt(it, -1) }?.takeIf { it >= 0 }
        val awayGoals = awayKey?.let { fullTime.optInt(it, -1) }?.takeIf { it >= 0 }
        return homeGoals to awayGoals
    }

    fun formatUtcToLocalStrict(utcDate: String, timeZone: TimeZone): Pair<String, String>? {
        val date = parseUtcTimestamp(utcDate) ?: return null
        val localDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            this.timeZone = timeZone
        }
        val kickoffFormat = SimpleDateFormat("dd MMM • HH:mm", Locale.US).apply {
            this.timeZone = timeZone
        }
        return localDateFormat.format(date) to kickoffFormat.format(date)
    }

    fun formatUtcToLocal(utcDate: String, timeZone: TimeZone): Pair<String, String> {
        return formatUtcToLocalStrict(utcDate, timeZone) ?: (utcDate.take(10) to utcDate.take(16))
    }

    fun formatUtcShortDate(utcDate: String): String {
        val date = parseUtcTimestamp(utcDate) ?: return utcDate.take(10)
        val fmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(date)
    }

    fun parseUtcTimestamp(utcDate: String): Date? {
        val trimmed = utcDate.trim()
        if (trimmed.isBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mmXXX",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(trimmed)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }
}

object FootballDataStatistics {

    fun computeFormPercentage(standing: RealTeamStanding?, defaultValue: Int): Int {
        if (standing == null) return defaultValue

        val letters = standing.formRaw
            .split(',', '-', ' ')
            .map { it.trim().uppercase(Locale.US) }
            .filter { it in setOf("W", "D", "L") }

        val recentFormScore = if (letters.isNotEmpty()) {
            // football-data.org lists form chronologically; give slightly higher weight to latest games
            var weightedSum = 0.0
            var totalWeight = 0.0
            letters.forEachIndexed { idx, letter ->
                val weight = 1.0 + idx * 0.2
                val score = when (letter) {
                    "W" -> 100.0
                    "D" -> 42.0
                    else -> 8.0
                }
                weightedSum += score * weight
                totalWeight += weight
            }
            weightedSum / totalWeight
        } else {
            null
        }

        val seasonPpgScore = if (standing.playedGames > 0) {
            val ppgRatio = standing.points.toDouble() / (standing.playedGames * 3.0)
            (ppgRatio * 100.0).coerceIn(5.0, 98.0)
        } else {
            null
        }

        val blended = when {
            recentFormScore != null && seasonPpgScore != null ->
                0.65 * recentFormScore + 0.35 * seasonPpgScore
            recentFormScore != null -> recentFormScore
            seasonPpgScore != null -> seasonPpgScore
            else -> defaultValue.toDouble()
        }
        return blended.roundToInt().coerceIn(8, 96)
    }

    fun formatRecentFormSummary(standing: RealTeamStanding?, isHome: Boolean): String {
        if (standing == null) {
            return if (isHome) {
                "Cup/international fixture • Current league table unavailable"
            } else {
                "Cup/international fixture • Current league table unavailable"
            }
        }
        val cleanForm = standing.formRaw
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("-")
        val posLabel = if (standing.position > 0) "Pos #${standing.position} • " else ""
        val formPrefix = if (cleanForm.isNotBlank()) "Last 5: $cleanForm • " else ""
        return "${posLabel}${formPrefix}${standing.points} pts (${standing.goalsFor} GF / ${standing.goalsAgainst} GA)"
    }

    fun formatH2hMatchResults(fixture: RealFootballFixture): List<String> {
        return fixture.h2hMatches.map { h2h ->
            "${h2h.dateDisplay}: ${h2h.homeTeamName} ${h2h.homeGoals}-${h2h.awayGoals} ${h2h.awayTeamName}"
        }
    }

    fun formatH2hSummary(fixture: RealFootballFixture): String {
        if (fixture.h2hMatches.isEmpty()) {
            return "No recent recorded meetings available between ${fixture.homeShortName} and ${fixture.awayShortName}."
        }
        var homeWins = 0
        var draws = 0
        var awayWins = 0
        val homeNorm = normalizeTeamName(fixture.homeTeamName)
        val homeShortNorm = normalizeTeamName(fixture.homeShortName)

        for (h2h in fixture.h2hMatches) {
            val h2hHomeNorm = normalizeTeamName(h2h.homeTeamName)
            val currentHomeWasHome = h2hHomeNorm == homeNorm ||
                h2hHomeNorm == homeShortNorm ||
                h2hHomeNorm.contains(homeShortNorm) ||
                homeShortNorm.contains(h2hHomeNorm)
            when {
                h2h.homeGoals == h2h.awayGoals -> draws++
                currentHomeWasHome && h2h.homeGoals > h2h.awayGoals -> homeWins++
                !currentHomeWasHome && h2h.awayGoals > h2h.homeGoals -> homeWins++
                else -> awayWins++
            }
        }
        return "Last ${fixture.h2hMatches.size} meetings: ${fixture.homeShortName} $homeWins W • $draws D • ${fixture.awayShortName} $awayWins W"
    }

    private val NON_MAINSTREAM_COMPETITION_REGEX = Regex(
        "\\b(women|woman|womens|fem|femenil|femenina|feminine|frauen|dames|kvinner|uwcl|wsl|nwsl|u17|u18|u19|u20|u21|u23|under\\s*19|under\\s*21|youth|juniors|primavera|reserve|reserves|friendly|friendlies|club\\s+friendly|amateur)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isMainstreamSeniorMenCompetition(
        leagueName: String,
        leagueSlug: String,
        homeName: String,
        awayName: String,
    ): Boolean {
        val slugLower = leagueSlug.lowercase(Locale.US)
        if (slugLower.contains("women") || slugLower.contains(".w.") || slugLower.endsWith(".w") ||
            slugLower.contains("uwcl") || slugLower.contains("wsl") || slugLower.contains("nwsl") ||
            slugLower.contains("friendly") || slugLower.contains("youth") ||
            slugLower.contains("u19") || slugLower.contains("u21")
        ) {
            return false
        }
        val combined = "$leagueName $homeName $awayName"
        if (NON_MAINSTREAM_COMPETITION_REGEX.containsMatchIn(combined)) return false
        if (Regex("\\b[Ww]\\b").containsMatchIn(leagueName) ||
            leagueName.contains("(W)", ignoreCase = true) ||
            homeName.contains("(W)", ignoreCase = true) ||
            awayName.contains("(W)", ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    fun hasVerifiedStatisticalBacking(fixture: RealFootballFixture): Boolean {
        // Never endorse an unranked lower-tier home side against a ranked away opponent
        if (fixture.homeStanding == null && fixture.awayStanding != null) return false
        return fixture.homeStanding != null || fixture.h2hMatches.isNotEmpty()
    }

    fun computeThreeZeroStrengthScore(fixture: RealFootballFixture): Double {
        val homeDefault = when {
            fixture.homeStanding == null && fixture.awayStanding != null -> 34
            else -> 50
        }
        val awayDefault = when {
            fixture.homeStanding != null && fixture.awayStanding == null -> 38
            else -> 50
        }

        val homeForm = computeFormPercentage(fixture.homeStanding, defaultValue = homeDefault)
        val awayForm = computeFormPercentage(fixture.awayStanding, defaultValue = awayDefault)
        val formEdge = (homeForm - awayForm).toDouble()

        val attackDefenseEdge = run {
            val h = fixture.homeStanding
            val a = fixture.awayStanding
            if (h != null && a != null && h.playedGames > 0 && a.playedGames > 0 &&
                (h.goalsFor > 0 || h.goalsAgainst > 0) && (a.goalsFor > 0 || a.goalsAgainst > 0)
            ) {
                val homeGfPg = h.goalsFor.toDouble() / h.playedGames
                val homeGaPg = h.goalsAgainst.toDouble() / h.playedGames
                val awayGfPg = a.goalsFor.toDouble() / a.playedGames
                val awayGaPg = a.goalsAgainst.toDouble() / a.playedGames
                (homeGfPg * 14.0) + (awayGaPg * 14.0) - (homeGaPg * 12.0) - (awayGfPg * 8.0)
            } else {
                0.0
            }
        }

        val tableGap = run {
            val hPos = fixture.homeStanding?.position ?: 0
            val aPos = fixture.awayStanding?.position ?: 0
            if (hPos > 0 && aPos > 0) (aPos - hPos) * 1.4 else 0.0
        }

        var h2hEdge = 0.0
        val homeShortNorm = normalizeTeamName(fixture.homeShortName)
        for (m in fixture.h2hMatches) {
            val h2hHomeNorm = normalizeTeamName(m.homeTeamName)
            val isHome = h2hHomeNorm.contains(homeShortNorm) || homeShortNorm.contains(h2hHomeNorm)
            val goalDiffForCurrentHome = if (isHome) m.homeGoals - m.awayGoals else m.awayGoals - m.homeGoals
            h2hEdge += when {
                goalDiffForCurrentHome >= 3 -> 7.0
                goalDiffForCurrentHome > 0 -> 3.0
                goalDiffForCurrentHome < 0 -> -4.0
                else -> 0.0
            }
        }

        return 55.0 + (formEdge * 0.45) + attackDefenseEdge + tableGap + h2hEdge
    }

    fun buildPredictionsFromRealFixtures(
        fixtures: List<RealFootballFixture>,
        dateIso: String,
    ): List<MatchPrediction> {
        val verifiedCandidates = fixtures
            .filter { hasVerifiedStatisticalBacking(it) && computeThreeZeroStrengthScore(it) >= 58.0 }
            .sortedByDescending { computeThreeZeroStrengthScore(it) }

        val rankedPool = if (verifiedCandidates.isNotEmpty()) {
            verifiedCandidates
        } else {
            fixtures
                .filterNot { it.homeStanding == null && it.awayStanding != null }
                .sortedByDescending { computeThreeZeroStrengthScore(it) }
        }

        val ranked = rankedPool.take(12)

        return ranked.map { fixture ->
            val rawStrength = computeThreeZeroStrengthScore(fixture)
            val safety = rawStrength.roundToInt().coerceIn(65, 95)
            val homeFormPct = computeFormPercentage(fixture.homeStanding, defaultValue = 62)
            val awayFormPct = computeFormPercentage(fixture.awayStanding, defaultValue = 42)
            MatchPrediction(
                id = fixture.predictionId,
                homeTeam = fixture.homeShortName,
                awayTeam = fixture.awayShortName,
                league = fixture.competitionName,
                kickoffTime = "$dateIso • ${fixture.kickoffDisplay}",
                predictedScore = MatchPrediction.STRICT_SCORE,
                safetyPercentage = safety,
                h2hSummary = formatH2hSummary(fixture),
                h2hMatchResults = formatH2hMatchResults(fixture),
                homeRecentForm = formatRecentFormSummary(fixture.homeStanding, isHome = true),
                awayRecentForm = formatRecentFormSummary(fixture.awayStanding, isHome = false),
                tipsterConsensus = "",
                breakdown = ConfidenceBreakdown(
                    h2hScore = 0,
                    homeFormScore = homeFormPct,
                    awayFormScore = awayFormPct,
                    awayVulnerabilityScore = (100 - awayFormPct).coerceIn(10, 95),
                    tipsterSignalScore = 0,
                    derivationFormulaSummary = "League standings, goal differential, and head-to-head stats (${fixture.source.title}).",
                ),
                predictionDateIso = dateIso,
                homeInsightText = buildTeamInsightParagraph(fixture.homeShortName, fixture.homeStanding),
                awayInsightText = buildTeamInsightParagraph(fixture.awayShortName, fixture.awayStanding),
                forecastSummary = buildMatchForecastParagraph(fixture, dateIso, safety),
            )
        }.sortedByDescending { it.safetyPercentage }
    }

    fun buildTeamInsightParagraph(teamName: String, standing: RealTeamStanding?): String {
        if (standing == null) {
            return "$teamName enters this cup or international fixture with knockout/tournament rotation; check recent head-to-head and matchday lineups."
        }
        val letters = standing.formRaw
            .split(',', '-', ' ')
            .map { it.trim().uppercase(Locale.US) }
            .filter { it in setOf("W", "D", "L") }

        val formParagraph = if (letters.isNotEmpty()) {
            val w = letters.count { it == "W" }
            val d = letters.count { it == "D" }
            val l = letters.count { it == "L" }
            "In the last ${letters.size} league matches, $teamName have won $w, drawn $d and lost $l."
        } else if (standing.position > 0) {
            "$teamName currently sit #${standing.position} in the league table with ${standing.points} points."
        } else {
            "$teamName hold a ${standing.won}W-${standing.draw}D-${standing.lost}L overall record this season."
        }

        val goalsParagraph = when {
            standing.playedGames > 0 && (standing.goalsFor > 0 || standing.goalsAgainst > 0) -> {
                "$teamName have scored ${standing.goalsFor} goals and conceded ${standing.goalsAgainst} goals across ${standing.playedGames} league matches (${standing.won}W-${standing.draw}D-${standing.lost}L)."
            }
            standing.playedGames > 0 -> {
                "$teamName have recorded ${standing.won} wins, ${standing.draw} draws and ${standing.lost} losses across ${standing.playedGames} matches."
            }
            else -> {
                "Season table stats are pending opening matchdays."
            }
        }

        return "$formParagraph\n\n$goalsParagraph"
    }

    fun buildMatchForecastParagraph(
        fixture: RealFootballFixture,
        dateIso: String,
        safetyPercentage: Int,
    ): String {
        val dateDisplay = PredictionArchiveManager.formatShortDate(dateIso)
        val timeOnly = fixture.kickoffDisplay.substringAfter("•", fixture.kickoffDisplay).trim()
        val h = fixture.homeStanding
        val a = fixture.awayStanding

        val goalsOutlook = if (h != null && a != null && h.playedGames > 0 && a.playedGames > 0 &&
            (h.goalsFor > 0 || h.goalsAgainst > 0) && (a.goalsFor > 0 || a.goalsAgainst > 0)
        ) {
            val expectedHomeGoals = (h.goalsFor.toDouble() / h.playedGames + a.goalsAgainst.toDouble() / a.playedGames) / 2.0
            val expectedAwayGoals = (a.goalsFor.toDouble() / a.playedGames + h.goalsAgainst.toDouble() / a.playedGames) / 2.0
            val totalExpected = expectedHomeGoals + expectedAwayGoals
            val ouSuggestion = if (totalExpected >= 2.35) "Over 2.5 goals" else "Under 2.5 goals"
            val bttsSuggestion = if (expectedAwayGoals < 0.95) "No" else "Yes"
            "Goal market trends point toward $ouSuggestion, with a $bttsSuggestion outlook for Both Teams to Score based on ${fixture.homeShortName}'s defensive record (${h.goalsAgainst} conceded in ${h.playedGames} games)."
        } else {
            "Statistical trends point toward Over 2.5 goals with a strong home clean-sheet bias (Both Teams to Score: No)."
        }

        return buildString {
            append("Statistical Forecast for this ${fixture.competitionName} match:\n\n")
            append("${fixture.homeShortName} host ${fixture.awayShortName} on $dateDisplay at $timeOnly.\n\n")
            append("Strict engine prediction: 3-0 (${fixture.homeShortName} home win • $safetyPercentage% confidence).\n\n")
            append("The likely winner is ${fixture.homeShortName}.\n\n")
            append(goalsOutlook)
        }
    }

    fun evaluateResults(
        predictions: List<MatchPrediction>,
        apiMatches: List<RealFootballFixture>,
    ): List<MatchResultUpdate> {
        val byPredictionId = apiMatches.associateBy { it.predictionId }
        val byNumericFdId = apiMatches.filter { it.idPrefix == "fd" }.associateBy { it.matchId }

        return predictions.map { prediction ->
            val numericFdId = prediction.id.removePrefix("fd_").toIntOrNull()
            val matched = byPredictionId[prediction.id]
                ?: (if (prediction.id.startsWith("fd_")) numericFdId?.let { byNumericFdId[it] } else null)
                ?: findByTeams(prediction, apiMatches)

            if (matched == null) {
                MatchResultUpdate(
                    id = prediction.id,
                    actualScore = null,
                    resultStatus = MatchResultStatus.PENDING,
                    resultNote = "Fixture result not yet available in live feed.",
                )
            } else {
                val status = matched.status.uppercase(Locale.US)
                val h = matched.fullTimeHomeGoals
                val a = matched.fullTimeAwayGoals

                when {
                    status in setOf("POSTPONED", "CANCELLED", "SUSPENDED") -> {
                        MatchResultUpdate(
                            id = prediction.id,
                            actualScore = null,
                            resultStatus = MatchResultStatus.POSTPONED,
                            resultNote = "Match ${status.lowercase(Locale.US)}.",
                        )
                    }
                    status == "FINISHED" && h != null && a != null -> {
                        val scoreText = "$h-$a"
                        val outcome = when {
                            h == 3 && a == 0 -> MatchResultStatus.EXACT_3_0
                            h > a -> MatchResultStatus.HOME_WIN
                            else -> MatchResultStatus.MISSED
                        }
                        val note = when (outcome) {
                            MatchResultStatus.EXACT_3_0 -> "Exact 3-0 home win landed ($scoreText)."
                            MatchResultStatus.HOME_WIN -> "Home team won $scoreText (predicted 3-0)."
                            MatchResultStatus.MISSED -> "Full-time score: $scoreText."
                            else -> "Full-time score: $scoreText."
                        }
                        MatchResultUpdate(
                            id = prediction.id,
                            actualScore = scoreText,
                            resultStatus = outcome,
                            resultNote = note,
                        )
                    }
                    status in setOf("IN_PLAY", "PAUSED", "HALFTIME") && h != null && a != null -> {
                        MatchResultUpdate(
                            id = prediction.id,
                            actualScore = "$h-$a",
                            resultStatus = MatchResultStatus.PENDING,
                            resultNote = "Match in progress ($h-$a).",
                        )
                    }
                    else -> {
                        MatchResultUpdate(
                            id = prediction.id,
                            actualScore = null,
                            resultStatus = MatchResultStatus.PENDING,
                            resultNote = "Match has not finished yet ($status).",
                        )
                    }
                }
            }
        }
    }

    private fun findByTeams(
        prediction: MatchPrediction,
        apiMatches: List<RealFootballFixture>,
    ): RealFootballFixture? {
        val targetHome = normalizeTeamName(prediction.homeTeam)
        val targetAway = normalizeTeamName(prediction.awayTeam)
        return apiMatches.firstOrNull { m ->
            teamsMatch(targetHome, m.homeTeamName, m.homeShortName) &&
                teamsMatch(targetAway, m.awayTeamName, m.awayShortName)
        }
    }

    fun teamsMatch(
        normalizedTarget: String,
        candidateFull: String,
        candidateShort: String,
    ): Boolean {
        if (normalizedTarget.isBlank()) return false
        val mFull = normalizeTeamName(candidateFull)
        val mShort = normalizeTeamName(candidateShort)
        if (mFull == normalizedTarget || mShort == normalizedTarget) return true
        if (normalizedTarget.length >= 4 && (mFull.contains(normalizedTarget) || mShort.contains(normalizedTarget))) return true
        if (mShort.length >= 4 && normalizedTarget.contains(mShort)) return true
        if (mFull.length >= 4 && normalizedTarget.contains(mFull)) return true
        return false
    }

    fun areSameFixture(a: RealFootballFixture, b: RealFootballFixture): Boolean {
        if (a.localDateIso.isNotBlank() && b.localDateIso.isNotBlank() && a.localDateIso != b.localDateIso) {
            return false
        }
        val aHome = normalizeTeamName(a.homeShortName.ifBlank { a.homeTeamName })
        val aAway = normalizeTeamName(a.awayShortName.ifBlank { a.awayTeamName })
        return teamsMatch(aHome, b.homeTeamName, b.homeShortName) &&
            teamsMatch(aAway, b.awayTeamName, b.awayShortName)
    }

    fun normalizeTeamName(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), " ")
            .replace(Regex("\\b(fc|cf|sc|ac|as|afc|fk|bk|if|sd|cd|ud|rc|rcd|sv|sk|nk)\\b"), " ")
            .replace(Regex("\\butd\\b"), "united")
            .replace(Regex("\\bman\\b"), "manchester")
            .replace(Regex("\\bst\\b"), "saint")
            .replace(Regex("\\bpsg\\b"), "paris saint germain")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
