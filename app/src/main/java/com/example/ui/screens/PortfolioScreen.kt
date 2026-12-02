package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.OpenPosition
import com.example.domain.model.SignalDirection
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import com.example.util.PriceFormatters
import java.util.Locale
import kotlin.math.abs

@Composable
fun PortfolioScreen(
    state: AegisUiState,
    onClosePosition: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED
    val analytics = state.analytics

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Account Telemetry Summary
        item {
            AegisGlassCard(highlighted = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Connected Account Overview",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary
                    )
                    StatusPillBadge(
                        text = state.account.bridgeState.label,
                        accentColor = if (isConnected) AegisCyan else AegisTextMuted
                    )
                }
                if (isConnected) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${state.account.brokerName} • ${state.account.brokerServer} • #${state.account.loginId}" +
                            (state.account.leverage?.takeIf { it > 0 }?.let { " • 1:$it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextMuted
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StatColumn("Balance", state.account.balance?.let { "$${String.format(Locale.US, "%,.2f", it)}" } ?: "--")
                    StatColumn("Equity", state.account.equity?.let { "$${String.format(Locale.US, "%,.2f", it)}" } ?: "--")
                    StatColumn("Free Margin", state.account.freeMargin?.let { "$${String.format(Locale.US, "%,.2f", it)}" } ?: "--")
                    val liveFloating = state.account.effectiveFloatingPnl()
                    StatColumn(
                        "Floating P/L",
                        if (isConnected) {
                            val sign = if (liveFloating >= 0) "+" else "-"
                            "$sign$${String.format(Locale.US, "%.2f", abs(liveFloating))}"
                        } else "--",
                        valueColor = if (liveFloating >= 0) AegisEmerald else AegisCrimson
                    )
                }
            }
        }

        // 2. Open Positions & Basket Monitor
        item {
            Text(
                text = "Open Positions (${state.openPositions.size})",
                style = MaterialTheme.typography.titleLarge,
                color = AegisTextPrimary
            )
        }

        if (state.openPositions.isEmpty()) {
            item {
                AegisGlassCard {
                    Text(
                        text = if (isConnected) "No active open positions on ${state.account.loginId}." else "DISCONNECTED — Connect account to monitor live positions.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary
                    )
                }
            }
        } else {
            itemsIndexed(
                items = state.openPositions,
                key = { idx, pos -> "${idx}_${pos.contractId}" }
            ) { _, pos ->
                OpenPositionCard(
                    pos = pos,
                    canCloseDemo = state.account.isVirtual,
                    onClose = { onClosePosition(pos.contractId) }
                )
            }
        }

        // 3. Real Trade Analytics
        item {
            AegisGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Account Performance Analytics",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary
                    )
                    StatusPillBadge(
                        text = if (analytics.hasData) "${analytics.totalTrades} DEALS" else "NO DATA",
                        accentColor = if (analytics.hasData) AegisCyan else AegisTextMuted
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (!analytics.hasData) {
                    Text(
                        text = "No closed trades retrieved from connected account yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatColumn("Win Rate", String.format(Locale.US, "%.1f%%", analytics.winRatePct))
                        StatColumn("Profit Factor", String.format(Locale.US, "%.2f", analytics.profitFactor))
                        StatColumn("Expectancy", "$${String.format(Locale.US, "%.2f", analytics.expectancy)}")
                        StatColumn("Max DD", "$${String.format(Locale.US, "%.2f", analytics.maxDrawdownUsd)}")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatColumn("Gross Profit", "+$${String.format(Locale.US, "%.2f", analytics.grossProfit)}", AegisEmerald)
                        StatColumn("Gross Loss", "-$${String.format(Locale.US, "%.2f", analytics.grossLoss)}", AegisCrimson)
                        StatColumn("Avg Hold", "${String.format(Locale.US, "%.1f", analytics.avgHoldingMinutes)}m")
                    }
                }
            }
        }

        // 4. Closed Deals (Real Dates & Timestamps)
        item {
            Text(
                text = "Closed Account History (${state.closedTrades.size})",
                style = MaterialTheme.typography.titleLarge,
                color = AegisTextPrimary
            )
        }

        if (state.closedTrades.isEmpty()) {
            item {
                AegisGlassCard {
                    Text(
                        text = if (isConnected) "No recent closed deals found in account profit_table." else "DISCONNECTED — Connect account to inspect real trade dates and P/L.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary
                    )
                }
            }
        } else {
            itemsIndexed(
                items = state.closedTrades,
                key = { idx, t -> "${idx}_${t.transactionId}_${t.contractId}_${t.sellEpochSec}" }
            ) { _, trade ->
                ClosedTradeCard(trade = trade)
            }
        }
    }
}

@Composable
private fun OpenPositionCard(
    pos: OpenPosition,
    canCloseDemo: Boolean,
    onClose: () -> Unit
) {
    val isPositive = pos.floatingPnl >= 0
    val dateStr = DateFormatters.formatShortDateTime(pos.openEpochSec * 1000L)
    AegisGlassCard(modifier = Modifier.testTag("open_pos_${pos.contractId}")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusPillBadge(
                    text = pos.direction.label,
                    accentColor = if (pos.direction == SignalDirection.BUY) AegisEmerald else AegisCrimson
                )
                Text(text = pos.symbol, style = MaterialTheme.typography.titleMedium, color = AegisTextPrimary)
            }
            Text(
                text = "${if (isPositive) "+" else "-"}$${String.format(Locale.US, "%.2f", abs(pos.floatingPnl))}",
                style = MaterialTheme.typography.titleMedium,
                color = if (isPositive) AegisEmerald else AegisCrimson
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Basket ${pos.basketId} • Stake/Vol ${String.format(Locale.US, "%.2f", pos.volumeOrStake)} • Stage: ${pos.stopStage.label}",
            style = MaterialTheme.typography.bodySmall,
            color = AegisTextSecondary
        )
        Text(
            text = "Entry ${PriceFormatters.formatPrice(pos.entryPrice, pos.symbol)} -> Now ${PriceFormatters.formatPrice(pos.currentPrice, pos.symbol)} • Opened $dateStr",
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextMuted
        )
        if (canCloseDemo) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onClose,
                border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.height(40.dp)
            ) {
                Text("Close Demo Contract", color = AegisCrimson, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ClosedTradeCard(trade: ClosedTrade) {
    val dateStr = DateFormatters.formatClosedTrade(trade.sellEpochSec * 1000L)
    val positive = trade.profitLoss >= 0
    AegisGlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${trade.symbol} • #${trade.contractId}",
                    style = MaterialTheme.typography.titleSmall,
                    color = AegisTextPrimary
                )
                Text(
                    text = dateStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
            }
            Text(
                text = "${if (positive) "+" else "-"}$${String.format(Locale.US, "%.2f", abs(trade.profitLoss))}",
                style = MaterialTheme.typography.titleMedium,
                color = if (positive) AegisEmerald else AegisCrimson
            )
        }
    }
}

@Composable
private fun StatColumn(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = AegisTextPrimary
) {
    Column {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = AegisTextMuted)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = value, style = MaterialTheme.typography.labelLarge, color = valueColor)
    }
}
