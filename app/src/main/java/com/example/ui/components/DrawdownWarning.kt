package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCrimsonBg
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisTextMuted
import java.util.Locale

enum class DrawdownAlertSeverity {
    DISCONNECTED,
    SAFE,
    APPROACHING,
    EXCEEDED
}

data class DrawdownMetricAssessment(
    val currentPct: Double,
    val limitPct: Double,
    val ratio: Double,
    val severity: DrawdownAlertSeverity
)

data class DrawdownOverallAssessment(
    val daily: DrawdownMetricAssessment,
    val peak: DrawdownMetricAssessment,
    val overallSeverity: DrawdownAlertSeverity,
    val warningMessage: String?
)

val DrawdownMetricColorKey = SemanticsPropertyKey<Color>("DrawdownMetricColor")
var SemanticsPropertyReceiver.drawdownMetricColor by DrawdownMetricColorKey

object DrawdownWarningEvaluator {
    const val APPROACHING_THRESHOLD = 0.75

    fun assessMetric(
        currentPct: Double,
        limitPct: Double,
        isConnected: Boolean
    ): DrawdownMetricAssessment {
        val safeLimit = limitPct.coerceAtLeast(0.01)
        val cleanCurrent = currentPct.coerceAtLeast(0.0)
        val ratio = cleanCurrent / safeLimit
        val severity = when {
            !isConnected -> DrawdownAlertSeverity.DISCONNECTED
            ratio >= 1.0 -> DrawdownAlertSeverity.EXCEEDED
            ratio >= APPROACHING_THRESHOLD -> DrawdownAlertSeverity.APPROACHING
            else -> DrawdownAlertSeverity.SAFE
        }
        return DrawdownMetricAssessment(
            currentPct = cleanCurrent,
            limitPct = safeLimit,
            ratio = ratio,
            severity = severity
        )
    }

    fun assess(
        account: AccountTelemetry,
        riskStatus: RiskStatus,
        riskConfig: RiskConfig,
        currentDailyOverride: Double? = null,
        currentPeakOverride: Double? = null
    ): DrawdownOverallAssessment {
        val isConnected = account.connectionStatus == ConnectionStatus.CONNECTED
        val dailyLimit = account.bridgeMaxDailyDrawdownPct ?: riskConfig.maxDailyDrawdownPct
        val peakLimit = account.bridgeMaxPeakDrawdownPct ?: riskConfig.maxPeakDrawdownPct

        val dailyPct = currentDailyOverride ?: riskStatus.dailyDrawdownPct
        val peakPct = currentPeakOverride ?: riskStatus.peakDrawdownPct

        val daily = assessMetric(dailyPct, dailyLimit, isConnected)
        val peak = assessMetric(peakPct, peakLimit, isConnected)

        val overall = when {
            !isConnected -> DrawdownAlertSeverity.DISCONNECTED
            daily.severity == DrawdownAlertSeverity.EXCEEDED ||
                peak.severity == DrawdownAlertSeverity.EXCEEDED -> DrawdownAlertSeverity.EXCEEDED
            daily.severity == DrawdownAlertSeverity.APPROACHING ||
                peak.severity == DrawdownAlertSeverity.APPROACHING -> DrawdownAlertSeverity.APPROACHING
            else -> DrawdownAlertSeverity.SAFE
        }

        val message = when (overall) {
            DrawdownAlertSeverity.EXCEEDED -> buildString {
                append("LIMIT BREACHED: ")
                val parts = mutableListOf<String>()
                if (daily.severity == DrawdownAlertSeverity.EXCEEDED) {
                    parts.add(
                        "Daily DD ${String.format(Locale.US, "%.2f%%", daily.currentPct)} >= ${String.format(Locale.US, "%.1f%%", daily.limitPct)}"
                    )
                }
                if (peak.severity == DrawdownAlertSeverity.EXCEEDED) {
                    parts.add(
                        "Peak DD ${String.format(Locale.US, "%.2f%%", peak.currentPct)} >= ${String.format(Locale.US, "%.1f%%", peak.limitPct)}"
                    )
                }
                append(parts.joinToString(" • "))
            }
            DrawdownAlertSeverity.APPROACHING -> buildString {
                append("APPROACHING LIMIT: ")
                val parts = mutableListOf<String>()
                if (daily.severity == DrawdownAlertSeverity.APPROACHING) {
                    parts.add(
                        "Daily DD ${String.format(Locale.US, "%.2f%%", daily.currentPct)} / ${String.format(Locale.US, "%.1f%%", daily.limitPct)} (${(daily.ratio * 100).toInt()}%)"
                    )
                }
                if (peak.severity == DrawdownAlertSeverity.APPROACHING) {
                    parts.add(
                        "Peak DD ${String.format(Locale.US, "%.2f%%", peak.currentPct)} / ${String.format(Locale.US, "%.1f%%", peak.limitPct)} (${(peak.ratio * 100).toInt()}%)"
                    )
                }
                append(parts.joinToString(" • "))
            }
            else -> null
        }

        return DrawdownOverallAssessment(
            daily = daily,
            peak = peak,
            overallSeverity = overall,
            warningMessage = message
        )
    }
}

fun DrawdownAlertSeverity.targetMetricColor(): Color = when (this) {
    DrawdownAlertSeverity.DISCONNECTED -> AegisTextMuted
    DrawdownAlertSeverity.SAFE -> AegisEmerald
    DrawdownAlertSeverity.APPROACHING -> AegisCrimson
    DrawdownAlertSeverity.EXCEEDED -> AegisCrimson
}

fun DrawdownAlertSeverity.targetBorderColor(): Color = when (this) {
    DrawdownAlertSeverity.DISCONNECTED -> AegisBorderSubtle
    DrawdownAlertSeverity.SAFE -> AegisEmerald.copy(alpha = 0.45f)
    DrawdownAlertSeverity.APPROACHING -> AegisCrimson.copy(alpha = 0.78f)
    DrawdownAlertSeverity.EXCEEDED -> AegisCrimson
}

fun DrawdownAlertSeverity.targetContainerColor(): Color = when (this) {
    DrawdownAlertSeverity.DISCONNECTED -> AegisInsetPanel
    DrawdownAlertSeverity.SAFE -> AegisInsetPanel
    DrawdownAlertSeverity.APPROACHING -> Color(0xFF261219)
    DrawdownAlertSeverity.EXCEEDED -> AegisCrimsonBg.copy(alpha = 0.42f)
}

@Composable
fun rememberAnimatedDrawdownColor(severity: DrawdownAlertSeverity): Color {
    val animated by animateColorAsState(
        targetValue = severity.targetMetricColor(),
        animationSpec = tween(durationMillis = 300),
        label = "drawdownMetricColor"
    )
    return animated
}

@Composable
fun rememberAnimatedDrawdownBorder(severity: DrawdownAlertSeverity): Color {
    val animated by animateColorAsState(
        targetValue = severity.targetBorderColor(),
        animationSpec = tween(durationMillis = 300),
        label = "drawdownBorderColor"
    )
    return animated
}

@Composable
fun rememberAnimatedDrawdownContainer(severity: DrawdownAlertSeverity): Color {
    val animated by animateColorAsState(
        targetValue = severity.targetContainerColor(),
        animationSpec = tween(durationMillis = 300),
        label = "drawdownContainerColor"
    )
    return animated
}
