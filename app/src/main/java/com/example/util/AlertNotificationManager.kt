package com.example.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.domain.model.AegisAlert
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertSeverity

class AlertNotificationManager(private val context: Context) {

    companion object {
        const val CHANNEL_CRITICAL = "aegis_critical_alerts"
        const val CHANNEL_TRADE = "aegis_trade_alerts"
        private const val MAX_SEEN_IDS = 500
    }

    private val seenNotificationKeys = LinkedHashSet<String>()

    init {
        ensureChannels()
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun notifyIfEligible(alert: AegisAlert, activeInstrument: String? = null) {
        if (alert.acknowledged) return
        val normalizedActive = com.example.domain.model.normalizeSupportedInstrument(activeInstrument)
        val normalizedAlertSym = com.example.domain.model.normalizeSupportedInstrument(alert.symbol)
        if (normalizedActive != null && !alert.symbol.isNullOrBlank()) {
            val isSignalOrTrade = alert.category == AlertCategory.TRADE || !alert.signalId.isNullOrBlank()
            val symbolMatches = normalizedAlertSym == normalizedActive ||
                alert.symbol.equals(normalizedActive, ignoreCase = true)
            if (isSignalOrTrade && !symbolMatches) {
                return
            }
        }
        val eligible = alert.severity == AlertSeverity.CRITICAL ||
            alert.category == AlertCategory.CRITICAL ||
            alert.category == AlertCategory.TRADE
        if (!eligible) return
        if (!hasNotificationPermission()) return

        val key = alert.dedupKey.ifBlank { alert.id }
        synchronized(seenNotificationKeys) {
            if (!seenNotificationKeys.add(key)) return
            if (seenNotificationKeys.size > MAX_SEEN_IDS) {
                val first = seenNotificationKeys.firstOrNull()
                if (first != null) seenNotificationKeys.remove(first)
            }
        }

        val isCritical = alert.severity == AlertSeverity.CRITICAL || alert.category == AlertCategory.CRITICAL
        val channelId = if (isCritical) CHANNEL_CRITICAL else CHANNEL_TRADE
        val title = buildString {
            append(if (isCritical) "AEGIS CRITICAL ALERT" else "AEGIS Trade Update")
            if (!alert.symbol.isNullOrBlank()) {
                append(" • ")
                append(alert.symbol)
            }
        }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_route", "alerts")
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            alert.id.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_aegis_notification)
            .setContentTitle(title)
            .setContentText(alert.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.message))
            .setPriority(if (isCritical) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (isCritical) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(alert.dedupKey.hashCode(), notification)
        }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val criticalChannel = NotificationChannel(
            CHANNEL_CRITICAL,
            "AEGIS Critical Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "MT5 disconnects, broker verification errors, ambiguous executions, and drawdown breaches."
        }
        val tradeChannel = NotificationChannel(
            CHANNEL_TRADE,
            "AEGIS Trade Events",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Demo order fills, closed positions, and SL/TP updates."
        }
        mgr.createNotificationChannel(criticalChannel)
        mgr.createNotificationChannel(tradeChannel)
    }
}
