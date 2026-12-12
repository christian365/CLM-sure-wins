package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.PredictionArchiveManager
import com.example.model.DailyPredictionRecord
import com.example.model.MatchResultStatus
import com.example.ui.AppShellState
import com.example.ui.FREE_MATCH_LIMIT
import com.example.ui.components.ArchivedMatchCard
import com.example.ui.components.VipLockedPredictionCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.neonColors

private enum class HistoryFilter {
    ALL_DAYS,
    WITH_RESULTS,
    EXACT_HITS,
}

@Composable
fun PreviousDayTabContent(
    state: AppShellState,
    onCheckResultsForDate: (String) -> Unit,
    onAutoCheckResults: (String) -> Unit,
    onDismissStatusMessage: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    val yesterdayIso = state.yesterdayDateIso
    val yesterdayRecord = state.yesterdayRecord
    val isChecking = state.checkingResultsForDateIso == yesterdayIso
    var expandedMatchIds by rememberSaveable { mutableStateOf(setOf<String>()) }

    LaunchedEffect(yesterdayIso, yesterdayRecord?.dateIso) {
        if (yesterdayRecord != null &&
            yesterdayRecord.predictions.any { it.resultStatus == MatchResultStatus.PENDING }
        ) {
            onAutoCheckResults(yesterdayIso)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("previous_day_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "prev_day_header") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, neon.cardBorder),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.prev_day_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = PredictionArchiveManager.formatDisplayDate(yesterdayIso),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (yesterdayRecord != null && yesterdayRecord.predictions.isNotEmpty()) {
                            Button(
                                onClick = { onCheckResultsForDate(yesterdayIso) },
                                enabled = !isChecking,
                                shape = MaterialTheme.shapes.medium,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier.testTag("check_yesterday_results_button"),
                            ) {
                                if (isChecking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Checking…")
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.FactCheck,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.prev_day_check_results))
                                }
                            }
                        }
                    }

                    if (yesterdayRecord != null && yesterdayRecord.predictions.isNotEmpty()) {
                        val exactHits = yesterdayRecord.predictions.count { it.resultStatus == MatchResultStatus.EXACT_3_0 }
                        val homeWins = yesterdayRecord.predictions.count {
                            it.resultStatus == MatchResultStatus.EXACT_3_0 || it.resultStatus == MatchResultStatus.HOME_WIN
                        }
                        val missed = yesterdayRecord.predictions.count { it.resultStatus == MatchResultStatus.MISSED }
                        val pending = yesterdayRecord.predictions.count { it.resultStatus == MatchResultStatus.PENDING }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ArchiveStatBox(
                                label = "Picks",
                                value = "${yesterdayRecord.predictions.size}",
                                highlightColor = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            ArchiveStatBox(
                                label = "Exact 3-0",
                                value = "$exactHits",
                                highlightColor = neon.highConfidence,
                                modifier = Modifier.weight(1f),
                            )
                            ArchiveStatBox(
                                label = "Home Wins",
                                value = "$homeWins",
                                highlightColor = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            ArchiveStatBox(
                                label = if (pending > 0) "Pending" else "Missed",
                                value = if (pending > 0) "$pending" else "$missed",
                                highlightColor = if (pending > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        if (!state.resultsStatusMessage.isNullOrBlank()) {
            item(key = "prev_day_status") {
                ResultsFeedbackBanner(
                    message = state.resultsStatusMessage,
                    onDismiss = onDismissStatusMessage,
                )
            }
        }

        if (yesterdayRecord == null || yesterdayRecord.predictions.isEmpty()) {
            item(key = "prev_day_empty") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("previous_day_empty_card"),
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, neon.cardBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.EventNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = stringResource(R.string.prev_day_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(
                                R.string.prev_day_empty_body,
                                PredictionArchiveManager.formatDisplayDate(yesterdayIso),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            itemsIndexed(
                items = yesterdayRecord.predictions,
                key = { _, item -> "prev_${yesterdayRecord.dateIso}_${item.id}" },
            ) { index, match ->
                val isExpanded = match.id in expandedMatchIds
                ArchivedMatchCard(
                    prediction = match,
                    rankIndex = index,
                    isExpanded = isExpanded,
                    onToggleExpand = {
                        expandedMatchIds = if (isExpanded) {
                            expandedMatchIds - match.id
                        } else {
                            expandedMatchIds + match.id
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun MonthlyHistoryTabContent(
    state: AppShellState,
    onCheckPendingResults: () -> Unit,
    onCheckResultsForDate: (String) -> Unit,
    onOpenVip: () -> Unit,
    onDismissStatusMessage: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    val archive = state.archiveState
    var activeFilter by rememberSaveable { mutableStateOf(HistoryFilter.ALL_DAYS) }
    var expandedDayIso by rememberSaveable { mutableStateOf(setOf<String>()) }
    var expandedMatchKeys by rememberSaveable { mutableStateOf(setOf<String>()) }

    val cycleStart = archive.cycleStartDateIso.ifBlank { state.todayDateIso }
    val nextReset = archive.nextResetDateIso.ifBlank { PredictionArchiveManager.addOneMonthIso(cycleStart) }
    val daysUntilReset = PredictionArchiveManager.daysBetween(state.todayDateIso, nextReset).coerceAtLeast(0L)

    val allMatches = remember(archive.days) { archive.days.flatMap { it.predictions } }
    val totalPicks = allMatches.size
    val totalExactHits = allMatches.count { it.resultStatus == MatchResultStatus.EXACT_3_0 }
    val totalHomeWins = allMatches.count {
        it.resultStatus == MatchResultStatus.EXACT_3_0 || it.resultStatus == MatchResultStatus.HOME_WIN
    }
    val decidedMatches = allMatches.count {
        it.resultStatus == MatchResultStatus.EXACT_3_0 ||
            it.resultStatus == MatchResultStatus.HOME_WIN ||
            it.resultStatus == MatchResultStatus.MISSED
    }
    val winRateLabel = if (decidedMatches > 0) {
        "${((totalHomeWins * 100f) / decidedMatches).toInt()}%"
    } else {
        "--"
    }
    val hasPendingPastDay = remember(archive.days, state.todayDateIso) {
        archive.days.any { day ->
            day.dateIso < state.todayDateIso && day.predictions.any { it.resultStatus == MatchResultStatus.PENDING }
        }
    }

    val filteredDays = remember(archive.days, activeFilter) {
        archive.days.filter { day ->
            when (activeFilter) {
                HistoryFilter.ALL_DAYS -> true
                HistoryFilter.WITH_RESULTS -> day.predictions.any {
                    it.resultStatus != MatchResultStatus.PENDING
                }
                HistoryFilter.EXACT_HITS -> day.predictions.any {
                    it.resultStatus == MatchResultStatus.EXACT_3_0
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("monthly_history_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "monthly_archive_summary") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, neon.cardBorder),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CalendarMonth,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.history_archive_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${PredictionArchiveManager.formatShortDate(cycleStart)} → ${PredictionArchiveManager.formatShortDate(nextReset)}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Surface(
                            color = neon.neonGlowSoft,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, neon.neonGlow.copy(alpha = 0.5f)),
                        ) {
                            Text(
                                text = if (daysUntilReset == 0L) "Resets next day" else "Resets in ${daysUntilReset}d",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ArchiveStatBox(
                            label = "Days",
                            value = "${archive.days.size}",
                            highlightColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        ArchiveStatBox(
                            label = "Picks",
                            value = "$totalPicks",
                            highlightColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        ArchiveStatBox(
                            label = "Exact 3-0",
                            value = "$totalExactHits",
                            highlightColor = neon.highConfidence,
                            modifier = Modifier.weight(1f),
                        )
                        ArchiveStatBox(
                            label = "Win Rate",
                            value = winRateLabel,
                            highlightColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Text(
                        text = "All predictions and verified results are archived for one full month, then reset automatically when the monthly cycle ends.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (hasPendingPastDay) {
                        OutlinedButton(
                            onClick = onCheckPendingResults,
                            enabled = state.checkingResultsForDateIso == null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("check_archive_results_button"),
                        ) {
                            if (state.checkingResultsForDateIso != null) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Checking ${PredictionArchiveManager.formatShortDate(state.checkingResultsForDateIso)}…")
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Verify Pending Past Results")
                            }
                        }
                    }
                }
            }
        }

        if (!state.resultsStatusMessage.isNullOrBlank()) {
            item(key = "history_status_banner") {
                ResultsFeedbackBanner(
                    message = state.resultsStatusMessage,
                    onDismiss = onDismissStatusMessage,
                )
            }
        }

        if (archive.days.isNotEmpty()) {
            item(key = "history_filter_chips") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = activeFilter == HistoryFilter.ALL_DAYS,
                        onClick = { activeFilter = HistoryFilter.ALL_DAYS },
                        label = { Text("All (${archive.days.size})") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = neon.neonGlowSoft,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    FilterChip(
                        selected = activeFilter == HistoryFilter.WITH_RESULTS,
                        onClick = { activeFilter = HistoryFilter.WITH_RESULTS },
                        label = { Text("With Results") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = neon.neonGlowSoft,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    FilterChip(
                        selected = activeFilter == HistoryFilter.EXACT_HITS,
                        onClick = { activeFilter = HistoryFilter.EXACT_HITS },
                        label = { Text("3-0 Hits") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = neon.neonGlowSoft,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
        }

        if (filteredDays.isEmpty()) {
            item(key = "history_empty_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, neon.cardBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = stringResource(R.string.history_archive_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.history_archive_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            itemsIndexed(
                items = filteredDays,
                key = { _, day -> "day_${day.dateIso}" },
            ) { _, day ->
                val isDayExpanded = day.dateIso in expandedDayIso
                val isToday = day.dateIso == state.todayDateIso
                val isYesterday = day.dateIso == state.yesterdayDateIso
                val dayLabel = when {
                    isToday -> "Today • ${PredictionArchiveManager.formatDisplayDate(day.dateIso)}"
                    isYesterday -> "Yesterday • ${PredictionArchiveManager.formatDisplayDate(day.dateIso)}"
                    else -> PredictionArchiveManager.formatDisplayDate(day.dateIso)
                }

                ArchivedDayGroupCard(
                    day = day,
                    dayLabel = dayLabel,
                    isToday = isToday,
                    isVipActive = state.isVipActive,
                    isCheckingThisDay = state.checkingResultsForDateIso == day.dateIso,
                    isExpanded = isDayExpanded,
                    expandedMatchKeys = expandedMatchKeys,
                    onToggleDayExpand = {
                        expandedDayIso = if (isDayExpanded) {
                            expandedDayIso - day.dateIso
                        } else {
                            expandedDayIso + day.dateIso
                        }
                    },
                    onToggleMatchExpand = { matchKey ->
                        expandedMatchKeys = if (matchKey in expandedMatchKeys) {
                            expandedMatchKeys - matchKey
                        } else {
                            expandedMatchKeys + matchKey
                        }
                    },
                    onCheckResults = { onCheckResultsForDate(day.dateIso) },
                    onOpenVip = onOpenVip,
                )
            }
        }
    }
}

@Composable
private fun ArchivedDayGroupCard(
    day: DailyPredictionRecord,
    dayLabel: String,
    isToday: Boolean,
    isVipActive: Boolean,
    isCheckingThisDay: Boolean,
    isExpanded: Boolean,
    expandedMatchKeys: Set<String>,
    onToggleDayExpand: () -> Unit,
    onToggleMatchExpand: (String) -> Unit,
    onCheckResults: () -> Unit,
    onOpenVip: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    val exactHits = day.predictions.count { it.resultStatus == MatchResultStatus.EXACT_3_0 }
    val homeWins = day.predictions.count {
        it.resultStatus == MatchResultStatus.EXACT_3_0 || it.resultStatus == MatchResultStatus.HOME_WIN
    }
    val pendingCount = day.predictions.count { it.resultStatus == MatchResultStatus.PENDING }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("archive_day_card_${day.dateIso}"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, neon.cardBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleDayExpand)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "Locked daily predictions",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = dayLabel,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = buildString {
                            append("${day.predictions.size} picks")
                            if (exactHits > 0) append(" • $exactHits exact 3-0")
                            if (homeWins > 0) append(" • $homeWins wins")
                            if (pendingCount > 0) append(" • $pendingCount pending")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (isExpanded) "Collapse day" else "Expand day",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(spring()) + fadeIn(),
                exit = shrinkVertically(spring()) + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HorizontalDivider(color = neon.cardBorder.copy(alpha = 0.5f))

                    if (!isToday && pendingCount > 0) {
                        OutlinedButton(
                            onClick = onCheckResults,
                            enabled = !isCheckingThisDay,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isCheckingThisDay) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Checking results…")
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.FactCheck,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Check Results for ${PredictionArchiveManager.formatShortDate(day.dateIso)}")
                            }
                        }
                    }

                    day.predictions.forEachIndexed { index, match ->
                        val isHiddenTodayVip = isToday && !isVipActive && index >= FREE_MATCH_LIMIT
                        if (isHiddenTodayVip) {
                            VipLockedPredictionCard(
                                prediction = match,
                                rankIndex = index,
                                onUnlockClick = onOpenVip,
                            )
                        } else {
                            val matchKey = "${day.dateIso}_${match.id}"
                            val isMatchExpanded = matchKey in expandedMatchKeys
                            ArchivedMatchCard(
                                prediction = match,
                                rankIndex = index,
                                isExpanded = isMatchExpanded,
                                onToggleExpand = { onToggleMatchExpand(matchKey) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveStatBox(
    label: String,
    value: String,
    highlightColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val neon = MaterialTheme.neonColors
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, neon.cardBorder.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = highlightColor,
                maxLines = 1,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ResultsFeedbackBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    Surface(
        color = neon.neonGlowSoft,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, neon.neonGlow.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Dismiss",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onDismiss)
                    .padding(4.dp),
            )
        }
    }
}
