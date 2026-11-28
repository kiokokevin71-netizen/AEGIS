package com.example.ui.screens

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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.AiInsightState
import com.example.domain.model.ConnectionStatus
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.components.XauUsdCandlestickChart
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MarketsScreen(
    state: AegisUiState,
    onSelectTimeframe: (String) -> Unit,
    onTriggerGeminiBriefing: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED
    val quote = state.quote
    val candles = when (state.selectedChartTimeframe) {
        "M5" -> quote.m5Candles
        "M15" -> quote.m15Candles
        else -> quote.m1Candles
    }

    val listState = rememberLazyListState()
    LaunchedEffect(state.aiInsightState) {
        if (state.aiInsightState is AiInsightState.Loading) {
            listState.animateScrollToItem(2)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Live Bid / Ask / Spread / Regime Header
        item {
            AegisGlassCard(highlighted = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "${quote.displayName} (${quote.symbol})",
                            style = MaterialTheme.typography.titleLarge,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = if (isConnected && quote.quoteEpochMs != null) {
                                val t = com.example.util.DateFormatters.formatTimeOnly(quote.quoteEpochMs)
                                "Last tick $t (${quote.quoteAgeSec ?: 0}s ago)"
                            } else {
                                "DISCONNECTED • No live quote stream"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextSecondary
                        )
                    }
                    StatusPillBadge(
                        text = quote.regime.label.uppercase(Locale.US),
                        accentColor = if (isConnected) AegisCyan else AegisTextMuted
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MarketPriceTile(
                        label = "BID",
                        value = quote.bid?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                        color = AegisCrimson
                    )
                    MarketPriceTile(
                        label = "ASK",
                        value = quote.ask?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                        color = AegisEmerald
                    )
                    MarketPriceTile(
                        label = "SPREAD",
                        value = quote.spreadPoints?.let { "${it.toInt()} pts" } ?: "--",
                        color = AegisGold
                    )
                    MarketPriceTile(
                        label = "ATR (14)",
                        value = quote.atr14?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                        color = AegisCyan
                    )
                }
            }
        }

        // Candlestick Chart + Timeframe Switcher
        item {
            AegisGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Live OHLC & EMA Structure",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("M1", "M5", "M15").forEach { tf ->
                            FilterChip(
                                selected = state.selectedChartTimeframe == tf,
                                onClick = { onSelectTimeframe(tf) },
                                label = { Text(tf, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AegisPanelElevated,
                                    selectedLabelColor = AegisCyan
                                ),
                                modifier = Modifier.testTag("tf_chip_$tf")
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                XauUsdCandlestickChart(
                    candles = candles,
                    currentBid = quote.bid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "EMA9: ${quote.ema9?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisCyan
                    )
                    Text(
                        text = "EMA21: ${quote.ema21?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisGold
                    )
                    Text(
                        text = "RSI14: ${quote.rsi14?.let { String.format(Locale.US, "%.1f", it) } ?: "--"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextSecondary
                    )
                }
            }
        }

        // Gemini AI Market & Regime Analyst
        item {
            AegisGlassCard(highlighted = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AegisCyan)
                        Column {
                            Text(
                                text = "AEGIS Gemini Quant Analyst",
                                style = MaterialTheme.typography.titleMedium,
                                color = AegisTextPrimary
                            )
                            Text(
                                text = "Advisory commentary only — never alters risk or submits orders",
                                style = MaterialTheme.typography.bodySmall,
                                color = AegisTextSecondary
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))

                when (val ai = state.aiInsightState) {
                    is AiInsightState.Idle -> {
                        Text(
                            text = "Generate an AI commentary grounded in your live account balance, XAUUSD regime, and 6 specialist agents.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AegisTextSecondary
                        )
                    }
                    is AiInsightState.Loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = AegisCyan,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Synthesizing live telemetry with Gemini...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AegisCyan
                            )
                        }
                    }
                    is AiInsightState.Streaming -> {
                        Text(
                            text = ai.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AegisTextPrimary
                        )
                    }
                    is AiInsightState.Success -> {
                        Text(
                            text = ai.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AegisTextPrimary
                        )
                    }
                    is AiInsightState.Error -> {
                        Text(
                            text = ai.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AegisCrimson,
                            modifier = Modifier.testTag("ai_error_message")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onTriggerGeminiBriefing,
                    enabled = state.aiInsightState !is AiInsightState.Loading && state.aiInsightState !is AiInsightState.Streaming,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AegisCyan,
                        contentColor = AegisBackground
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("generate_ai_briefing_button")
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (state.aiInsightState is AiInsightState.Error) {
                            "Retry Gemini Analysis"
                        } else {
                            "Analyze Live Market & Account"
                        },
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun MarketPriceTile(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color
) {
    Column {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = AegisTextMuted)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = value, style = MaterialTheme.typography.titleMedium, color = color)
    }
}
