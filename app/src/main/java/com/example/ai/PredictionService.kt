package com.example.ai

import android.util.Log
import com.example.model.ConfidenceBreakdown
import com.example.model.GroundingSource
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MatchResultUpdate
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerateContentResponse
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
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
private const val SEARCH_PRIMARY_TIMEOUT_MS = 25_000L
private const val SEARCH_FALLBACK_TIMEOUT_MS = 25_000L
private const val FORMAT_PRIMARY_TIMEOUT_MS = 18_000L
private const val FORMAT_FALLBACK_TIMEOUT_MS = 20_000L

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

data class GroundedPredictionPayload(
    val rawJson: String,
    val groundingSources: List<GroundingSource> = emptyList(),
)

interface PredictionEngine {
    suspend fun fetchGroundedThreeZeroPredictionsJson(
        targetDateIso: String,
        targetDateDisplay: String,
    ): GroundedPredictionPayload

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
                            "homeTeam" to Schema.string(description = "Verified Home football club name"),
                            "awayTeam" to Schema.string(description = "Verified Away football club name"),
                            "league" to Schema.string(description = "Competition or domestic league name"),
                            "kickoffTime" to Schema.string(description = "Verified kickoff date and time matching the target date"),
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
                    description = "Verified football matches scheduled strictly on the requested date and predicted as 3-0 home wins",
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

    private val formatterSystemPrompt = content {
        text(
            "You are a strict structured JSON formatter for football predictions. " +
                "Convert ONLY the verified fixtures or verified match scores present in the provided search report. " +
                "NEVER invent, add, or guess teams, dates, H2H results, or scores that are not explicitly in the provided search report."
        )
    }

    private fun buildSearchConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun buildPredictionJsonConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = predictionSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun buildResultsJsonConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = resultsSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primarySearchModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildSearchConfig(ThinkingLevel.LOW),
            tools = listOf(Tool.googleSearch()),
        )
    }

    private val fallbackSearchModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildSearchConfig(ThinkingLevel.MINIMAL),
            tools = listOf(Tool.googleSearch()),
        )
    }

    private val primaryPredictionJsonModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildPredictionJsonConfig(ThinkingLevel.MINIMAL),
            systemInstruction = formatterSystemPrompt,
        )
    }

    private val fallbackPredictionJsonModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildPredictionJsonConfig(ThinkingLevel.LOW),
            systemInstruction = formatterSystemPrompt,
        )
    }

    private val primaryResultsJsonModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildResultsJsonConfig(ThinkingLevel.MINIMAL),
            systemInstruction = formatterSystemPrompt,
        )
    }

    private val fallbackResultsJsonModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildResultsJsonConfig(ThinkingLevel.LOW),
            systemInstruction = formatterSystemPrompt,
        )
    }

    override suspend fun fetchGroundedThreeZeroPredictionsJson(
        targetDateIso: String,
        targetDateDisplay: String,
    ): GroundedPredictionPayload {
        // Step 1: Grounded Google Search for REAL fixtures scheduled strictly on targetDateDisplay
        val searchPrompt = """
            Use Google Search to check live football (soccer) match schedules for the exact date: $targetDateDisplay ($targetDateIso).
            Search real match schedules from BBC Sport, ESPN, Flashscore, Sofascore, LiveScore, UEFA, or CAF for fixtures kicking off specifically on $targetDateDisplay ($targetDateIso).

            CRITICAL ACCURACY RULES:
            1. ONLY include REAL football fixtures verified in live search results to be scheduled on $targetDateDisplay ($targetDateIso).
            2. NEVER invent, guess, or fabricate matches, teams, kickoff times, H2H results, or recent form.
            3. Double-check the exact kickoff date of every match — exclude matches from yesterday, tomorrow, or any other date.
            4. Look across active leagues playing on $targetDateDisplay ($targetDateIso) (e.g., Premier League, Championship, La Liga, Bundesliga, Serie A, Ligue 1, Eredivisie, Primeira Liga, UEFA/CAF club or international matches, South African PSL, TNM Super League).
            5. Select up to 10 strongest home-favorite matches (or fewer if fewer real fixtures exist on this date) suitable for a strict 3-0 home win prediction, ranked highest to lowest confidence (65% to 95%).
            6. For each verified match on $targetDateDisplay ($targetDateIso), list:
               - Home Team vs Away Team
               - Competition / League
               - Kickoff date ($targetDateIso) and kickoff time
               - Confidence percentage (65-95)
               - 3 to 5 actual past Head-to-Head match results with date/year and scoreline (NO percentages in H2H)
               - Home team recent last-5 form (W/D/L and 0-100 rating)
               - Away team recent last-5 form (W/D/L and 0-100 rating)
            7. If no verified football fixtures can be confirmed for $targetDateDisplay ($targetDateIso), output ONLY: NO_VERIFIED_FIXTURES_FOUND
        """.trimIndent()

        val searchResponse = runWithFallback(
            primary = primarySearchModel,
            fallback = fallbackSearchModel,
            primaryTimeoutMs = SEARCH_PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = SEARCH_FALLBACK_TIMEOUT_MS,
        ) { model ->
            model.generateContent(searchPrompt)
        }

        val groundedText = searchResponse.text.orEmpty().trim()
        if (groundedText.isBlank() || "NO_VERIFIED_FIXTURES_FOUND" in groundedText) {
            throw IllegalStateException(
                "No verified live football fixtures were found scheduled for $targetDateDisplay ($targetDateIso)."
            )
        }

        val groundingMetadata = searchResponse.candidates.firstOrNull()?.groundingMetadata
        val groundingSources = extractGroundingSources(searchResponse)
        val hasGroundingEvidence = groundingSources.isNotEmpty() ||
            !groundingMetadata?.webSearchQueries.isNullOrEmpty()
        if (!hasGroundingEvidence) {
            Log.w(TAG, "Search response lacked grounding metadata for $targetDateIso; rejecting ungrounded fixtures.")
            throw IllegalStateException(
                "Live schedule search could not confirm fixtures for $targetDateDisplay ($targetDateIso). Please tap Retry."
            )
        }

        // Step 2: Convert ONLY the grounded search findings into strict JSON schema
        val formatPrompt = """
            Convert ONLY the verified football fixtures for $targetDateDisplay ($targetDateIso) from the live search report below into the JSON schema.
            Rules:
            - Include ONLY fixtures explicitly named in the search report below. Do NOT invent or pad with extra matches.
            - Set every id using "${targetDateIso}_home_away".
            - Every predictedScore MUST be "3-0".
            - h2hResults must contain actual scorelines from the report without percentages.
            - Rank from highest safetyPercentage descending.

            Live Search Report:
            $groundedText
        """.trimIndent()

        val rawJson = runWithFallback(
            primary = primaryPredictionJsonModel,
            fallback = fallbackPredictionJsonModel,
            primaryTimeoutMs = FORMAT_PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = FORMAT_FALLBACK_TIMEOUT_MS,
        ) { model ->
            streamContentText(model, formatPrompt)
        }

        return GroundedPredictionPayload(
            rawJson = rawJson,
            groundingSources = groundingSources,
        )
    }

    override suspend fun evaluatePastMatchesResultsJson(
        dateIso: String,
        dateDisplay: String,
        matches: List<MatchPrediction>,
    ): String {
        val fixtureLines = matches.joinToString("\n") { m ->
            "- id=\"${m.id}\" | ${m.homeTeam} vs ${m.awayTeam} | League: ${m.league} | Kickoff: ${m.kickoffTime} | Predicted: ${m.predictedScore}"
        }

        // Step 1: Google Search for actual verified full-time scores
        val searchPrompt = """
            Use Google Search to check the ACTUAL verified full-time final scores for these football fixtures on $dateDisplay ($dateIso):
            $fixtureLines

            Rules:
            - Report the exact verified full-time score "HomeGoals-AwayGoals" for each fixture from live results.
            - If a match has not finished yet, was postponed, or its official final score cannot be verified in Google Search, mark it explicitly as PENDING (or POSTPONED if confirmed postponed).
            - NEVER guess a score. Include the exact fixture id for every item.
        """.trimIndent()

        val searchResponse = runWithFallback(
            primary = primarySearchModel,
            fallback = fallbackSearchModel,
            primaryTimeoutMs = SEARCH_PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = SEARCH_FALLBACK_TIMEOUT_MS,
        ) { model ->
            model.generateContent(searchPrompt)
        }

        val groundedResultsText = searchResponse.text.orEmpty().trim()
        if (groundedResultsText.isBlank()) {
            throw IllegalStateException("Could not verify live match results for $dateDisplay.")
        }

        // Step 2: Convert verified scores into strict JSON schema
        val formatPrompt = """
            Convert ONLY the verified match results below into the JSON schema, matching every exact input "id":
            $fixtureLines

            Outcome mapping:
            - "EXACT_3_0" if full-time score is 3-0
            - "HOME_WIN" if home team won by another scoreline
            - "MISSED" if draw or away win
            - "POSTPONED" if postponed/cancelled
            - "PENDING" if final result is unconfirmed or not finished

            Verified Results Report:
            $groundedResultsText
        """.trimIndent()

        return runWithFallback(
            primary = primaryResultsJsonModel,
            fallback = fallbackResultsJsonModel,
            primaryTimeoutMs = FORMAT_PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = FORMAT_FALLBACK_TIMEOUT_MS,
        ) { model ->
            streamContentText(model, formatPrompt)
        }
    }

    private fun extractGroundingSources(response: GenerateContentResponse): List<GroundingSource> {
        val chunks = response.candidates.firstOrNull()?.groundingMetadata?.groundingChunks ?: return emptyList()
        return chunks.mapNotNull { chunk ->
            val web = chunk.web ?: return@mapNotNull null
            val title = web.title?.trim().orEmpty()
            val uri = web.uri?.trim().orEmpty()
            if (title.isBlank() && uri.isBlank()) {
                null
            } else {
                GroundingSource(
                    title = title.ifBlank { uri },
                    uri = uri,
                )
            }
        }.distinctBy { it.uri.ifBlank { it.title } }.take(6)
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
            Log.e(TAG, "App Check preflight failed: $preflightFailure")
            throw IllegalStateException("App Check verification failed: $preflightFailure")
        }
        try {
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
