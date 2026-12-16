package com.example.data

import com.example.ai.PredictionEngine
import com.example.model.DailyPredictionRecord
import com.example.model.MatchPrediction
import com.example.model.MonthlyArchiveState

class PredictionRepository(
    private val aiEngine: PredictionEngine,
    private val preferencesRepository: UserPreferencesRepository,
) {
    suspend fun getLockedRecordForDate(
        dateIso: String,
        requireGrounded: Boolean = false,
        minEngineVersion: Int = 1,
    ): DailyPredictionRecord? {
        val snapshot = preferencesRepository.getArchiveSnapshot(dateIso)
        return snapshot.days.firstOrNull {
            it.dateIso == dateIso &&
                it.predictions.isNotEmpty() &&
                (!requireGrounded || it.isGroundedVerified) &&
                it.engineVersion >= minEngineVersion
        }
    }

    /**
     * Enforces daily locking: if verified predictions already exist for [targetDateIso],
     * returns the locked original predictions without running a new search. Fetches real
     * fixtures once per calendar date and locks them for the rest of the day.
     */
    suspend fun getOrGenerateLockedPredictionsForDate(
        targetDateIso: String = PredictionArchiveManager.todayIso(),
    ): DailyPredictionRecord {
        val existingLocked = getLockedRecordForDate(
            dateIso = targetDateIso,
            requireGrounded = true,
            minEngineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
        )
        if (existingLocked != null && existingLocked.isLocked) {
            return existingLocked
        }

        val targetDateDisplay = PredictionArchiveManager.formatDisplayDate(targetDateIso)
        val verifiedResult = aiEngine.fetchVerifiedThreeZeroPredictions(
            targetDateIso = targetDateIso,
            targetDateDisplay = targetDateDisplay,
        )
        if (verifiedResult.predictions.isEmpty()) {
            throw IllegalStateException("No scheduled 3-0 match predictions were found for $targetDateDisplay.")
        }

        val now = System.currentTimeMillis()
        val newRecord = DailyPredictionRecord(
            dateIso = targetDateIso,
            generatedAtEpochMillis = now,
            isLocked = true,
            isGroundedVerified = true,
            groundingSources = verifiedResult.groundingSources,
            predictions = verifiedResult.predictions,
            engineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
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
        val updates = aiEngine.evaluatePastMatchesResults(
            dateIso = dateIso,
            dateDisplay = dateDisplay,
            matches = matches,
        )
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
