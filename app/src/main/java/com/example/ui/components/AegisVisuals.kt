package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.ClosedTrade
import com.example.domain.model.DailyPerformanceBucket
import com.example.domain.model.OhlcCandle
import com.example.domain.quant.Indicators
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisDeepBlue
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisIceBlue
import com.example.util.DateFormatters
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable
fun AegisGlassCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val borderColor = if (highlighted) AegisBorderGlow else AegisBorderSubtle
    val brush = Brush.verticalGradient(
        colors = listOf(
            if (highlighted) AegisPanelElevated else AegisPanel,
            AegisInsetPanel
        )
    )
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(18.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .background(brush)
                .padding(14.dp),
            content = content
        )
    }
}

@Composable
fun StatusPillBadge(
    text: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = true
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.40f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun PipelineStagesRow(
    ingestActive: Boolean,
    featuresActive: Boolean,
    agentsActive: Boolean,
    executeArmed: Boolean,
    modifier: Modifier = Modifier
) {
    val stages = listOf(
        "Ingest" to ingestActive,
        "Features" to featuresActive,
        "Agents" to agentsActive,
        "Execute" to executeArmed
    )
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        stages.forEach { (label, active) ->
            val dotColor = if (active) AegisCyan else AegisTextMuted
            val bg = if (active) AegisPanelElevated else AegisInsetPanel
            val border = if (active) AegisBorderGlow else AegisBorderSubtle
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .border(1.dp, border, RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) AegisTextPrimary else AegisTextMuted
                )
            }
        }
    }
}

@Composable
fun MiniSparklineCanvas(
    values: List<Double>,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    val clean = androidx.compose.runtime.remember(values) { values.filter { it.isFinite() } }
    Canvas(modifier = modifier) {
        if (clean.size < 2 || size.width <= 0f || size.height <= 0f) {
            drawLine(
                color = AegisBorderSubtle,
                start = Offset(0f, size.height * 0.6f),
                end = Offset(size.width, size.height * 0.6f),
                strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
            )
            return@Canvas
        }
        val minVal = clean.minOrNull() ?: 0.0
        val maxVal = clean.maxOrNull() ?: 1.0
        val range = max(maxVal - minVal, 1e-6)
        val stepX = size.width / (clean.size - 1).coerceAtLeast(1)

        val linePath = Path()
        val fillPath = Path()

        clean.forEachIndexed { idx, v ->
            val x = idx * stepX
            val norm = ((v - minVal) / range).toFloat().coerceIn(0f, 1f)
            val y = size.height - (norm * size.height * 0.8f) - size.height * 0.1f
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, size.height)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                listOf(lineColor.copy(alpha = 0.35f), Color.Transparent)
            )
        )
        drawPath(
            path = linePath,
            color = lineColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
fun MiniBarsCanvas(
    values: List<Double>,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val clean = androidx.compose.runtime.remember(values) { values.filter { it.isFinite() } }
    Canvas(modifier = modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val count = if (clean.isEmpty()) 6 else min(clean.size, 8)
        val gap = 4.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
        val maxVal = max(clean.maxOfOrNull { abs(it) } ?: 1.0, 1e-6)

        for (i in 0 until count) {
            val v = if (clean.isEmpty()) 0.15f else (abs(clean[i]) / maxVal).toFloat().coerceIn(0.18f, 1f)
            val h = size.height * v
            val left = i * (barWidth + gap)
            val top = size.height - h
            val activeColor = if (clean.isEmpty()) AegisBorderSubtle else if (i == count - 1) barColor else barColor.copy(alpha = 0.45f)
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(left, top),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
        }
    }
}

@Composable
fun GlowingCylindricalBarChart(
    buckets: List<DailyPerformanceBucket>,
    selectedDayKey: String?,
    isConnected: Boolean,
    currency: String,
    onSelectDay: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val maxMagnitude = max(buckets.maxOfOrNull { abs(it.netPnl) } ?: 1.0, 1.0)
    val hasAnyTrades = buckets.any { it.hasTrades }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            buckets.forEach { bucket ->
                val isSelected = bucket.dayKey == selectedDayKey || (selectedDayKey == null && bucket.isToday)
                val targetFill = when {
                    !isConnected -> 0.10f
                    !bucket.hasTrades -> 0.14f
                    else -> (abs(bucket.netPnl) / maxMagnitude).toFloat().coerceIn(0.22f, 0.92f)
                }
                val animFill by animateFloatAsState(
                    targetValue = targetFill,
                    animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
                    label = "cylinderFill"
                )
                val isNegative = bucket.netPnl < 0.0
                val pnlLabel = when {
                    !isConnected -> "--"
                    !bucket.hasTrades -> "0"
                    bucket.netPnl >= 0 -> "+${String.format(Locale.US, "%.0f", bucket.netPnl)}"
                    else -> String.format(Locale.US, "%.0f", bucket.netPnl)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectDay(bucket.dayKey) }
                        .testTag("day_bar_${bucket.dayKey}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom
                ) {
                    Text(
                        text = pnlLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            !isConnected || !bucket.hasTrades -> AegisTextMuted
                            isNegative -> AegisCrimson
                            isSelected -> AegisCyan
                            else -> AegisEmerald
                        },
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cylWidth = size.width * 0.78f
                            val left = (size.width - cylWidth) / 2f
                            val radius = CornerRadius(cylWidth * 0.28f, cylWidth * 0.28f)

                            // Outer glass tube shell
                            drawRoundRect(
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        Color(0xFF0A101B),
                                        Color(0xFF121C2D),
                                        Color(0xFF0A101B)
                                    )
                                ),
                                topLeft = Offset(left, 0f),
                                size = Size(cylWidth, size.height),
                                cornerRadius = radius
                            )
                            drawRoundRect(
                                color = if (isSelected) AegisBorderGlow else AegisBorderSubtle,
                                topLeft = Offset(left, 0f),
                                size = Size(cylWidth, size.height),
                                cornerRadius = radius,
                                style = Stroke(width = 1.dp.toPx())
                            )

                            // Inner glowing plasma level
                            val fillHeight = (size.height * animFill).coerceAtLeast(10.dp.toPx())
                            val fillTop = size.height - fillHeight
                            val plasmaBrush = when {
                                isSelected && !isNegative -> Brush.verticalGradient(
                                    listOf(Color(0xFF99F6FF), AegisCyan, AegisDeepBlue)
                                )
                                isNegative -> Brush.verticalGradient(
                                    listOf(Color(0xFFFCA5A5), AegisCrimson, Color(0xFF7F1D1D))
                                )
                                bucket.hasTrades -> Brush.verticalGradient(
                                    listOf(AegisIceBlue.copy(alpha = 0.75f), Color(0xFF1E3A5F))
                                )
                                else -> Brush.verticalGradient(
                                    listOf(Color(0xFF1F2937), Color(0xFF0F172A))
                                )
                            }
                            drawRoundRect(
                                brush = plasmaBrush,
                                topLeft = Offset(left + 2.dp.toPx(), fillTop),
                                size = Size(cylWidth - 4.dp.toPx(), fillHeight - 2.dp.toPx()),
                                cornerRadius = radius
                            )

                            // Top meniscus ring
                            drawOval(
                                color = Color.White.copy(alpha = if (isSelected) 0.45f else 0.12f),
                                topLeft = Offset(left + 3.dp.toPx(), fillTop),
                                size = Size(cylWidth - 6.dp.toPx(), 6.dp.toPx())
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = bucket.displayLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (bucket.isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 9.sp
                        ),
                        color = if (bucket.isToday || isSelected) AegisCyan else AegisTextMuted,
                        maxLines = 1
                    )
                }
            }
        }

        if (!isConnected || !hasAnyTrades) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AegisBackgroundOverlay)
                    .border(1.dp, AegisBorderGlow, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (!isConnected) {
                        "DISCONNECTED • CONNECT ACCOUNT FOR LIVE $currency DATA"
                    } else {
                        "NO CLOSED TRADES IN TRAILING 7 DAYS"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextSecondary
                )
            }
        }
    }
}

private val AegisBackgroundOverlay = Color(0xD9070B12)

@Composable
fun GlobalRiskHourglassGauge(
    utilizationRatio: Float,
    circuitTripped: Boolean,
    modifier: Modifier = Modifier
) {
    val animRatio by animateFloatAsState(
        targetValue = utilizationRatio.coerceIn(0.05f, 1f),
        animationSpec = tween(500),
        label = "riskGauge"
    )
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = min(size.width, size.height) * 0.46f
        val glowColor = if (circuitTripped) AegisCrimson else AegisCyan

        // Ambient radial glow
        drawCircle(
            brush = Brush.radialGradient(
                listOf(glowColor.copy(alpha = 0.25f), Color.Transparent),
                center = Offset(cx, cy),
                radius = radius * 1.15f
            ),
            radius = radius * 1.15f,
            center = Offset(cx, cy)
        )

        // Outer technical ring
        drawCircle(
            color = AegisBorderSubtle,
            radius = radius,
            center = Offset(cx, cy),
            style = Stroke(width = 2.dp.toPx())
        )

        // Utilization arc
        drawArc(
            color = glowColor,
            startAngle = -90f,
            sweepAngle = 360f * animRatio,
            useCenter = false,
            topLeft = Offset(cx - radius, cy - radius),
            size = Size(radius * 2, radius * 2),
            style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
        )

        // Hourglass silhouette inside
        val hgW = radius * 0.56f
        val hgH = radius * 0.72f
        val topBulb = Path().apply {
            moveTo(cx - hgW, cy - hgH)
            lineTo(cx + hgW, cy - hgH)
            lineTo(cx, cy)
            close()
        }
        val bottomBulb = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + hgW, cy + hgH)
            lineTo(cx - hgW, cy + hgH)
            close()
        }
        drawPath(
            path = topBulb,
            brush = Brush.verticalGradient(
                listOf(glowColor.copy(alpha = 0.55f), glowColor.copy(alpha = 0.12f))
            )
        )
        drawPath(
            path = bottomBulb,
            brush = Brush.verticalGradient(
                listOf(glowColor.copy(alpha = 0.15f), glowColor.copy(alpha = 0.75f))
            )
        )
        drawPath(
            path = topBulb,
            color = AegisIceBlue.copy(alpha = 0.7f),
            style = Stroke(width = 1.2.dp.toPx())
        )
        drawPath(
            path = bottomBulb,
            color = AegisIceBlue.copy(alpha = 0.7f),
            style = Stroke(width = 1.2.dp.toPx())
        )
    }
}

@Composable
fun XauUsdCandlestickChart(
    candles: List<OhlcCandle>,
    currentBid: Double?,
    modifier: Modifier = Modifier,
    symbolLabel: String = "XAUUSD"
) {
    val visible = androidx.compose.runtime.remember(candles) { candles.takeLast(55) }
    val ema9 = androidx.compose.runtime.remember(visible) { Indicators.emaSeries(visible.map { it.close }, 9) }
    val ema21 = androidx.compose.runtime.remember(visible) { Indicators.emaSeries(visible.map { it.close }, 21) }

    Box(modifier = modifier) {
        if (visible.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "NO LIVE CANDLES • CONNECT ACCOUNT TO STREAM $symbolLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
            }
            return
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val minPrice = visible.minOf { it.low }
            val maxPrice = visible.maxOf { it.high }
            val minPad = if (maxPrice > 0.0) maxPrice * 1e-5 else 1e-5
            val pad = max((maxPrice - minPrice) * 0.08, minPad)
            val lowBound = minPrice - pad
            val highBound = maxPrice + pad
            val priceRange = max(highBound - lowBound, 1e-5)

            fun yFor(price: Double): Float {
                val norm = ((price - lowBound) / priceRange).toFloat()
                return size.height - (norm * size.height)
            }

            // Grid lines
            for (g in 1..4) {
                val gy = size.height * (g / 5f)
                drawLine(
                    color = AegisBorderSubtle.copy(alpha = 0.5f),
                    start = Offset(0f, gy),
                    end = Offset(size.width, gy),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                )
            }

            val slotW = size.width / visible.size.coerceAtLeast(1)
            val bodyW = (slotW * 0.62f).coerceAtLeast(3f)

            visible.forEachIndexed { idx, bar ->
                val cx = idx * slotW + slotW / 2f
                val isBull = bar.close >= bar.open
                val color = if (isBull) AegisEmerald else AegisCrimson

                // Wick
                drawLine(
                    color = color.copy(alpha = 0.85f),
                    start = Offset(cx, yFor(bar.high)),
                    end = Offset(cx, yFor(bar.low)),
                    strokeWidth = 1.4.dp.toPx()
                )
                // Body
                val openY = yFor(bar.open)
                val closeY = yFor(bar.close)
                val topY = min(openY, closeY)
                val bodyH = max(abs(closeY - openY), 2.dp.toPx())
                drawRoundRect(
                    color = color,
                    topLeft = Offset(cx - bodyW / 2f, topY),
                    size = Size(bodyW, bodyH),
                    cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
                )
            }

            // EMA 9 & EMA 21 overlays
            if (ema9.size == visible.size) {
                val p9 = Path()
                ema9.forEachIndexed { idx, v ->
                    val cx = idx * slotW + slotW / 2f
                    val y = yFor(v)
                    if (idx == 0) p9.moveTo(cx, y) else p9.lineTo(cx, y)
                }
                drawPath(p9, color = AegisCyan, style = Stroke(width = 1.6.dp.toPx()))
            }
            if (ema21.size == visible.size) {
                val p21 = Path()
                ema21.forEachIndexed { idx, v ->
                    val cx = idx * slotW + slotW / 2f
                    val y = yFor(v)
                    if (idx == 0) p21.moveTo(cx, y) else p21.lineTo(cx, y)
                }
                drawPath(p21, color = AegisGold, style = Stroke(width = 1.6.dp.toPx()))
            }

            // Current live Bid line
            if (currentBid != null && currentBid in lowBound..highBound) {
                val bidY = yFor(currentBid)
                drawLine(
                    color = AegisCyan.copy(alpha = 0.85f),
                    start = Offset(0f, bidY),
                    end = Offset(size.width, bidY),
                    strokeWidth = 1.2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 5f), 0f)
                )
            }
        }
    }
}

data class HistoricalPnlPoint(
    val epochSec: Long,
    val symbol: String,
    val tradePnl: Double,
    val cumulativePnl: Double,
    val shortDateLabel: String,
    val fullDateTimeLabel: String
)

@Composable
fun HistoricalPnlLineChart(
    trades: List<ClosedTrade>,
    isConnected: Boolean,
    currency: String,
    modifier: Modifier = Modifier
) {
    val points = remember(trades) {
        val sorted = trades.sortedBy { it.sellEpochSec }
        var running = 0.0
        sorted.map { t ->
            val pnl = if (t.profitLoss.isFinite()) t.profitLoss else 0.0
            running += pnl
            val ms = t.sellEpochSec * 1000L
            HistoricalPnlPoint(
                epochSec = t.sellEpochSec,
                symbol = t.symbol,
                tradePnl = pnl,
                cumulativePnl = running,
                shortDateLabel = DateFormatters.formatShortDay(ms),
                fullDateTimeLabel = DateFormatters.formatClosedTrade(ms)
            )
        }
    }

    var selectedIndex by remember(points) {
        mutableStateOf(if (points.isNotEmpty()) points.lastIndex else null)
    }

    if (!isConnected || points.isEmpty()) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(AegisInsetPanel)
                .border(1.dp, AegisBorderSubtle, RoundedCornerShape(12.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (!isConnected) {
                    "DISCONNECTED • CONNECT DERIV ACCOUNT FOR HISTORICAL P/L"
                } else {
                    "NO CLOSED TRADES IN DERIV PROFIT TABLE"
                },
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
        }
        return
    }

    val minVal = remember(points) { min(0.0, points.minOf { it.cumulativePnl }) }
    val maxVal = remember(points) { max(0.0, points.maxOf { it.cumulativePnl }) }
    val span = max(maxVal - minVal, 1.0)
    val pad = span * 0.12
    val lowBound = minVal - pad
    val highBound = maxVal + pad
    val netTotal = points.last().cumulativePnl
    val strokeColor = if (netTotal >= 0.0) AegisEmerald else AegisCrimson
    val activeIdx = selectedIndex?.coerceIn(0, points.lastIndex) ?: points.lastIndex
    val activePoint = points[activeIdx]

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Recharts-style Interactive Tooltip Readout Bar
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
                    text = "${activePoint.symbol} • ${activePoint.fullDateTimeLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val tradeSign = if (activePoint.tradePnl >= 0) "+" else "-"
                Text(
                    text = "Deal P/L: $tradeSign${String.format(Locale.US, "%.2f", abs(activePoint.tradePnl))} $currency",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activePoint.tradePnl >= 0) AegisEmerald else AegisCrimson
                )
            }
            val cumSign = if (activePoint.cumulativePnl >= 0) "+" else "-"
            Text(
                text = "$cumSign${String.format(Locale.US, "%,.2f", abs(activePoint.cumulativePnl))} $currency",
                style = MaterialTheme.typography.labelLarge,
                color = if (activePoint.cumulativePnl >= 0) AegisCyan else AegisCrimson
            )
        }

        // Cartesian Grid + Line/Area Canvas with Y-Axis Labels
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Y-Axis Labels
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(54.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = String.format(Locale.US, "$%.0f", highBound),
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1
                )
                Text(
                    text = String.format(Locale.US, "$%.0f", (highBound + lowBound) / 2.0),
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1
                )
                Text(
                    text = String.format(Locale.US, "$%.0f", lowBound),
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    maxLines = 1
                )
            }

            // Plot Area
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(points) {
                        detectTapGestures { offset ->
                            if (points.size == 1) {
                                selectedIndex = 0
                            } else if (size.width > 0) {
                                val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                selectedIndex = kotlin.math.round(ratio * (points.lastIndex)).toInt()
                                    .coerceIn(0, points.lastIndex)
                            }
                        }
                    }
                    .pointerInput(points) {
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            if (points.size > 1 && size.width > 0) {
                                val ratio = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                selectedIndex = kotlin.math.round(ratio * (points.lastIndex)).toInt()
                                    .coerceIn(0, points.lastIndex)
                            }
                        }
                    }
            ) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                val totalRange = max(highBound - lowBound, 1e-5)

                fun yFor(value: Double): Float {
                    val norm = ((value - lowBound) / totalRange).toFloat().coerceIn(0f, 1f)
                    return size.height - (norm * size.height)
                }

                // Cartesian dashed horizontal gridlines
                for (step in 0..4) {
                    val gy = size.height * (step / 4f)
                    drawLine(
                        color = AegisBorderSubtle.copy(alpha = 0.65f),
                        start = Offset(0f, gy),
                        end = Offset(size.width, gy),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    )
                }

                // Zero P/L reference baseline
                if (0.0 in lowBound..highBound) {
                    val zeroY = yFor(0.0)
                    drawLine(
                        color = AegisTextMuted.copy(alpha = 0.7f),
                        start = Offset(0f, zeroY),
                        end = Offset(size.width, zeroY),
                        strokeWidth = 1.2.dp.toPx()
                    )
                }

                val coords = points.mapIndexed { idx, p ->
                    val x = if (points.size == 1) size.width / 2f else (idx.toFloat() / points.lastIndex) * size.width
                    Offset(x, yFor(p.cumulativePnl))
                }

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
                            listOf(strokeColor.copy(alpha = 0.34f), Color.Transparent)
                        )
                    )
                    drawPath(
                        path = linePath,
                        color = strokeColor,
                        style = Stroke(
                            width = 2.5.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }

                // Data point dots when count is compact
                if (coords.size <= 30) {
                    coords.forEachIndexed { idx, pt ->
                        if (idx != activeIdx) {
                            drawCircle(
                                color = strokeColor,
                                radius = 3.dp.toPx(),
                                center = pt
                            )
                        }
                    }
                }

                // Active Recharts-style vertical cursor & highlighted node
                val activeCoord = coords[activeIdx]
                drawLine(
                    color = AegisCyan.copy(alpha = 0.75f),
                    start = Offset(activeCoord.x, 0f),
                    end = Offset(activeCoord.x, size.height),
                    strokeWidth = 1.2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                )
                drawCircle(
                    color = AegisCyan.copy(alpha = 0.30f),
                    radius = 9.dp.toPx(),
                    center = activeCoord
                )
                drawCircle(
                    color = AegisCyan,
                    radius = 4.5.dp.toPx(),
                    center = activeCoord
                )
            }
        }

        // X-Axis Real Dates
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 62.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = points.first().shortDateLabel,
                style = MaterialTheme.typography.labelSmall,
                color = AegisTextMuted
            )
            if (points.size >= 3) {
                Text(
                    text = points[points.size / 2].shortDateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
            }
            Text(
                text = points.last().shortDateLabel,
                style = MaterialTheme.typography.labelSmall,
                color = AegisCyan
            )
        }
    }
}

