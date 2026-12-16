package com.example.data

import com.example.model.ConfidenceBreakdown
import com.example.model.DailyPredictionRecord
import com.example.model.GroundingSource
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MatchResultUpdate
import com.example.model.MonthlyArchiveState
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

object PredictionArchiveManager {

    const val CURRENT_ENGINE_VERSION = 2

    fun todayIso(
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            this.timeZone = timeZone
        }
        return sdf.format(Date(nowMillis))
    }

    fun yesterdayIso(
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            this.timeZone = timeZone
        }
        return sdf.format(cal.time)
    }

    fun addOneMonthIso(dateIso: String): String {
        val parsed = parseIsoDate(dateIso) ?: return dateIso
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            time = parsed
            add(Calendar.MONTH, 1)
        }
        return formatUtcIso(cal.time)
    }

    fun daysBetween(startIso: String, endIso: String): Long {
        val start = parseIsoDate(startIso) ?: return 0L
        val end = parseIsoDate(endIso) ?: return 0L
        return TimeUnit.MILLISECONDS.toDays(end.time - start.time)
    }

    fun formatDisplayDate(dateIso: String): String {
        val parsed = parseIsoDate(dateIso) ?: return dateIso
        val sdf = SimpleDateFormat("EEE, dd MMM yyyy", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(parsed)
    }

    fun formatShortDate(dateIso: String): String {
        val parsed = parseIsoDate(dateIso) ?: return dateIso
        val sdf = SimpleDateFormat("dd MMM yyyy", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(parsed)
    }

    /**
     * Retains daily predictions & results for at least one full month (from [cycleStartDateIso]
     * until [nextResetDateIso] = cycleStart + 1 month), then restarts cleanly once that month ends.
     */
    fun applyMonthlyRollover(
        archive: MonthlyArchiveState,
        todayIso: String,
    ): MonthlyArchiveState {
        if (archive.cycleStartDateIso.isBlank()) {
            val nextReset = addOneMonthIso(todayIso)
            return archive.copy(
                cycleStartDateIso = todayIso,
                nextResetDateIso = nextReset,
                days = archive.days.sortedByDescending { it.dateIso },
            )
        }

        val effectiveReset = archive.nextResetDateIso.ifBlank {
            addOneMonthIso(archive.cycleStartDateIso)
        }

        val cycleCompleted = todayIso >= effectiveReset
        return if (cycleCompleted) {
            val newReset = addOneMonthIso(todayIso)
            // Restart archive cleanly for the new monthly cycle, keeping today's record if somehow present
            val todayOnly = archive.days.filter { it.dateIso == todayIso }
            MonthlyArchiveState(
                cycleStartDateIso = todayIso,
                nextResetDateIso = newReset,
                days = todayOnly,
            )
        } else {
            archive.copy(
                nextResetDateIso = effectiveReset,
                days = archive.days.sortedByDescending { it.dateIso },
            )
        }
    }

    /**
     * Locks predictions for [record.dateIso]. If a locked non-empty record already exists for that
     * date, returns the existing archive unchanged so refreshes can never alter the day's picks,
     * unless an ungrounded legacy record is being replaced by a newly grounded verified record.
     */
    fun upsertLockedDay(
        archive: MonthlyArchiveState,
        record: DailyPredictionRecord,
        todayIso: String,
    ): MonthlyArchiveState {
        val rolled = applyMonthlyRollover(archive, todayIso)
        val existing = rolled.days.firstOrNull { it.dateIso == record.dateIso }
        val shouldPreserveExisting = existing != null &&
            existing.isLocked &&
            existing.predictions.isNotEmpty() &&
            (existing.isGroundedVerified || !record.isGroundedVerified) &&
            existing.engineVersion >= record.engineVersion
        if (shouldPreserveExisting) {
            return rolled
        }

        val lockedRecord = record.copy(
            isLocked = true,
            predictions = record.predictions.map { it.copy(predictionDateIso = record.dateIso) },
        )
        val updatedDays = (rolled.days.filterNot { it.dateIso == record.dateIso } + lockedRecord)
            .sortedByDescending { it.dateIso }

        return rolled.copy(days = updatedDays)
    }

    fun applyResultsToDay(
        archive: MonthlyArchiveState,
        dateIso: String,
        updates: List<MatchResultUpdate>,
        checkedAtMillis: Long,
    ): MonthlyArchiveState {
        val updateById = updates.associateBy { it.id }
        val updatedDays = archive.days.map { day ->
            if (day.dateIso != dateIso) {
                day
            } else {
                val updatedPredictions = day.predictions.map { match ->
                    val upd = updateById[match.id]
                    if (upd == null) {
                        match
                    } else {
                        match.copy(
                            actualScore = upd.actualScore ?: match.actualScore,
                            resultStatus = upd.resultStatus,
                            resultNote = upd.resultNote.ifBlank { match.resultNote },
                        )
                    }
                }
                day.copy(
                    resultsLastCheckedEpochMillis = checkedAtMillis,
                    predictions = updatedPredictions,
                )
            }
        }
        return archive.copy(days = updatedDays)
    }

    fun serializeArchive(state: MonthlyArchiveState): String {
        val root = JSONObject().apply {
            put("cycleStartDateIso", state.cycleStartDateIso)
            put("nextResetDateIso", state.nextResetDateIso)
            val daysArray = JSONArray()
            state.days.forEach { day ->
                daysArray.put(
                    JSONObject().apply {
                        put("dateIso", day.dateIso)
                        put("generatedAtEpochMillis", day.generatedAtEpochMillis)
                        put("isLocked", day.isLocked)
                        put("isGroundedVerified", day.isGroundedVerified)
                        val sourcesArray = JSONArray()
                        day.groundingSources.forEach { src ->
                            sourcesArray.put(
                                JSONObject().apply {
                                    put("title", src.title)
                                    put("uri", src.uri)
                                }
                            )
                        }
                        put("groundingSources", sourcesArray)
                        put("resultsLastCheckedEpochMillis", day.resultsLastCheckedEpochMillis)
                        put("engineVersion", day.engineVersion)
                        val matchesArray = JSONArray()
                        day.predictions.forEach { match ->
                            matchesArray.put(serializeMatch(match))
                        }
                        put("predictions", matchesArray)
                    }
                )
            }
            put("days", daysArray)
        }
        return root.toString()
    }

    fun parseArchive(rawJson: String?): MonthlyArchiveState {
        if (rawJson.isNullOrBlank()) return MonthlyArchiveState()
        return runCatching {
            val root = JSONObject(rawJson)
            val cycleStart = root.optString("cycleStartDateIso")
            val nextReset = root.optString("nextResetDateIso")
            val daysArray = root.optJSONArray("days") ?: JSONArray()
            val days = buildList {
                for (i in 0 until daysArray.length()) {
                    val dayObj = daysArray.getJSONObject(i)
                    val dateIso = dayObj.optString("dateIso")
                    if (dateIso.isBlank()) continue
                    val predsArray = dayObj.optJSONArray("predictions") ?: JSONArray()
                    val predictions = buildList {
                        for (j in 0 until predsArray.length()) {
                            add(parseMatch(predsArray.getJSONObject(j), dateIso))
                        }
                    }
                    val sourcesArray = dayObj.optJSONArray("groundingSources") ?: JSONArray()
                    val sources = buildList {
                        for (j in 0 until sourcesArray.length()) {
                            val srcObj = sourcesArray.optJSONObject(j) ?: continue
                            val title = srcObj.optString("title").trim()
                            val uri = srcObj.optString("uri").trim()
                            if (title.isNotBlank() || uri.isNotBlank()) {
                                add(GroundingSource(title = title.ifBlank { uri }, uri = uri))
                            }
                        }
                    }
                    add(
                        DailyPredictionRecord(
                            dateIso = dateIso,
                            generatedAtEpochMillis = dayObj.optLong("generatedAtEpochMillis", 0L),
                            isLocked = dayObj.optBoolean("isLocked", true),
                            isGroundedVerified = dayObj.optBoolean("isGroundedVerified", false),
                            groundingSources = sources,
                            resultsLastCheckedEpochMillis = dayObj.optLong("resultsLastCheckedEpochMillis", 0L),
                            predictions = predictions,
                            engineVersion = dayObj.optInt("engineVersion", 1),
                        )
                    )
                }
            }.sortedByDescending { it.dateIso }

            MonthlyArchiveState(
                cycleStartDateIso = cycleStart,
                nextResetDateIso = nextReset,
                days = days,
            )
        }.getOrDefault(MonthlyArchiveState())
    }

    private fun serializeMatch(match: MatchPrediction): JSONObject {
        return JSONObject().apply {
            put("id", match.id)
            put("homeTeam", match.homeTeam)
            put("awayTeam", match.awayTeam)
            put("league", match.league)
            put("kickoffTime", match.kickoffTime)
            put("predictedScore", match.predictedScore)
            put("safetyPercentage", match.safetyPercentage)
            put("h2hSummary", match.h2hSummary)
            put("h2hMatchResults", JSONArray(match.h2hMatchResults))
            put("homeRecentForm", match.homeRecentForm)
            put("awayRecentForm", match.awayRecentForm)
            put("tipsterConsensus", match.tipsterConsensus)
            put("h2hScore", match.breakdown.h2hScore)
            put("homeFormScore", match.breakdown.homeFormScore)
            put("awayFormScore", match.breakdown.awayFormScore)
            put("awayVulnerabilityScore", match.breakdown.awayVulnerabilityScore)
            put("tipsterSignalScore", match.breakdown.tipsterSignalScore)
            put("derivationFormulaSummary", match.breakdown.derivationFormulaSummary)
            put("predictionDateIso", match.predictionDateIso)
            put("actualScore", match.actualScore ?: JSONObject.NULL)
            put("resultStatus", match.resultStatus.name)
            put("resultNote", match.resultNote)
            put("homeInsightText", match.homeInsightText)
            put("awayInsightText", match.awayInsightText)
            put("forecastSummary", match.forecastSummary)
        }
    }

    private fun parseMatch(obj: JSONObject, fallbackDateIso: String): MatchPrediction {
        val statusName = obj.optString("resultStatus", MatchResultStatus.PENDING.name)
        val status = MatchResultStatus.entries.firstOrNull { it.name == statusName }
            ?: MatchResultStatus.PENDING
        val rawActual = if (obj.isNull("actualScore")) null else obj.optString("actualScore").takeIf { it.isNotBlank() }

        val h2hArray = obj.optJSONArray("h2hMatchResults") ?: JSONArray()
        val h2hResults = buildList {
            for (i in 0 until h2hArray.length()) {
                val entry = h2hArray.optString(i).trim()
                if (entry.isNotBlank()) add(entry)
            }
        }
        val awayVuln = obj.optInt("awayVulnerabilityScore", 65)
        val awayForm = if (obj.has("awayFormScore")) {
            obj.optInt("awayFormScore", 40)
        } else {
            (100 - awayVuln).coerceIn(15, 85)
        }

        return MatchPrediction(
            id = obj.optString("id"),
            homeTeam = obj.optString("homeTeam"),
            awayTeam = obj.optString("awayTeam"),
            league = obj.optString("league"),
            kickoffTime = obj.optString("kickoffTime"),
            predictedScore = obj.optString("predictedScore", MatchPrediction.STRICT_SCORE),
            safetyPercentage = obj.optInt("safetyPercentage", 80),
            h2hSummary = obj.optString("h2hSummary"),
            h2hMatchResults = h2hResults,
            homeRecentForm = obj.optString("homeRecentForm"),
            awayRecentForm = obj.optString("awayRecentForm"),
            tipsterConsensus = obj.optString("tipsterConsensus"),
            breakdown = ConfidenceBreakdown(
                h2hScore = obj.optInt("h2hScore", 0),
                homeFormScore = obj.optInt("homeFormScore", 80),
                awayFormScore = awayForm,
                awayVulnerabilityScore = awayVuln,
                tipsterSignalScore = obj.optInt("tipsterSignalScore", 0),
                derivationFormulaSummary = obj.optString("derivationFormulaSummary"),
            ),
            predictionDateIso = obj.optString("predictionDateIso").ifBlank { fallbackDateIso },
            actualScore = rawActual,
            resultStatus = status,
            resultNote = obj.optString("resultNote"),
            homeInsightText = obj.optString("homeInsightText"),
            awayInsightText = obj.optString("awayInsightText"),
            forecastSummary = obj.optString("forecastSummary"),
        )
    }

    private fun parseIsoDate(dateIso: String): Date? {
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(dateIso)
        }.getOrNull()
    }

    private fun formatUtcIso(date: Date): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(date)
    }
}
