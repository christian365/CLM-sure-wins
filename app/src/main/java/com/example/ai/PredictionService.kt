package com.example.ai

import android.util.Log
import com.example.model.ConfidenceBreakdown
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
        targetDateIso: String,
        targetDateDisplay: String,
    ): String

    suspend fun evaluatePastMatchesResultsJson(
        dateIso: String,
        dateDisplay: String,
        matches: List<MatchPrediction>,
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
                            "kickoffTime" to Schema.string(description = "Kickoff date and time in CAT/UTC matching the target date"),
                            "predictedScore" to Schema.string(description = "Must always be strictly 3-0"),
                            "safetyPercentage" to Schema.integer(description = "Overall 3-0 prediction confidence percentage from 65 to 96"),
                            "h2hResults" to Schema.array(
                                items = Schema.string(description = "Actual past H2H meeting with date/year and exact scoreline, e.g. '15 Mar 2026: Arsenal 3-0 Burnley'. Do NOT include percentages."),
                                description = "3 to 5 actual previous head-to-head match results with scores, without percentages",
                            ),
                            "h2hSummary" to Schema.string(description = "Brief factual H2H summary using match scores and wins/draws/losses without percentages"),
                            "homeRecentForm" to Schema.string(description = "Home team last 5 matches W/D/L sequence and goals scored/conceded"),
                            "awayRecentForm" to Schema.string(description = "Away team last 5 matches W/D/L sequence and goals scored/conceded"),
                            "homeFormPercentage" to Schema.integer(description = "Home team current form rating from 0 to 100"),
                            "awayFormPercentage" to Schema.integer(description = "Away team current form rating from 0 to 100"),
                        ),
                    ),
                    description = "List of 9 to 10 high-confidence football matches scheduled strictly on the requested date and predicted as 3-0 home wins",
                ),
            ),
        )
    }

    private val resultsSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "results" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "id" to Schema.string(description = "Exact fixture id from the input list"),
                            "actualScore" to Schema.string(description = "Full-time final score formatted as 'H-A' (e.g. '3-0', '2-1', '1-1'), or 'PENDING' if unavailable"),
                            "outcome" to Schema.enumeration(
                                values = listOf("EXACT_3_0", "HOME_WIN", "MISSED", "POSTPONED", "PENDING"),
                                description = "Match outcome relative to the 3-0 home win prediction",
                            ),
                            "resultNote" to Schema.string(description = "Concise match result summary note"),
                        ),
                    ),
                    description = "Evaluated match outcomes for the requested date",
                ),
            ),
        )
    }

    private val systemPrompt = content {
        text(
            "You are a quantitative football prediction pipeline specializing exclusively in 3-0 Home Win scorelines. " +
                "Every single match you output MUST strictly predict '3-0' for the home team and MUST be strictly specific to the single calendar date requested. " +
                "Provide actual Head-to-Head match results with scores (never percentages in H2H), current form strings and 0-100 form ratings for both home and away teams, " +
                "and overall 3-0 prediction confidence percentage. " +
                "Surface 10 strong candidate fixtures across major global and African football leagues (e.g., Premier League, La Liga, Bundesliga, Serie A, UEFA competitions, CAF Champions League, South African PSL, TNM Super League)."
        )
    }

    private fun buildPredictionConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = predictionSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun buildResultsConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = resultsSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryPredictionModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildPredictionConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt,
        )
    }

    private val fallbackPredictionModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildPredictionConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt,
        )
    }

    private val primaryResultsModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildResultsConfig(ThinkingLevel.LOW),
        )
    }

    private val fallbackResultsModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildResultsConfig(ThinkingLevel.MINIMAL),
        )
    }

    override suspend fun fetchRawThreeZeroPredictionsJson(
        targetDateIso: String,
        targetDateDisplay: String,
    ): String {
        val prompt = """
            Generate 10 high-conviction 3-0 home win football predictions strictly for date: $targetDateDisplay ($targetDateIso).
            Strict rules:
            1. DATE-SPECIFIC ONLY: Every fixture MUST be scheduled specifically on $targetDateDisplay ($targetDateIso). Do NOT include matches from yesterday or future dates.
            2. Format each kickoffTime with the date and kickoff time (e.g. "$targetDateIso • 19:45 CAT").
            3. Include the date "$targetDateIso" in each fixture id slug (e.g. "${targetDateIso}_teamA_teamB").
            4. Every fixture's predictedScore MUST strictly be "3-0".
            5. Rank fixtures from highest safetyPercentage (prediction confidence from 94% down to 72%).
            6. In h2hResults, list 3 to 5 actual previous head-to-head match results with date/month/year and exact final scoreline (e.g. "18 Feb 2026: Home 3-0 Away"). Do NOT include any percentages in h2hResults or h2hSummary.
            7. Provide homeFormPercentage (0-100, reflecting strong recent home form) and awayFormPercentage (0-100, reflecting away team's actual recent form), along with last 5 matches W/D/L sequence and goals in homeRecentForm and awayRecentForm.
        """.trimIndent()

        return runWithFallback(primaryPredictionModel, fallbackPredictionModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }
    }

    override suspend fun evaluatePastMatchesResultsJson(
        dateIso: String,
        dateDisplay: String,
        matches: List<MatchPrediction>,
    ): String {
        val fixtureLines = matches.joinToString("\n") { m ->
            "- id=\"${m.id}\" | ${m.homeTeam} vs ${m.awayTeam} | League: ${m.league} | Kickoff: ${m.kickoffTime} | Predicted: ${m.predictedScore}"
        }
        val prompt = """
            Verify the full-time match results for the following football fixtures scheduled on $dateDisplay ($dateIso).
            Fixtures:
            $fixtureLines

            Instructions:
            1. Return one result object per fixture using its exact input "id".
            2. Provide "actualScore" as "HomeGoals-AwayGoals" (e.g. "3-0", "2-0", "1-1") if the match has completed and the full-time result is known.
            3. If a match has not finished yet or its verified final score cannot be confirmed, set actualScore to "PENDING", outcome to "PENDING", and explain briefly in resultNote.
            4. Map outcome accurately:
               - "EXACT_3_0" if full-time score is 3-0
               - "HOME_WIN" if home team won by another scoreline (e.g. 2-0, 1-0, 3-1, 4-0)
               - "MISSED" if draw or away win
               - "POSTPONED" if postponed/cancelled
               - "PENDING" if final result is not yet confirmed
        """.trimIndent()

        return runWithFallback(primaryResultsModel, fallbackResultsModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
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
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        val preflightFailure = ensureAppCheckTokenReady()
        if (!preflightFailure.isNullOrBlank()) {
            Log.e(TAG, "App Check preflight failed: $preflightFailure")
            throw IllegalStateException("App Check verification failed: $preflightFailure")
        }
        try {
            try {
                return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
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
            return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if ("app check" in e.message.orEmpty().lowercase()) {
                val diagnostic = diagnoseAppCheckFailure()
                if (!diagnostic.isNullOrBlank()) {
                    Log.e(TAG, "App Check token diagnostic: $diagnostic", e)
                    throw IllegalStateException("${e.message} ($diagnostic)", e)
                }
            }
            throw e
        }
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
