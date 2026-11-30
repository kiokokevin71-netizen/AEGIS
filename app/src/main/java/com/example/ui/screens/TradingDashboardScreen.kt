package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.OpenPosition
import com.example.domain.model.SignalDirection
import com.example.domain.model.normalizeSupportedInstrument
import com.example.domain.quant.Indicators
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.DrawdownTrackerCard
import com.example.ui.components.HistoricalPnlLineChart
import com.example.ui.components.MiniSparklineCanvas
import com.example.ui.components.RecentExecutedTradesCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisIceBlue
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import com.example.util.LiveClockText
import java.util.Locale
import kotlin.math.abs

@Composable
fun TradingDashboard(
    state: AegisUiState,
    onBack: () -> Unit,
    onOpenConnectSheet: () -> Unit,
    onRefresh: () -> Unit,
    onClosePosition: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED
    val activeInstrument = normalizeSupportedInstrument(state.account.selectedInstrument)
        ?: normalizeSupportedInstrument(state.config.mt5Symbol)
        ?: "XAUUSD"

    val lockedPositions = state.openPositions.filter { pos ->
        normalizeSupportedInstrument(pos.symbol) == activeInstrument
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("trading_dashboard_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Screen Header
        item {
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
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("trading_dashboard_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Overview",
                            tint = AegisCyan
                        )
                    }
                    Column {
                        Text(
                            text = "TradingDashboard",
                            style = MaterialTheme.typography.headlineMedium,
                            color = AegisTextPrimary,
                            modifier = Modifier.testTag("trading_dashboard_title")
                        )
                        LiveClockText(
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextMuted
                        )
                    }
                }

                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("trading_dashboard_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh real-time telemetry",
                        tint = AegisCyan
                    )
                }
            }
        }

        // Card 1: Real-Time Account Balance
        item {
            RealTimeBalanceCard(
                state = state,
                isConnected = isConnected,
                onOpenConnectSheet = onOpenConnectSheet
            )
        }

        // Card 2: Historical Profit & Loss Line Graph
        item {
            HistoricalPnlLineCard(
                state = state,
                isConnected = isConnected
            )
        }

        // Card 2b: Daily & Peak Drawdown Tracker
        item {
            DrawdownTrackerCard(
                account = state.account,
                riskStatus = state.riskStatus,
                riskConfig = state.config.riskConfig,
                samples = state.drawdownHistory
            )
        }

        // Card 3: Last 10 Executed Trades (Scrollable)
        item {
            RecentExecutedTradesCard(
                openPositions = state.openPositions,
                closedTrades = state.closedTrades,
                isConnected = isConnected,
                currency = state.account.currency,
                loginId = state.account.loginId
            )
        }

        // Card 4: Active Locked Instrument Positions
        item {
            ActiveXauUsdPositionsCard(
                activeInstrument = activeInstrument,
                positions = lockedPositions,
                totalAccountPositions = state.openPositions.size,
                isConnected = isConnected,
                canCloseDemo = state.account.isVirtual,
                currency = state.account.currency,
                onClosePosition = onClosePosition
            )
        }

        // Card 4b: Pending MT5 Orders (when bridge connected or orders exist)
        if (state.pendingOrders.isNotEmpty()) {
            item {
                PendingOrdersCard(orders = state.pendingOrders)
            }
        }

        // Card 5: Latest Market Volatility Metrics
        item {
            MarketVolatilityMetricsCard(
                state = state,
                isConnected = isConnected
            )
        }
    }
}

@Composable
private fun HistoricalPnlLineCard(
    state: AegisUiState,
    isConnected: Boolean
) {
    val netPnl = state.closedTrades.sumOf { it.profitLoss }
    val sign = if (netPnl >= 0) "+" else "-"
    AegisGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("historical_pnl_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ShowChart,
                    contentDescription = null,
                    tint = AegisCyan,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Historical Profit & Loss",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary
                    )
                    Text(
                        text = "Cumulative Deriv profit_table curve (${state.closedTrades.size} deals)",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextMuted
                    )
                }
            }

            StatusPillBadge(
                text = if (isConnected && state.closedTrades.isNotEmpty()) {
                    "$sign$${String.format(Locale.US, "%.2f", abs(netPnl))}"
                } else {
                    "NO DATA"
                },
                accentColor = if (!isConnected || state.closedTrades.isEmpty()) {
                    AegisTextMuted
                } else if (netPnl >= 0) {
                    AegisEmerald
                } else {
                    AegisCrimson
                }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        HistoricalPnlLineChart(
            trades = state.closedTrades,
            isConnected = isConnected,
            currency = state.account.currency,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun RealTimeBalanceCard(
    state: AegisUiState,
    isConnected: Boolean,
    onOpenConnectSheet: () -> Unit
) {
    val acc = state.account
    val lastSyncStr = acc.lastSyncedEpochMs?.let {
        DateFormatters.formatShortDateTime(it)
    } ?: "--"

    AegisGlassCard(
        highlighted = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("balance_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AccountBalanceWallet,
                    contentDescription = null,
                    tint = AegisCyan,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Real-Time Account Balance",
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisTextPrimary
                )
            }

            StatusPillBadge(
                text = if (isConnected) acc.accountTypeLabel else "DISCONNECTED",
                accentColor = if (isConnected) {
                    if (acc.isVirtual) AegisEmerald else AegisGold
                } else {
                    AegisCrimson
                }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (!isConnected || acc.balance == null) {
            Text(
                text = "NO ACCOUNT DATA",
                style = MaterialTheme.typography.headlineMedium,
                color = AegisTextMuted
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = acc.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = AegisTextSecondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onOpenConnectSheet,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AegisCyan,
                    contentColor = AegisBackground
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("trading_dashboard_connect_btn")
            ) {
                Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Connect Live Account", style = MaterialTheme.typography.titleSmall)
            }
        } else {
            Text(
                text = "${acc.currency} ${String.format(Locale.US, "%,.2f", acc.balance)}",
                style = MaterialTheme.typography.displaySmall,
                color = AegisTextPrimary,
                modifier = Modifier.testTag("realtime_balance_value")
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${acc.brokerName} (${acc.brokerServer}) • #${acc.loginId} • Synced $lastSyncStr",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPillBadge(
                    text = acc.bridgeState.label,
                    accentColor = if (acc.executionEnabled) AegisEmerald else AegisCyan,
                    showDot = false
                )
                if (acc.leverage != null && acc.leverage > 0) {
                    StatusPillBadge(
                        text = "1:${acc.leverage}",
                        accentColor = AegisGold,
                        showDot = false
                    )
                }
                acc.marginLevel?.takeIf { it > 0.0 }?.let { ml ->
                    StatusPillBadge(
                        text = "Margin ${String.format(Locale.US, "%.0f%%", ml)}",
                        accentColor = AegisCyan,
                        showDot = false
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = AegisBorderSubtle)
            Spacer(modifier = Modifier.height(12.dp))

            val liveFloating = if (
                acc.equity != null &&
                acc.balance != null &&
                abs(acc.floatingPnl) < 1e-9 &&
                abs(acc.equity - acc.balance) > 1e-9
            ) {
                acc.equity - acc.balance
            } else {
                acc.floatingPnl
            }
            val floatSign = if (liveFloating >= 0.0) "+" else "-"
            val floatColor = if (liveFloating >= 0.0) AegisEmerald else AegisCrimson

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricTile(
                    label = "EQUITY",
                    value = acc.equity?.let { String.format(Locale.US, "$%,.2f", it) } ?: "--",
                    valueColor = AegisCyan,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "FREE MARGIN",
                    value = acc.freeMargin?.let { String.format(Locale.US, "$%,.2f", it) } ?: "--",
                    valueColor = AegisTextPrimary,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "FLOATING P/L",
                    value = "$floatSign$${String.format(Locale.US, "%.2f", abs(liveFloating))}",
                    valueColor = floatColor,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("realtime_floating_pnl_tile")
                )
            }
        }
    }
}

@Composable
private fun PendingOrdersCard(
    orders: List<com.example.domain.model.PendingOrder>
) {
    AegisGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pending_orders_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Pending MT5 Orders",
                style = MaterialTheme.typography.titleMedium,
                color = AegisTextPrimary
            )
            StatusPillBadge(
                text = "${orders.size} PENDING",
                accentColor = AegisGold
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            orders.forEach { order ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AegisInsetPanel)
                        .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "${order.symbol} • ${order.orderType} (#${order.ticket})",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Entry ${String.format(Locale.US, "%.2f", order.priceOpen)} | SL ${
                                order.sl?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
                            } | TP ${order.tp?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextSecondary
                        )
                    }
                    Text(
                        text = "${String.format(Locale.US, "%.2f", order.volume)} lots",
                        style = MaterialTheme.typography.labelMedium,
                        color = AegisCyan
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveXauUsdPositionsCard(
    activeInstrument: String,
    positions: List<OpenPosition>,
    totalAccountPositions: Int,
    isConnected: Boolean,
    canCloseDemo: Boolean,
    currency: String,
    onClosePosition: (String) -> Unit
) {
    val netFloating = positions.sumOf { it.floatingPnl }
    val floatSign = if (netFloating >= 0) "+" else "-"

    AegisGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("xauusd_positions_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CandlestickChart,
                    contentDescription = null,
                    tint = AegisGold,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Active $activeInstrument Positions",
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisTextPrimary
                )
            }

            StatusPillBadge(
                text = if (isConnected) "${positions.size} OPEN" else "OFFLINE",
                accentColor = if (!isConnected) AegisTextMuted else if (positions.isEmpty()) AegisCyan else AegisEmerald
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (!isConnected) {
            Text(
                text = "DISCONNECTED — Connect your account to stream open $activeInstrument positions.",
                style = MaterialTheme.typography.bodyMedium,
                color = AegisTextSecondary
            )
        } else if (positions.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AegisInsetPanel)
                    .border(1.dp, AegisBorderSubtle, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "0 ACTIVE $activeInstrument POSITIONS",
                        style = MaterialTheme.typography.labelLarge,
                        color = AegisTextSecondary
                    )
                    Text(
                        text = if (totalAccountPositions > 0) {
                            "$totalAccountPositions non-$activeInstrument contract(s) open in Portfolio."
                        } else {
                            "No open $activeInstrument exposure. Risk Governor ready."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextMuted
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Net $activeInstrument Floating P/L",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisTextSecondary
                )
                Text(
                    text = "$floatSign${String.format(Locale.US, "%.2f", abs(netFloating))} $currency",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (netFloating >= 0) AegisEmerald else AegisCrimson
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                positions.forEach { pos ->
                    PositionRowItem(
                        pos = pos,
                        canCloseDemo = canCloseDemo,
                        onClose = { onClosePosition(pos.contractId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PositionRowItem(
    pos: OpenPosition,
    canCloseDemo: Boolean,
    onClose: () -> Unit
) {
    val isBull = pos.direction == SignalDirection.BUY
    val isProfit = pos.floatingPnl >= 0
    val openTimeStr = DateFormatters.formatShortDateTime(pos.openEpochSec * 1000L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AegisInsetPanel)
            .border(1.dp, AegisBorderGlow.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPillBadge(
                    text = pos.direction.label,
                    accentColor = if (isBull) AegisEmerald else AegisCrimson,
                    showDot = false
                )
                Text(
                    text = "${pos.symbol} • ${pos.basketId}",
                    style = MaterialTheme.typography.titleSmall,
                    color = AegisTextPrimary
                )
            }
            Text(
                text = "${if (isProfit) "+" else "-"}$${String.format(Locale.US, "%.2f", abs(pos.floatingPnl))}",
                style = MaterialTheme.typography.labelLarge,
                color = if (isProfit) AegisEmerald else AegisCrimson
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Entry ${String.format(Locale.US, "%.2f", pos.entryPrice)} | Spot ${String.format(Locale.US, "%.2f", pos.currentPrice)}",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextSecondary
            )
            Text(
                text = "Vol ${String.format(Locale.US, "%.2f", pos.volumeOrStake)}",
                style = MaterialTheme.typography.labelSmall,
                color = AegisCyan
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "SL ${pos.currentSl?.let { String.format(Locale.US, "%.2f", it) } ?: "--"} • ${pos.stopStage.label}",
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
            Text(
                text = openTimeStr,
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
        }

        if (canCloseDemo) {
            OutlinedButton(
                onClick = onClose,
                border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
            ) {
                Text("Close Demo Position", color = AegisCrimson, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun MarketVolatilityMetricsCard(
    state: AegisUiState,
    isConnected: Boolean
) {
    val quote = state.quote
    val stop = state.adaptiveStop
    val atrSeries = Indicators.atrSeries(quote.m1Candles, 14).takeLast(24)
    val bbWidth = Indicators.bollingerBandwidth(quote.m1Candles, 20)
    val volRatio = if (quote.atr14 != null && quote.historicalAtr != null && quote.historicalAtr > 0) {
        quote.atr14 / quote.historicalAtr
    } else null

    AegisGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("volatility_metrics_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = AegisCyan,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Market Volatility Metrics",
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisTextPrimary
                )
            }

            StatusPillBadge(
                text = stop.volatilityState,
                accentColor = when {
                    !isConnected || quote.atr14 == null -> AegisTextMuted
                    stop.volatilityState.contains("EXTREME") -> AegisCrimson
                    stop.volatilityState.contains("ELEVATED") -> AegisGold
                    else -> AegisCyan
                }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (isConnected && quote.bid != null) {
                "${quote.symbol} Bid ${String.format(Locale.US, "%.2f", quote.bid)} / Ask ${
                    quote.ask?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
                } • Regime: ${quote.regime.label}"
            } else {
                "DISCONNECTED • Awaiting live ${quote.symbol} tick & candle stream"
            },
            style = MaterialTheme.typography.bodySmall,
            color = AegisTextSecondary
        )

        Spacer(modifier = Modifier.height(10.dp))

        MiniSparklineCanvas(
            values = atrSeries,
            lineColor = AegisIceBlue,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricTile(
                label = "ATR (14)",
                value = quote.atr14?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                valueColor = AegisCyan,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "VOL RATIO",
                value = volRatio?.let { String.format(Locale.US, "%.2fx", it) } ?: "--",
                valueColor = if ((volRatio ?: 1.0) > 1.35) AegisGold else AegisEmerald,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "SPREAD",
                value = quote.spreadPoints?.let { "${it.toInt()} pts" } ?: "--",
                valueColor = AegisGold,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricTile(
                label = "RSI (14)",
                value = quote.rsi14?.let { String.format(Locale.US, "%.1f", it) } ?: "--",
                valueColor = AegisTextPrimary,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "BB WIDTH",
                value = bbWidth?.let { String.format(Locale.US, "%.3f%%", it * 100) } ?: "--",
                valueColor = AegisIceBlue,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = "SL MULT",
                value = "${stop.adaptiveMultiplier}x ATR",
                valueColor = AegisCyan,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AegisInsetPanel)
            .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
