package com.example

import com.example.data.ESPN_SOCCER_SOURCE
import com.example.data.EspnSoccerParser
import com.example.data.FOOTBALL_DATA_SOURCE
import com.example.data.FOTMOB_SOURCE
import com.example.data.FootballDataStatistics
import com.example.data.FotMobParser
import com.example.data.MultiSourceFootballDataClient
import com.example.data.PredictionArchiveManager
import com.example.data.RealFootballFixture
import com.example.data.RealTeamStanding
import com.example.model.ConfidenceBreakdown
import com.example.model.DailyPredictionRecord
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MonthlyArchiveState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiSourceFixturesTest {

    @Test
    fun espnScoreboardParser_filtersProvisionalTimeValidFalseTbdAndWomensMatches() {
        val sampleJson = """
            {
              "leagues": [
                { "id": "23", "name": "English Premier League", "abbreviation": "eng.1" }
              ],
              "events": [
                {
                  "id": "704210",
                  "uid": "s:600~l:23~e:704210",
                  "date": "2026-12-16T19:45Z",
                  "leagues": [
                    { "id": "23", "name": "English Premier League", "abbreviation": "ENG.1" }
                  ],
                  "competitions": [
                    {
                      "timeValid": true,
                      "competitors": [
                        {
                          "homeAway": "home",
                          "score": "0",
                          "form": "WWWDW",
                          "records": [{ "type": "total", "summary": "11-3-1" }],
                          "team": { "id": "360", "displayName": "Manchester United", "shortDisplayName": "Man Utd" }
                        },
                        {
                          "homeAway": "away",
                          "score": "0",
                          "form": "LDLLW",
                          "records": [{ "type": "total", "summary": "4-3-8" }],
                          "team": { "id": "399", "displayName": "Southampton FC", "shortDisplayName": "Southampton" }
                        }
                      ],
                      "status": {
                        "type": { "name": "STATUS_SCHEDULED", "state": "pre", "completed": false }
                      }
                    }
                  ]
                },
                {
                  "id": "704211",
                  "date": "2026-12-16T20:00Z",
                  "leagues": [
                    { "id": "99", "name": "Coppa Italia", "abbreviation": "ita.coppa" }
                  ],
                  "competitions": [
                    {
                      "timeValid": false,
                      "competitors": [
                        { "homeAway": "home", "team": { "id": "114", "displayName": "Napoli" } },
                        { "homeAway": "away", "team": { "id": "109", "displayName": "Fiorentina" } }
                      ],
                      "status": {
                        "type": { "name": "STATUS_SCHEDULED", "state": "pre", "shortDetail": "TBD" }
                      }
                    }
                  ]
                },
                {
                  "id": "704212",
                  "date": "2026-12-16T20:00Z",
                  "leagues": [
                    { "id": "120", "name": "UEFA Women's Champions League", "abbreviation": "uefa.wchampions" }
                  ],
                  "competitions": [
                    {
                      "timeValid": true,
                      "competitors": [
                        { "homeAway": "home", "team": { "id": "201", "displayName": "Man City Women" } },
                        { "homeAway": "away", "team": { "id": "202", "displayName": "Vienna" } }
                      ],
                      "status": {
                        "type": { "name": "STATUS_SCHEDULED", "state": "pre", "completed": false }
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val tz = TimeZone.getTimeZone("UTC")
        val fixtures = EspnSoccerParser.parseScoreboardJson(sampleJson, tz)
        assertEquals(1, fixtures.size)
        assertEquals("espn_704210", fixtures[0].predictionId)
        assertEquals("W,W,W,D,W", fixtures[0].homeStanding?.formRaw)
    }

    @Test
    fun buildPredictions_rejectsUnrankedAmateurHomeTeamAgainstRankedOpponent() {
        val rankedAwayStanding = RealTeamStanding(
            teamId = 50,
            teamName = "Feyenoord",
            position = 2,
            playedGames = 15,
            won = 11,
            draw = 2,
            lost = 2,
            points = 35,
            goalsFor = 38,
            goalsAgainst = 12,
            goalDifference = 26,
            formRaw = "W,W,W,D,W",
        )
        val unrankedUpsetCup = RealFootballFixture(
            matchId = 8801,
            competitionCode = "KNVB",
            competitionName = "KNVB Cup",
            utcDateIso = "2026-12-16T17:45:00Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 19:45",
            status = "SCHEDULED",
            homeTeamId = 9001,
            homeTeamName = "GVVV",
            homeShortName = "GVVV",
            awayTeamId = 50,
            awayTeamName = "Feyenoord",
            awayShortName = "Feyenoord",
            fullTimeHomeGoals = null,
            fullTimeAwayGoals = null,
            homeStanding = null,
            awayStanding = rankedAwayStanding,
            idPrefix = "espn",
            externalMatchId = "8801",
            source = ESPN_SOCCER_SOURCE,
        )

        val verifiedFavorite = RealFootballFixture(
            matchId = 8802,
            competitionCode = "NED.1",
            competitionName = "Dutch Eredivisie",
            utcDateIso = "2026-12-16T19:00:00Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 21:00",
            status = "SCHEDULED",
            homeTeamId = 60,
            homeTeamName = "PSV Eindhoven",
            homeShortName = "PSV",
            awayTeamId = 61,
            awayTeamName = "Almere City",
            awayShortName = "Almere",
            fullTimeHomeGoals = null,
            fullTimeAwayGoals = null,
            homeStanding = rankedAwayStanding.copy(teamId = 60, teamName = "PSV", position = 1),
            awayStanding = rankedAwayStanding.copy(
                teamId = 61, teamName = "Almere", position = 17, won = 2, draw = 3, lost = 10,
                points = 9, goalsFor = 11, goalsAgainst = 32, formRaw = "L,L,D,L,L",
            ),
            idPrefix = "espn",
            externalMatchId = "8802",
            source = ESPN_SOCCER_SOURCE,
        )

        assertFalse(FootballDataStatistics.hasVerifiedStatisticalBacking(unrankedUpsetCup))
        assertTrue(FootballDataStatistics.hasVerifiedStatisticalBacking(verifiedFavorite))

        val picks = FootballDataStatistics.buildPredictionsFromRealFixtures(
            fixtures = listOf(unrankedUpsetCup, verifiedFavorite),
            dateIso = "2026-12-16",
        )
        assertEquals(1, picks.size)
        assertEquals("PSV", picks[0].homeTeam)
    }

    @Test
    fun espnStandingsAndSummaryParser_extractsTableAndHeadToHead() {
        val standingsJson = """
            {
              "children": [
                {
                  "standings": {
                    "entries": [
                      {
                        "team": { "id": "360", "displayName": "Manchester United", "shortDisplayName": "Man Utd" },
                        "stats": [
                          { "name": "rank", "value": 2 },
                          { "name": "gamesPlayed", "value": 15 },
                          { "name": "wins", "value": 11 },
                          { "name": "ties", "value": 3 },
                          { "name": "losses", "value": 1 },
                          { "name": "points", "value": 36 },
                          { "name": "pointsFor", "value": 34 },
                          { "name": "pointsAgainst", "value": 10 }
                        ]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val table = EspnSoccerParser.parseStandingsJson(standingsJson)
        val utd = table[360]!!
        assertEquals(2, utd.position)
        assertEquals(34, utd.goalsFor)
        assertEquals(10, utd.goalsAgainst)
        assertEquals(36, utd.points)

        val summaryJson = """
            {
              "headToHeadGames": [
                {
                  "events": [
                    {
                      "gameDate": "2026-01-12T15:00:00Z",
                      "homeTeamName": "Man Utd",
                      "awayTeamName": "Southampton",
                      "homeTeamScore": "3",
                      "awayTeamScore": "0"
                    }
                  ]
                }
              ],
              "form": [
                {
                  "team": { "id": "360" },
                  "events": [
                    { "gameResult": "W" },
                    { "gameResult": "W" },
                    { "gameResult": "D" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val enrichment = EspnSoccerParser.parseMatchSummaryJson(summaryJson, homeTeamId = 360, awayTeamId = 399)
        assertEquals(1, enrichment.h2hMatches.size)
        assertEquals(3, enrichment.h2hMatches[0].homeGoals)
        assertEquals(0, enrichment.h2hMatches[0].awayGoals)
        assertEquals("D,W,W", enrichment.homeFormRaw)
    }

    @Test
    fun fotMobParser_extractsNextDataAndFiltersBadDates() {
        val nextDataHtml = """
            <html><body>
            <script id="__NEXT_DATA__" type="application/json">
            {
              "props": {
                "pageProps": {
                  "initialState": {
                    "matches": {
                      "leagues": [
                        {
                          "ccode": "ESP",
                          "name": "LaLiga",
                          "matches": [
                            {
                              "id": 991001,
                              "home": { "id": 10, "name": "Villarreal", "shortName": "Villarreal", "score": 2 },
                              "away": { "id": 11, "name": "Getafe", "shortName": "Getafe", "score": 0 },
                              "status": { "utcTime": "2026-12-16T15:00:00Z", "finished": true, "started": true, "cancelled": false }
                            },
                            {
                              "id": 991002,
                              "home": { "id": 12, "name": "Bad Date FC", "shortName": "Bad", "score": 0 },
                              "away": { "id": 13, "name": "None FC", "shortName": "None", "score": 0 },
                              "status": { "utcTime": "invalid-date", "finished": false, "started": false, "cancelled": false }
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val fmFixtures = FotMobParser.parseNextDataHtml(nextDataHtml, TimeZone.getTimeZone("UTC"))
        assertEquals(1, fmFixtures.size)
        assertEquals("fm_991001", fmFixtures[0].predictionId)
        assertEquals("ESP LaLiga", fmFixtures[0].competitionName)
        assertEquals("FINISHED", fmFixtures[0].status)
        assertEquals(2, fmFixtures[0].fullTimeHomeGoals)
    }

    @Test
    fun mergeAndEvaluate_deduplicatesAndUpgradesOldEngineVersion() {
        val fdScheduled = RealFootballFixture(
            matchId = 5001,
            competitionCode = "PL",
            competitionName = "Premier League",
            utcDateIso = "2026-12-16T19:45:00Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 19:45",
            status = "SCHEDULED",
            homeTeamId = 66,
            homeTeamName = "Manchester United FC",
            homeShortName = "Man United",
            awayTeamId = 340,
            awayTeamName = "Southampton FC",
            awayShortName = "Southampton",
            fullTimeHomeGoals = null,
            fullTimeAwayGoals = null,
            idPrefix = "fd",
            source = FOOTBALL_DATA_SOURCE,
        )

        val espnFinishedDuplicate = RealFootballFixture(
            matchId = 704210,
            competitionCode = "ENG.1",
            competitionName = "English Premier League",
            utcDateIso = "2026-12-16T19:45Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 19:45",
            status = "FINISHED",
            homeTeamId = 360,
            homeTeamName = "Manchester United",
            homeShortName = "Man Utd",
            awayTeamId = 399,
            awayTeamName = "Southampton",
            awayShortName = "Southampton",
            fullTimeHomeGoals = 3,
            fullTimeAwayGoals = 0,
            idPrefix = "espn",
            externalMatchId = "704210",
            source = ESPN_SOCCER_SOURCE,
        )

        val fotMobUnique = RealFootballFixture(
            matchId = 991001,
            competitionCode = "ESP",
            competitionName = "ESP LaLiga",
            utcDateIso = "2026-12-16T15:00:00Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 15:00",
            status = "FINISHED",
            homeTeamId = 10,
            homeTeamName = "Villarreal",
            homeShortName = "Villarreal",
            awayTeamId = 11,
            awayTeamName = "Getafe",
            awayShortName = "Getafe",
            fullTimeHomeGoals = 2,
            fullTimeAwayGoals = 0,
            idPrefix = "fm",
            externalMatchId = "991001",
            source = FOTMOB_SOURCE,
        )

        val merged = MultiSourceFootballDataClient.mergeAndDeduplicateFixtures(
            listOf(listOf(fdScheduled), listOf(espnFinishedDuplicate), listOf(fotMobUnique))
        )
        assertEquals(2, merged.size)

        val predictions = listOf(
            MatchPrediction(
                id = "fd_5001", homeTeam = "Man United", awayTeam = "Southampton", league = "Premier League",
                kickoffTime = "19:45", safetyPercentage = 88, h2hSummary = "", homeRecentForm = "",
                awayRecentForm = "", breakdown = ConfidenceBreakdown(), predictionDateIso = "2026-12-16",
            ),
            MatchPrediction(
                id = "fm_991001", homeTeam = "Villarreal", awayTeam = "Getafe", league = "LaLiga",
                kickoffTime = "15:00", safetyPercentage = 84, h2hSummary = "", homeRecentForm = "",
                awayRecentForm = "", breakdown = ConfidenceBreakdown(), predictionDateIso = "2026-12-16",
            ),
        )

        val updates = FootballDataStatistics.evaluateResults(predictions, merged)
        assertEquals(MatchResultStatus.EXACT_3_0, updates[0].resultStatus)
        assertEquals(MatchResultStatus.HOME_WIN, updates[1].resultStatus)

        // Verify engineVersion 1 gets upgraded by engineVersion 2 cleanly
        val oldV1Archive = MonthlyArchiveState(
            cycleStartDateIso = "2026-12-01",
            nextResetDateIso = "2027-01-01",
            days = listOf(
                DailyPredictionRecord(
                    dateIso = "2026-12-16",
                    generatedAtEpochMillis = 100L,
                    isLocked = true,
                    isGroundedVerified = true,
                    predictions = listOf(predictions[0]),
                    engineVersion = 1,
                )
            ),
        )
        val upgraded = PredictionArchiveManager.upsertLockedDay(
            archive = oldV1Archive,
            record = DailyPredictionRecord(
                dateIso = "2026-12-16",
                generatedAtEpochMillis = 200L,
                isLocked = true,
                isGroundedVerified = true,
                predictions = listOf(predictions[1]),
                engineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
            ),
            todayIso = "2026-12-16",
        )
        assertEquals("fm_991001", upgraded.days.first().predictions.first().id)
        assertEquals(PredictionArchiveManager.CURRENT_ENGINE_VERSION, upgraded.days.first().engineVersion)
    }
}
