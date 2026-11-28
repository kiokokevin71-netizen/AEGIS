package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.DrawdownSample
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCrimsonBg
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

enum class DrawdownSeriesFilter(val label: String) {
    BOTH("Both"),
    DAILY("Daily"),
    PEAK("Peak")
}

@Composable
fun DrawdownTrackerCard(
    account: AccountTelemetry,
    riskStatus: RiskStatus,
    riskConfig: RiskConfig,
    samples: List<DrawdownSample>,
    modifier: Modifier = Modifier
) {
    val isConnected = account.connectionStatus == ConnectionStatus.CONNECTED
    val dailyLimitPct = (account.bridgeMaxDailyDrawdownPct ?: riskConfig.maxDailyDrawdownPct).coerceAtLeast(0.1)
    val peakLimitPct = (account.bridgeMaxPeakDrawdownPct ?: riskConfig.maxPeakDrawdownPct).coerceAtLeast(0.1)

    val effectiveSamples = remember(samples, account, isConnected) {
        if (!isConnected) {
            emptyList()
        } else if (samples.isNotEmpty()) {
            samples
        } else {
            val eq = account.equity ?: account.balance
            if (eq != null) {
                val dailyStart = account.dailyStartEquity ?: account.balance ?: eq
                val peakEq = account.peakEquity ?: max(dailyStart, eq)
                listOf(
                    DrawdownSample(
                        timestampMs = account.lastSyncedEpochMs ?: System.currentTimeMillis(),
                        equity = eq,
                        dailyStartEquity = dailyStart,
                        peakEquity = peakEq,
                        dailyDrawdownPct = riskStatus.dailyDrawdownPct,
                        peakDrawdownPct = riskStatus.peakDrawdownPct
                    )
                )
            } else {
                emptyList()
            }
        }
    }

    val latestSample = effectiveSamples.lastOrNull()
    val currentDailyDd = latestSample?.dailyDrawdownPct ?: riskStatus.dailyDrawdownPct
    val currentPeakDd = latestSample?.peakDrawdownPct ?: riskStatus.peakDrawdownPct
    val dailyStartEq = latestSample?.dailyStartEquity ?: account.dailyStartEquity ?: account.balance
    val peakEq = latestSample?.peakEquity ?: account.peakEquity ?: account.equity

    val assessment = DrawdownWarningEvaluator.assess(
        account = account,
        riskStatus = riskStatus,
        riskConfig = riskConfig,
        currentDailyOverride = currentDailyDd,
        currentPeakOverride = currentPeakDd
    )
    val dailyColor = rememberAnimatedDrawdownColor(assessment.daily.severity)
    val dailyBorder = rememberAnimatedDrawdownBorder(assessment.daily.severity)
    val dailyContainer = rememberAnimatedDrawdownContainer(assessment.daily.severity)
    val peakColor = rememberAnimatedDrawdownColor(assessment.peak.severity)
    val peakBorder = rememberAnimatedDrawdownBorder(assessment.peak.severity)
    val peakContainer = rememberAnimatedDrawdownContainer(assessment.peak.severity)
    val overallColor = rememberAnimatedDrawdownColor(assessment.overallSeverity)

    val isWarningOrBreach = assessment.overallSeverity == DrawdownAlertSeverity.APPROACHING ||
        assessment.overallSeverity == DrawdownAlertSeverity.EXCEEDED

    val statusText = when (assessment.overallSeverity) {
        DrawdownAlertSeverity.DISCONNECTED -> "DISCONNECTED"
        DrawdownAlertSeverity.EXCEEDED -> "LIMIT BREACHED"
        DrawdownAlertSeverity.APPROACHING -> "APPROACHING LIMIT"
        DrawdownAlertSeverity.SAFE -> "WITHIN LIMITS"
    }

    val peakSeriesColor = when (assessment.peak.severity) {
        DrawdownAlertSeverity.APPROACHING, DrawdownAlertSeverity.EXCEEDED -> AegisCrimson
        DrawdownAlertSeverity.SAFE -> Color(0xFF34D399)
        DrawdownAlertSeverity.DISCONNECTED -> AegisTextMuted
    }

    var filter by remember { mutableStateOf(DrawdownSeriesFilter.BOTH) }

    AegisGlassCard(
        highlighted = isWarningOrBreach,
        modifier = modifier
            .fillMaxWidth()
            .testTag("drawdown_tracker_card")
    ) {
        // Header Row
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
                    imageVector = Icons.AutoMirrored.Filled.TrendingDown,
                    contentDescription = "Daily and Peak Drawdown Tracker",
                    tint = overallColor,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Daily & Peak Drawdown Tracker",
                        style = MaterialTheme.typography.titleMedium,
                        color = AegisTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isConnected) {
                            "Bridge equity telemetry vs. safety limits (${effectiveSamples.size} pts)"
                        } else {
                            "Awaiting live bridge account telemetry"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            StatusPillBadge(
                text = statusText,
                accentColor = overallColor,
                modifier = Modifier
                    .testTag("drawdown_status_badge")
                    .semantics { drawdownMetricColor = overallColor }
            )
        }

        AnimatedVisibility(visible = assessment.warningMessage != null) {
            Column {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AegisCrimsonBg.copy(alpha = 0.45f))
                        .border(1.dp, AegisCrimson.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("drawdown_warning_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Drawdown limit warning",
                        tint = AegisCrimson,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = assessment.warningMessage ?: "",
                        style = MaterialTheme.typography.labelMedium,
                        color = AegisCrimson
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Summary Metric Tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DrawdownMetricTile(
                label = "DAILY DD",
                value = if (isConnected) String.format(Locale.US, "%.2f%%", currentDailyDd) else "--",
                subLabel = "Limit ${String.format(Locale.US, "%.1f%%", dailyLimitPct)}",
                valueColor = dailyColor,
                borderColor = dailyBorder,
                containerColor = dailyContainer,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drawdown_daily_value")
                    .semantics { drawdownMetricColor = dailyColor }
            )
            DrawdownMetricTile(
                label = "PEAK DD",
                value = if (isConnected) String.format(Locale.US, "%.2f%%", currentPeakDd) else "--",
                subLabel = "Limit ${String.format(Locale.US, "%.1f%%", peakLimitPct)}",
                valueColor = peakColor,
                borderColor = peakBorder,
                containerColor = peakContainer,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drawdown_peak_value")
                    .semantics { drawdownMetricColor = peakColor }
            )
            DrawdownMetricTile(
                label = "HIGH-WATER",
                value = if (isConnected && peakEq != null) {
                    String.format(Locale.US, "$%,.2f", peakEq)
                } else {
                    "--"
                },
                subLabel = if (isConnected && dailyStartEq != null) {
                    "Start $${String.format(Locale.US, "%,.0f", dailyStartEq)}"
                } else {
                    "Start --"
                },
                valueColor = if (isConnected) AegisTextPrimary else AegisTextMuted,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drawdown_highwater_value")
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Series Selector Pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DrawdownSeriesFilter.entries.forEach { option ->
                val selected = filter == option
                val tag = when (option) {
                    DrawdownSeriesFilter.BOTH -> "drawdown_filter_both"
                    DrawdownSeriesFilter.DAILY -> "drawdown_filter_daily"
                    DrawdownSeriesFilter.PEAK -> "drawdown_filter_peak"
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) AegisPanelElevated else AegisInsetPanel)
                        .border(
                            width = 1.dp,
                            color = if (selected) AegisBorderGlow else AegisBorderSubtle,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable { filter = option }
                        .testTag(tag),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) AegisCyan else AegisTextSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Recharts-style Interactive Cartesian Drawdown Chart
        DrawdownComparisonChart(
            samples = effectiveSamples,
            isConnected = isConnected,
            currency = account.currency,
            dailyLimitPct = dailyLimitPct,
            peakLimitPct = peakLimitPct,
            dailySeriesColor = dailyColor,
            peakSeriesColor = peakSeriesColor,
            filter = filter,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("drawdown_tracker_chart")
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Legend Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LegendChip(color = dailyColor, label = "Daily DD", isDashed = false)
            LegendChip(color = peakSeriesColor, label = "Peak DD", isDashed = false)
            LegendChip(
                color = AegisGold,
                label = "Daily ${String.format(Locale.US, "%.1f%%", dailyLimitPct)}",
                isDashed = true
            )
            LegendChip(
                color = AegisCrimson,
                label = "Peak ${String.format(Locale.US, "%.1f%%", peakLimitPct)}",
                isDashed = true
            )
        }
    }
}

@Composable
private fun DrawdownComparisonChart(
    samples: List<DrawdownSample>,
    isConnected: Boolean,
    currency: String,
    dailyLimitPct: Double,
    peakLimitPct: Double,
    dailySeriesColor: Color,
    peakSeriesColor: Color,
    filter: DrawdownSeriesFilter,
    modifier: Modifier = Modifier
) {
    if (!isConnected || samples.isEmpty()) {
        Box(
            modifier = modifier
                .height(172.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(AegisInsetPanel)
                .border(1.dp, AegisBorderSubtle, RoundedCornerShape(12.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (!isConnected) {
                        "DISCONNECTED • CONNECT BRIDGE FOR LIVE DRAWDOWN TELEMETRY"
                    } else {
                        "AWAITING FIRST BRIDGE EQUITY TELEMETRY SAMPLE"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
                Text(
                    text = "Safety Limits: Daily ${String.format(Locale.US, "%.1f%%", dailyLimitPct)} • Peak ${String.format(Locale.US, "%.1f%%", peakLimitPct)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisGold
                )
            }
        }
        return
    }

    var selectedIndex by remember(samples) {
        mutableStateOf(samples.lastIndex)
    }
    val activeIdx = selectedIndex.coerceIn(0, samples.lastIndex)
    val active = samples[activeIdx]
    val activeDailyColor = DrawdownWarningEvaluator.assessMetric(
        active.dailyDrawdownPct,
        dailyLimitPct,
        isConnected
    ).severity.targetMetricColor()
    val activePeakColor = DrawdownWarningEvaluator.assessMetric(
        active.peakDrawdownPct,
        peakLimitPct,
        isConnected
    ).severity.targetMetricColor()

    val maxObserved = remember(samples) {
        samples.maxOfOrNull { max(it.dailyDrawdownPct, it.peakDrawdownPct) } ?: 0.0
    }
    val yMax = max(max(peakLimitPct, dailyLimitPct) * 1.18, maxObserved * 1.18).coerceAtLeast(1.0)
    val showDaily = filter == DrawdownSeriesFilter.BOTH || filter == DrawdownSeriesFilter.DAILY
    val showPeak = filter == DrawdownSeriesFilter.BOTH || filter == DrawdownSeriesFilter.PEAK

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Recharts-style Interactive Crosshair Tooltip Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(AegisInsetPanel)
                .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${DateFormatters.formatTimeOnly(active.timestampMs)} • Eq ${String.format(Locale.US, "%,.2f", active.equity)} $currency",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Start ${String.format(Locale.US, "%,.0f", active.dailyStartEquity)} • Peak ${String.format(Locale.US, "%,.0f", active.peakEquity)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "Daily ${String.format(Locale.US, "%.2f%%", active.dailyDrawdownPct)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = activeDailyColor
                )
                Text(
                    text = "Peak ${String.format(Locale.US, "%.2f%%", active.peakDrawdownPct)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = activePeakColor
                )
            }
        }

        // Cartesian Grid + Curves + Dashed Safety Limit Lines
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Y-Axis % Labels
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(44.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = String.format(Locale.US, "%.1f%%", yMax),
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1
                )
                Text(
                    text = String.format(Locale.US, "%.1f%%", yMax * 0.5),
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1
                )
                Text(
                    text = "0.0%",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1
                )
            }

            // Plot Canvas
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(samples) {
                        detectTapGestures { offset ->
                            if (samples.size <= 1) {
                                selectedIndex = 0
                            } else if (size.width > 0) {
                                val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                selectedIndex = (ratio * samples.lastIndex)
                                    .roundToInt()
                                    .coerceIn(0, samples.lastIndex)
                            }
                        }
                    }
                    .pointerInput(samples) {
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            if (samples.size > 1 && size.width > 0) {
                                val ratio = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                selectedIndex = (ratio * samples.lastIndex)
                                    .roundToInt()
                                    .coerceIn(0, samples.lastIndex)
                            }
                        }
                    }
            ) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas

                fun yForPct(pct: Double): Float {
                    val norm = (pct / yMax).toFloat().coerceIn(0f, 1f)
                    return size.height - (norm * size.height)
                }

                // Cartesian horizontal gridlines
                for (step in 0..4) {
                    val gy = size.height * (step / 4f)
                    drawLine(
                        color = AegisBorderSubtle.copy(alpha = 0.6f),
                        start = Offset(0f, gy),
                        end = Offset(size.width, gy),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    )
                }

                // Zero baseline
                drawLine(
                    color = AegisTextMuted.copy(alpha = 0.65f),
                    start = Offset(0f, size.height),
                    end = Offset(size.width, size.height),
                    strokeWidth = 1.dp.toPx()
                )

                // Safety Limit Reference Lines
                if (showDaily) {
                    val dailyLimitY = yForPct(dailyLimitPct)
                    drawLine(
                        color = AegisGold.copy(alpha = 0.9f),
                        start = Offset(0f, dailyLimitY),
                        end = Offset(size.width, dailyLimitY),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
                    )
                }
                if (showPeak) {
                    val peakLimitY = yForPct(peakLimitPct)
                    drawLine(
                        color = AegisCrimson.copy(alpha = 0.9f),
                        start = Offset(0f, peakLimitY),
                        end = Offset(size.width, peakLimitY),
                        strokeWidth = 1.6.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 6f), 0f)
                    )
                }

                fun xForIdx(idx: Int): Float {
                    return if (samples.size == 1) {
                        size.width * 0.5f
                    } else {
                        (idx.toFloat() / samples.lastIndex) * size.width
                    }
                }

                fun drawDrawdownSeries(
                    values: List<Double>,
                    lineColor: Color,
                    fillAlpha: Float
                ) {
                    val coords = values.mapIndexed { idx, v -> Offset(xForIdx(idx), yForPct(v)) }
                    if (coords.size >= 2) {
                        val linePath = Path()
                        val areaPath = Path()
                        coords.forEachIndexed { idx, pt ->
                            if (idx == 0) {
                                linePath.moveTo(pt.x, pt.y)
                                areaPath.moveTo(pt.x, size.height)
                                areaPath.lineTo(pt.x, pt.y)
                            } else {
                                val prev = coords[idx - 1]
                                val midX = (prev.x + pt.x) / 2f
                                linePath.cubicTo(midX, prev.y, midX, pt.y, pt.x, pt.y)
                                areaPath.cubicTo(midX, prev.y, midX, pt.y, pt.x, pt.y)
                            }
                        }
                        areaPath.lineTo(coords.last().x, size.height)
                        areaPath.close()

                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(
                                listOf(lineColor.copy(alpha = fillAlpha), Color.Transparent)
                            )
                        )
                        drawPath(
                            path = linePath,
                            color = lineColor,
                            style = Stroke(
                                width = 2.4.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    } else if (coords.size == 1) {
                        val pt = coords.first()
                        drawLine(
                            color = lineColor.copy(alpha = 0.45f),
                            start = Offset(0f, pt.y),
                            end = Offset(size.width, pt.y),
                            strokeWidth = 1.6.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f), 0f)
                        )
                    }

                    if (coords.size <= 24) {
                        coords.forEachIndexed { idx, pt ->
                            if (idx != activeIdx) {
                                drawCircle(
                                    color = lineColor,
                                    radius = 2.8.dp.toPx(),
                                    center = pt
                                )
                            }
                        }
                    }

                    val activePt = coords[activeIdx]
                    drawCircle(
                        color = lineColor.copy(alpha = 0.28f),
                        radius = 8.dp.toPx(),
                        center = activePt
                    )
                    drawCircle(
                        color = lineColor,
                        radius = 4.2.dp.toPx(),
                        center = activePt
                    )
                }

                // Active vertical crosshair line
                val activeX = xForIdx(activeIdx)
                drawLine(
                    color = AegisTextSecondary.copy(alpha = 0.55f),
                    start = Offset(activeX, 0f),
                    end = Offset(activeX, size.height),
                    strokeWidth = 1.1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                )

                if (showPeak) {
                    drawDrawdownSeries(
                        values = samples.map { it.peakDrawdownPct },
                        lineColor = peakSeriesColor,
                        fillAlpha = 0.22f
                    )
                }
                if (showDaily) {
                    drawDrawdownSeries(
                        values = samples.map { it.dailyDrawdownPct },
                        lineColor = dailySeriesColor,
                        fillAlpha = 0.28f
                    )
                }
            }
        }

        // X-Axis Real Sample Timestamps
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 52.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = DateFormatters.formatTimeOnly(samples.first().timestampMs),
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
            if (samples.size >= 3) {
                Text(
                    text = DateFormatters.formatTimeOnly(samples[samples.size / 2].timestampMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
            }
            Text(
                text = DateFormatters.formatTimeOnly(samples.last().timestampMs),
                style = MaterialTheme.typography.labelSmall,
                color = AegisCyan
            )
        }
    }
}

@Composable
private fun DrawdownMetricTile(
    label: String,
    value: String,
    subLabel: String,
    valueColor: Color,
    borderColor: Color = AegisBorderSubtle,
    containerColor: Color = AegisInsetPanel,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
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
            style = MaterialTheme.typography.labelLarge,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = subLabel,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LegendChip(
    color: Color,
    label: String,
    isDashed: Boolean
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isDashed) {
            Canvas(modifier = Modifier.size(width = 14.dp, height = 6.dp)) {
                drawLine(
                    color = color,
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 3f), 0f)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextSecondary,
            maxLines = 1
        )
    }
}
