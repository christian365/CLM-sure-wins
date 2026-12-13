package com.example

import com.example.data.FOOTBALL_DATA_DEFAULT_PLACEHOLDER
import com.example.data.FootballDataApiClient
import com.example.data.FootballDataParser
import com.example.data.FootballDataRateLimiter
import com.example.data.FootballDataStatistics
import com.example.data.RealFootballFixture
import com.example.data.RealHeadToHeadMatch
import com.example.data.RealTeamStanding
import com.example.model.ConfidenceBreakdown
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FootballDataServiceTest {

    @Test
    fun parseMatchesJson_mapsUtcDatesToLocalDateAndFiltersCorrectly() {
        val sampleJson = """
            {
              "matches": [
                {
                  "id": 5001,
                  "utcDate": "2026-12-13T15:00:00Z",
                  "status": "TIMED",
                  "competition": { "code": "PL", "name": "Premier League" },
                  "homeTeam": { "id": 57, "name": "Arsenal FC", "shortName": "Arsenal" },
                  "awayTeam": { "id": 402, "name": "Brentford FC", "shortName": "Brentford" },
                  "score": { "fullTime": { "home": null, "away": null } }
                },
                {
                  "id": 5002,
                  "utcDate": "2026-12-12T22:30:00Z",
                  "status": "TIMED",
                  "competition": { "code": "PD", "name": "Primera Division" },
                  "homeTeam": { "id": 86, "name": "Real Madrid CF", "shortName": "Real Madrid" },
                  "awayTeam": { "id": 298, "name": "Girona FC", "shortName": "Girona" },
                  "score": { "fullTime": { "home": null, "away": null } }
                }
              ]
            }
        """.trimIndent()

        // Africa/Blantyre is UTC+2, so 22:30Z on Dec 12 is 00:30 on Dec 13 local time
        val catZone = TimeZone.getTimeZone("GMT+02:00")
        val fixtures = FootballDataParser.parseMatchesJson(sampleJson, catZone)

        assertEquals(2, fixtures.size)
        assertEquals("2026-12-13", fixtures[0].localDateIso)
        assertEquals("13 Dec • 17:00", fixtures[0].kickoffDisplay)
        assertEquals("2026-12-13", fixtures[1].localDateIso)
        assertEquals("13 Dec • 00:30", fixtures[1].kickoffDisplay)
    }

    @Test
    fun parseStandingsAndHeadToHead_extractsFormAndActualScorelinesWithoutPercentages() {
        val standingsJson = """
            {
              "standings": [
                {
                  "type": "TOTAL",
                  "table": [
                    {
                      "position": 1,
                      "team": { "id": 57, "name": "Arsenal FC", "shortName": "Arsenal" },
                      "playedGames": 15,
                      "won": 12,
                      "draw": 2,
                      "lost": 1,
                      "points": 38,
                      "goalsFor": 36,
                      "goalsAgainst": 9,
                      "goalDifference": 27,
                      "form": "W,W,W,D,W"
                    },
                    {
                      "position": 16,
                      "team": { "id": 402, "name": "Brentford FC", "shortName": "Brentford" },
                      "playedGames": 15,
                      "won": 3,
                      "draw": 3,
                      "lost": 9,
                      "points": 12,
                      "goalsFor": 14,
                      "goalsAgainst": 30,
                      "goalDifference": -16,
                      "form": "L,L,D,L,L"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val h2hJson = """
            {
              "matches": [
                {
                  "utcDate": "2026-03-15T15:00:00Z",
                  "status": "FINISHED",
                  "homeTeam": { "shortName": "Arsenal" },
                  "awayTeam": { "shortName": "Brentford" },
                  "score": { "fullTime": { "home": 3, "away": 0 } }
                },
                {
                  "utcDate": "2025-11-02T14:00:00Z",
                  "status": "FINISHED",
                  "homeTeam": { "shortName": "Brentford" },
                  "awayTeam": { "shortName": "Arsenal" },
                  "score": { "fullTime": { "home": 0, "away": 2 } }
                }
              ]
            }
        """.trimIndent()

        val table = FootballDataParser.parseStandingsJson(standingsJson)
        val h2hList = FootballDataParser.parseHeadToHeadJson(h2hJson)

        val homeStanding = table[57]!!
        val awayStanding = table[402]!!
        assertTrue(FootballDataStatistics.computeFormPercentage(homeStanding, 50) > 80)
        assertTrue(FootballDataStatistics.computeFormPercentage(awayStanding, 50) < 35)

        val fixture = RealFootballFixture(
            matchId = 5001,
            competitionCode = "PL",
            competitionName = "Premier League",
            utcDateIso = "2026-12-13T15:00:00Z",
            localDateIso = "2026-12-13",
            kickoffDisplay = "13 Dec • 17:00",
            status = "TIMED",
            homeTeamId = 57,
            homeTeamName = "Arsenal FC",
            homeShortName = "Arsenal",
            awayTeamId = 402,
            awayTeamName = "Brentford FC",
            awayShortName = "Brentford",
            fullTimeHomeGoals = null,
            fullTimeAwayGoals = null,
            homeStanding = homeStanding,
            awayStanding = awayStanding,
            h2hMatches = h2hList,
        )

        val formattedH2h = FootballDataStatistics.formatH2hMatchResults(fixture)
        assertEquals(2, formattedH2h.size)
        assertTrue(formattedH2h[0].contains("Arsenal 3-0 Brentford"))
        assertTrue(formattedH2h.none { '%' in it })

        val built = FootballDataStatistics.buildPredictionsFromRealFixtures(listOf(fixture), "2026-12-13")
        assertEquals(1, built.size)
        assertEquals("3-0", built[0].predictedScore)
        assertEquals("fd_5001", built[0].id)
        assertTrue(built[0].safetyPercentage in 65..95)
    }

    @Test
    fun evaluateResults_mapsExact30HomeWinMissedPostponedAndPending() {
        val predictions = listOf(
            samplePrediction("fd_101", "Arsenal", "Brentford"),
            samplePrediction("fd_102", "Barcelona", "Getafe"),
            samplePrediction("fd_103", "Bayern", "Mainz"),
            samplePrediction("fd_104", "Inter", "Como"),
        )
        val apiMatches = listOf(
            RealFootballFixture(
                matchId = 101, competitionCode = "PL", competitionName = "Premier League",
                utcDateIso = "2026-12-12T15:00:00Z", localDateIso = "2026-12-12", kickoffDisplay = "17:00",
                status = "FINISHED", homeTeamId = 1, homeTeamName = "Arsenal FC", homeShortName = "Arsenal",
                awayTeamId = 2, awayTeamName = "Brentford FC", awayShortName = "Brentford",
                fullTimeHomeGoals = 3, fullTimeAwayGoals = 0,
            ),
            RealFootballFixture(
                matchId = 102, competitionCode = "PD", competitionName = "La Liga",
                utcDateIso = "2026-12-12T18:00:00Z", localDateIso = "2026-12-12", kickoffDisplay = "20:00",
                status = "FINISHED", homeTeamId = 3, homeTeamName = "FC Barcelona", homeShortName = "Barcelona",
                awayTeamId = 4, awayTeamName = "Getafe CF", awayShortName = "Getafe",
                fullTimeHomeGoals = 2, fullTimeAwayGoals = 1,
            ),
            RealFootballFixture(
                matchId = 103, competitionCode = "BL1", competitionName = "Bundesliga",
                utcDateIso = "2026-12-12T15:30:00Z", localDateIso = "2026-12-12", kickoffDisplay = "17:30",
                status = "FINISHED", homeTeamId = 5, homeTeamName = "Bayern Munich", homeShortName = "Bayern",
                awayTeamId = 6, awayTeamName = "FSV Mainz", awayShortName = "Mainz",
                fullTimeHomeGoals = 1, fullTimeAwayGoals = 1,
            ),
            RealFootballFixture(
                matchId = 104, competitionCode = "SA", competitionName = "Serie A",
                utcDateIso = "2026-12-12T19:45:00Z", localDateIso = "2026-12-12", kickoffDisplay = "21:45",
                status = "POSTPONED", homeTeamId = 7, homeTeamName = "Inter Milan", homeShortName = "Inter",
                awayTeamId = 8, awayTeamName = "Como 1907", awayShortName = "Como",
                fullTimeHomeGoals = null, fullTimeAwayGoals = null,
            ),
        )

        val updates = FootballDataStatistics.evaluateResults(predictions, apiMatches)
        assertEquals(MatchResultStatus.EXACT_3_0, updates[0].resultStatus)
        assertEquals("3-0", updates[0].actualScore)
        assertEquals(MatchResultStatus.HOME_WIN, updates[1].resultStatus)
        assertEquals("2-1", updates[1].actualScore)
        assertEquals(MatchResultStatus.MISSED, updates[2].resultStatus)
        assertEquals("1-1", updates[2].actualScore)
        assertEquals(MatchResultStatus.POSTPONED, updates[3].resultStatus)
    }

    @Test
    fun missingApiKey_throwsHelpfulConfigurationMessage() = runTest {
        val client = FootballDataApiClient(apiKeyProvider = { FOOTBALL_DATA_DEFAULT_PLACEHOLDER })
        val error = runCatching {
            client.fetchMatchesForDate("2026-12-13", excludeNonPlayable = true)
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("FOOTBALL_DATA_API_KEY"))
    }

    @Test
    fun rateLimiter_throttlesBasedOnResponseHeadersAndClearsAfterReset() = runTest {
        var now = 1_000_000L
        val limiter = FootballDataRateLimiter(nowProvider = { now })

        // Plenty of quota -> 0 delay
        limiter.updateFromHeaders(requestsAvailableMinute = 8, requestCounterResetSeconds = 40)
        assertEquals(0L, limiter.computePreRequestDelayMs())

        // Exhausted quota -> waits until reset window
        limiter.updateFromHeaders(requestsAvailableMinute = 0, requestCounterResetSeconds = 5)
        assertEquals(5_250L, limiter.computePreRequestDelayMs())

        // After reset window elapses -> delay resets to 0
        now += 6_000L
        assertEquals(0L, limiter.computePreRequestDelayMs())
    }

    private fun samplePrediction(id: String, home: String, away: String) = MatchPrediction(
        id = id,
        homeTeam = home,
        awayTeam = away,
        league = "League",
        kickoffTime = "17:00",
        safetyPercentage = 85,
        h2hSummary = "Summary",
        homeRecentForm = "W-W-W",
        awayRecentForm = "L-L-D",
        breakdown = ConfidenceBreakdown(),
        predictionDateIso = "2026-12-12",
    )
}
