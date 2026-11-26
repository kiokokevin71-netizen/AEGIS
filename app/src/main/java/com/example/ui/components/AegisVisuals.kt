package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    Canvas(modifier = modifier) {
        if (values.size < 2) {
            drawLine(
                color = AegisBorderSubtle,
                start = Offset(0f, size.height * 0.6f),
                end = Offset(size.width, size.height * 0.6f),
                strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
            )
            return@Canvas
        }
        val minVal = values.minOrNull() ?: 0.0
        val maxVal = values.maxOrNull() ?: 1.0
        val range = max(maxVal - minVal, 1e-6)
        val stepX = size.width / (values.size - 1).coerceAtLeast(1)

        val linePath = Path()
        val fillPath = Path()

        values.forEachIndexed { idx, v ->
            val x = idx * stepX
            val norm = ((v - minVal) / range).toFloat()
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
    Canvas(modifier = modifier) {
        val count = if (values.isEmpty()) 6 else min(values.size, 8)
        val gap = 4.dp.toPx()
        val barWidth = (size.width - gap * (count - 1)) / count
        val maxVal = max(values.maxOfOrNull { abs(it) } ?: 1.0, 1e-6)

        for (i in 0 until count) {
            val v = if (values.isEmpty()) 0.15f else (abs(values[i]) / maxVal).toFloat().coerceIn(0.18f, 1f)
            val h = size.height * v
            val left = i * (barWidth + gap)
            val top = size.height - h
            val activeColor = if (values.isEmpty()) AegisBorderSubtle else if (i == count - 1) barColor else barColor.copy(alpha = 0.45f)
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
    modifier: Modifier = Modifier
) {
    val visible = candles.takeLast(55)
    val ema9 = Indicators.emaSeries(visible.map { it.close }, 9)
    val ema21 = Indicators.emaSeries(visible.map { it.close }, 21)

    Box(modifier = modifier) {
        if (visible.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "NO LIVE CANDLES • CONNECT ACCOUNT TO STREAM XAUUSD",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
            }
            return
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val minPrice = visible.minOf { it.low }
            val maxPrice = visible.maxOf { it.high }
            val pad = max((maxPrice - minPrice) * 0.08, 0.05)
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
