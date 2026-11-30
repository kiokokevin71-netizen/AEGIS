package com.example.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.SignalsFilterState
import com.example.domain.model.StreamConnectionState
import com.example.domain.model.normalizeSupportedInstrument
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisCyanMuted
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisIceBlue
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import java.util.Locale

@Composable
fun SignalsScreen(
    state: AegisUiState,
    onRefresh: () -> Unit,
    onScanNow: (String) -> Unit,
    onReconnect: () -> Unit,
    onSelectSignal: (String) -> Unit,
    onUpdateFilter: (SignalsFilterState) -> Unit,
    onFormatSignalShareText: (ScannedSignal) -> String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val filter = state.signalsFilter
    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED
    val activeInstrument = normalizeSupportedInstrument(state.account.selectedInstrument)
        ?: normalizeSupportedInstrument(state.config.mt5Symbol)
        ?: "XAUUSD"
    val activeLockGen = state.account.instrumentLockGeneration
        .coerceAtLeast(state.config.instrumentLockGeneration)
        .coerceAtLeast(1)
    val availableSymbols = listOf(activeInstrument)
    val filtered = state.filteredSignals.filter { sig ->
        !sig.archived &&
            normalizeSupportedInstrument(sig.symbol) == activeInstrument &&
            sig.instrumentLockGeneration == activeLockGen
    }
    var showArchived by remember { mutableStateOf(false) }

    val streamAccent = when (state.streamState) {
        StreamConnectionState.LIVE_WS -> AegisEmerald
        StreamConnectionState.POLLING_FALLBACK -> AegisCyan
        StreamConnectionState.RECONNECTING -> AegisGold
        StreamConnectionState.ERROR -> AegisCrimson
        StreamConnectionState.DISCONNECTED -> AegisTextMuted
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("signals_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.signals_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = AegisTextPrimary,
                        modifier = Modifier.testTag("signals_title")
                    )
                    Text(
                        text = stringResource(R.string.signals_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPillBadge(
                        text = state.streamState.label,
                        accentColor = streamAccent,
                        modifier = Modifier.testTag("signals_stream_badge")
                    )
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("signals_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Signals",
                            tint = AegisCyan
                        )
                    }
                }
            }
        }

        // Demo Signals vs Execution Distinction Banner
        item {
            AegisGlassCard(
                highlighted = state.account.executionEnabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.account.executionEnabled && state.account.isVirtual) {
                                "DEMO EXECUTION ARMED • $activeInstrument LOCKED (GEN #$activeLockGen)"
                            } else {
                                "DEMO SIGNALS ONLY • $activeInstrument LOCKED (GEN #$activeLockGen)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.account.executionEnabled && state.account.isVirtual) AegisGold else AegisCyan,
                            modifier = Modifier.testTag("signals_hard_lock_badge")
                        )
                        Text(
                            text = "Active feed strictly isolated to $activeInstrument (Lock Gen #$activeLockGen). Cross-instrument historical signals are archived separately.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onScanNow(state.selectedChartTimeframe) },
                        enabled = isConnected,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AegisCyan,
                            contentColor = AegisBackground
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("signals_scan_now_button")
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Scan", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Offline / Reconnect / Error feedback
        if (!isConnected || !state.signalsAlertsError.isNullOrBlank()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AegisInsetPanel)
                        .border(
                            1.dp,
                            if (!state.signalsAlertsError.isNullOrBlank()) AegisCrimson.copy(alpha = 0.5f) else AegisGold.copy(alpha = 0.4f),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(12.dp)
                        .testTag("signals_offline_banner"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SyncProblem,
                            contentDescription = null,
                            tint = if (!state.signalsAlertsError.isNullOrBlank()) AegisCrimson else AegisGold,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = state.signalsAlertsError ?: stringResource(R.string.signals_offline_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    TextButton(
                        onClick = onReconnect,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Reconnect", color = AegisCyan)
                    }
                }
            }
        }

        if (state.isLoadingSignalsAlerts) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = AegisCyan)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Syncing signals from bridge…", style = MaterialTheme.typography.labelSmall, color = AegisTextSecondary)
                }
            }
        }

        // Filter Panel: Symbol, Direction, Timeframe, Status
        item {
            AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Filters (${filtered.size} / ${state.scannedSignals.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = AegisTextPrimary
                    )
                    if (filter != SignalsFilterState()) {
                        TextButton(
                            onClick = { onUpdateFilter(SignalsFilterState()) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Reset", color = AegisCyan)
                        }
                    }
                }

                // Direction & Timeframe Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(null to "All Dir", SignalDirection.BUY to "BUY", SignalDirection.SELL to "SELL").forEach { (dir, label) ->
                        SignalFilterChip(
                            label = label,
                            selected = filter.direction == dir,
                            onClick = { onUpdateFilter(filter.copy(direction = dir)) },
                            testTag = "filter_dir_${dir?.name ?: "ALL"}"
                        )
                    }
                    listOf(null to "All TF", "M1" to "M1", "M5" to "M5", "M15" to "M15").forEach { (tf, label) ->
                        SignalFilterChip(
                            label = label,
                            selected = filter.timeframe == tf,
                            onClick = { onUpdateFilter(filter.copy(timeframe = tf)) },
                            testTag = "filter_tf_${tf ?: "ALL"}"
                        )
                    }
                }

                // Symbol Row
                if (availableSymbols.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SignalFilterChip(
                            label = "All Symbols",
                            selected = filter.symbol == null,
                            onClick = { onUpdateFilter(filter.copy(symbol = null)) },
                            testTag = "filter_symbol_ALL"
                        )
                        availableSymbols.forEach { sym ->
                            SignalFilterChip(
                                label = sym,
                                selected = filter.symbol.equals(sym, ignoreCase = true),
                                onClick = { onUpdateFilter(filter.copy(symbol = sym)) },
                                testTag = "filter_symbol_$sym"
                            )
                        }
                    }
                }

                // Status Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SignalFilterChip(
                        label = "All Status",
                        selected = filter.status == null,
                        onClick = { onUpdateFilter(filter.copy(status = null)) },
                        testTag = "filter_status_ALL"
                    )
                    SignalStatus.entries.forEach { st ->
                        SignalFilterChip(
                            label = st.label,
                            selected = filter.status == st,
                            onClick = { onUpdateFilter(filter.copy(status = st)) },
                            testTag = "filter_status_${st.name}"
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.signals_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary,
                        modifier = Modifier.testTag("signals_empty_state")
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Connect the Windows MT5 bridge or adjust your filters to inspect live & historical scanner signals.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextMuted
                    )
                }
            }
        } else {
            items(
                items = filtered,
                key = { it.id }
            ) { signal ->
                SignalWindowCard(
                    signal = signal,
                    onClick = { onSelectSignal(signal.id) },
                    onShare = { shareSignalIntent(context, onFormatSignalShareText(signal)) }
                )
            }
        }

        if (state.archivedSignals.isNotEmpty()) {
            item {
                AegisGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("archived_signals_section")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Archived Signals (${state.archivedSignals.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = AegisTextSecondary
                            )
                            Text(
                                text = "Excluded from active feed, alerts, and sharing due to instrument switch or stale lock generation.",
                                style = MaterialTheme.typography.labelSmall,
                                color = AegisTextMuted
                            )
                        }
                        TextButton(
                            onClick = { showArchived = !showArchived },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_archived_signals_button")
                        ) {
                            Text(if (showArchived) "Hide" else "View", color = AegisCyan)
                        }
                    }
                }
            }

            if (showArchived) {
                items(
                    items = state.archivedSignals,
                    key = { "arch_${it.id}" }
                ) { archSig ->
                    ArchivedSignalCard(
                        signal = archSig,
                        onClick = { onSelectSignal(archSig.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SignalFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label, style = MaterialTheme.typography.labelSmall) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AegisPanelElevated,
            selectedLabelColor = AegisCyan,
            containerColor = AegisInsetPanel,
            labelColor = AegisTextSecondary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = AegisBorderSubtle,
            selectedBorderColor = AegisCyan
        ),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    )
}

@Composable
private fun SignalWindowCard(
    signal: ScannedSignal,
    onClick: () -> Unit,
    onShare: () -> Unit
) {
    val unavailable = stringResource(R.string.field_unavailable)
    val dirColor = when (signal.direction) {
        SignalDirection.BUY -> AegisEmerald
        SignalDirection.SELL -> AegisCrimson
        else -> AegisGold
    }
    val statusColor = signalStatusColor(signal.status)

    AegisGlassCard(
        highlighted = signal.status == SignalStatus.EXECUTED || signal.status == SignalStatus.EXECUTING,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signal_card_${signal.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                StatusPillBadge(text = signal.direction.label, accentColor = dirColor, showDot = false)
                Column {
                    Text(
                        text = "${signal.symbol} • ${signal.timeframe}",
                        style = MaterialTheme.typography.titleSmall,
                        color = AegisTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = signal.strategy.ifBlank { unavailable },
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusPillBadge(
                    text = signal.status.label,
                    accentColor = statusColor,
                    modifier = Modifier.testTag("signal_status_${signal.id}")
                )
                IconButton(
                    onClick = onShare,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Share ${signal.symbol} signal",
                        tint = AegisCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MetricMiniCell(
                label = "Entry",
                value = if (signal.entryPrice > 0.0) String.format(Locale.US, "%.2f", signal.entryPrice) else unavailable
            )
            MetricMiniCell(
                label = "Stop Loss",
                value = signal.stopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: unavailable
            )
            MetricMiniCell(
                label = "Take Profit",
                value = signal.takeProfit?.let { String.format(Locale.US, "%.2f", it) } ?: unavailable
            )
            MetricMiniCell(
                label = "R:R",
                value = signal.riskRewardRatio?.let { String.format(Locale.US, "1:%.2f", it) } ?: unavailable
            )
            MetricMiniCell(
                label = "Conf",
                value = "${(signal.confidence * 100).toInt()}%"
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = DateFormatters.formatUtcDateTime(signal.createdAtMs),
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
            Text(
                text = "Tap for indicators →",
                style = MaterialTheme.typography.labelSmall,
                color = AegisCyan
            )
        }
    }
}

@Composable
private fun ArchivedSignalCard(
    signal: ScannedSignal,
    onClick: () -> Unit
) {
    AegisGlassCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("archived_signal_card_${signal.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${signal.symbol} • ${signal.direction.label} (${signal.timeframe}) • Gen #${signal.instrumentLockGeneration}",
                    style = MaterialTheme.typography.titleSmall,
                    color = AegisTextSecondary
                )
                Text(
                    text = signal.invalidatedReason ?: "Archived historical signal",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusPillBadge(
                text = "ARCHIVED",
                accentColor = AegisGold,
                showDot = false
            )
        }
    }
}

@Composable
private fun MetricMiniCell(label: String, value: String) {
    Column {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = AegisTextMuted)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = AegisTextPrimary)
    }
}

fun signalStatusColor(status: SignalStatus): Color {
    return when (status) {
        SignalStatus.EXECUTED -> AegisEmerald
        SignalStatus.EXECUTING -> AegisCyan
        SignalStatus.VALIDATED -> AegisIceBlue
        SignalStatus.QUEUED -> AegisGold
        SignalStatus.DETECTED -> AegisCyanMuted
        SignalStatus.REJECTED -> AegisCrimson
        SignalStatus.EXPIRED -> AegisGold
        SignalStatus.CANCELLED -> AegisTextMuted
        SignalStatus.UNKNOWN -> AegisTextMuted
    }
}

private fun shareSignalIntent(context: Context, text: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, "AEGIS MT5 Signal")
        type = "text/plain"
    }
    val chooser = Intent.createChooser(sendIntent, "Share MT5 Trading Signal")
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
