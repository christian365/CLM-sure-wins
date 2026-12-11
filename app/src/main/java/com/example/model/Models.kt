package com.example.model

data class UserProfile(
    val fullName: String = "",
    val phoneNumber: String = "",
    val email: String = "",
    val isRegistered: Boolean = false,
)

data class ConfidenceBreakdown(
    val h2hScore: Int,
    val homeFormScore: Int,
    val awayVulnerabilityScore: Int,
    val tipsterSignalScore: Int,
    val derivationFormulaSummary: String,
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
    val homeRecentForm: String,
    val awayRecentForm: String,
    val tipsterConsensus: String,
    val breakdown: ConfidenceBreakdown,
) {
    companion object {
        const val STRICT_SCORE = "3-0"
    }
}

sealed interface PredictionUiState {
    data object Idle : PredictionUiState
    data class Loading(val receivedChunks: Int = 0) : PredictionUiState
    data class Success(
        val predictions: List<MatchPrediction>,
        val lastUpdatedEpochMillis: Long,
    ) : PredictionUiState
    data class Error(
        val message: String,
        val cachedPredictions: List<MatchPrediction> = emptyList(),
        val lastUpdatedEpochMillis: Long = 0L,
    ) : PredictionUiState
}
