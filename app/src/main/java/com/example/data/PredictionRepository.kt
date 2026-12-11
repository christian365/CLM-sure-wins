package com.example.data

import com.example.ai.PredictionEngine
import com.example.ai.PredictionJsonParser
import com.example.model.MatchPrediction

class PredictionRepository(
    private val aiEngine: PredictionEngine,
    private val preferencesRepository: UserPreferencesRepository,
) {
    fun parseCachedPredictions(rawJson: String?): List<MatchPrediction> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching { PredictionJsonParser.parse(rawJson) }.getOrDefault(emptyList())
    }

    suspend fun generateFreshThreeZeroPredictions(
        onChunkProgress: (Int) -> Unit = {},
    ): Pair<List<MatchPrediction>, Long> {
        val rawJson = aiEngine.fetchRawThreeZeroPredictionsJson(onChunkProgress)
        if (rawJson.isBlank()) {
            throw IllegalStateException("AI prediction engine returned an empty payload.")
        }
        val parsed = PredictionJsonParser.parse(rawJson)
        if (parsed.isEmpty()) {
            throw IllegalStateException("AI prediction engine returned zero 3-0 matches.")
        }
        val now = System.currentTimeMillis()
        preferencesRepository.savePredictionsCache(rawJson, now)
        return parsed to now
    }
}
