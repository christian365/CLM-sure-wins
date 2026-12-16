package com.example.ai

import android.util.Log
import com.example.data.ESPN_SOCCER_SOURCE
import com.example.data.FOOTBALL_DATA_SOURCE
import com.example.data.FootballDataSource
import com.example.data.FootballDataStatistics
import com.example.data.MultiSourceFootballDataClient
import com.example.data.RealFootballFixture
import com.example.model.ConfidenceBreakdown
import com.example.model.GroundingSource
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MatchResultUpdate
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "PredictionService"
private const val PRIMARY_TIMEOUT_MS = 20_000L
private const val FALLBACK_TIMEOUT_MS = 20_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class VerifiedPredictionsResult(
    val predictions: List<MatchPrediction>,
    val groundingSources: List<GroundingSource> = emptyList(),
)

interface PredictionEngine {
    suspend fun fetchVerifiedThreeZeroPredictions(
        targetDateIso: String,
        targetDateDisplay: String,
    ): VerifiedPredictionsResult

    suspend fun evaluatePastMatchesResults(
        dateIso: String,
        dateDisplay: String,
        matches: List<MatchPrediction>,
    ): List<MatchResultUpdate>
}

class FirebaseAiPredictionEngine(
    private val footballDataSource: FootballDataSource = MultiSourceFootballDataClient(),
) : PredictionEngine {

    private val rankingSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "rankings" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "id" to Schema.string(description = "Exact fixture id from the input list, e.g. fd_12345 or espn_67890"),
                            "safetyPercentage" to Schema.integer(description = "Strict 3-0 home win prediction confidence percentage from 65 to 96"),
                            "h2hSummary" to Schema.string(description = "Concise factual H2H summary using match scorelines and win/draw counts without percentages"),
                        ),
                    ),
                    description = "Top 12 (or fewer) verified fixtures ranked highest to lowest for a strict 3-0 home win",
                ),
            ),
        )
    }

    private val rankingSystemPrompt = content {
        text(
            "You are a football quantitative analyst ranking REAL scheduled fixtures for strict 3-0 home win probability. " +
                "Evaluate ONLY the provided fixture IDs from the live match feeds. " +
                "Do NOT invent teams or scores, and do NOT include percentages inside h2hSummary."
        )
    }

    private fun buildRankingJsonConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = rankingSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryRankingModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildRankingJsonConfig(ThinkingLevel.LOW),
            systemInstruction = rankingSystemPrompt,
        )
    }

    private val fallbackRankingModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildRankingJsonConfig(ThinkingLevel.MINIMAL),
            systemInstruction = rankingSystemPrompt,
        )
    }

    override suspend fun fetchVerifiedThreeZeroPredictions(
        targetDateIso: String,
        targetDateDisplay: String,
    ): VerifiedPredictionsResult {
        // 1. Load real fixtures strictly for targetDateIso across all configured global feeds
        val realFixtures = footballDataSource.fetchMatchesForDate(
            dateIso = targetDateIso,
            excludeNonPlayable = true,
        )
        if (realFixtures.isEmpty()) {
            throw IllegalStateException(
                "No scheduled football fixtures were found on $targetDateDisplay ($targetDateIso) across global match feeds."
            )
        }

        // 2. Enrich with real league standings/form and real head-to-head results
        val enrichedFixtures = footballDataSource.enrichWithStandingsAndH2h(
            fixtures = realFixtures,
            dateIso = targetDateIso,
        )
        val verifiedShortlist = enrichedFixtures
            .filter { FootballDataStatistics.hasVerifiedStatisticalBacking(it) && FootballDataStatistics.computeThreeZeroStrengthScore(it) >= 58.0 }
            .sortedByDescending { FootballDataStatistics.computeThreeZeroStrengthScore(it) }
        val shortlisted = (if (verifiedShortlist.isNotEmpty()) {
            verifiedShortlist
        } else {
            enrichedFixtures
                .filterNot { it.homeStanding == null && it.awayStanding != null }
                .sortedByDescending { FootballDataStatistics.computeThreeZeroStrengthScore(it) }
        }).take(15)

        val baselinePredictions = FootballDataStatistics.buildPredictionsFromRealFixtures(
            fixtures = shortlisted,
            dateIso = targetDateIso,
        )

        // 3. Optionally refine confidence % & H2H commentary with Firebase AI (no paid search tool).
        // Real teams, kickoff times, H2H scorelines, and form bars always remain locked to live fixture feeds.
        val refinedPredictions = try {
            refineRankingsWithFirebaseAi(
                targetDateIso = targetDateIso,
                targetDateDisplay = targetDateDisplay,
                fixtures = shortlisted,
                baseline = baselinePredictions,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "AI confidence refinement unavailable (${e.message}); using real statistical rankings.")
            baselinePredictions
        }

        val contributedSources = realFixtures
            .map { it.source }
            .distinctBy { it.uri }
            .ifEmpty { listOf(FOOTBALL_DATA_SOURCE, ESPN_SOCCER_SOURCE) }

        return VerifiedPredictionsResult(
            predictions = refinedPredictions,
            groundingSources = contributedSources,
        )
    }

    override suspend fun evaluatePastMatchesResults(
        dateIso: String,
        dateDisplay: String,
        matches: List<MatchPrediction>,
    ): List<MatchResultUpdate> {
        if (matches.isEmpty()) return emptyList()
        val apiMatches = footballDataSource.fetchMatchesForDate(
            dateIso = dateIso,
            excludeNonPlayable = false,
        )
        return FootballDataStatistics.evaluateResults(
            predictions = matches,
            apiMatches = apiMatches,
        )
    }

    private suspend fun refineRankingsWithFirebaseAi(
        targetDateIso: String,
        targetDateDisplay: String,
        fixtures: List<RealFootballFixture>,
        baseline: List<MatchPrediction>,
    ): List<MatchPrediction> {
        val baselineById = baseline.associateBy { it.id }
        val fixtureContext = fixtures.joinToString("\n") { f ->
            val id = f.predictionId
            val hStand = f.homeStanding?.let {
                "Pos#${it.position}, ${it.playedGames}P ${it.won}W-${it.draw}D-${it.lost}L, ${it.points}pts, GF:${it.goalsFor} GA:${it.goalsAgainst}, Form:${it.formRaw}"
            } ?: "No table data"
            val aStand = f.awayStanding?.let {
                "Pos#${it.position}, ${it.playedGames}P ${it.won}W-${it.draw}D-${it.lost}L, ${it.points}pts, GF:${it.goalsFor} GA:${it.goalsAgainst}, Form:${it.formRaw}"
            } ?: "No table data"
            val h2hText = FootballDataStatistics.formatH2hMatchResults(f)
                .ifEmpty { listOf("None recorded") }
                .joinToString(" | ")
            "- id=\"$id\" | ${f.homeShortName} vs ${f.awayShortName} (${f.competitionName}, ${f.kickoffDisplay}) | Home[$hStand] | Away[$aStand] | H2H[$h2hText]"
        }

        val prompt = """
            Analyze these REAL football fixtures scheduled on $targetDateDisplay ($targetDateIso) and rank up to 12 strongest home favorites for a strict 3-0 home win:
            $fixtureContext

            Rules:
            - Output ONLY ids from the input list above.
            - Set safetyPercentage between 65 and 95 reflecting how realistic a clean-sheet 3-0 home win is from the standings, goals scored/conceded, form, and H2H results above.
            - Write h2hSummary using factual counts and scorelines only (NO percentages).
        """.trimIndent()

        val rawJson = runWithFallback(
            primary = primaryRankingModel,
            fallback = fallbackRankingModel,
            primaryTimeoutMs = PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = FALLBACK_TIMEOUT_MS,
        ) { model ->
            streamContentText(model, prompt)
        }
        if (rawJson.isBlank()) return baseline

        val root = JSONObject(rawJson)
        val array = root.optJSONArray("rankings") ?: return baseline
        val merged = mutableListOf<MatchPrediction>()
        val seenIds = mutableSetOf<String>()

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val realMatch = baselineById[id] ?: continue
            if (!seenIds.add(id)) continue

            val aiConfidence = obj.optInt("safetyPercentage", realMatch.safetyPercentage).coerceIn(65, 96)
            val aiH2hSummary = obj.optString("h2hSummary").trim()
                .takeIf { it.isNotBlank() && '%' !in it }
                ?: realMatch.h2hSummary

            merged.add(
                realMatch.copy(
                    safetyPercentage = aiConfidence,
                    h2hSummary = aiH2hSummary,
                )
            )
        }

        // Fill any remaining real fixtures up to 12 if AI returned fewer
        if (merged.size < baseline.size) {
            for (item in baseline) {
                if (item.id !in seenIds && merged.size < 12) {
                    merged.add(item)
                }
            }
        }

        return if (merged.isEmpty()) baseline else merged.sortedByDescending { it.safetyPercentage }.take(12)
    }

    private suspend fun streamContentText(model: GenerativeModel, prompt: String): String {
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
            }
        }
        return buffer.toString()
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        primaryTimeoutMs: Long,
        fallbackTimeoutMs: Long,
        block: suspend (GenerativeModel) -> T,
    ): T {
        val preflightFailure = ensureAppCheckTokenReady()
        if (!preflightFailure.isNullOrBlank()) {
            throw IllegalStateException("App Check verification unavailable: $preflightFailure")
        }
        try {
            return withTimeout(primaryTimeoutMs) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${primaryTimeoutMs}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(fallbackTimeoutMs) { block(fallback) }
    }
}

object PredictionJsonParser {
    fun parse(rawJson: String, dateIso: String = ""): List<MatchPrediction> {
        val root = JSONObject(rawJson)
        val array = root.getJSONArray("matches")
        val items = mutableListOf<MatchPrediction>()

        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val homeFormScore = obj.optInt(
                "homeFormPercentage",
                obj.optInt("homeFormScore", 82),
            ).coerceIn(10, 99)

            val hasAwayForm = obj.has("awayFormPercentage") || obj.has("awayFormScore")
            val awayVulnScore = obj.optInt("awayVulnerabilityScore", 65).coerceIn(1, 99)
            val awayFormScore = if (hasAwayForm) {
                obj.optInt("awayFormPercentage", obj.optInt("awayFormScore", 38)).coerceIn(5, 95)
            } else {
                (100 - awayVulnScore).coerceIn(15, 85)
            }

            val rawSafety = obj.optInt("safetyPercentage", 80).coerceIn(50, 98)

            val h2hArray = obj.optJSONArray("h2hResults") ?: JSONArray()
            val h2hList = buildList {
                for (j in 0 until h2hArray.length()) {
                    val entry = h2hArray.optString(j).trim()
                    if (entry.isNotBlank()) add(entry)
                }
            }

            val fallbackId = if (dateIso.isNotBlank()) "${dateIso}_match_${i + 1}" else "match_${i + 1}"
            items.add(
                MatchPrediction(
                    id = obj.optString("id").ifBlank { fallbackId },
                    homeTeam = obj.getString("homeTeam"),
                    awayTeam = obj.getString("awayTeam"),
                    league = obj.optString("league", "Premier Division"),
                    kickoffTime = obj.optString("kickoffTime", "Today • 19:45 CAT"),
                    predictedScore = MatchPrediction.STRICT_SCORE,
                    safetyPercentage = rawSafety,
                    h2hSummary = obj.optString("h2hSummary"),
                    h2hMatchResults = h2hList,
                    homeRecentForm = obj.optString("homeRecentForm"),
                    awayRecentForm = obj.optString("awayRecentForm"),
                    tipsterConsensus = obj.optString("tipsterConsensus"),
                    breakdown = ConfidenceBreakdown(
                        h2hScore = obj.optInt("h2hScore", 0),
                        homeFormScore = homeFormScore,
                        awayFormScore = awayFormScore,
                        awayVulnerabilityScore = awayVulnScore,
                        tipsterSignalScore = obj.optInt("tipsterSignalScore", 0),
                        derivationFormulaSummary = obj.optString("derivationFormulaSummary"),
                    ),
                    predictionDateIso = dateIso,
                )
            )
        }

        return items.sortedByDescending { it.safetyPercentage }
    }
}

object MatchResultJsonParser {
    private val SCORE_REGEX = Regex("^(\\d+)\\s*[-:]\\s*(\\d+)$")

    fun parse(rawJson: String): List<MatchResultUpdate> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("results") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("id").trim()
                if (id.isBlank()) continue
                val rawScore = obj.optString("actualScore").trim()
                val outcomeStr = obj.optString("outcome").trim().uppercase()
                val note = obj.optString("resultNote").trim()

                val scoreMatch = SCORE_REGEX.matchEntire(rawScore)
                val normalizedScore = if (scoreMatch != null) {
                    "${scoreMatch.groupValues[1]}-${scoreMatch.groupValues[2]}"
                } else {
                    null
                }

                val status = when {
                    outcomeStr == "POSTPONED" -> MatchResultStatus.POSTPONED
                    outcomeStr == "PENDING" || rawScore.equals("PENDING", ignoreCase = true) -> MatchResultStatus.PENDING
                    scoreMatch != null -> {
                        val h = scoreMatch.groupValues[1].toIntOrNull() ?: 0
                        val a = scoreMatch.groupValues[2].toIntOrNull() ?: 0
                        when {
                            h == 3 && a == 0 -> MatchResultStatus.EXACT_3_0
                            h > a -> MatchResultStatus.HOME_WIN
                            else -> MatchResultStatus.MISSED
                        }
                    }
                    outcomeStr == "EXACT_3_0" -> MatchResultStatus.EXACT_3_0
                    outcomeStr == "HOME_WIN" -> MatchResultStatus.HOME_WIN
                    outcomeStr == "MISSED" -> MatchResultStatus.MISSED
                    else -> MatchResultStatus.PENDING
                }

                add(
                    MatchResultUpdate(
                        id = id,
                        actualScore = normalizedScore,
                        resultStatus = status,
                        resultNote = note,
                    )
                )
            }
        }
    }
}
