package com.example.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MULTI_SOURCE_TAG = "MultiSourceFootball"
private const val PER_PROVIDER_TIMEOUT_MS = 18_000L

class MultiSourceFootballDataClient(
    private val footballDataClient: FootballDataApiClient = FootballDataApiClient(),
    private val espnClient: EspnSoccerClient = EspnSoccerClient(),
    private val fotMobClient: FotMobClient = FotMobClient(),
    private val theSportsDbClient: TheSportsDBClient = TheSportsDBClient(),
) : FootballDataSource {

    override suspend fun fetchMatchesForDate(
        dateIso: String,
        excludeNonPlayable: Boolean,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        var fdError: Throwable? = null

        val (fdFixtures, espnFixtures, fotMobFixtures, tsdbFixtures) = coroutineScope {
            val fdDeferred = async {
                if (!footballDataClient.isApiKeyConfigured()) {
                    emptyList()
                } else {
                    withTimeoutOrNull(PER_PROVIDER_TIMEOUT_MS) {
                        runCatching {
                            footballDataClient.fetchMatchesForDate(dateIso, excludeNonPlayable)
                        }.onFailure {
                            fdError = it
                            Log.w(MULTI_SOURCE_TAG, "football-data.org skipped/failed: ${it.message}")
                        }.getOrDefault(emptyList())
                    } ?: emptyList()
                }
            }

            val espnDeferred = async {
                withTimeoutOrNull(PER_PROVIDER_TIMEOUT_MS) {
                    runCatching {
                        espnClient.fetchMatchesForDate(dateIso, excludeNonPlayable)
                    }.onFailure {
                        Log.w(MULTI_SOURCE_TAG, "ESPN soccer skipped/failed: ${it.message}")
                    }.getOrDefault(emptyList())
                } ?: emptyList()
            }

            val fotMobDeferred = async {
                withTimeoutOrNull(PER_PROVIDER_TIMEOUT_MS) {
                    runCatching {
                        fotMobClient.fetchMatchesForDate(dateIso, excludeNonPlayable)
                    }.onFailure {
                        Log.w(MULTI_SOURCE_TAG, "FotMob skipped/failed: ${it.message}")
                    }.getOrDefault(emptyList())
                } ?: emptyList()
            }

            val tsdbDeferred = async {
                withTimeoutOrNull(PER_PROVIDER_TIMEOUT_MS) {
                    runCatching {
                        theSportsDbClient.fetchMatchesForDate(dateIso, excludeNonPlayable)
                    }.onFailure {
                        Log.w(MULTI_SOURCE_TAG, "TheSportsDB skipped/failed: ${it.message}")
                    }.getOrDefault(emptyList())
                } ?: emptyList()
            }

            QuadResult(
                fdDeferred.await(),
                espnDeferred.await(),
                fotMobDeferred.await(),
                tsdbDeferred.await(),
            )
        }

        val merged = mergeAndDeduplicateFixtures(
            primaryLists = listOf(fdFixtures, espnFixtures, fotMobFixtures, tsdbFixtures),
        )
        Log.d(
            MULTI_SOURCE_TAG,
            "Fetched pool for $dateIso -> fd=${fdFixtures.size}, espn=${espnFixtures.size}, " +
                "fotmob=${fotMobFixtures.size}, tsdb=${tsdbFixtures.size}, merged=${merged.size}",
        )

        if (merged.isEmpty() && fdError != null) {
            throw fdError!!
        }
        merged
    }

    override suspend fun enrichWithStandingsAndH2h(
        fixtures: List<RealFootballFixture>,
        dateIso: String,
    ): List<RealFootballFixture> = withContext(Dispatchers.IO) {
        if (fixtures.isEmpty()) return@withContext emptyList()

        val fdFixtures = fixtures.filter { it.idPrefix == "fd" }
        val nonFdFixtures = fixtures.filter { it.idPrefix != "fd" }

        // 1. Enrich football-data.org fixtures using official quota-throttled client
        val enrichedFd = if (fdFixtures.isNotEmpty() && footballDataClient.isApiKeyConfigured()) {
            runCatching {
                footballDataClient.enrichWithStandingsAndH2h(fdFixtures, dateIso)
            }.getOrDefault(fdFixtures)
        } else {
            fdFixtures
        }

        // 2. Enrich ESPN fixtures with league standings for up to 8 active leagues
        val espnFixtures = nonFdFixtures.filter { it.idPrefix == "espn" }
        val topEspnLeagues = espnFixtures
            .asSequence()
            .filter { it.leagueSlug.isNotBlank() }
            .groupBy { it.leagueSlug }
            .entries
            .sortedByDescending { (_, group) ->
                group.maxOfOrNull { FootballDataStatistics.computeThreeZeroStrengthScore(it) } ?: 0.0
            }
            .take(8)
            .map { it.key }

        val espnStandingsMap = coroutineScope {
            topEspnLeagues.map { slug ->
                async {
                    val table = withTimeoutOrNull(8_000L) {
                        espnClient.fetchStandings(slug)
                    }.orEmpty()
                    slug to table
                }
            }.awaitAll().toMap()
        }

        val espnWithStandings = espnFixtures.map { fixture ->
            val table = espnStandingsMap[fixture.leagueSlug].orEmpty()
            val tableHome = table[fixture.homeTeamId]
            val tableAway = table[fixture.awayTeamId]
            fixture.copy(
                homeStanding = mergeStandings(primary = tableHome, secondary = fixture.homeStanding),
                awayStanding = mergeStandings(primary = tableAway, secondary = fixture.awayStanding),
            )
        }

        // 3. Enrich top 8 ESPN candidates with match summary (H2H + recent W/D/L form)
        val topEspnIdsForSummary = espnWithStandings
            .sortedByDescending { FootballDataStatistics.computeThreeZeroStrengthScore(it) }
            .take(8)
            .map { it.predictionId }
            .toSet()

        val espnSummaries = coroutineScope {
            espnWithStandings
                .filter { it.predictionId in topEspnIdsForSummary }
                .map { fixture ->
                    async {
                        val enrichment = withTimeoutOrNull(8_000L) {
                            espnClient.fetchMatchSummary(
                                leagueSlug = fixture.leagueSlug,
                                eventId = fixture.externalMatchId,
                                homeTeamId = fixture.homeTeamId,
                                awayTeamId = fixture.awayTeamId,
                            )
                        } ?: EspnMatchEnrichment()
                        fixture.predictionId to enrichment
                    }
                }.awaitAll().toMap()
        }

        val enrichedEspn = espnWithStandings.map { fixture ->
            val summary = espnSummaries[fixture.predictionId]
            if (summary == null) {
                fixture
            } else {
                fixture.copy(
                    h2hMatches = if (summary.h2hMatches.isNotEmpty()) summary.h2hMatches else fixture.h2hMatches,
                    homeStanding = attachFormIfMissing(fixture.homeStanding, fixture.homeTeamId, fixture.homeShortName, summary.homeFormRaw),
                    awayStanding = attachFormIfMissing(fixture.awayStanding, fixture.awayTeamId, fixture.awayShortName, summary.awayFormRaw),
                )
            }
        }

        val otherFixtures = nonFdFixtures.filter { it.idPrefix != "espn" }
        enrichedFd + enrichedEspn + otherFixtures
    }

    private fun mergeStandings(
        primary: RealTeamStanding?,
        secondary: RealTeamStanding?,
    ): RealTeamStanding? {
        if (primary == null) return secondary
        if (secondary == null) return primary
        return primary.copy(
            formRaw = primary.formRaw.ifBlank { secondary.formRaw },
        )
    }

    private fun attachFormIfMissing(
        standing: RealTeamStanding?,
        teamId: Int,
        teamName: String,
        formRaw: String,
    ): RealTeamStanding? {
        if (formRaw.isBlank()) return standing
        if (standing == null) {
            val letters = formRaw.split(",").filter { it in setOf("W", "D", "L") }
            val w = letters.count { it == "W" }
            val d = letters.count { it == "D" }
            val l = letters.count { it == "L" }
            return RealTeamStanding(
                teamId = teamId,
                teamName = teamName,
                position = 0,
                playedGames = letters.size,
                won = w,
                draw = d,
                lost = l,
                points = (w * 3) + d,
                goalsFor = 0,
                goalsAgainst = 0,
                goalDifference = 0,
                formRaw = formRaw,
            )
        }
        return if (standing.formRaw.isBlank()) standing.copy(formRaw = formRaw) else standing
    }

    companion object {
        fun mergeAndDeduplicateFixtures(
            primaryLists: List<List<RealFootballFixture>>,
        ): List<RealFootballFixture> {
            val result = mutableListOf<RealFootballFixture>()
            for (sourceList in primaryLists) {
                for (incoming in sourceList) {
                    val existingIdx = result.indexOfFirst { existing ->
                        FootballDataStatistics.areSameFixture(existing, incoming)
                    }
                    if (existingIdx < 0) {
                        result.add(incoming)
                    } else {
                        result[existingIdx] = mergeDuplicateFixture(result[existingIdx], incoming)
                    }
                }
            }
            return result
        }

        private fun mergeDuplicateFixture(
            existing: RealFootballFixture,
            incoming: RealFootballFixture,
        ): RealFootballFixture {
            val existingHasScore = existing.fullTimeHomeGoals != null && existing.fullTimeAwayGoals != null
            val incomingHasScore = incoming.fullTimeHomeGoals != null && incoming.fullTimeAwayGoals != null
            val upgradeStatus = (existing.status == "SCHEDULED" && incoming.status in setOf("FINISHED", "IN_PLAY", "POSTPONED", "CANCELLED")) ||
                (!existingHasScore && incomingHasScore)

            return existing.copy(
                status = if (upgradeStatus) incoming.status else existing.status,
                fullTimeHomeGoals = existing.fullTimeHomeGoals ?: incoming.fullTimeHomeGoals,
                fullTimeAwayGoals = existing.fullTimeAwayGoals ?: incoming.fullTimeAwayGoals,
                homeStanding = existing.homeStanding ?: incoming.homeStanding,
                awayStanding = existing.awayStanding ?: incoming.awayStanding,
                h2hMatches = if (existing.h2hMatches.isNotEmpty()) existing.h2hMatches else incoming.h2hMatches,
            )
        }
    }

    private data class QuadResult(
        val first: List<RealFootballFixture>,
        val second: List<RealFootballFixture>,
        val third: List<RealFootballFixture>,
        val fourth: List<RealFootballFixture>,
    )
}
