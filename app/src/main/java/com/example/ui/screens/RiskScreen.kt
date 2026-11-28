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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ExecutionMode
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.DrawdownAlertSeverity
import com.example.ui.components.DrawdownTrackerCard
import com.example.ui.components.DrawdownWarningEvaluator
import com.example.ui.components.StatusPillBadge
import com.example.ui.components.drawdownMetricColor
import com.example.ui.components.rememberAnimatedDrawdownColor
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisPanel
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import java.util.Locale

@Composable
fun RiskScreen(
    state: AegisUiState,
    onSetExecutionSafety: (paperMode: Boolean, demoArmed: Boolean) -> Unit,
    onToggleAgentsPaused: () -> Unit,
    onToggleStopNewEntries: () -> Unit,
    onReconnect: () -> Unit,
    onTriggerKillSwitch: () -> Unit,
    onResetKillSwitch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED
    val risk = state.riskStatus
    val cfg = state.config.riskConfig
    val stop = state.adaptiveStop
    var showKillConfirm by remember { mutableStateOf(false) }

    if (showKillConfirm) {
        AlertDialog(
            onDismissRequest = { showKillConfirm = false },
            containerColor = AegisPanel,
            title = {
                Text("Confirm Emergency Kill Switch", color = AegisCrimson)
            },
            text = {
                Text(
                    "This immediately pauses all 6 agents, halts new entries, and attempts to close any open Deriv Demo contracts. Live accounts remain strictly read-only.",
                    color = AegisTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showKillConfirm = false
                        onTriggerKillSwitch()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AegisCrimson)
                ) {
                    Text("EXECUTE KILL SWITCH", color = AegisTextPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { showKillConfirm = false }) {
                    Text("Cancel", color = AegisTextSecondary)
                }
            }
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("risk_screen_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Execution Safety Interlocks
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
                        Icon(Icons.Default.Lock, contentDescription = null, tint = AegisGold)
                        Text(
                            text = "Execution Safety Interlock",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = "LIVE HARD DISABLED",
                        accentColor = AegisCrimson
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Paper Mode",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Observe real live account & market data without order submission.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = state.config.paperMode,
                        onCheckedChange = { paper ->
                            onSetExecutionSafety(paper, false)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisCyan),
                        modifier = Modifier.testTag("paper_mode_switch")
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Arm Deriv Demo Execution",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (state.account.isVirtual) AegisTextPrimary else AegisTextMuted
                        )
                        Text(
                            text = if (state.account.isVirtual) {
                                "Verified virtual account (${state.account.loginId}). Requires Paper Mode OFF."
                            } else {
                                "Requires a verified Deriv Demo (VRTC) connection."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = !state.config.paperMode && state.config.demoArmed && state.account.isVirtual,
                        enabled = state.account.isVirtual && isConnected,
                        onCheckedChange = { armed ->
                            onSetExecutionSafety(!armed, armed)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisEmerald),
                        modifier = Modifier.testTag("demo_arm_switch")
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                StatusPillBadge(
                    text = "ACTIVE STATE: ${state.executionMode.label}",
                    accentColor = when (state.executionMode) {
                        ExecutionMode.DERIV_DEMO_EXECUTION, ExecutionMode.MT5_AUTO_EXECUTION -> AegisEmerald
                        ExecutionMode.LIVE_DISABLED -> AegisCrimson
                        ExecutionMode.PAPER_MODE -> AegisCyan
                    }
                )
            }
        }

        // 2. Independent Risk Governor
        item {
            AegisGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = AegisCyan)
                        Text(
                            text = "Independent Risk Governor",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = risk.governorStatus,
                        accentColor = if (risk.circuitBreakerTripped) AegisCrimson else if (isConnected) AegisEmerald else AegisTextMuted
                    )
                }

                if (risk.vetoReason != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Active Veto: ${risk.vetoReason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisGold
                    )
                }

                val latestDdSample = state.drawdownHistory.lastOrNull()
                val drawdownAssessment = DrawdownWarningEvaluator.assess(
                    account = state.account,
                    riskStatus = risk,
                    riskConfig = cfg,
                    currentDailyOverride = latestDdSample?.dailyDrawdownPct,
                    currentPeakOverride = latestDdSample?.peakDrawdownPct
                )
                val dailyDdColor = rememberAnimatedDrawdownColor(drawdownAssessment.daily.severity)
                val peakDdColor = rememberAnimatedDrawdownColor(drawdownAssessment.peak.severity)

                Spacer(modifier = Modifier.height(12.dp))
                RiskLimitBar(
                    label = "Total Open Risk (${String.format(Locale.US, "%.2f%%", risk.openRiskPct)} / ${cfg.maxTotalOpenRiskPct}%)",
                    progress = (risk.openRiskPct / cfg.maxTotalOpenRiskPct.coerceAtLeast(0.01)).toFloat()
                )
                Spacer(modifier = Modifier.height(10.dp))
                RiskLimitBar(
                    label = "Daily Drawdown (${String.format(Locale.US, "%.2f%%", drawdownAssessment.daily.currentPct)} / ${drawdownAssessment.daily.limitPct}%)",
                    progress = drawdownAssessment.daily.ratio.toFloat(),
                    barColor = dailyDdColor,
                    labelColor = if (drawdownAssessment.daily.severity == DrawdownAlertSeverity.SAFE ||
                        drawdownAssessment.daily.severity == DrawdownAlertSeverity.DISCONNECTED
                    ) AegisTextSecondary else dailyDdColor,
                    modifier = Modifier
                        .testTag("risk_daily_drawdown_bar")
                        .semantics { drawdownMetricColor = dailyDdColor }
                )
                Spacer(modifier = Modifier.height(10.dp))
                RiskLimitBar(
                    label = "Peak Drawdown (${String.format(Locale.US, "%.2f%%", drawdownAssessment.peak.currentPct)} / ${drawdownAssessment.peak.limitPct}%)",
                    progress = drawdownAssessment.peak.ratio.toFloat(),
                    barColor = peakDdColor,
                    labelColor = if (drawdownAssessment.peak.severity == DrawdownAlertSeverity.SAFE ||
                        drawdownAssessment.peak.severity == DrawdownAlertSeverity.DISCONNECTED
                    ) AegisTextSecondary else peakDdColor,
                    modifier = Modifier
                        .testTag("risk_peak_drawdown_bar")
                        .semantics { drawdownMetricColor = peakDdColor }
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Positions: ${risk.openPositionCount}/${cfg.maxConcurrentPositions}",
                        style = MaterialTheme.typography.labelMedium,
                        color = AegisTextSecondary
                    )
                    Text(
                        text = "Risk/Basket: ${cfg.riskPerBasketPct}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = AegisTextSecondary
                    )
                    Text(
                        text = "Max Spread: ${cfg.maxSpreadPoints.toInt()} pts",
                        style = MaterialTheme.typography.labelMedium,
                        color = AegisTextSecondary
                    )
                }
            }
        }

        // 2b. Daily & Peak Drawdown Tracker Chart
        item {
            DrawdownTrackerCard(
                account = state.account,
                riskStatus = risk,
                riskConfig = cfg,
                samples = state.drawdownHistory
            )
        }

        // 3. Adaptive Stop-Loss & Profit Protection Engine
        item {
            AegisGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Adaptive Stop-Loss Engine",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary
                    )
                    StatusPillBadge(
                        text = stop.volatilityState,
                        accentColor = if (stop.currentAtr != null) AegisCyan else AegisTextMuted
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                KeyValueLine("Current ATR(14)", stop.currentAtr?.let { String.format(Locale.US, "%.2f", it) } ?: "--")
                KeyValueLine("Adaptive Multiplier", "${stop.adaptiveMultiplier}x ATR")
                KeyValueLine("Initial SL Distance", stop.initialStopDistance?.let { String.format(Locale.US, "%.2f pts", it) } ?: "--")
                KeyValueLine("Break-Even Status", if (stop.breakEvenActive) "ACTIVATED" else "MONITORING (0.5R+)")
                KeyValueLine("Adaptive Trailing", if (stop.trailingActive) "TRAILING ACTIVE" else "STANDBY (1.5R+)")
                KeyValueLine("Locked Profit", "$${String.format(Locale.US, "%.2f", stop.lockedProfitUsd)}")
                KeyValueLine("Basket Protection", stop.basketProtectionState)
                KeyValueLine("Last Mod Result", stop.lastModificationResult)
            }
        }

        // 4. Operator Controls & Emergency Kill Switch
        item {
            AegisGlassCard {
                Text(
                    text = "Engine Controls",
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisTextPrimary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onToggleAgentsPaused,
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("toggle_agents_button")
                    ) {
                        Icon(
                            imageVector = if (state.config.agentsPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null,
                            tint = AegisCyan
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.config.agentsPaused) "Resume Agents" else "Pause Agents",
                            color = AegisTextPrimary,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }

                    OutlinedButton(
                        onClick = onToggleStopNewEntries,
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("toggle_entries_button")
                    ) {
                        Text(
                            text = if (state.config.newEntriesStopped) "Allow Entries" else "Stop New Entries",
                            color = if (state.config.newEntriesStopped) AegisGold else AegisTextPrimary,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onReconnect,
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("reconnect_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = AegisCyan)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reconnect", color = AegisTextPrimary, style = MaterialTheme.typography.labelMedium)
                    }

                    if (state.config.killSwitchActive) {
                        Button(
                            onClick = onResetKillSwitch,
                            colors = ButtonDefaults.buttonColors(containerColor = AegisEmerald, contentColor = AegisBackground),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("reset_kill_switch_button")
                        ) {
                            Text("Reset Kill Switch", style = MaterialTheme.typography.labelMedium)
                        }
                    } else {
                        Button(
                            onClick = { showKillConfirm = true },
                            colors = ButtonDefaults.buttonColors(containerColor = AegisCrimson, contentColor = AegisTextPrimary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("kill_switch_button")
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Kill Switch", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RiskLimitBar(
    label: String,
    progress: Float,
    barColor: Color = AegisCyan,
    labelColor: Color = AegisTextSecondary,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = labelColor)
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
            color = barColor,
            trackColor = AegisBorderSubtle
        )
    }
}

@Composable
private fun KeyValueLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = AegisTextSecondary)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = AegisTextPrimary)
    }
}
