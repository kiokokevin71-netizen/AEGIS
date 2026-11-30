package com.example.ui.screens

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import java.util.Locale

@Composable
fun SignalDetailScreen(
    signal: ScannedSignal?,
    onBack: () -> Unit,
    onFormatSignalShareText: (ScannedSignal) -> String,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val unavailable = stringResource(R.string.field_unavailable)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("signal_detail_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("signal_detail_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Signals",
                            tint = AegisCyan
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.signal_detail_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = signal?.let { "${it.symbol} • ${it.timeframe} • ${it.id}" } ?: unavailable,
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextMuted
                        )
                    }
                }
                if (signal != null && !signal.archived) {
                    IconButton(
                        onClick = { shareDetailIntent(context, onFormatSignalShareText(signal)) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share Signal Detail",
                            tint = AegisCyan
                        )
                    }
                }
            }
        }

        if (signal == null) {
            item {
                AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Signal record unavailable.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary
                    )
                }
            }
            return@LazyColumn
        }

        val dirColor = when (signal.direction) {
            SignalDirection.BUY -> AegisEmerald
            SignalDirection.SELL -> AegisCrimson
            else -> AegisGold
        }

        // Core Overview
        item {
            AegisGlassCard(highlighted = true, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPillBadge(text = signal.direction.label, accentColor = dirColor, showDot = false)
                        Text(
                            text = "${signal.symbol} (${signal.timeframe})",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = signal.status.label,
                        accentColor = signalStatusColor(signal.status),
                        modifier = Modifier.testTag("detail_status_badge")
                    )
                }
                if (signal.archived) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AegisGold.copy(alpha = 0.14f))
                            .border(1.dp, AegisGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                            .testTag("detail_archived_banner")
                    ) {
                        Text(
                            text = "ARCHIVED • ${signal.invalidatedReason ?: "Previous instrument lock generation"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisGold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                DetailRow("Signal ID", signal.id)
                DetailRow("Lock Generation", "Gen #${signal.instrumentLockGeneration}")
                DetailRow("Strategy", signal.strategy.ifBlank { unavailable })
                DetailRow("Confidence", "${(signal.confidence * 100).toInt()}%")
                DetailRow("Entry Price", if (signal.entryPrice > 0.0) String.format(Locale.US, "%.2f", signal.entryPrice) else unavailable)
                DetailRow("Stop Loss", signal.stopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: unavailable)
                DetailRow("Take Profit", signal.takeProfit?.let { String.format(Locale.US, "%.2f", it) } ?: unavailable)
                DetailRow("Risk / Reward", signal.riskRewardRatio?.let { String.format(Locale.US, "1 : %.2f", it) } ?: unavailable)
                DetailRow("Regime", signal.regime.label)
                DetailRow("Source Broker", signal.sourceBroker.ifBlank { unavailable })
                DetailRow("Generated (UTC)", DateFormatters.formatUtcDateTime(signal.createdAtMs))
                DetailRow("Expires (UTC)", signal.expiresEpochSec?.let { DateFormatters.formatUtcDateTime(it * 1000L) } ?: unavailable)
                DetailRow("Updated (UTC)", DateFormatters.formatUtcDateTime(signal.updatedAtMs))
            }
        }

        // Technical Indicators Snapshot (never fabricated — shows Unavailable when absent)
        item {
            AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Technical Telemetry Snapshot",
                    style = MaterialTheme.typography.titleSmall,
                    color = AegisTextPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))
                DetailRow("EMA 9", signal.ema9?.let { String.format(Locale.US, "%.3f", it) } ?: unavailable, tag = "detail_ema9")
                DetailRow("EMA 21", signal.ema21?.let { String.format(Locale.US, "%.3f", it) } ?: unavailable, tag = "detail_ema21")
                DetailRow("EMA 50", signal.ema50?.let { String.format(Locale.US, "%.3f", it) } ?: unavailable, tag = "detail_ema50")
                DetailRow("RSI (14)", signal.rsi14?.let { String.format(Locale.US, "%.2f", it) } ?: unavailable, tag = "detail_rsi14")
                DetailRow("ATR (14)", signal.atr14?.let { String.format(Locale.US, "%.3f", it) } ?: unavailable, tag = "detail_atr14")
                DetailRow("Spread (pts)", signal.spreadPoints?.let { String.format(Locale.US, "%.1f", it) } ?: unavailable, tag = "detail_spread")
                DetailRow("Quote Freshness", signal.quoteAgeSec?.let { "${it}s" } ?: unavailable, tag = "detail_quote_age")
            }
        }

        // Validation & Authoritative Bridge Execution Status
        item {
            AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Validation & Authoritative Execution",
                    style = MaterialTheme.typography.titleSmall,
                    color = AegisTextPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))

                val validationLabel = when (signal.validationPassed) {
                    true -> "PASSED"
                    false -> "FAILED"
                    null -> unavailable
                }
                val validationColor = when (signal.validationPassed) {
                    true -> AegisEmerald
                    false -> AegisCrimson
                    null -> AegisTextMuted
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Validation Gate", style = MaterialTheme.typography.labelSmall, color = AegisTextMuted)
                    Text(
                        text = validationLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = validationColor,
                        modifier = Modifier.testTag("detail_validation_state")
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Rationale: ${signal.rationale.ifBlank { unavailable }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisTextSecondary
                )

                if (signal.validationReasons.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AegisInsetPanel)
                            .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Validation Checks",
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisCyan
                        )
                        signal.validationReasons.forEach { reason ->
                            Text(
                                text = "• $reason",
                                style = MaterialTheme.typography.bodySmall,
                                color = AegisTextSecondary
                            )
                        }
                    }
                }

                if (!signal.rejectionReason.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AegisCrimson.copy(alpha = 0.14f))
                            .border(1.dp, AegisCrimson.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                            .testTag("detail_rejection_reason")
                    ) {
                        Text(
                            text = "Rejection Reason: ${signal.rejectionReason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisCrimson
                        )
                    }
                }

                HorizontalDivider(
                    color = AegisBorderSubtle,
                    modifier = Modifier.padding(vertical = 10.dp)
                )

                DetailRow("Authoritative Status", signal.status.label)
                DetailRow("Execution Ticket", signal.executionTicket?.let { "#$it" } ?: unavailable)
                DetailRow("Execution Intent ID", signal.executionIntentId ?: unavailable)
                DetailRow("Execution Error", signal.executionError ?: unavailable)

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Execution state is controlled exclusively by the Windows AEGIS Bridge. Android cannot independently mark an order executed.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
            }
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    tag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = AegisTextMuted)
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = if (value == "Unavailable") AegisTextMuted else AegisTextPrimary,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier
        )
    }
}

private fun shareDetailIntent(context: Context, text: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, "AEGIS MT5 Signal Detail")
        type = "text/plain"
    }
    val chooser = Intent.createChooser(sendIntent, "Share MT5 Trading Signal")
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
