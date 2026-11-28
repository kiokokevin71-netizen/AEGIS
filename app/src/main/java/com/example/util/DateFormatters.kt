package com.example.util

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DateFormatters {
    private val dayKeyFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
    private val shortDayFmt = ThreadLocal.withInitial { SimpleDateFormat("EEE, dd", Locale.US) }
    private val fullDateFmt = ThreadLocal.withInitial { SimpleDateFormat("MMM dd, yyyy", Locale.US) }
    private val fullDateTimeFmt = ThreadLocal.withInitial { SimpleDateFormat("EEE, MMM dd, yyyy • HH:mm:ss", Locale.US) }
    private val shortDateTimeFmt = ThreadLocal.withInitial { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US) }
    private val closedTradeFmt = ThreadLocal.withInitial { SimpleDateFormat("MMM dd, yyyy • HH:mm:ss", Locale.US) }
    private val timeOnlyFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss", Locale.US) }
    private val utcDateTimeFmt = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
    }

    fun formatDayKey(epochMs: Long): String = dayKeyFmt.get()!!.format(Date(epochMs))
    fun formatShortDay(epochMs: Long): String = shortDayFmt.get()!!.format(Date(epochMs))
    fun formatFullDate(epochMs: Long): String = fullDateFmt.get()!!.format(Date(epochMs))
    fun formatFullDateTime(epochMs: Long): String = fullDateTimeFmt.get()!!.format(Date(epochMs))
    fun formatShortDateTime(epochMs: Long): String = shortDateTimeFmt.get()!!.format(Date(epochMs))
    fun formatClosedTrade(epochMs: Long): String = closedTradeFmt.get()!!.format(Date(epochMs))
    fun formatTimeOnly(epochMs: Long): String = timeOnlyFmt.get()!!.format(Date(epochMs))
    fun formatUtcDateTime(epochMs: Long): String = utcDateTimeFmt.get()!!.format(Date(epochMs))
}

@Composable
fun LiveClockText(
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelSmall,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }
    Text(
        text = DateFormatters.formatFullDateTime(nowMs),
        style = style,
        color = color,
        modifier = modifier
    )
}
