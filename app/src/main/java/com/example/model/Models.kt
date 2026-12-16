package com.example.model

enum class MatchResultStatus(val label: String) {
    PENDING("Pending"),
    EXACT_3_0("Exact 3-0 Hit"),
    HOME_WIN("Home Win"),
    MISSED("Missed"),
    POSTPONED("Postponed"),
}

data class UserProfile(
    val fullName: String = "",
    val phoneNumber: String = "",
    val email: String = "",
    val isRegistered: Boolean = false,
)

data class ConfidenceBreakdown(
    val h2hScore: Int = 0,
    val homeFormScore: Int = 80,
    val awayFormScore: Int = 40,
    val awayVulnerabilityScore: Int = 60,
    val tipsterSignalScore: Int = 80,
    val derivationFormulaSummary: String = "",
)

data class MatchPrediction(
    val id: String,
    val homeTeam: String,
    val awayTeam: String,
    val league: String,
    val kickoffTime: String,
    val predictedScore: String = STRICT_SCORE,
    val safetyPercentage: Int,
    val h2hSummary: String,
    val h2hMatchResults: List<String> = emptyList(),
    val homeRecentForm: String,
    val awayRecentForm: String,
    val tipsterConsensus: String = "",
    val breakdown: ConfidenceBreakdown,
    val predictionDateIso: String = "",
    val actualScore: String? = null,
    val resultStatus: MatchResultStatus = MatchResultStatus.PENDING,
    val resultNote: String = "",
    val homeInsightText: String = "",
    val awayInsightText: String = "",
    val forecastSummary: String = "",
) {
    companion object {
        const val STRICT_SCORE = "3-0"
    }
}

data class GroundingSource(
    val title: String,
    val uri: String,
)

data class DailyPredictionRecord(
    val dateIso: String,
    val generatedAtEpochMillis: Long,
    val isLocked: Boolean = true,
    val isGroundedVerified: Boolean = false,
    val groundingSources: List<GroundingSource> = emptyList(),
    val resultsLastCheckedEpochMillis: Long = 0L,
    val predictions: List<MatchPrediction> = emptyList(),
    val engineVersion: Int = 1,
)

data class MonthlyArchiveState(
    val cycleStartDateIso: String = "",
    val nextResetDateIso: String = "",
    val days: List<DailyPredictionRecord> = emptyList(),
)

data class MatchResultUpdate(
    val id: String,
    val actualScore: String?,
    val resultStatus: MatchResultStatus,
    val resultNote: String,
)

sealed interface PredictionUiState {
    data object Idle : PredictionUiState
    data object Loading : PredictionUiState
    data class Success(
        val predictions: List<MatchPrediction>,
        val lastUpdatedEpochMillis: Long,
        val dateIso: String = "",
        val isLockedForToday: Boolean = true,
        val groundingSources: List<GroundingSource> = emptyList(),
    ) : PredictionUiState

    data class Error(
        val message: String,
        val cachedPredictions: List<MatchPrediction> = emptyList(),
        val lastUpdatedEpochMillis: Long = 0L,
        val dateIso: String = "",
        val isLockedForToday: Boolean = false,
    ) : PredictionUiState
}
