package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.PredictionArchiveManager
import com.example.model.GroundingSource
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.ui.components.MatchResultBadge
import com.example.ui.components.TeamFormBarRow
import com.example.ui.components.ThemeToggleChip
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.neonColors
import java.util.Locale

private val TIME_EXTRACT_REGEX = Regex("\\b(\\d{1,2}:\\d{2})\\b")
private val H2H_LINE_REGEX = Regex("^(.+?):\\s*(.+?)\\s+(\\d+)\\s*[-:]\\s*(\\d+)\\s+(.+)$")

private data class ParsedH2hRow(
    val dateLabel: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeGoals: String,
    val awayGoals: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatchDetailScreen(
    prediction: MatchPrediction?,
    isDarkMode: Boolean,
    groundingSources: List<GroundingSource> = emptyList(),
    onToggleDarkMode: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val neon = MaterialTheme.neonColors

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = prediction?.let { "${it.homeTeam} vs ${it.awayTeam}" } ?: "Match Details",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("detail_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back),
                        )
                    }
                },
                actions = {
                    ThemeToggleChip(
                        isDarkMode = isDarkMode,
                        onToggleDarkMode = onToggleDarkMode,
                        modifier = Modifier.padding(end = 10.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (prediction == null) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Match details are unavailable right now.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val timeOnly = remember(prediction.kickoffTime) {
                    TIME_EXTRACT_REGEX.find(prediction.kickoffTime)?.groupValues?.get(1) ?: "TBD"
                }
                val dateLabel = remember(prediction.predictionDateIso) {
                    if (prediction.predictionDateIso.isNotBlank()) {
                        PredictionArchiveManager.formatShortDate(prediction.predictionDateIso)
                    } else {
                        "Today"
                    }
                }
                val forecastBody = remember(prediction) {
                    prediction.forecastSummary.ifBlank {
                        buildFallbackForecast(prediction, dateLabel, timeOnly)
                    }
                }
                val homeInsightBody = remember(prediction) {
                    prediction.homeInsightText.ifBlank {
                        prediction.homeRecentForm.ifBlank { "${prediction.homeTeam} recent form rating: ${prediction.breakdown.homeFormScore}%." }
                    }
                }
                val awayInsightBody = remember(prediction) {
                    prediction.awayInsightText.ifBlank {
                        prediction.awayRecentForm.ifBlank { "${prediction.awayTeam} recent form rating: ${prediction.breakdown.awayFormScore}%." }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxSize()
                        .testTag("match_detail_list"),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 1. Title Header Card ("Home vs Away Prediction")
                    item(key = "detail_title") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, neon.cardBorder),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${prediction.homeTeam} vs ${prediction.awayTeam} Prediction",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (prediction.resultStatus != MatchResultStatus.PENDING) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        MatchResultBadge(
                                            resultStatus = prediction.resultStatus,
                                            actualScore = prediction.actualScore,
                                        )
                                    }
                                    if (prediction.resultNote.isNotBlank()) {
                                        Text(
                                            text = prediction.resultNote,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Hero Matchup Banner (Crests, Kickoff Time, Date, League, 3-0 & Confidence)
                    item(key = "detail_hero_banner") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detail_hero_banner"),
                            shape = MaterialTheme.shapes.extraLarge,
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            border = BorderStroke(1.dp, neon.neonGlow.copy(alpha = 0.55f)),
                        ) {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Image(
                                    painter = painterResource(id = R.drawable.img_hero_stadium),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.matchParentSize(),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    neon.heroScrimStart.copy(alpha = 0.94f),
                                                    neon.heroScrimEnd.copy(alpha = 0.90f),
                                                )
                                            )
                                        )
                                        .padding(18.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        Text(
                                            text = "${prediction.homeTeam} vs ${prediction.awayTeam}",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = Color(0xFFD6E6FF),
                                            textAlign = TextAlign.Center,
                                        )

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceEvenly,
                                        ) {
                                            TeamCrestColumn(
                                                teamName = prediction.homeTeam,
                                                roleLabel = "HOME",
                                                ringColor = Color(0xFF00E5FF),
                                                modifier = Modifier.weight(1f),
                                            )

                                            Column(
                                                modifier = Modifier.weight(1.1f),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Text(
                                                    text = timeOnly,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 26.sp,
                                                    color = Color.White,
                                                )
                                                Text(
                                                    text = dateLabel,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color(0xFFD6E6FF),
                                                )
                                                Text(
                                                    text = prediction.league,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = Color(0xFF9AF6FF),
                                                    textAlign = TextAlign.Center,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }

                                            TeamCrestColumn(
                                                teamName = prediction.awayTeam,
                                                roleLabel = "AWAY",
                                                ringColor = Color(0xFF00E676),
                                                modifier = Modifier.weight(1f),
                                            )
                                        }

                                        HorizontalDivider(color = Color.White.copy(alpha = 0.14f))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Surface(
                                                color = Color(0xFF003B4D),
                                                shape = RoundedCornerShape(12.dp),
                                                border = BorderStroke(1.5.dp, Color(0xFF00E5FF)),
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                ) {
                                                    Text(
                                                        text = "HOME WIN",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                        color = Color(0xFF9AF6FF),
                                                    )
                                                    Text(
                                                        text = prediction.predictedScore,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 20.sp,
                                                        color = Color.White,
                                                    )
                                                }
                                            }

                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Filled.Shield,
                                                            contentDescription = null,
                                                            tint = Color(0xFF00E676),
                                                            modifier = Modifier.size(15.dp),
                                                        )
                                                        Text(
                                                            text = stringResource(R.string.dash_safety_label),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = Color(0xFFD6E6FF),
                                                        )
                                                    }
                                                    Text(
                                                        text = "${prediction.safetyPercentage}%",
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 15.sp,
                                                        color = Color(0xFF00E676),
                                                    )
                                                }
                                                LinearProgressIndicator(
                                                    progress = { (prediction.safetyPercentage / 100f).coerceIn(0f, 1f) },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(7.dp)
                                                        .clip(RoundedCornerShape(50)),
                                                    color = Color(0xFF00E676),
                                                    trackColor = Color.White.copy(alpha = 0.16f),
                                                    strokeCap = StrokeCap.Round,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 3. TIP ANALYSIS / MATCH FORECAST Card
                    item(key = "detail_tip_analysis") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detail_forecast_card"),
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, neon.cardBorder),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Analytics,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "TIP ANALYSIS",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                HorizontalDivider(color = neon.cardBorder.copy(alpha = 0.6f))
                                Text(
                                    text = "MATCH FORECAST",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = forecastBody,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }

                    // 4. KEY INFORMATION & Current Team Form Percentage Bars Card
                    item(key = "detail_key_info") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detail_key_info_card"),
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, neon.cardBorder),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "KEY INFORMATION",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }

                                HorizontalDivider(color = neon.cardBorder.copy(alpha = 0.6f))

                                // Home Team Key Information + Form Bar
                                TeamKeyInfoSection(
                                    teamName = prediction.homeTeam,
                                    roleLabel = "Home",
                                    badgeColor = MaterialTheme.colorScheme.primary,
                                    insightBody = homeInsightBody,
                                    formPercentage = prediction.breakdown.homeFormScore,
                                    recentFormSummary = prediction.homeRecentForm,
                                    barColor = neon.highConfidence,
                                )

                                HorizontalDivider(color = neon.cardBorder.copy(alpha = 0.5f))

                                // Away Team Key Information + Form Bar
                                TeamKeyInfoSection(
                                    teamName = prediction.awayTeam,
                                    roleLabel = "Away",
                                    badgeColor = MaterialTheme.colorScheme.secondary,
                                    insightBody = awayInsightBody,
                                    formPercentage = prediction.breakdown.awayFormScore,
                                    recentFormSummary = prediction.awayRecentForm,
                                    barColor = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    }

                    // 5. HEAD-TO-HEAD (H2H) Actual Match Results Card (No Percentages)
                    item(key = "detail_h2h_results") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detail_h2h_card"),
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, neon.cardBorder),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.TrendingUp,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "HEAD-TO-HEAD (H2H) RESULTS",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }

                                if (prediction.h2hSummary.isNotBlank()) {
                                    Text(
                                        text = prediction.h2hSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                HorizontalDivider(color = neon.cardBorder.copy(alpha = 0.6f))

                                if (prediction.h2hMatchResults.isEmpty()) {
                                    Text(
                                        text = "No recent head-to-head match scores recorded for this pairing.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    prediction.h2hMatchResults.forEachIndexed { index, rawLine ->
                                        val parsed = remember(rawLine) { parseH2hLine(rawLine) }
                                        if (parsed != null) {
                                            H2hFixtureScoreRow(
                                                parsed = parsed,
                                                homeTeamName = prediction.homeTeam,
                                            )
                                        } else {
                                            Text(
                                                text = rawLine,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 13.sp,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(vertical = 4.dp),
                                            )
                                        }
                                        if (index < prediction.h2hMatchResults.lastIndex) {
                                            HorizontalDivider(color = neon.cardBorder.copy(alpha = 0.35f))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (groundingSources.isNotEmpty()) {
                        item(key = "detail_sources") {
                            GroundingSourcesFooter(sources = groundingSources)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamCrestColumn(
    teamName: String,
    roleLabel: String,
    ringColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TeamShieldBadge(
            teamName = teamName,
            ringColor = ringColor,
            sizeDp = 50,
        )
        Text(
            text = roleLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
            color = ringColor,
        )
    }
}

@Composable
private fun TeamShieldBadge(
    teamName: String,
    ringColor: Color,
    sizeDp: Int,
) {
    val monogram = remember(teamName) {
        val parts = teamName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase(Locale.US)
            parts.size == 1 -> parts[0].take(3).uppercase(Locale.US)
            else -> "FC"
        }
    }
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.5.dp, ringColor.copy(alpha = 0.85f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = monogram,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = if (sizeDp >= 44) 14.sp else 11.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun TeamKeyInfoSection(
    teamName: String,
    roleLabel: String,
    badgeColor: Color,
    insightBody: String,
    formPercentage: Int,
    recentFormSummary: String,
    barColor: Color,
) {
    val neon = MaterialTheme.neonColors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TeamShieldBadge(
                teamName = teamName,
                ringColor = badgeColor,
                sizeDp = 34,
            )
            Column {
                Text(
                    text = teamName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "$roleLabel Side",
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                )
            }
        }

        Text(
            text = insightBody,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Surface(
            color = neon.neonGlowSoft,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, neon.cardBorder.copy(alpha = 0.6f)),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                TeamFormBarRow(
                    teamName = teamName,
                    roleLabel = roleLabel,
                    formPercentage = formPercentage,
                    recentFormSummary = recentFormSummary,
                    barColor = barColor,
                )
            }
        }
    }
}

@Composable
private fun H2hFixtureScoreRow(
    parsed: ParsedH2hRow,
    homeTeamName: String,
) {
    val highlightHome = parsed.homeTeam.contains(homeTeamName.take(5), ignoreCase = true)
    val highlightAway = parsed.awayTeam.contains(homeTeamName.take(5), ignoreCase = true)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = parsed.dateLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(86.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = parsed.homeTeam,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (highlightHome) FontWeight.Bold else FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = parsed.awayTeam,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (highlightAway) FontWeight.Bold else FontWeight.Normal,
                ),
                color = if (highlightAway) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.padding(start = 12.dp),
        ) {
            Text(
                text = parsed.homeGoals,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = parsed.awayGoals,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun parseH2hLine(raw: String): ParsedH2hRow? {
    val match = H2H_LINE_REGEX.matchEntire(raw.trim()) ?: return null
    return ParsedH2hRow(
        dateLabel = match.groupValues[1].trim(),
        homeTeam = match.groupValues[2].trim(),
        homeGoals = match.groupValues[3].trim(),
        awayGoals = match.groupValues[4].trim(),
        awayTeam = match.groupValues[5].trim(),
    )
}

private fun buildFallbackForecast(
    prediction: MatchPrediction,
    dateLabel: String,
    timeOnly: String,
): String {
    return buildString {
        append("Statistical Prediction Analysis for this ${prediction.league} game:\n\n")
        append("${prediction.homeTeam} meets ${prediction.awayTeam} in ${prediction.league} on $dateLabel at $timeOnly.\n\n")
        append("Statistics predict a full-time result of ${prediction.predictedScore} (${prediction.safetyPercentage}% confidence).\n\n")
        append("The likely winner is ${prediction.homeTeam}.")
    }
}
