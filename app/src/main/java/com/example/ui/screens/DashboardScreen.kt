package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.PredictionArchiveManager
import com.example.model.GroundingSource
import com.example.model.MatchPrediction
import com.example.model.PredictionUiState
import com.example.ui.AppShellState
import com.example.ui.FREE_MATCH_LIMIT
import com.example.ui.components.ClmTopBar
import com.example.ui.components.MatchPredictionCard
import com.example.ui.components.VipLockedPredictionCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.neonColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class DashboardTab {
    TODAY,
    PREVIOUS_DAY,
    HISTORY,
}

private enum class PredictionFilter {
    ALL,
    FREE_ONLY,
    HIGH_SAFETY,
}

@Composable
fun DashboardScreen(
    state: AppShellState,
    onToggleDarkMode: (Boolean) -> Unit,
    onScanPredictions: () -> Unit,
    onRefreshDateRollover: () -> Unit,
    onCheckResultsForDate: (String) -> Unit,
    onAutoCheckResults: (String) -> Unit,
    onCheckPendingResults: () -> Unit,
    onDismissResultsMessage: () -> Unit,
    onOpenVip: () -> Unit,
    onOpenAccount: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableStateOf(DashboardTab.TODAY) }
    var expandedMatchIds by rememberSaveable { mutableStateOf(setOf<String>()) }
    var activeFilter by rememberSaveable { mutableStateOf(PredictionFilter.ALL) }
    val neon = MaterialTheme.neonColors

    LaunchedEffect(Unit) {
        onRefreshDateRollover()
    }

    BackHandler(enabled = selectedTab != DashboardTab.TODAY) {
        selectedTab = DashboardTab.TODAY
    }

    val predictions: List<MatchPrediction> = when (val predState = state.predictionState) {
        is PredictionUiState.Success -> predState.predictions
        is PredictionUiState.Error -> predState.cachedPredictions
        else -> emptyList()
    }

    val isLockedForToday = (state.predictionState as? PredictionUiState.Success)?.isLockedForToday == true &&
        predictions.isNotEmpty()

    val filteredWithOriginalRank = remember(predictions, activeFilter) {
        predictions.mapIndexed { index, match -> index to match }.filter { (index, match) ->
            when (activeFilter) {
                PredictionFilter.ALL -> true
                PredictionFilter.FREE_ONLY -> index < FREE_MATCH_LIMIT
                PredictionFilter.HIGH_SAFETY -> match.safetyPercentage >= 85
            }
        }
    }

    val lastUpdatedMillis = when (val predState = state.predictionState) {
        is PredictionUiState.Success -> predState.lastUpdatedEpochMillis
        is PredictionUiState.Error -> predState.lastUpdatedEpochMillis
        else -> 0L
    }

    val groundingSources = (state.predictionState as? PredictionUiState.Success)
        ?.groundingSources
        .orEmpty()

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 4.dp,
                windowInsets = WindowInsets.navigationBars,
                modifier = Modifier.testTag("dashboard_bottom_nav"),
            ) {
                NavigationBarItem(
                    selected = selectedTab == DashboardTab.TODAY,
                    onClick = {
                        onRefreshDateRollover()
                        selectedTab = DashboardTab.TODAY
                    },
                    icon = {
                        Icon(
                            imageVector = if (selectedTab == DashboardTab.TODAY) Icons.Filled.Today else Icons.Outlined.Today,
                            contentDescription = stringResource(R.string.tab_today),
                        )
                    },
                    label = { Text(stringResource(R.string.tab_today), maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = neon.neonGlowSoft,
                    ),
                    modifier = Modifier.testTag("nav_tab_today"),
                )
                NavigationBarItem(
                    selected = selectedTab == DashboardTab.PREVIOUS_DAY,
                    onClick = {
                        onRefreshDateRollover()
                        selectedTab = DashboardTab.PREVIOUS_DAY
                    },
                    icon = {
                        Icon(
                            imageVector = if (selectedTab == DashboardTab.PREVIOUS_DAY) Icons.Filled.CalendarToday else Icons.Outlined.CalendarToday,
                            contentDescription = stringResource(R.string.tab_previous_day),
                        )
                    },
                    label = { Text(stringResource(R.string.tab_previous_day), maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = neon.neonGlowSoft,
                    ),
                    modifier = Modifier.testTag("nav_tab_previous_day"),
                )
                NavigationBarItem(
                    selected = selectedTab == DashboardTab.HISTORY,
                    onClick = {
                        onRefreshDateRollover()
                        selectedTab = DashboardTab.HISTORY
                    },
                    icon = {
                        Icon(
                            imageVector = if (selectedTab == DashboardTab.HISTORY) Icons.Filled.History else Icons.Outlined.History,
                            contentDescription = stringResource(R.string.tab_history),
                        )
                    },
                    label = { Text(stringResource(R.string.tab_history), maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = neon.neonGlowSoft,
                    ),
                    modifier = Modifier.testTag("nav_tab_history"),
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize(),
            ) {
                ClmTopBar(
                    isDarkMode = state.isDarkMode,
                    isVipActive = state.isVipActive,
                    onToggleDarkMode = onToggleDarkMode,
                    onOpenVip = onOpenVip,
                    onOpenAccount = onOpenAccount,
                )

                when (selectedTab) {
                    DashboardTab.TODAY -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("predictions_list"),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            // 3-0 Prediction Engine Hero Card
                            item(key = "hero_engine") {
                                MatchEngineHeroCard(
                                    userName = state.userProfile.fullName,
                                    todayDateIso = state.todayDateIso,
                                    totalMatches = predictions.size,
                                    isVipActive = state.isVipActive,
                                    isLockedForToday = isLockedForToday,
                                    isLoading = state.predictionState is PredictionUiState.Loading,
                                    lastUpdatedMillis = lastUpdatedMillis,
                                    onScanClick = onScanPredictions,
                                )
                            }

                            // Error banner if match loading failed
                            if (state.predictionState is PredictionUiState.Error) {
                                item(key = "error_banner") {
                                    Surface(
                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                        shape = MaterialTheme.shapes.medium,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("ai_error_banner"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.ErrorOutline,
                                                contentDescription = "Error",
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Match Load Alert",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                                Text(
                                                    text = state.predictionState.message,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = onScanPredictions,
                                                modifier = Modifier.testTag("retry_scan_button"),
                                            ) {
                                                Text("Retry")
                                            }
                                        }
                                    }
                                }
                            }

                            // Filter Chips Row
                            if (predictions.isNotEmpty()) {
                                item(key = "filter_chips") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        FilterChip(
                                            selected = activeFilter == PredictionFilter.ALL,
                                            onClick = { activeFilter = PredictionFilter.ALL },
                                            label = { Text("All (${predictions.size})") },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = neon.neonGlowSoft,
                                                selectedLabelColor = MaterialTheme.colorScheme.primary,
                                            ),
                                            modifier = Modifier.testTag("filter_all_chip"),
                                        )
                                        FilterChip(
                                            selected = activeFilter == PredictionFilter.FREE_ONLY,
                                            onClick = { activeFilter = PredictionFilter.FREE_ONLY },
                                            label = { Text("Free (3)") },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = neon.neonGlowSoft,
                                                selectedLabelColor = MaterialTheme.colorScheme.primary,
                                            ),
                                            modifier = Modifier.testTag("filter_free_chip"),
                                        )
                                        FilterChip(
                                            selected = activeFilter == PredictionFilter.HIGH_SAFETY,
                                            onClick = { activeFilter = PredictionFilter.HIGH_SAFETY },
                                            label = { Text("85%+ Confidence") },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = neon.neonGlowSoft,
                                                selectedLabelColor = MaterialTheme.colorScheme.primary,
                                            ),
                                            modifier = Modifier.testTag("filter_high_safety_chip"),
                                        )
                                    }
                                }
                            }

                            // Loading State (cleanly displays "Loading matches…" while background work finishes)
                            if (predictions.isEmpty() && state.predictionState is PredictionUiState.Loading) {
                                item(key = "loading_state") {
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("loading_matches_card"),
                                        shape = MaterialTheme.shapes.large,
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, neon.cardBorder),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(28.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            CircularProgressIndicator(
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(36.dp),
                                            )
                                            Text(
                                                text = stringResource(R.string.dash_scanning),
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                            } else if (predictions.isEmpty() && state.predictionState !is PredictionUiState.Error) {
                                item(key = "empty_state") {
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = MaterialTheme.shapes.large,
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, neon.cardBorder),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(24.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.SportsSoccer,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(40.dp),
                                            )
                                            Text(
                                                text = "${PredictionArchiveManager.formatShortDate(state.todayDateIso)} • 3-0 Match Picks",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Button(onClick = onScanPredictions) {
                                                Text(stringResource(R.string.dash_scan_cta))
                                            }
                                        }
                                    }
                                }
                            }

                            // Predictions List (Strictly 3 Free Open + Remaining VIP Locked)
                            itemsIndexed(
                                items = filteredWithOriginalRank,
                                key = { _, pair -> pair.second.id },
                            ) { _, (originalIndex, match) ->
                                val isUnlocked = state.isVipActive || originalIndex < FREE_MATCH_LIMIT
                                if (isUnlocked) {
                                    val isExpanded = match.id in expandedMatchIds
                                    MatchPredictionCard(
                                        prediction = match,
                                        rankIndex = originalIndex,
                                        isExpanded = isExpanded,
                                        onToggleExpand = {
                                            expandedMatchIds = if (isExpanded) {
                                                expandedMatchIds - match.id
                                            } else {
                                                expandedMatchIds + match.id
                                            }
                                        },
                                    )
                                } else {
                                    VipLockedPredictionCard(
                                        prediction = match,
                                        rankIndex = originalIndex,
                                        onUnlockClick = onOpenVip,
                                    )
                                }
                            }

                            // Bottom VIP Subscription CTA Card when Free Tier
                            if (!state.isVipActive && predictions.size > FREE_MATCH_LIMIT) {
                                item(key = "vip_upgrade_cta") {
                                    VipUpsellBanner(
                                        lockedCount = predictions.size - FREE_MATCH_LIMIT,
                                        onOpenVip = onOpenVip,
                                    )
                                }
                            }

                            if (groundingSources.isNotEmpty()) {
                                item(key = "grounding_sources") {
                                    GroundingSourcesFooter(sources = groundingSources)
                                }
                            }
                        }
                    }

                    DashboardTab.PREVIOUS_DAY -> {
                        PreviousDayTabContent(
                            state = state,
                            onCheckResultsForDate = onCheckResultsForDate,
                            onAutoCheckResults = onAutoCheckResults,
                            onDismissStatusMessage = onDismissResultsMessage,
                        )
                    }

                    DashboardTab.HISTORY -> {
                        MonthlyHistoryTabContent(
                            state = state,
                            onCheckPendingResults = onCheckPendingResults,
                            onCheckResultsForDate = onCheckResultsForDate,
                            onOpenVip = onOpenVip,
                            onDismissStatusMessage = onDismissResultsMessage,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchEngineHeroCard(
    userName: String,
    todayDateIso: String,
    totalMatches: Int,
    isVipActive: Boolean,
    isLockedForToday: Boolean,
    isLoading: Boolean,
    lastUpdatedMillis: Long,
    onScanClick: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    val shortDate = remember(todayDateIso) { PredictionArchiveManager.formatShortDate(todayDateIso) }
    val statusBadgeLabel = remember(lastUpdatedMillis, isLockedForToday, shortDate) {
        when {
            isLockedForToday -> "$shortDate • Locked"
            lastUpdatedMillis > 0L -> "$shortDate • " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(lastUpdatedMillis))
            else -> shortDate
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge),
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_hero_stadium),
            contentDescription = "3-0 football prediction dashboard banner",
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            neon.heroScrimStart,
                            neon.heroScrimEnd,
                        )
                    )
                )
                .padding(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (userName.isNotBlank()) "Welcome, $userName" else "3-0 Home Win Radar",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = Color(0xFF00E5FF).copy(alpha = 0.2f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, Color(0xFF00E5FF).copy(alpha = 0.7f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (isLockedForToday) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = "Locked",
                                    tint = Color(0xFF9AF6FF),
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                            Text(
                                text = statusBadgeLabel,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = Color(0xFF9AF6FF),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                Text(
                    text = "Strict 3-0 Home Win Predictions",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )

                Text(
                    text = if (isLockedForToday && totalMatches > 0) {
                        val tierPart = if (isVipActive) {
                            "$totalMatches matches unlocked"
                        } else {
                            "$FREE_MATCH_LIMIT free • ${(totalMatches - FREE_MATCH_LIMIT).coerceAtLeast(0)} VIP locked"
                        }
                        "$tierPart • Tap any match to view H2H results & team form."
                    } else {
                        "Today's date-specific 3-0 home win predictions for $shortDate."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFD6E6FF),
                )

                Button(
                    onClick = onScanClick,
                    enabled = !isLoading,
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isLockedForToday) Color(0xFF003B4D) else Color(0xFF00E5FF),
                        contentColor = if (isLockedForToday) Color(0xFF9AF6FF) else Color(0xFF002029),
                        disabledContainerColor = Color(0xFF00E5FF).copy(alpha = 0.5f),
                        disabledContentColor = Color(0xFF002029),
                    ),
                    border = if (isLockedForToday) BorderStroke(1.dp, Color(0xFF00E5FF).copy(alpha = 0.7f)) else null,
                    modifier = Modifier.testTag("scan_predictions_button"),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFF002029),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.dash_scanning),
                            fontWeight = FontWeight.Bold,
                        )
                    } else if (isLockedForToday) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.dash_locked_cta),
                            fontWeight = FontWeight.Bold,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.dash_scan_cta),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VipUpsellBanner(
    lockedCount: Int,
    onOpenVip: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenVip)
            .testTag("dashboard_vip_banner"),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = neon.vipSurface),
        border = BorderStroke(1.5.dp, neon.neonGlow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_vip_crest),
                contentDescription = "VIP crown crest",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(14.dp)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.WorkspacePremium,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.dash_vip_banner_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "Unlock $lockedCount more high-safety 3-0 home wins for MWK 10,000 / month.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Icon(
                imageVector = Icons.Filled.LockOpen,
                contentDescription = "Subscribe to VIP",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroundingSourcesFooter(sources: List<GroundingSource>) {
    val neon = MaterialTheme.neonColors
    val uriHandler = LocalUriHandler.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("grounding_sources_card"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, neon.cardBorder),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Public,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Verified Fixture Sources",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                sources.forEach { source ->
                    Surface(
                        color = neon.neonGlowSoft,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, neon.cardBorder),
                        modifier = Modifier.clickable(enabled = source.uri.isNotBlank()) {
                            runCatching { uriHandler.openUri(source.uri) }
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = source.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (source.uri.isNotBlank()) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = "Open source ${source.title}",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val Int.sp get() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)
