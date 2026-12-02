package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.AegisApplication
import com.example.MainActivity
import com.example.R
import com.example.domain.model.BridgeConnectionSnapshot
import com.example.domain.model.BridgeConnectionState
import com.example.util.DateFormatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground data-sync service for maintaining optional background bridge monitoring and alert delivery.
 * Respects Android 14+ dataSync foregroundServiceType and Android 15+ onTimeout restrictions.
 */
class BridgeMonitorForegroundService : Service() {

    companion object {
        private const val TAG = "BridgeMonitorFGS"
        const val CHANNEL_ID = "aegis_bridge_monitor"
        const val NOTIFICATION_ID = 4108
        const val ACTION_START = "com.example.action.START_BRIDGE_MONITOR"
        const val ACTION_STOP = "com.example.action.STOP_BRIDGE_MONITOR"
        const val ACTION_RECONNECT = "com.example.action.RECONNECT_BRIDGE_MONITOR"

        fun start(context: Context) {
            val intent = Intent(context, BridgeMonitorForegroundService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to start foreground bridge monitor service", err)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BridgeMonitorForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
                .onFailure { err -> Log.w(TAG, "Unable to stop foreground bridge monitor service", err) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    private fun promoteForegroundSafe(notification: Notification): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.onFailure { err ->
            Log.w(TAG, "startForeground rejected by system", err)
        }.getOrDefault(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? AegisApplication
        val initialSnapshot = app?.bridgeConnectionManager?.snapshot?.value ?: BridgeConnectionSnapshot()
        val notification = buildNotification(initialSnapshot)

        if (intent?.action == ACTION_STOP) {
            promoteForegroundSafe(notification)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_RECONNECT) {
            app?.bridgeConnectionManager?.manualReconnect()
        }

        if (!promoteForegroundSafe(notification)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (collectorJob == null && app != null) {
            collectorJob = serviceScope.launch {
                app.bridgeConnectionManager.snapshot.collect { snap ->
                    val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    runCatching {
                        mgr?.notify(NOTIFICATION_ID, buildNotification(snap))
                    }
                }
            }
        }

        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ dataSync FGS quota reached; stop cleanly to avoid ForegroundServiceDidNotStopInTimeException
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        collectorJob?.cancel()
        collectorJob = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(snapshot: BridgeConnectionSnapshot): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val reconnectIntent = Intent(this, BridgeMonitorForegroundService::class.java).apply {
            action = ACTION_RECONNECT
        }
        val reconnectPending = PendingIntent.getService(
            this,
            102,
            reconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = when (snapshot.state) {
            BridgeConnectionState.CONNECTED -> if (snapshot.mt5Connected) {
                "AEGIS Bridge: CONNECTED"
            } else {
                "AEGIS Bridge: CONNECTED (MT5 Offline)"
            }
            BridgeConnectionState.CONNECTING -> "AEGIS Bridge: CONNECTING"
            BridgeConnectionState.RECONNECTING -> "AEGIS Bridge: RECONNECTING"
            BridgeConnectionState.DISCONNECTED -> "AEGIS Bridge: DISCONNECTED"
            BridgeConnectionState.AUTHENTICATION_FAILED -> "AEGIS Bridge: AUTH FAILED"
        }

        val hbText = snapshot.lastHeartbeatEpochMs?.let {
            "Last heartbeat ${DateFormatters.formatTimeOnly(it)}"
        } ?: snapshot.statusMessage

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_aegis_notification)
            .setContentTitle(title)
            .setContentText(hbText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, "Reconnect", reconnectPending)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AEGIS Bridge Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent status notification for background Windows MT5 bridge monitoring."
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }
}
