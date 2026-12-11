package com.example.ai

import android.util.Log
import com.example.model.ConfidenceBreakdown
import com.example.model.MatchPrediction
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
import org.json.JSONObject

private const val TAG = "PredictionAiService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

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

interface PredictionEngine {
    suspend fun fetchRawThreeZeroPredictionsJson(
        onChunkProgress: (Int) -> Unit = {},
    ): String
}

class FirebaseAiPredictionEngine : PredictionEngine {

    private val predictionSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "matches" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "id" to Schema.string(description = "Unique slug identifier for the fixture"),
                            "homeTeam" to Schema.string(description = "Home football club name"),
                            "awayTeam" to Schema.string(description = "Away football club name"),
                            "league" to Schema.string(description = "Competition or domestic league name"),
                            "kickoffTime" to Schema.string(description = "Upcoming kickoff window in CAT/UTC"),
                            "predictedScore" to Schema.string(description = "Must always be strictly 3-0"),
                            "safetyPercentage" to Schema.integer(description = "Overall 3-0 home win safety percentage from 65 to 96"),
                            "h2hSummary" to Schema.string(description = "Concise Head-to-Head historical summary favoring a 3-0 home win"),
                            "homeRecentForm" to Schema.string(description = "Home team last 5 home matches form and goals scored/conceded"),
                            "awayRecentForm" to Schema.string(description = "Away team last 5 away matches form and goals scored/conceded"),
                            "tipsterConsensus" to Schema.string(description = "Aggregated online tipster & statistical model consensus signal"),
                            "h2hScore" to Schema.integer(description = "H2H dominance score 0-100"),
                            "homeFormScore" to Schema.integer(description = "Home attacking & clean-sheet form score 0-100"),
                            "awayVulnerabilityScore" to Schema.integer(description = "Away defensive vulnerability score 0-100"),
                            "tipsterSignalScore" to Schema.integer(description = "Aggregated online tipster consensus score 0-100"),
                            "derivationFormulaSummary" to Schema.string(description = "Clear explanation showing how the 4 weighted components produced safetyPercentage"),
                        ),
                    ),
                    description = "List of 9 to 10 high-confidence football matches strictly predicted as 3-0 home wins",
                ),
            ),
        )
    }

    private val systemPrompt = content {
        text(
            "You are CLM Sure Wins AI, a quantitative football prediction pipeline specializing exclusively in 3-0 Home Win scorelines. " +
                "Every single match you output MUST strictly predict '3-0' for the home team. " +
                "Cross-check Head-to-Head dominance (30% weight), recent home scoring & clean-sheet form (30% weight), " +
                "away defensive vulnerability on the road (20% weight), and aggregated online tipster consensus (20% weight) to compute safetyPercentage. " +
                "Surface 10 strong candidate fixtures across major global and African football leagues (e.g., Premier League, La Liga, Bundesliga, Serie A, UEFA competitions, CAF Champions League, South African PSL, TNM Super League)."
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = predictionSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt,
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt,
        )
    }

    override suspend fun fetchRawThreeZeroPredictionsJson(
        onChunkProgress: (Int) -> Unit,
    ): String {
        val prompt = """
            Generate 10 high-conviction 3-0 home win football predictions for today's and upcoming fixtures.
            Strict rules:
            1. Every fixture's predictedScore MUST strictly be "3-0".
            2. Rank fixtures from highest safetyPercentage (e.g., 94%) down to 72%.
            3. Provide realistic, football-accurate H2H records, recent 5-match home/away form strings with goals for/against, and aggregated tipster signals.
            4. Ensure safetyPercentage aligns mathematically with the 4 component scores:
               safetyPercentage ≈ round(0.30*h2hScore + 0.30*homeFormScore + 0.20*awayVulnerabilityScore + 0.20*tipsterSignalScore).
            5. In derivationFormulaSummary, show the exact weighted arithmetic so users can audit how the percentage was derived.
        """.trimIndent()

        return runWithFallback { model ->
            var chunkCount = 0
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    chunkCount++
                    onChunkProgress(chunkCount)
                }
            }
            buffer.toString()
        }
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
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }
}

object PredictionJsonParser {
    fun parse(rawJson: String): List<MatchPrediction> {
        val root = JSONObject(rawJson)
        val array = root.getJSONArray("matches")
        val items = mutableListOf<MatchPrediction>()

        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val h2hScore = obj.optInt("h2hScore", 80).coerceIn(40, 99)
            val homeFormScore = obj.optInt("homeFormScore", 82).coerceIn(40, 99)
            val awayVulnScore = obj.optInt("awayVulnerabilityScore", 76).coerceIn(40, 99)
            val tipsterScore = obj.optInt("tipsterSignalScore", 80).coerceIn(40, 99)

            val rawSafety = obj.optInt(
                "safetyPercentage",
                ((h2hScore * 0.30) + (homeFormScore * 0.30) + (awayVulnScore * 0.20) + (tipsterScore * 0.20)).toInt(),
            ).coerceIn(50, 98)

            items.add(
                MatchPrediction(
                    id = obj.optString("id").ifBlank { "match_${i + 1}" },
                    homeTeam = obj.getString("homeTeam"),
                    awayTeam = obj.getString("awayTeam"),
                    league = obj.optString("league", "Premier Division"),
                    kickoffTime = obj.optString("kickoffTime", "Today • 19:45 CAT"),
                    predictedScore = MatchPrediction.STRICT_SCORE,
                    safetyPercentage = rawSafety,
                    h2hSummary = obj.optString("h2hSummary"),
                    homeRecentForm = obj.optString("homeRecentForm"),
                    awayRecentForm = obj.optString("awayRecentForm"),
                    tipsterConsensus = obj.optString("tipsterConsensus"),
                    breakdown = ConfidenceBreakdown(
                        h2hScore = h2hScore,
                        homeFormScore = homeFormScore,
                        awayVulnerabilityScore = awayVulnScore,
                        tipsterSignalScore = tipsterScore,
                        derivationFormulaSummary = obj.optString("derivationFormulaSummary"),
                    ),
                )
            )
        }

        return items.sortedByDescending { it.safetyPercentage }
    }
}
