package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.JournalCategory
import com.example.domain.model.JournalSeverity
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.MiniSparklineCanvas
import com.example.ui.components.StatusPillBadge
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.PriceFormatters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    state: AegisUiState,
    onRunBacktest: (String) -> Unit,
    onClearJournal: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var selectedFilter by remember { mutableStateOf<JournalCategory?>(null) }
    val filteredEntries = remember(state.journalEntries, selectedFilter) {
        if (selectedFilter == null) state.journalEntries
        else state.journalEntries.filter { it.category == selectedFilter }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Chronological Walk-Forward Backtest Card (Zero Look-Ahead Bias)
        item {
            AegisGlassCard(highlighted = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Walk-Forward Validation",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Chronological OOS validation on fetched live OHLC candles",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onRunBacktest(state.selectedChartTimeframe) },
                        colors = ButtonDefaults.buttonColors(containerColor = AegisCyan, contentColor = AegisBackground),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("run_backtest_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Run ${state.selectedChartTimeframe}", style = MaterialTheme.typography.labelMedium)
                    }
                }

                state.backtestReport?.let { rep ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${rep.startDateLabel} -> ${rep.endDateLabel} (${rep.candleCount} bars)",
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextMuted
                        )
                        StatusPillBadge(
                            text = if (rep.walkForwardPassed) "OOS PASSED" else "REJECTED",
                            accentColor = if (rep.walkForwardPassed) AegisEmerald else AegisGold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    MiniSparklineCanvas(
                        values = rep.equityCurve,
                        lineColor = if (rep.netProfitUsd >= 0) AegisEmerald else AegisCrimson,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Trades: ${rep.totalTrades} • IS Win: ${String.format(Locale.US, "%.1f%%", rep.inSampleWinRatePct)} • OOS Win: ${String.format(Locale.US, "%.1f%%", rep.outOfSampleWinRatePct)} • PF: ${String.format(Locale.US, "%.2f", rep.profitFactor)} • MaxDD: ${String.format(Locale.US, "%.2f%%", rep.maxDrawdownPct)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = rep.validationSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
            }
        }

        // 2. Journal Controls & Category Filters
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Audit Journal (${filteredEntries.size})",
                    style = MaterialTheme.typography.titleLarge,
                    color = AegisTextPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                            val exportText = filteredEntries.joinToString("\n") { e ->
                                "[${fmt.format(Date(e.timestampMs))}] [${e.severity}] [${e.category}] ${e.title}: ${e.details}"
                            }.ifBlank { "No AEGIS journal entries." }
                            PriceFormatters.shareTextSafe(
                                context = context,
                                text = exportText,
                                subject = "AEGIS Audit Journal",
                                chooserTitle = "Export AEGIS Journal"
                            )
                        },
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(40.dp)
                            .testTag("export_journal_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Export journal", tint = AegisCyan)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Export", color = AegisTextPrimary, style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onClearJournal,
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(40.dp)
                            .testTag("clear_journal_button")
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Clear journal", tint = AegisTextSecondary)
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedFilter == null,
                    onClick = { selectedFilter = null },
                    label = { Text("ALL", style = MaterialTheme.typography.labelSmall) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AegisPanelElevated,
                        selectedLabelColor = AegisCyan
                    )
                )
                JournalCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedFilter == cat,
                        onClick = { selectedFilter = cat },
                        label = { Text(cat.name, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AegisPanelElevated,
                            selectedLabelColor = AegisCyan
                        )
                    )
                }
            }
        }

        if (filteredEntries.isEmpty()) {
            item {
                AegisGlassCard {
                    Text(
                        text = "No audit events recorded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary
                    )
                }
            }
        } else {
            items(filteredEntries, key = { it.id }) { entry ->
                val timeStr = com.example.util.DateFormatters.formatShortDateTime(entry.timestampMs)
                val sevColor = when (entry.severity) {
                    JournalSeverity.SUCCESS -> AegisEmerald
                    JournalSeverity.WARNING -> AegisGold
                    JournalSeverity.ERROR -> AegisCrimson
                    JournalSeverity.INFO -> AegisCyan
                }
                AegisGlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPillBadge(text = entry.category.name, accentColor = sevColor, showDot = true)
                        Text(text = timeStr, style = MaterialTheme.typography.labelSmall, color = AegisTextMuted)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = entry.title, style = MaterialTheme.typography.titleSmall, color = AegisTextPrimary)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = entry.details, style = MaterialTheme.typography.bodySmall, color = AegisTextSecondary)
                }
            }
        }
    }
}
