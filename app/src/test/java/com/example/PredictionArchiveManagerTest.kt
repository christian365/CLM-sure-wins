package com.example

import com.example.ai.MatchResultJsonParser
import com.example.ai.PredictionJsonParser
import com.example.data.PredictionArchiveManager
import com.example.model.ConfidenceBreakdown
import com.example.model.DailyPredictionRecord
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MonthlyArchiveState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PredictionArchiveManagerTest {

    private fun sampleMatch(id: String, home: String, away: String): MatchPrediction {
        return MatchPrediction(
            id = id,
            homeTeam = home,
            awayTeam = away,
            league = "Premier League",
            kickoffTime = "2026-12-12 • 15:00 CAT",
            predictedScore = "3-0",
            safetyPercentage = 88,
            h2hSummary = "$home won last 3 home meetings without conceding.",
            h2hMatchResults = listOf(
                "15 Mar 2026: $home 3-0 $away",
                "02 Nov 2025: $away 0-2 $home",
                "10 Feb 2025: $home 4-0 $away",
            ),
            homeRecentForm = "W-W-W-W-D (14 GF, 2 GA)",
            awayRecentForm = "L-L-D-L-L (2 GF, 11 GA)",
            breakdown = ConfidenceBreakdown(homeFormScore = 88, awayFormScore = 32),
        )
    }

    @Test
    fun upsertLockedDay_preservesFirstGeneratedPredictionsOnReload() {
        val original = DailyPredictionRecord(
            dateIso = "2026-12-12",
            generatedAtEpochMillis = 1_000L,
            isLocked = true,
            predictions = listOf(sampleMatch("m1", "Arsenal", "Burnley")),
        )
        val reloadAttempt = DailyPredictionRecord(
            dateIso = "2026-12-12",
            generatedAtEpochMillis = 2_000L,
            isLocked = true,
            predictions = listOf(sampleMatch("m2", "Chelsea", "Everton")),
        )

        val afterFirst = PredictionArchiveManager.upsertLockedDay(
            archive = MonthlyArchiveState(),
            record = original,
            todayIso = "2026-12-12",
        )
        val afterReload = PredictionArchiveManager.upsertLockedDay(
            archive = afterFirst,
            record = reloadAttempt,
            todayIso = "2026-12-12",
        )

        assertEquals(1, afterReload.days.size)
        assertEquals("Arsenal", afterReload.days.first().predictions.first().homeTeam)
        assertEquals(1_000L, afterReload.days.first().generatedAtEpochMillis)
    }

    @Test
    fun upsertLockedDay_replacesLegacyUngroundedRecord_withGroundedRecord() {
        val legacyUngrounded = DailyPredictionRecord(
            dateIso = "2026-12-12",
            generatedAtEpochMillis = 1_000L,
            isLocked = true,
            isGroundedVerified = false,
            predictions = listOf(sampleMatch("m1", "Fake FC", "Imaginary United")),
        )
        val grounded = DailyPredictionRecord(
            dateIso = "2026-12-12",
            generatedAtEpochMillis = 2_000L,
            isLocked = true,
            isGroundedVerified = true,
            predictions = listOf(sampleMatch("m2", "Verified Home", "Verified Away")),
        )
        val subsequentReload = DailyPredictionRecord(
            dateIso = "2026-12-12",
            generatedAtEpochMillis = 3_000L,
            isLocked = true,
            isGroundedVerified = true,
            predictions = listOf(sampleMatch("m3", "Other Home", "Other Away")),
        )

        val afterLegacy = PredictionArchiveManager.upsertLockedDay(
            archive = MonthlyArchiveState(),
            record = legacyUngrounded,
            todayIso = "2026-12-12",
        )
        val afterGrounded = PredictionArchiveManager.upsertLockedDay(
            archive = afterLegacy,
            record = grounded,
            todayIso = "2026-12-12",
        )
        val afterReload = PredictionArchiveManager.upsertLockedDay(
            archive = afterGrounded,
            record = subsequentReload,
            todayIso = "2026-12-12",
        )

        assertEquals(1, afterReload.days.size)
        assertTrue(afterReload.days.first().isGroundedVerified)
        assertEquals("Verified Home", afterReload.days.first().predictions.first().homeTeam)
        assertEquals(2_000L, afterReload.days.first().generatedAtEpochMillis)
    }

    @Test
    fun monthlyRollover_retainsForAtLeastOneMonth_thenRestartsAfterMonthEnds() {
        val day1 = DailyPredictionRecord(
            dateIso = "2026-12-12",
            generatedAtEpochMillis = 1_000L,
            isLocked = true,
            predictions = listOf(sampleMatch("m1", "Liverpool", "Wolves")),
        )
        val day20 = DailyPredictionRecord(
            dateIso = "2027-01-01",
            generatedAtEpochMillis = 2_000L,
            isLocked = true,
            predictions = listOf(sampleMatch("m2", "Man City", "Bournemouth")),
        )

        var archive = PredictionArchiveManager.upsertLockedDay(MonthlyArchiveState(), day1, "2026-12-12")
        archive = PredictionArchiveManager.upsertLockedDay(archive, day20, "2027-01-01")

        // Still within 1-month window (Dec 12 -> Jan 11): both days must remain stored
        val beforeReset = PredictionArchiveManager.applyMonthlyRollover(archive, "2027-01-11")
        assertEquals(2, beforeReset.days.size)
        assertEquals("2026-12-12", beforeReset.cycleStartDateIso)
        assertEquals("2027-01-12", beforeReset.nextResetDateIso)

        // Month cycle ends on 2027-01-12: archive restarts cleanly for the new month
        val afterReset = PredictionArchiveManager.applyMonthlyRollover(beforeReset, "2027-01-12")
        assertTrue(afterReset.days.isEmpty())
        assertEquals("2027-01-12", afterReset.cycleStartDateIso)
        assertEquals("2027-02-12", afterReset.nextResetDateIso)
    }

    @Test
    fun applyResultsAndSerializeRoundTrip_updatesYesterdayOutcomesAccurately() {
        val yesterday = DailyPredictionRecord(
            dateIso = "2026-12-11",
            generatedAtEpochMillis = 1_000L,
            isLocked = true,
            predictions = listOf(
                sampleMatch("m1", "Real Madrid", "Getafe"),
                sampleMatch("m2", "Bayern", "Augsburg"),
                sampleMatch("m3", "Inter", "Empoli"),
            ),
        )
        val archive = PredictionArchiveManager.upsertLockedDay(MonthlyArchiveState(), yesterday, "2026-12-12")

        val rawResultsJson = """
            {
              "results": [
                {"id": "m1", "actualScore": "3-0", "outcome": "EXACT_3_0", "resultNote": "Exact 3-0 hit"},
                {"id": "m2", "actualScore": "2-0", "outcome": "HOME_WIN", "resultNote": "Home win by 2"},
                {"id": "m3", "actualScore": "1-1", "outcome": "MISSED", "resultNote": "Draw 1-1"}
              ]
            }
        """.trimIndent()
        val parsedResults = MatchResultJsonParser.parse(rawResultsJson)
        val updated = PredictionArchiveManager.applyResultsToDay(
            archive = archive,
            dateIso = "2026-12-11",
            updates = parsedResults,
            checkedAtMillis = 5_000L,
        )

        val serialized = PredictionArchiveManager.serializeArchive(updated)
        val restored = PredictionArchiveManager.parseArchive(serialized)
        val restoredYesterday = restored.days.first()

        assertEquals(MatchResultStatus.EXACT_3_0, restoredYesterday.predictions[0].resultStatus)
        assertEquals("3-0", restoredYesterday.predictions[0].actualScore)
        assertEquals(MatchResultStatus.HOME_WIN, restoredYesterday.predictions[1].resultStatus)
        assertEquals("2-0", restoredYesterday.predictions[1].actualScore)
        assertEquals(MatchResultStatus.MISSED, restoredYesterday.predictions[2].resultStatus)
        assertEquals("1-1", restoredYesterday.predictions[2].actualScore)
        assertEquals(3, restoredYesterday.predictions[0].h2hMatchResults.size)
        assertEquals(32, restoredYesterday.predictions[0].breakdown.awayFormScore)
    }

    @Test
    fun predictionJsonParser_parsesActualH2hResultsAndTeamFormPercentages() {
        val rawJson = """
            {
              "matches": [
                {
                  "id": "2026-12-12_arsenal_burnley",
                  "homeTeam": "Arsenal",
                  "awayTeam": "Burnley",
                  "league": "Premier League",
                  "kickoffTime": "2026-12-12 • 15:00 CAT",
                  "predictedScore": "3-0",
                  "safetyPercentage": 91,
                  "h2hResults": [
                    "14 Apr 2026: Arsenal 3-0 Burnley",
                    "22 Nov 2025: Burnley 0-2 Arsenal"
                  ],
                  "h2hSummary": "Arsenal won both meetings without conceding.",
                  "homeRecentForm": "W-W-W-W-W (15 GF, 1 GA)",
                  "awayRecentForm": "L-L-L-D-L (3 GF, 12 GA)",
                  "homeFormPercentage": 92,
                  "awayFormPercentage": 28
                }
              ]
            }
        """.trimIndent()

        val parsed = PredictionJsonParser.parse(rawJson, "2026-12-12")
        assertEquals(1, parsed.size)
        val match = parsed.first()
        assertEquals("3-0", match.predictedScore)
        assertEquals(91, match.safetyPercentage)
        assertEquals(2, match.h2hMatchResults.size)
        assertEquals("14 Apr 2026: Arsenal 3-0 Burnley", match.h2hMatchResults[0])
        assertEquals(92, match.breakdown.homeFormScore)
        assertEquals(28, match.breakdown.awayFormScore)
    }
}
