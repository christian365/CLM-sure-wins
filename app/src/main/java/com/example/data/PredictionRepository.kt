package com.example.data

import com.example.ai.MatchResultJsonParser
import com.example.ai.PredictionEngine
import com.example.ai.PredictionJsonParser
import com.example.model.DailyPredictionRecord
import com.example.model.MatchPrediction
import com.example.model.MonthlyArchiveState

class PredictionRepository(
    private val aiEngine: PredictionEngine,
    private val preferencesRepository: UserPreferencesRepository,
) {
    suspend fun getLockedRecordForDate(dateIso: String): DailyPredictionRecord? {
        val snapshot = preferencesRepository.getArchiveSnapshot(dateIso)
        return snapshot.days.firstOrNull { it.dateIso == dateIso && it.predictions.isNotEmpty() }
    }

    /**
     * Enforces daily locking: if predictions already exist for [targetDateIso], returns the
     * locked original predictions without running a new search. Runs the background search only
     * when no predictions have been saved yet for [targetDateIso].
     */
    suspend fun getOrGenerateLockedPredictionsForDate(
        targetDateIso: String = PredictionArchiveManager.todayIso(),
    ): DailyPredictionRecord {
        val existingLocked = getLockedRecordForDate(targetDateIso)
        if (existingLocked != null && existingLocked.isLocked) {
            return existingLocked
        }

        val targetDateDisplay = PredictionArchiveManager.formatDisplayDate(targetDateIso)
        val rawJson = aiEngine.fetchRawThreeZeroPredictionsJson(
            targetDateIso = targetDateIso,
            targetDateDisplay = targetDateDisplay,
        )
        if (rawJson.isBlank()) {
            throw IllegalStateException("Match prediction service returned an empty payload.")
        }

        val parsed = PredictionJsonParser.parse(rawJson, dateIso = targetDateIso)
        if (parsed.isEmpty()) {
            throw IllegalStateException("No 3-0 match predictions were returned for $targetDateDisplay.")
        }

        val now = System.currentTimeMillis()
        val newRecord = DailyPredictionRecord(
            dateIso = targetDateIso,
            generatedAtEpochMillis = now,
            isLocked = true,
            predictions = parsed,
        )
        val updatedArchive = preferencesRepository.saveLockedDailyRecord(newRecord, targetDateIso)
        return updatedArchive.days.firstOrNull { it.dateIso == targetDateIso } ?: newRecord
    }

    suspend fun evaluateResultsForDate(
        dateIso: String,
        matches: List<MatchPrediction>,
    ): MonthlyArchiveState {
        if (matches.isEmpty()) {
            return preferencesRepository.getArchiveSnapshot()
        }
        val dateDisplay = PredictionArchiveManager.formatDisplayDate(dateIso)
        val rawJson = aiEngine.evaluatePastMatchesResultsJson(
            dateIso = dateIso,
            dateDisplay = dateDisplay,
            matches = matches,
        )
        if (rawJson.isBlank()) {
            throw IllegalStateException("Match result service returned an empty response.")
        }
        val updates = MatchResultJsonParser.parse(rawJson)
        if (updates.isEmpty()) {
            throw IllegalStateException("No match results could be retrieved for $dateDisplay.")
        }
        return preferencesRepository.saveEvaluatedResultsForDate(
            dateIso = dateIso,
            updates = updates,
            checkedAtMillis = System.currentTimeMillis(),
        )
    }
}
