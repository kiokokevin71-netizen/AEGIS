package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.ClosedTrade
import com.example.domain.model.OpenPosition
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import com.example.util.PriceFormatters
import java.util.Locale
import kotlin.math.abs

enum class ExecutedTradeStatus(val label: String) {
    OPEN("OPEN"),
    WON("WON"),
    LOST("LOST"),
    CLOSED("CLOSED")
}

data class ExecutedTradeItem(
    val uniqueKey: String,
    val contractId: String,
    val symbol: String,
    val sideLabel: String,
    val status: ExecutedTradeStatus,
    val entryPriceLabel: String,
    val profitLoss: Double,
    val executedEpochSec: Long,
    val dateTimeLabel: String
)

fun buildLastTenExecutedTrades(
    openPositions: List<OpenPosition>,
    closedTrades: List<ClosedTrade>,
    currency: String
): List<ExecutedTradeItem> {
    val openContractIds = openPositions.mapTo(HashSet()) { it.contractId }
    val combined = ArrayList<ExecutedTradeItem>(openPositions.size + closedTrades.size)

    openPositions.forEachIndexed { idx, pos ->
        val entryDisplay = when {
            pos.entryPrice > 0.0 -> PriceFormatters.formatGroupedPrice(pos.entryPrice, pos.symbol)
            pos.volumeOrStake > 0.0 -> "$currency ${String.format(Locale.US, "%.2f", pos.volumeOrStake)}"
            else -> "--"
        }
        combined.add(
            ExecutedTradeItem(
                uniqueKey = "open_${idx}_${pos.contractId}",
                contractId = pos.contractId,
                symbol = pos.symbol,
                sideLabel = pos.direction.label,
                status = ExecutedTradeStatus.OPEN,
                entryPriceLabel = entryDisplay,
                profitLoss = pos.floatingPnl,
                executedEpochSec = pos.openEpochSec,
                dateTimeLabel = DateFormatters.formatClosedTrade(pos.openEpochSec * 1000L)
            )
        )
    }

    closedTrades.forEachIndexed { idx, trade ->
        if (trade.contractId.isNotBlank() && trade.contractId in openContractIds) {
            return@forEachIndexed
        }
        val status = when {
            trade.profitLoss > 0.0 -> ExecutedTradeStatus.WON
            trade.profitLoss < 0.0 -> ExecutedTradeStatus.LOST
            else -> ExecutedTradeStatus.CLOSED
        }
        val entryDisplay = when {
            trade.entrySpot != null && trade.entrySpot > 0.0 ->
                PriceFormatters.formatGroupedPrice(trade.entrySpot, trade.symbol)
            trade.buyPrice > 0.0 ->
                String.format(Locale.US, "$%,.2f", trade.buyPrice)
            else -> "--"
        }
        val side = resolveTradeSide(trade.actionType, trade.shortcode)
        val tsSec = maxOf(trade.sellEpochSec, trade.purchaseEpochSec)
        combined.add(
            ExecutedTradeItem(
                uniqueKey = "closed_${idx}_${trade.transactionId}_${trade.contractId}_$tsSec",
                contractId = trade.contractId.ifBlank { trade.transactionId },
                symbol = trade.symbol,
                sideLabel = side,
                status = status,
                entryPriceLabel = entryDisplay,
                profitLoss = trade.profitLoss,
                executedEpochSec = tsSec,
                dateTimeLabel = DateFormatters.formatClosedTrade(tsSec * 1000L)
            )
        )
    }

    return combined
        .sortedByDescending { it.executedEpochSec }
        .take(10)
}

private fun resolveTradeSide(actionType: String, shortcode: String): String {
    val combined = "$actionType $shortcode".uppercase(Locale.US)
    return when {
        combined.contains("PUT") || combined.contains("MULTDOWN") || combined.contains("SELL") -> "SELL"
        combined.contains("CALL") || combined.contains("MULTUP") || combined.contains("BUY") -> "BUY"
        else -> actionType.uppercase(Locale.US).ifBlank { "TRADE" }
    }
}

@Composable
fun RecentExecutedTradesCard(
    openPositions: List<OpenPosition>,
    closedTrades: List<ClosedTrade>,
    isConnected: Boolean,
    currency: String,
    loginId: String,
    modifier: Modifier = Modifier
) {
    val recentTrades = remember(openPositions, closedTrades, currency) {
        buildLastTenExecutedTrades(openPositions, closedTrades, currency)
    }

    AegisGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("recent_executed_trades_card")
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
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ReceiptLong,
                    contentDescription = null,
                    tint = AegisCyan,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Last 10 Executed Trades",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary
                    )
                    Text(
                        text = if (isConnected) {
                            "Deriv account ${loginId.ifBlank { "stream" }} • Scrollable feed"
                        } else {
                            "Connect Deriv account for real execution history"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            StatusPillBadge(
                text = if (isConnected) "${recentTrades.size} / 10" else "OFFLINE",
                accentColor = if (isConnected && recentTrades.isNotEmpty()) AegisCyan else AegisTextMuted
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        RecentExecutedTradesList(
            trades = recentTrades,
            isConnected = isConnected,
            currency = currency
        )
    }
}

@Composable
fun RecentExecutedTradesList(
    trades: List<ExecutedTradeItem>,
    isConnected: Boolean,
    currency: String,
    modifier: Modifier = Modifier
) {
    if (!isConnected) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AegisInsetPanel)
                .border(1.dp, AegisBorderSubtle, RoundedCornerShape(12.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "DISCONNECTED • CONNECT DERIV ACCOUNT FOR EXECUTED TRADES",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    if (trades.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AegisInsetPanel)
                .border(1.dp, AegisBorderSubtle, RoundedCornerShape(12.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "NO EXECUTED TRADES FOUND ON ACCOUNT",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val listState = rememberLazyListState()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "CONTRACT / DATE",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                modifier = Modifier.weight(1.45f)
            )
            Text(
                text = "STATUS",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(68.dp)
            )
            Text(
                text = "ENTRY",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(0.85f)
            )
            Text(
                text = "P/L ($currency)",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(0.9f)
            )
        }

        HorizontalDivider(color = AegisBorderSubtle)
        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp, max = 300.dp)
                .testTag("recent_executed_trades_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(
                items = trades,
                key = { _, item -> item.uniqueKey }
            ) { index, item ->
                ExecutedTradeListRow(
                    item = item,
                    modifier = Modifier.testTag("executed_trade_row_$index")
                )
            }
        }
    }
}

@Composable
private fun ExecutedTradeListRow(
    item: ExecutedTradeItem,
    modifier: Modifier = Modifier
) {
    val isProfit = item.profitLoss >= 0.0
    val pnlSign = if (isProfit) "+" else "-"
    val pnlColor = if (item.profitLoss == 0.0) {
        AegisTextSecondary
    } else if (isProfit) {
        AegisEmerald
    } else {
        AegisCrimson
    }

    val statusColor: Color = when (item.status) {
        ExecutedTradeStatus.OPEN -> AegisCyan
        ExecutedTradeStatus.WON -> AegisEmerald
        ExecutedTradeStatus.LOST -> AegisCrimson
        ExecutedTradeStatus.CLOSED -> AegisTextSecondary
    }

    val borderColor = if (item.status == ExecutedTradeStatus.OPEN) {
        AegisBorderGlow.copy(alpha = 0.7f)
    } else {
        AegisBorderSubtle
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AegisInsetPanel)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1.45f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "${item.symbol} • ${item.sideLabel}",
                style = MaterialTheme.typography.labelLarge,
                color = AegisTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "#${item.contractId} • ${item.dateTimeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Box(
            modifier = Modifier.width(68.dp),
            contentAlignment = Alignment.Center
        ) {
            StatusPillBadge(
                text = item.status.label,
                accentColor = statusColor,
                showDot = item.status == ExecutedTradeStatus.OPEN
            )
        }

        Text(
            text = item.entryPriceLabel,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextSecondary,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.85f)
        )

        Text(
            text = "$pnlSign$${String.format(Locale.US, "%.2f", abs(item.profitLoss))}",
            style = MaterialTheme.typography.labelLarge,
            color = pnlColor,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.9f)
        )
    }
}
