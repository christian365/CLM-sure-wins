package com.example

import com.example.data.ESPN_SOCCER_SOURCE
import com.example.data.EspnSoccerParser
import com.example.data.FOOTBALL_DATA_SOURCE
import com.example.data.FOTMOB_SOURCE
import com.example.data.FootballDataStatistics
import com.example.data.FotMobParser
import com.example.data.MultiSourceFootballDataClient
import com.example.data.RealFootballFixture
import com.example.data.THESPORTSDB_SOURCE
import com.example.data.TheSportsDBParser
import com.example.model.ConfidenceBreakdown
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import org.junit.Assert.assertEquals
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
    fun espnScoreboardParser_parsesGlobalLeaguesInlineFormAndStatuses() {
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
                  "id": "704299",
                  "date": "2026-12-16T16:00Z",
                  "leagues": [
                    { "id": "81", "name": "Saudi Pro League", "abbreviation": "ksa.1" }
                  ],
                  "competitions": [
                    {
                      "competitors": [
                        {
                          "homeAway": "home",
                          "score": "3",
                          "team": { "id": "901", "displayName": "Al Hilal", "shortDisplayName": "Al Hilal" }
                        },
                        {
                          "homeAway": "away",
                          "score": "0",
                          "team": { "id": "902", "displayName": "Al Fateh", "shortDisplayName": "Al Fateh" }
                        }
                      ],
                      "status": {
                        "type": { "name": "STATUS_FINAL", "state": "post", "completed": true }
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val tz = TimeZone.getTimeZone("UTC")
        val fixtures = EspnSoccerParser.parseScoreboardJson(sampleJson, tz)
        assertEquals(2, fixtures.size)

        val first = fixtures[0]
        assertEquals("espn_704210", first.predictionId)
        assertEquals("eng.1", first.leagueSlug)
        assertEquals("English Premier League", first.competitionName)
        assertEquals("SCHEDULED", first.status)
        assertEquals("W,W,W,D,W", first.homeStanding?.formRaw)
        assertEquals(11, first.homeStanding?.won)
        assertEquals(3, first.homeStanding?.draw)
        assertEquals(1, first.homeStanding?.lost)

        val second = fixtures[1]
        assertEquals("FINISHED", second.status)
        assertEquals(3, second.fullTimeHomeGoals)
        assertEquals(0, second.fullTimeAwayGoals)
        assertEquals("Saudi Pro League", second.competitionName)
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
    fun fotMobAndTheSportsDbParsers_extractLeaguesAndNextData() {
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
                          "ccode": "ALB",
                          "name": "Superliga",
                          "matches": [
                            {
                              "id": 991001,
                              "home": { "id": 10, "name": "Partizani", "shortName": "Partizani", "score": 2 },
                              "away": { "id": 11, "name": "Vora", "shortName": "Vora", "score": 0 },
                              "status": { "utcTime": "2026-12-16T15:00:00Z", "finished": true, "started": true, "cancelled": false }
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
        assertEquals("ALB Superliga", fmFixtures[0].competitionName)
        assertEquals("FINISHED", fmFixtures[0].status)
        assertEquals(2, fmFixtures[0].fullTimeHomeGoals)

        val tsdbJson = """
            {
              "events": [
                {
                  "idEvent": "210045",
                  "strSport": "Soccer",
                  "idLeague": "4335",
                  "strLeague": "Spanish La Liga",
                  "strHomeTeam": "Villarreal",
                  "strAwayTeam": "Getafe",
                  "strTimestamp": "2026-12-16T20:00:00Z",
                  "strStatus": "Not Started",
                  "intHomeScore": null,
                  "intAwayScore": null
                }
              ]
            }
        """.trimIndent()

        val tsdbFixtures = TheSportsDBParser.parseEventsDayJson(tsdbJson, TimeZone.getTimeZone("UTC"))
        assertEquals(1, tsdbFixtures.size)
        assertEquals("tsdb_210045", tsdbFixtures[0].predictionId)
        assertEquals("SCHEDULED", tsdbFixtures[0].status)
    }

    @Test
    fun mergeAndEvaluate_deduplicatesCrossSourceNamesAndUpdatesScores() {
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
            competitionCode = "ALB",
            competitionName = "ALB Superliga",
            utcDateIso = "2026-12-16T15:00:00Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 15:00",
            status = "FINISHED",
            homeTeamId = 10,
            homeTeamName = "Partizani",
            homeShortName = "Partizani",
            awayTeamId = 11,
            awayTeamName = "Vora",
            awayShortName = "Vora",
            fullTimeHomeGoals = 2,
            fullTimeAwayGoals = 0,
            idPrefix = "fm",
            externalMatchId = "991001",
            source = FOTMOB_SOURCE,
        )

        val tsdbUnique = RealFootballFixture(
            matchId = 210045,
            competitionCode = "4335",
            competitionName = "Spanish La Liga",
            utcDateIso = "2026-12-16T20:00:00Z",
            localDateIso = "2026-12-16",
            kickoffDisplay = "16 Dec • 20:00",
            status = "FINISHED",
            homeTeamId = 1,
            homeTeamName = "Villarreal",
            homeShortName = "Villarreal",
            awayTeamId = 2,
            awayTeamName = "Getafe",
            awayShortName = "Getafe",
            fullTimeHomeGoals = 1,
            fullTimeAwayGoals = 1,
            idPrefix = "tsdb",
            externalMatchId = "210045",
            source = THESPORTSDB_SOURCE,
        )

        val merged = MultiSourceFootballDataClient.mergeAndDeduplicateFixtures(
            listOf(listOf(fdScheduled), listOf(espnFinishedDuplicate), listOf(fotMobUnique), listOf(tsdbUnique))
        )

        // fd + espn duplicate merged into 1, total = 3 unique matches
        assertEquals(3, merged.size)
        assertEquals("FINISHED", merged[0].status)
        assertEquals(3, merged[0].fullTimeHomeGoals)
        assertEquals(0, merged[0].fullTimeAwayGoals)

        val predictions = listOf(
            MatchPrediction(
                id = "fd_5001", homeTeam = "Man United", awayTeam = "Southampton", league = "Premier League",
                kickoffTime = "19:45", safetyPercentage = 88, h2hSummary = "", homeRecentForm = "",
                awayRecentForm = "", breakdown = ConfidenceBreakdown(), predictionDateIso = "2026-12-16",
            ),
            MatchPrediction(
                id = "fm_991001", homeTeam = "Partizani", awayTeam = "Vora", league = "ALB Superliga",
                kickoffTime = "15:00", safetyPercentage = 84, h2hSummary = "", homeRecentForm = "",
                awayRecentForm = "", breakdown = ConfidenceBreakdown(), predictionDateIso = "2026-12-16",
            ),
            MatchPrediction(
                id = "tsdb_210045", homeTeam = "Villarreal", awayTeam = "Getafe", league = "La Liga",
                kickoffTime = "20:00", safetyPercentage = 81, h2hSummary = "", homeRecentForm = "",
                awayRecentForm = "", breakdown = ConfidenceBreakdown(), predictionDateIso = "2026-12-16",
            ),
        )

        val updates = FootballDataStatistics.evaluateResults(predictions, merged)
        assertTrue(updates[0].resultStatus == MatchResultStatus.EXACT_3_0)
        assertTrue(updates[1].resultStatus == MatchResultStatus.HOME_WIN)
        assertTrue(updates[2].resultStatus == MatchResultStatus.MISSED)
    }
}
