package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.AiInsightState
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.normalizeSupportedInstrument
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.components.XauUsdCandlestickChart
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.PriceFormatters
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
    val activeInstrument = normalizeSupportedInstrument(state.account.selectedInstrument)
        ?: normalizeSupportedInstrument(state.config.mt5Symbol)
        ?: "XAUUSD"
    val quote = state.quote
    val candles = when (state.selectedChartTimeframe) {
        "M5" -> quote.m5Candles
        "M15" -> quote.m15Candles
        else -> quote.m1Candles
    }

    val listState = rememberLazyListState()
    LaunchedEffect(state.aiInsightState) {
        if (state.aiInsightState is AiInsightState.Loading || state.aiInsightState is AiInsightState.Retrying) {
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${quote.displayName} (${quote.symbol})",
                            style = MaterialTheme.typography.titleLarge,
                            color = AegisTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isConnected && quote.quoteEpochMs != null) {
                                val t = com.example.util.DateFormatters.formatTimeOnly(quote.quoteEpochMs)
                                "Last tick $t (${quote.quoteAgeSec ?: 0}s ago)"
                            } else {
                                "DISCONNECTED • No live quote stream"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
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
                        value = quote.bid?.let { PriceFormatters.formatPrice(it, activeInstrument, quote.pipSize) } ?: "--",
                        color = AegisCrimson
                    )
                    MarketPriceTile(
                        label = "ASK",
                        value = quote.ask?.let { PriceFormatters.formatPrice(it, activeInstrument, quote.pipSize) } ?: "--",
                        color = AegisEmerald
                    )
                    MarketPriceTile(
                        label = "SPREAD",
                        value = quote.spreadPoints?.let { "${it.toInt()} pts" } ?: "--",
                        color = AegisGold
                    )
                    MarketPriceTile(
                        label = "ATR (14)",
                        value = quote.atr14?.let { PriceFormatters.formatAtr(it, activeInstrument, quote.pipSize) } ?: "--",
                        color = AegisCyan
                    )
                }
            }
        }

        // Candlestick Chart + Timeframe Switcher
        item {
            AegisGlassCard {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Live OHLC & EMA Structure",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("M1", "M5", "M15").forEach { tf ->
                            FilterChip(
                                selected = state.selectedChartTimeframe == tf,
                                onClick = { onSelectTimeframe(tf) },
                                label = {
                                    Text(
                                        text = tf,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AegisPanelElevated,
                                    selectedLabelColor = AegisCyan
                                ),
                                modifier = Modifier
                                    .widthIn(min = 52.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("tf_chip_$tf")
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                XauUsdCandlestickChart(
                    candles = candles,
                    currentBid = quote.bid,
                    symbolLabel = activeInstrument,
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
                        text = "EMA9: ${quote.ema9?.let { PriceFormatters.formatPrice(it, activeInstrument, quote.pipSize) } ?: "--"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisCyan
                    )
                    Text(
                        text = "EMA21: ${quote.ema21?.let { PriceFormatters.formatPrice(it, activeInstrument, quote.pipSize) } ?: "--"}",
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
            val aiState = state.aiInsightState
            val (badgeText, badgeColor) = when (aiState) {
                is AiInsightState.Idle -> "READY" to AegisTextMuted
                is AiInsightState.Loading -> "ANALYZING" to AegisCyan
                is AiInsightState.Retrying -> "RETRY ${aiState.attempt}/${aiState.maxAttempts}" to AegisGold
                is AiInsightState.Streaming -> "STREAMING" to AegisCyan
                is AiInsightState.Success -> {
                    val label = if (aiState.attemptsMade > 1) {
                        "LIVE • ${aiState.attemptsMade} TRIES"
                    } else {
                        "LIVE BRIEF"
                    }
                    label to AegisEmerald
                }
                is AiInsightState.Error -> {
                    val label = if (aiState.isRetryableError) "UNREACHABLE" else "ATTN NEEDED"
                    label to AegisCrimson
                }
            }

            AegisGlassCard(
                highlighted = true,
                modifier = Modifier.testTag("gemini_analyst_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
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
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPillBadge(
                        text = badgeText,
                        accentColor = badgeColor,
                        modifier = Modifier.testTag("gemini_status_badge")
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))

                when (aiState) {
                    is AiInsightState.Idle -> {
                        Text(
                            text = "Generate an AI commentary grounded in your live account balance, $activeInstrument regime, and 6 specialist agents.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AegisTextSecondary
                        )
                    }
                    is AiInsightState.Loading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(AegisInsetPanel)
                                .border(1.dp, AegisCyan.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                .padding(12.dp)
                                .testTag("gemini_loading_status")
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = AegisCyan,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Synthesizing live telemetry with Gemini...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AegisCyan
                                )
                                Text(
                                    text = "Streaming 4-section institutional brief from Firebase AI Logic",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AegisTextMuted
                                )
                            }
                        }
                    }
                    is AiInsightState.Retrying -> {
                        val total = aiState.nextDelaySec.coerceAtLeast(1).toFloat()
                        val elapsed = (aiState.nextDelaySec - aiState.remainingSec).coerceAtLeast(0).toFloat()
                        val progress = (elapsed / total).coerceIn(0.05f, 1f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(AegisInsetPanel)
                                .border(1.dp, AegisGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(12.dp)
                                .testTag("gemini_retry_status_card"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = AegisGold,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Intermittent network issue — retrying (${aiState.attempt}/${aiState.maxAttempts})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AegisGold
                                )
                            }
                            Text(
                                text = "${aiState.reason}. Next attempt in ${aiState.remainingSec}s (${aiState.nextDelaySec}s exponential backoff).",
                                style = MaterialTheme.typography.bodySmall,
                                color = AegisTextSecondary
                            )
                            LinearProgressIndicator(
                                progress = { progress },
                                color = AegisGold,
                                trackColor = AegisGold.copy(alpha = 0.2f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(50))
                            )
                        }
                    }
                    is AiInsightState.Streaming -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = aiState.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = AegisTextPrimary
                            )
                            Text(
                                text = "Streaming live Gemini response (attempt ${aiState.attempt})...",
                                style = MaterialTheme.typography.labelSmall,
                                color = AegisCyan
                            )
                        }
                    }
                    is AiInsightState.Success -> {
                        val generatedStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(aiState.generatedAtMs))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = aiState.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = AegisTextPrimary
                            )
                            Text(
                                text = if (aiState.attemptsMade > 1) {
                                    "Generated at $generatedStr • Recovered after ${aiState.attemptsMade} attempts"
                                } else {
                                    "Generated at $generatedStr"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = AegisTextMuted
                            )
                        }
                    }
                    is AiInsightState.Error -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(AegisInsetPanel)
                                .border(1.dp, AegisCrimson.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = aiState.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = AegisCrimson,
                                modifier = Modifier.testTag("ai_error_message")
                            )
                            if (aiState.attemptsMade > 1) {
                                Text(
                                    text = "Exhausted ${aiState.attemptsMade} automatic exponential backoff attempts.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AegisTextMuted
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                val isBusy = aiState is AiInsightState.Loading || aiState is AiInsightState.Streaming
                val buttonLabel = when (aiState) {
                    is AiInsightState.Loading,
                    is AiInsightState.Streaming -> "Generating Live Briefing..."
                    is AiInsightState.Retrying -> "Retry Now (Skip ${aiState.remainingSec}s Wait)"
                    is AiInsightState.Error -> "Retry Gemini Analysis"
                    is AiInsightState.Idle,
                    is AiInsightState.Success -> "Analyze Live Market & Account"
                }
                Button(
                    onClick = onTriggerGeminiBriefing,
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (aiState is AiInsightState.Retrying) AegisGold else AegisCyan,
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
                        text = buttonLabel,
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
