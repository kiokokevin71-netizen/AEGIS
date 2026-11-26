package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.AgentProposal
import com.example.domain.model.AiInsightState
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.SignalDirection
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.GlobalRiskHourglassGauge
import com.example.ui.components.GlowingCylindricalBarChart
import com.example.ui.components.MiniBarsCanvas
import com.example.ui.components.MiniSparklineCanvas
import com.example.ui.components.PipelineStagesRow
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
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun DashboardScreen(
    state: AegisUiState,
    onOpenConnectSheet: () -> Unit,
    onRefresh: () -> Unit,
    onSelectDay: (String) -> Unit,
    onTriggerAiBrief: () -> Unit,
    onNavigateToMarkets: () -> Unit,
    onNavigateToRisk: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED
    val isConnecting = state.account.connectionStatus == ConnectionStatus.CONNECTING
    val liveClockText = SimpleDateFormat("EEE, MMM dd, yyyy • HH:mm:ss", Locale.US)
        .format(Date(state.currentEpochMs))

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = maxWidth >= 840.dp

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Pipeline Stages & Live Connection Controls
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PipelineStagesRow(
                        ingestActive = isConnected && state.quote.bid != null,
                        featuresActive = state.quote.atr14 != null,
                        agentsActive = isConnected && !state.config.agentsPaused && state.proposals.isNotEmpty(),
                        executeArmed = isConnected && state.account.isVirtual && !state.config.paperMode && state.config.demoArmed,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onRefresh,
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("sync_data_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh account data",
                                tint = AegisCyan
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenConnectSheet,
                            border = BorderStroke(1.dp, if (isConnected) AegisBorderGlow else AegisCyan),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("connect_account_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = null,
                                tint = AegisCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isConnected) state.account.accountTypeLabel else "Connect",
                                style = MaterialTheme.typography.labelMedium,
                                color = AegisCyan
                            )
                        }
                    }
                }
            }

            // Connection Prompt Banner when Disconnected or Error
            if (!isConnected) {
                item {
                    AegisGlassCard(
                        highlighted = true,
                        onClick = onOpenConnectSheet,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("disconnected_banner")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                StatusPillBadge(
                                    text = if (isConnecting) "CONNECTING..." else "DISCONNECTED • NO ACCOUNT DATA",
                                    accentColor = if (isConnecting) AegisGold else AegisCrimson
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = state.account.statusMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AegisTextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Button(
                                onClick = onOpenConnectSheet,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AegisCyan,
                                    contentColor = AegisBackground
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("connect_account_cta")
                            ) {
                                Text("Connect", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // 2. Hero Account Equity / Net Alpha + 3 Top Mini Telemetry Cards
            item {
                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HeroEquityBlock(
                            state = state,
                            liveClockText = liveClockText,
                            isConnected = isConnected,
                            modifier = Modifier.weight(1.2f)
                        )
                        HeroMiniCardsRow(
                            state = state,
                            isConnected = isConnected,
                            modifier = Modifier.weight(1.8f)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HeroEquityBlock(
                            state = state,
                            liveClockText = liveClockText,
                            isConnected = isConnected,
                            modifier = Modifier.fillMaxWidth()
                        )
                        HeroMiniCardsRow(
                            state = state,
                            isConnected = isConnected,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // 3. Center Split: 7-Day Real Calendar Performance Bar Chart + Global Risk Exposure
            item {
                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        DailyPerformanceCard(
                            state = state,
                            isConnected = isConnected,
                            onSelectDay = onSelectDay,
                            modifier = Modifier.weight(1.55f)
                        )
                        GlobalRiskExposureCard(
                            state = state,
                            isConnected = isConnected,
                            onTriggerAiBrief = onTriggerAiBrief,
                            onNavigateToRisk = onNavigateToRisk,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        DailyPerformanceCard(
                            state = state,
                            isConnected = isConnected,
                            onSelectDay = onSelectDay,
                            modifier = Modifier.fillMaxWidth()
                        )
                        GlobalRiskExposureCard(
                            state = state,
                            isConnected = isConnected,
                            onTriggerAiBrief = onTriggerAiBrief,
                            onNavigateToRisk = onNavigateToRisk,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // 4. Multi-Agent Decision Layer (6 Specialist Agents + Risk Control)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Multi-Agent Decision Layer",
                                style = MaterialTheme.typography.titleLarge,
                                color = AegisTextPrimary
                            )
                            Text(
                                text = if (isConnected) {
                                    "${state.quote.symbol} • ${state.quote.regime.label} • Coordinator: ${state.coordinator.action.label}"
                                } else {
                                    "DISCONNECTED • Awaiting live XAUUSD market feed"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = AegisTextSecondary
                            )
                        }
                        StatusPillBadge(
                            text = state.executionMode.label,
                            accentColor = when {
                                !isConnected -> AegisTextMuted
                                state.config.demoArmed && !state.config.paperMode -> AegisEmerald
                                else -> AegisCyan
                            }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        state.proposals.forEach { proposal ->
                            AgentDecisionCard(
                                proposal = proposal,
                                onClick = onNavigateToMarkets,
                                modifier = Modifier.width(210.dp)
                            )
                        }
                        RiskControlSummaryCard(
                            state = state,
                            isConnected = isConnected,
                            onClick = onNavigateToRisk,
                            modifier = Modifier.width(210.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroEquityBlock(
    state: AegisUiState,
    liveClockText: String,
    isConnected: Boolean,
    modifier: Modifier = Modifier
) {
    val acc = state.account
    val equityDisplay = if (isConnected && acc.equity != null) {
        "${acc.currency} ${String.format(Locale.US, "%,.2f", acc.equity)}"
    } else {
        "DISCONNECTED"
    }
    val dailyPnl = acc.dailyPnl
    val dailyPct = acc.dailyPnlPct

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "AEGIS • ${state.quote.displayName}",
                style = MaterialTheme.typography.titleLarge,
                color = AegisTextPrimary
            )
            if (isConnected) {
                StatusPillBadge(
                    text = acc.loginId.ifBlank { "CONNECTED" },
                    accentColor = if (acc.isVirtual) AegisCyan else AegisGold
                )
            }
        }

        Text(
            text = liveClockText,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextMuted
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = equityDisplay,
                style = MaterialTheme.typography.displaySmall,
                color = if (isConnected) AegisTextPrimary else AegisTextMuted,
                modifier = Modifier.testTag("hero_equity_text")
            )
            if (isConnected && dailyPnl != null) {
                val positive = dailyPnl >= 0
                val badgeColor = if (positive) AegisEmerald else AegisCrimson
                val sign = if (positive) "+" else "-"
                StatusPillBadge(
                    text = "Daily $sign$${String.format(Locale.US, "%.2f", abs(dailyPnl))} (${
                        String.format(Locale.US, "%.2f%%", dailyPct ?: 0.0)
                    })",
                    accentColor = badgeColor
                )
            }
        }
    }
}

@Composable
private fun HeroMiniCardsRow(
    state: AegisUiState,
    isConnected: Boolean,
    modifier: Modifier = Modifier
) {
    val recentPnls = state.closedTrades.take(12).reversed().map { it.profitLoss }
    val candleCloses = state.quote.m1Candles.takeLast(20).map { it.close }

    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Mini Card 1: Kelly / Win Expectancy
        AegisGlassCard(modifier = Modifier.width(156.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.TrendingUp, contentDescription = null, tint = AegisEmerald, modifier = Modifier.size(15.dp))
                Text("Kelly criterion", style = MaterialTheme.typography.bodySmall, color = AegisTextSecondary)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isConnected && state.riskStatus.kellyCriterion != null) {
                    String.format(Locale.US, "%.3f", state.riskStatus.kellyCriterion)
                } else {
                    "NO DATA"
                },
                style = MaterialTheme.typography.titleMedium,
                color = AegisTextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            MiniSparklineCanvas(
                values = recentPnls,
                lineColor = AegisEmerald,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            )
        }

        // Mini Card 2: Active Exposure
        AegisGlassCard(modifier = Modifier.width(156.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.ShowChart, contentDescription = null, tint = AegisCyan, modifier = Modifier.size(15.dp))
                Text("Active exposure", style = MaterialTheme.typography.bodySmall, color = AegisTextSecondary)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isConnected) {
                    "$${String.format(Locale.US, "%.2f", state.riskStatus.activeExposureUsd)}"
                } else {
                    "NO DATA"
                },
                style = MaterialTheme.typography.titleMedium,
                color = AegisTextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            MiniBarsCanvas(
                values = state.openPositions.map { it.volumeOrStake },
                barColor = AegisCyan,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            )
        }

        // Mini Card 3: Live Quote & Regime
        AegisGlassCard(modifier = Modifier.width(166.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Speed, contentDescription = null, tint = AegisIceBlue, modifier = Modifier.size(15.dp))
                Text("XAU/USD Live", style = MaterialTheme.typography.bodySmall, color = AegisTextSecondary)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.quote.bid?.let { String.format(Locale.US, "%.2f", it) } ?: "NO DATA",
                style = MaterialTheme.typography.titleMedium,
                color = if (state.quote.bid != null) AegisCyan else AegisTextMuted
            )
            Spacer(modifier = Modifier.height(8.dp))
            MiniSparklineCanvas(
                values = candleCloses,
                lineColor = AegisIceBlue,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            )
        }
    }
}

@Composable
private fun DailyPerformanceCard(
    state: AegisUiState,
    isConnected: Boolean,
    onSelectDay: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val buckets = state.trailing7Days
    val periodNet = buckets.sumOf { it.netPnl }
    val selected = buckets.firstOrNull { it.dayKey == state.selectedDayKey } ?: buckets.lastOrNull()
    val balanceStr = state.account.balance?.let {
        "Balance: ${state.account.currency} ${String.format(Locale.US, "%,.2f", it)}"
    } ?: "Balance: DISCONNECTED"

    AegisGlassCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column {
                Text(
                    text = "7-Day Realized Performance",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AegisTextSecondary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (isConnected) {
                            val sign = if (periodNet >= 0) "+" else "-"
                            "$sign$${String.format(Locale.US, "%,.2f", abs(periodNet))}"
                        } else {
                            "NO DATA"
                        },
                        style = MaterialTheme.typography.headlineMedium,
                        color = AegisTextPrimary
                    )
                    if (isConnected && selected != null) {
                        StatusPillBadge(
                            text = "${selected.fullDateLabel} • ${selected.tradeCount} deals",
                            accentColor = if (selected.netPnl >= 0) AegisEmerald else AegisCrimson,
                            showDot = false
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(AegisInsetPanel)
                    .border(1.dp, AegisBorderGlow, RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = balanceStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisCyan
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        GlowingCylindricalBarChart(
            buckets = buckets,
            selectedDayKey = state.selectedDayKey,
            isConnected = isConnected,
            currency = state.account.currency,
            onSelectDay = onSelectDay,
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
        )
    }
}

@Composable
private fun GlobalRiskExposureCard(
    state: AegisUiState,
    isConnected: Boolean,
    onTriggerAiBrief: () -> Unit,
    onNavigateToRisk: () -> Unit,
    modifier: Modifier = Modifier
) {
    val risk = state.riskStatus
    val maxOpen = state.config.riskConfig.maxTotalOpenRiskPct.coerceAtLeast(0.01)
    val utilRatio = (risk.openRiskPct / maxOpen).toFloat().coerceIn(0.05f, 1f)

    AegisGlassCard(highlighted = true, modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Global Risk Exposure",
                style = MaterialTheme.typography.titleMedium,
                color = AegisTextPrimary
            )
            StatusPillBadge(
                text = risk.governorStatus,
                accentColor = if (risk.circuitBreakerTripped) AegisCrimson else if (isConnected) AegisCyan else AegisTextMuted
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GlobalRiskHourglassGauge(
                utilizationRatio = if (isConnected) utilRatio else 0.05f,
                circuitTripped = risk.circuitBreakerTripped,
                modifier = Modifier
                    .size(102.dp)
                    .clickable(onClick = onNavigateToRisk)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RiskMetricLine(
                    label = "VaR (95%)",
                    value = risk.var95Pct?.let { String.format(Locale.US, "-%.2f%%", it) } ?: "--",
                    valueColor = AegisCrimson
                )
                RiskMetricLine(
                    label = "Sharpe est.",
                    value = risk.sharpeEstimate?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                    valueColor = AegisCyan
                )
                RiskMetricLine(
                    label = "MaxDrawdown",
                    value = risk.maxDrawdownUsd?.let { String.format(Locale.US, "$%.2f", it) } ?: "--",
                    valueColor = AegisTextPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Coordinator Leader & Gemini AI Quick Briefing Sub-card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(AegisInsetPanel)
                .border(1.dp, AegisBorderGlow, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Coordinator Decision",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                    Text(
                        text = state.coordinator.winningAgent,
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onTriggerAiBrief,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("gemini_quick_brief_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Generate Gemini AI briefing",
                        tint = AegisCyan
                    )
                }
            }
            Text(
                text = state.coordinator.consensusSummary,
                style = MaterialTheme.typography.bodySmall,
                color = AegisCyan
            )
            if (state.aiInsightState is AiInsightState.Success) {
                Text(
                    text = state.aiInsightState.text.take(140) + "...",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun RiskMetricLine(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = AegisTextSecondary)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = valueColor)
    }
}

@Composable
private fun AgentDecisionCard(
    proposal: AgentProposal,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeColor = when (proposal.direction) {
        SignalDirection.BUY -> AegisEmerald
        SignalDirection.SELL -> AegisCrimson
        SignalDirection.NO_TRADE -> if (proposal.statusBadge == "OFFLINE") AegisTextMuted else AegisGold
        else -> AegisCyan
    }

    AegisGlassCard(
        onClick = onClick,
        modifier = modifier.testTag("agent_card_${proposal.agentId.code}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = proposal.agentId.code,
                style = MaterialTheme.typography.labelMedium,
                color = AegisCyan
            )
            StatusPillBadge(text = proposal.statusBadge, accentColor = badgeColor, showDot = false)
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = proposal.agentId.displayName,
            style = MaterialTheme.typography.titleMedium,
            color = AegisTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = proposal.rationale,
            style = MaterialTheme.typography.bodySmall,
            color = AegisTextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.height(32.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RecessedStatBox(
                label = proposal.metric1Label,
                value = proposal.metric1Value,
                modifier = Modifier.weight(1f)
            )
            RecessedStatBox(
                label = proposal.metric2Label,
                value = proposal.metric2Value,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun RiskControlSummaryCard(
    state: AegisUiState,
    isConnected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val risk = state.riskStatus
    val badgeColor = when {
        !isConnected -> AegisTextMuted
        risk.circuitBreakerTripped -> AegisCrimson
        risk.vetoReason != null -> AegisGold
        else -> AegisEmerald
    }
    AegisGlassCard(
        highlighted = true,
        onClick = onClick,
        modifier = modifier.testTag("agent_card_risk_control")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Shield, contentDescription = null, tint = AegisCyan, modifier = Modifier.size(16.dp))
            StatusPillBadge(
                text = if (!isConnected) "OFFLINE" else if (risk.circuitBreakerTripped) "TRIPPED" else "ARMED",
                accentColor = badgeColor,
                showDot = false
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Risk Control",
            style = MaterialTheme.typography.titleMedium,
            color = AegisTextPrimary
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = risk.vetoReason ?: "Open Risk ${String.format(Locale.US, "%.2f%%", risk.openRiskPct)} / ${state.config.riskConfig.maxTotalOpenRiskPct}% limit.",
            style = MaterialTheme.typography.bodySmall,
            color = AegisTextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.height(32.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RecessedStatBox(
                label = "Drawdown",
                value = if (isConnected) String.format(Locale.US, "%.2f%%", risk.dailyDrawdownPct) else "--",
                modifier = Modifier.weight(1f)
            )
            RecessedStatBox(
                label = "Breaches",
                value = if (isConnected) "${risk.breachesCount}" else "--",
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun RecessedStatBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AegisInsetPanel)
            .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = AegisTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
