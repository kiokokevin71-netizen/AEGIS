package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.domain.model.AegisAlert
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertDateFilter
import com.example.domain.model.AlertSeverity
import com.example.domain.model.AlertsFilterState
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.StreamConnectionState
import com.example.ui.AegisUiState
import com.example.ui.components.AegisGlassCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisInsetPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters

@Composable
fun AlertsScreen(
    state: AegisUiState,
    onRefresh: () -> Unit,
    onReconnect: () -> Unit,
    onAcknowledgeAlert: (String) -> Unit,
    onAcknowledgeAll: () -> Unit,
    onUpdateFilter: (AlertsFilterState) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val filter = state.alertsFilter
    val filtered = state.filteredAlerts
    val isConnected = state.account.connectionStatus == ConnectionStatus.CONNECTED

    val requiresNotifPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var notifGranted by remember {
        mutableStateOf(
            if (requiresNotifPermission) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }
    var permissionDeniedOnce by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
        if (!granted) permissionDeniedOnce = true
    }

    val alertSymbols = state.alerts.mapNotNull { it.symbol?.takeIf(String::isNotBlank) }.distinct().sorted()

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("alerts_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header + Unread Count + Mark All Read
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.alerts_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = AegisTextPrimary,
                        modifier = Modifier.testTag("alerts_title")
                    )
                    Text(
                        text = stringResource(R.string.alerts_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("alerts_refresh_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Alerts", tint = AegisCyan)
                }
            }
        }

        // Unread summary + Mark All Read
        item {
            AegisGlassCard(
                highlighted = state.criticalUnreadAlertCount > 0,
                modifier = Modifier.fillMaxWidth()
            ) {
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
                        StatusPillBadge(
                            text = "${state.unreadAlertCount} Unread",
                            accentColor = if (state.unreadAlertCount > 0) AegisGold else AegisEmerald,
                            modifier = Modifier.testTag("alerts_unread_badge")
                        )
                        if (state.criticalUnreadAlertCount > 0) {
                            StatusPillBadge(
                                text = "${state.criticalUnreadAlertCount} Critical",
                                accentColor = AegisCrimson
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onAcknowledgeAll,
                        enabled = state.unreadAlertCount > 0,
                        border = BorderStroke(1.dp, AegisBorderGlow),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("mark_all_alerts_read_button")
                    ) {
                        Icon(Icons.Default.DoneAll, contentDescription = null, tint = AegisCyan, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.alerts_mark_all_read), color = AegisCyan, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Notification permission banner on Android 13+ when not granted
        if (requiresNotifPermission && !notifGranted) {
            item {
                AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = AegisGold)
                        Text(
                            text = stringResource(R.string.notifications_permission_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.notifications_permission_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AegisCyan, contentColor = AegisBackground),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("request_notifications_permission_button")
                        ) {
                            Text(stringResource(R.string.notifications_permission_enable))
                        }
                        if (permissionDeniedOnce) {
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("App Settings", color = AegisTextSecondary)
                            }
                        }
                    }
                }
            }
        }

        // Offline / Stream Error banner
        if (!isConnected || state.streamState == StreamConnectionState.ERROR) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AegisInsetPanel)
                        .border(1.dp, AegisGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.SyncProblem, contentDescription = null, tint = AegisGold, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Bridge stream ${state.streamState.label.lowercase()} — displaying persisted alert history.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    TextButton(onClick = onReconnect, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Reconnect", color = AegisCyan)
                    }
                }
            }
        }

        if (state.isLoadingSignalsAlerts) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = AegisCyan)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Syncing alert history…", style = MaterialTheme.typography.labelSmall, color = AegisTextSecondary)
                }
            }
        }

        // Category, Severity, Date & Symbol Filters
        item {
            AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Alert Filters (${filtered.size} / ${state.alerts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = AegisTextPrimary
                    )
                    if (filter != AlertsFilterState()) {
                        TextButton(
                            onClick = { onUpdateFilter(AlertsFilterState()) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Reset", color = AegisCyan)
                        }
                    }
                }

                // Category Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AlertFilterChip(
                        label = "All",
                        selected = filter.category == null,
                        onClick = { onUpdateFilter(filter.copy(category = null)) },
                        testTag = "alert_cat_ALL"
                    )
                    AlertCategory.entries.forEach { cat ->
                        AlertFilterChip(
                            label = cat.label,
                            selected = filter.category == cat,
                            onClick = { onUpdateFilter(filter.copy(category = cat)) },
                            testTag = "alert_cat_${cat.name}"
                        )
                    }
                }

                // Severity + Unread-only Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AlertFilterChip(
                        label = "Unread Only",
                        selected = filter.unacknowledgedOnly,
                        onClick = { onUpdateFilter(filter.copy(unacknowledgedOnly = !filter.unacknowledgedOnly)) },
                        testTag = "alerts_unread_only_chip"
                    )
                    AlertFilterChip(
                        label = "All Severity",
                        selected = filter.severity == null,
                        onClick = { onUpdateFilter(filter.copy(severity = null)) },
                        testTag = "alert_sev_ALL"
                    )
                    AlertSeverity.entries.forEach { sev ->
                        AlertFilterChip(
                            label = sev.label,
                            selected = filter.severity == sev,
                            onClick = { onUpdateFilter(filter.copy(severity = sev)) },
                            testTag = "alert_sev_${sev.name}"
                        )
                    }
                }

                // Date + Symbol Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AlertDateFilter.entries.forEach { df ->
                        AlertFilterChip(
                            label = df.label,
                            selected = filter.dateFilter == df,
                            onClick = { onUpdateFilter(filter.copy(dateFilter = df)) },
                            testTag = "alert_date_${df.name}"
                        )
                    }
                    if (alertSymbols.isNotEmpty()) {
                        AlertFilterChip(
                            label = "All Symbols",
                            selected = filter.symbol == null,
                            onClick = { onUpdateFilter(filter.copy(symbol = null)) },
                            testTag = "alert_sym_ALL"
                        )
                        alertSymbols.forEach { sym ->
                            AlertFilterChip(
                                label = sym,
                                selected = filter.symbol.equals(sym, ignoreCase = true),
                                onClick = { onUpdateFilter(filter.copy(symbol = sym)) },
                                testTag = "alert_sym_$sym"
                            )
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.alerts_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisTextSecondary,
                        modifier = Modifier.testTag("alerts_empty_state")
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Persistent alerts survive app restarts and acknowledgements without deleting audit history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextMuted
                    )
                }
            }
        } else {
            items(
                items = filtered,
                key = { it.id }
            ) { alert ->
                AlertHistoryCard(
                    alert = alert,
                    onAcknowledge = { onAcknowledgeAlert(alert.id) }
                )
            }
        }
    }
}

@Composable
private fun AlertFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label, style = MaterialTheme.typography.labelSmall) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AegisPanelElevated,
            selectedLabelColor = AegisCyan,
            containerColor = AegisInsetPanel,
            labelColor = AegisTextSecondary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = AegisBorderSubtle,
            selectedBorderColor = AegisCyan
        ),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    )
}

@Composable
private fun AlertHistoryCard(
    alert: AegisAlert,
    onAcknowledge: () -> Unit
) {
    val accent = when (alert.category) {
        AlertCategory.CRITICAL -> AegisCrimson
        AlertCategory.WARNING -> AegisGold
        AlertCategory.TRADE -> AegisEmerald
        AlertCategory.INFO -> AegisCyan
    }
    val utcText = alert.createdUtc.ifBlank {
        DateFormatters.formatUtcDateTime(alert.createdEpochSec * 1000L)
    }

    AegisGlassCard(
        highlighted = !alert.acknowledged && alert.severity == AlertSeverity.CRITICAL,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("alert_card_${alert.id}")
    ) {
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
                if (!alert.acknowledged) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                }
                StatusPillBadge(text = alert.category.label, accentColor = accent, showDot = false)
                StatusPillBadge(text = alert.severity.label, accentColor = accent, showDot = false)
                if (!alert.symbol.isNullOrBlank()) {
                    StatusPillBadge(text = alert.symbol, accentColor = AegisCyan, showDot = false)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = alert.message,
            style = MaterialTheme.typography.bodyMedium,
            color = AegisTextPrimary
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${alert.source} • $utcText",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
                if (alert.ticket != null) {
                    Text(
                        text = "Ticket #${alert.ticket}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisCyan
                    )
                }
            }

            if (!alert.acknowledged) {
                OutlinedButton(
                    onClick = onAcknowledge,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ack_alert_${alert.id}")
                ) {
                    Text(stringResource(R.string.alerts_acknowledge), color = AegisTextPrimary, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.testTag("acked_badge_${alert.id}")
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AegisEmerald, modifier = Modifier.size(16.dp))
                    Text(
                        text = stringResource(R.string.alerts_acknowledged),
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisEmerald
                    )
                }
            }
        }
    }
}
