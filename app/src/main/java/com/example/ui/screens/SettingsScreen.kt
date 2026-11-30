package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.BridgeConnectionState
import com.example.domain.model.BridgeOperatingState
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.SUPPORTED_TRADING_INSTRUMENTS
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.normalizeSupportedInstrument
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
import com.example.ui.theme.AegisPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary
import com.example.util.DateFormatters
import java.util.Locale

@Composable
fun SettingsScreen(
    state: AegisUiState,
    onTestBridgeConnection: (bridgeUrl: String, bridgeToken: String) -> Unit,
    onSaveAndConnectBridge: (
        login: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeUrl: String,
        bridgeToken: String
    ) -> Unit,
    onDisconnect: () -> Unit,
    onOpenDerivSheet: () -> Unit,
    onStartScanning: () -> Unit,
    onStopScanning: () -> Unit,
    onAuthorizeDemoExecution: () -> Unit,
    onDisableExecution: () -> Unit,
    onUpdateAutomation: (
        chartScannerEnabled: Boolean?,
        autoShareSignalsEnabled: Boolean?,
        signalWebhookUrl: String?
    ) -> Unit,
    onScanChartNow: (String) -> ScannedSignal?,
    onFormatSignalShareText: (ScannedSignal) -> String,
    signedInEmail: String? = null,
    onSignOut: (() -> Unit)? = null,
    onReconnectBridge: () -> Unit = {},
    onToggleBackgroundMonitoring: (Boolean) -> Unit = {},
    onSelectTradingInstrument: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cfg = state.config
    val acc = state.account
    val isConnected = acc.connectionStatus == ConnectionStatus.CONNECTED
    val activeInstrument = normalizeSupportedInstrument(acc.selectedInstrument)
        ?: normalizeSupportedInstrument(cfg.mt5Symbol)
        ?: "XAUUSD"
    val activeLockGen = acc.instrumentLockGeneration
        .coerceAtLeast(cfg.instrumentLockGeneration)
        .coerceAtLeast(1)
    val activeScannedSignals = remember(state.scannedSignals, activeInstrument, activeLockGen) {
        state.scannedSignals.filter { sig ->
            !sig.archived &&
                normalizeSupportedInstrument(sig.symbol) == activeInstrument &&
                sig.instrumentLockGeneration == activeLockGen
        }
    }

    var mt5Login by remember { mutableStateOf(cfg.mt5Login) }
    var mt5Broker by remember { mutableStateOf(cfg.mt5Broker.ifBlank { "Deriv.com Limited" }) }
    var mt5Server by remember { mutableStateOf(cfg.mt5Server) }
    var mt5LotText by remember { mutableStateOf(String.format(Locale.US, "%.2f", cfg.mt5LotSize)) }
    var bridgeUrl by remember { mutableStateOf(cfg.bridgeBaseUrl) }
    var bridgeToken by remember { mutableStateOf(cfg.bridgeAuthToken) }
    var webhookUrl by remember { mutableStateOf(cfg.signalWebhookUrl) }
    var showToken by remember { mutableStateOf(false) }
    var showDemoExecConfirm by remember { mutableStateOf(false) }
    var scanFeedback by remember { mutableStateOf<String?>(null) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(
        cfg.mt5Login,
        cfg.mt5Broker,
        cfg.mt5Server,
        cfg.mt5LotSize,
        cfg.bridgeBaseUrl,
        cfg.bridgeAuthToken,
        cfg.signalWebhookUrl
    ) {
        if (mt5Login.isBlank() && cfg.mt5Login.isNotBlank()) mt5Login = cfg.mt5Login
        if (mt5Broker.isBlank() && cfg.mt5Broker.isNotBlank()) mt5Broker = cfg.mt5Broker
        if (mt5Server.isBlank() && cfg.mt5Server.isNotBlank()) mt5Server = cfg.mt5Server
        if (bridgeUrl.isBlank() && cfg.bridgeBaseUrl.isNotBlank()) bridgeUrl = cfg.bridgeBaseUrl
        if (bridgeToken.isBlank() && cfg.bridgeAuthToken.isNotBlank()) bridgeToken = cfg.bridgeAuthToken
        if (webhookUrl.isBlank() && cfg.signalWebhookUrl.isNotBlank()) webhookUrl = cfg.signalWebhookUrl
    }

    if (showDemoExecConfirm) {
        AlertDialog(
            onDismissRequest = { showDemoExecConfirm = false },
            containerColor = AegisPanel,
            title = {
                Text("Authorize MT5 Demo Execution?", color = AegisGold)
            },
            text = {
                Text(
                    "Authorizing DEMO_ONLY execution permits the Windows Bridge to submit validated BUY/SELL demo orders on your verified ${acc.brokerName} (${acc.brokerServer}) Demo account (#${acc.loginId}). Live accounts are strictly rejected, and execution automatically disables on broker mismatch, MT5 disconnect, or operator stop.",
                    color = AegisTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDemoExecConfirm = false
                        onAuthorizeDemoExecution()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AegisEmerald, contentColor = AegisBackground)
                ) {
                    Text("AUTHORIZE DEMO EXECUTION")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDemoExecConfirm = false }) {
                    Text("Keep Execution Disabled", color = AegisTextSecondary)
                }
            }
        )
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AegisCyan,
        unfocusedBorderColor = AegisBorderSubtle,
        focusedTextColor = AegisTextPrimary,
        unfocusedTextColor = AegisTextPrimary,
        focusedLabelColor = AegisCyan,
        unfocusedLabelColor = AegisTextSecondary
    )

    val bridgeSnap = state.bridgeConnectionSnapshot
    val bridgeLinkColor = when (bridgeSnap.state) {
        BridgeConnectionState.CONNECTED -> if (bridgeSnap.mt5Connected) AegisEmerald else AegisGold
        BridgeConnectionState.CONNECTING,
        BridgeConnectionState.RECONNECTING -> AegisGold
        BridgeConnectionState.AUTHENTICATION_FAILED -> AegisCrimson
        BridgeConnectionState.DISCONNECTED -> AegisTextMuted
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Column {
                Text(
                    text = "Windows MT5 Bridge & Controls",
                    style = MaterialTheme.typography.headlineSmall,
                    color = AegisTextPrimary,
                    modifier = Modifier.testTag("settings_title")
                )
                Text(
                    text = "Deriv.com Limited (DEMO_ONLY) • MT5 credentials remain strictly on your Windows host",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisTextSecondary
                )
            }
        }

        if (!signedInEmail.isNullOrBlank() && onSignOut != null) {
            item {
                AegisGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Signed-In Operator",
                                style = MaterialTheme.typography.labelSmall,
                                color = AegisTextMuted
                            )
                            Text(
                                text = signedInEmail,
                                style = MaterialTheme.typography.titleSmall,
                                color = AegisTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onSignOut,
                            border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Sign Out", color = AegisCrimson)
                        }
                    }
                }
            }
        }

        // 1. Windows MT5 Bridge Connection Card
        item {
            AegisGlassCard(
                highlighted = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mt5_connection_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, tint = AegisCyan)
                        Text(
                            text = "Windows Bridge & Broker",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = bridgeSnap.state.label,
                        accentColor = bridgeLinkColor,
                        modifier = Modifier.testTag("bridge_connection_state_badge")
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = if (isConnected) {
                        "${acc.brokerName} • Server: ${acc.brokerServer} • #${acc.loginId} • Balance ${acc.currency} ${
                            acc.balance?.let { String.format(Locale.US, "%,.2f", it) } ?: "--"
                        }"
                    } else {
                        bridgeSnap.statusMessage.ifBlank { acc.statusMessage }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (bridgeSnap.state == BridgeConnectionState.AUTHENTICATION_FAILED || acc.connectionStatus == ConnectionStatus.ERROR) AegisCrimson else AegisTextSecondary
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = buildString {
                        append("Bridge: ${bridgeSnap.state.label}")
                        append(" • MT5 Terminal: ${if (bridgeSnap.mt5Connected) "CONNECTED" else "DISCONNECTED"}")
                        bridgeSnap.lastHeartbeatEpochMs?.let { hb ->
                            append(" • Last Heartbeat: ${DateFormatters.formatShortDateTime(hb)}")
                        }
                        if (bridgeSnap.state == BridgeConnectionState.RECONNECTING && bridgeSnap.retryAttempt > 0) {
                            append(" • Retry #${bridgeSnap.retryAttempt}")
                            bridgeSnap.nextRetryDelaySec?.let { sec -> append(" (${sec}s)") }
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted,
                    modifier = Modifier.testTag("bridge_heartbeat_summary")
                )

                if (cfg.tokenDecryptionError) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AegisCrimson.copy(alpha = 0.14f))
                            .border(1.dp, AegisCrimson.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                            .testTag("token_decryption_warning")
                    ) {
                        Text(
                            text = "Keystore decryption failed for a saved token. Re-enter your Bridge Bearer Token (or Deriv API Token) and save again.",
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisCrimson
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Security reminder banner
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AegisInsetPanel)
                        .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = AegisEmerald, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Zero-Password Mobile Architecture: MT5 login & password stay in Windows MetaTrader 5 / .env. Android authenticates only with the Bridge Bearer Token (AES-256 Keystore encrypted).",
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisTextSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = bridgeUrl,
                    onValueChange = { bridgeUrl = it },
                    label = { Text("Windows Bridge Base URL") },
                    placeholder = { Text("https://pc.tailnet.ts.net or http://10.0.2.2:8000") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_bridge_url_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = bridgeToken,
                    onValueChange = { bridgeToken = it },
                    label = { Text("Bridge Bearer Token (Required)") },
                    placeholder = { Text("Matches AEGIS_BRIDGE_TOKEN in windows_bridge/.env") },
                    leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, tint = AegisCyan) },
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showToken) "Hide token" else "Show token",
                                tint = AegisTextSecondary
                            )
                        }
                    },
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_bridge_token_input")
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onTestBridgeConnection(bridgeUrl, bridgeToken) },
                        enabled = !state.isTestingConnection && bridgeUrl.isNotBlank(),
                        border = BorderStroke(1.dp, AegisBorderGlow),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("test_bridge_connection_button")
                    ) {
                        if (state.isTestingConnection) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AegisCyan)
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text("Test Bridge", color = AegisCyan, style = MaterialTheme.typography.labelLarge)
                    }

                    Button(
                        onClick = {
                            val parsedLot = mt5LotText.toDoubleOrNull()?.coerceIn(0.01, 50.0) ?: 0.01
                            onSaveAndConnectBridge(
                                mt5Login,
                                mt5Broker,
                                mt5Server,
                                activeInstrument,
                                parsedLot,
                                bridgeUrl,
                                bridgeToken
                            )
                        },
                        enabled = bridgeUrl.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AegisCyan,
                            contentColor = AegisBackground
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("mt5_connect_button")
                    ) {
                        Text("Connect Bridge", style = MaterialTheme.typography.titleSmall)
                    }
                }

                if (isConnected || cfg.bridgeBaseUrl.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onReconnectBridge,
                            border = BorderStroke(1.dp, AegisCyan),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("bridge_settings_reconnect_button")
                        ) {
                            Text("Reconnect", color = AegisCyan, style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                bridgeToken = ""
                                onDisconnect()
                            },
                            border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("mt5_disconnect_button")
                        ) {
                            Text("Clear & Disconnect", color = AegisCrimson, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                // Connection test diagnostic banner
                state.connectionCheckResult?.let { check ->
                    Spacer(modifier = Modifier.height(10.dp))
                    val ok = check.reachable && check.authenticated && check.mt5Connected && check.brokerVerified && check.isDemo
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AegisInsetPanel)
                            .border(
                                1.dp,
                                if (ok) AegisEmerald.copy(alpha = 0.6f) else AegisGold.copy(alpha = 0.6f),
                                RoundedCornerShape(10.dp)
                            )
                            .padding(10.dp)
                            .testTag("connection_check_result_box")
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = if (ok) AegisEmerald else AegisGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Bridge Check: ${check.state.label} (${check.operatingMode})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (ok) AegisEmerald else AegisGold
                                )
                            }
                            Text(
                                text = check.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = AegisTextSecondary
                            )
                        }
                    }
                }
            }
        }

        // 1a. Persistent Background Monitoring Card
        item {
            AegisGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("background_monitor_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.MonitorHeart, contentDescription = null, tint = AegisCyan, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Background Bridge Monitoring",
                                style = MaterialTheme.typography.titleSmall,
                                color = AegisTextPrimary
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Runs a foreground dataSync service notification for continuous health & alert checks across app switches. Android OS Doze and OEM battery rules may still limit background execution.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = cfg.backgroundMonitorEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasPerm) {
                                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                            onToggleBackgroundMonitoring(enabled)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisCyan),
                        modifier = Modifier.testTag("background_monitor_switch")
                    )
                }
            }
        }

        // 1b. Broker Verification & Instrument Profile
        item {
            AegisGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mt5_broker_profile_card")
            ) {
                Text(
                    text = "Broker Verification & Instrument Profile",
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisTextPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = mt5Broker,
                    onValueChange = { mt5Broker = it },
                    label = { Text("Expected Broker Legal Entity") },
                    placeholder = { Text("Deriv.com Limited") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_broker_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = mt5Server,
                    onValueChange = { mt5Server = it },
                    label = { Text("MT5 Server Name (Optional Verification)") },
                    placeholder = { Text("Leave blank to read active MT5 server") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_server_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = mt5Login,
                        onValueChange = { mt5Login = it },
                        label = { Text("MT5 Login # (Optional)") },
                        placeholder = { Text("Read from MT5") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("mt5_login_input")
                    )

                    OutlinedTextField(
                        value = mt5LotText,
                        onValueChange = { mt5LotText = it },
                        label = { Text("Lot Size") },
                        placeholder = { Text("0.01") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .width(110.dp)
                            .testTag("mt5_lot_size_input")
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = onOpenDerivSheet,
                    modifier = Modifier
                        .align(Alignment.End)
                        .testTag("settings_open_deriv_sheet_button")
                ) {
                    Text(
                        text = "Prefer Deriv WebSocket API? Configure here",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisCyan
                    )
                }
            }
        }

        // 1c. Single-Instrument Hard Lock Selector & Status
        item {
            val diag = state.bridgeDiagnostics
            val brokerSym = diag?.selectedBrokerSymbol ?: acc.selectedBrokerSymbol ?: "--"
            val instAvail = when {
                !isConnected -> "OFFLINE"
                diag?.selectedInstrumentAvailable ?: acc.selectedInstrumentAvailable -> "AVAILABLE"
                else -> "UNAVAILABLE"
            }
            val scanStatus = if (isConnected && (acc.scanningEnabled || cfg.chartScannerEnabled)) "ACTIVE" else "PAUSED"
            val execStatus = if (isConnected && acc.executionEnabled && acc.isVirtual && acc.brokerVerified) "ACTIVE" else "DISABLED"
            val openForInst = diag?.openPositionsForInstrument ?: acc.openPositionsForInstrument
            val pendingIntents = diag?.pendingExecutionIntents ?: acc.pendingExecutionIntents
            val switchEligible = diag?.switchEligible ?: acc.switchEligible
            val switchBlockedReason = diag?.switchBlockedReason ?: acc.switchBlockedReason
            val switchStatus = when {
                !isConnected -> "BLOCKED (Bridge disconnected)"
                switchEligible -> "ELIGIBLE"
                else -> "BLOCKED: ${switchBlockedReason ?: "Open positions or pending intents"}"
            }

            AegisGlassCard(
                highlighted = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mt5_instrument_hard_lock_section")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.CandlestickChart, contentDescription = null, tint = AegisGold, modifier = Modifier.size(16.dp))
                        Text(
                            text = "Trading Instrument Hard Lock",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = if (acc.hardLockEnforced) "ENFORCED" else "BYPASSED",
                        accentColor = if (acc.hardLockEnforced) AegisEmerald else AegisCrimson,
                        showDot = false
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "One active instrument only. Close positions & clear intents to switch.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SUPPORTED_TRADING_INSTRUMENTS.forEach { sym ->
                        val isSelected = activeInstrument.equals(sym, ignoreCase = true)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected) {
                                    onSelectTradingInstrument(sym)
                                }
                            },
                            label = { Text(sym, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AegisPanelElevated,
                                selectedLabelColor = AegisCyan
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = isSelected,
                                borderColor = AegisBorderSubtle,
                                selectedBorderColor = AegisCyan
                            ),
                            modifier = Modifier.testTag("instrument_chip_$sym")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AegisInsetPanel)
                        .border(1.dp, AegisBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .testTag("settings_instrument_lock_card")
                ) {
                    DiagnosticRow("Selected Instrument", "$activeInstrument (Lock Gen #$activeLockGen)")
                    DiagnosticRow("Hard-Lock Status", if (acc.hardLockEnforced) "ENFORCED" else "BYPASSED")
                    DiagnosticRow("Current Broker Symbol", brokerSym)
                    DiagnosticRow("MT5 Instrument Availability", instAvail)
                    DiagnosticRow("Active Scanning Status", scanStatus)
                    DiagnosticRow("Automatic Execution Status", execStatus)
                    DiagnosticRow("Open Positions ($activeInstrument)", "$openForInst")
                    DiagnosticRow("Pending Execution Intents", "$pendingIntents")
                    DiagnosticRow("Switch Eligibility", switchStatus)
                }

                state.instrumentSwitchFeedback?.let { fb ->
                    Spacer(modifier = Modifier.height(6.dp))
                    val ok = fb.startsWith("Hard-locked", ignoreCase = true) || fb.startsWith("Locked", ignoreCase = true)
                    Text(
                        text = fb,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ok) AegisEmerald else AegisGold,
                        modifier = Modifier.testTag("instrument_switch_feedback")
                    )
                }
            }
        }

        // 2. Bridge Diagnostics Card (No secrets)
        item {
            val diag = state.bridgeDiagnostics
            AegisGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bridge_diagnostics_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.MonitorHeart, contentDescription = null, tint = AegisCyan)
                        Text(
                            text = "MT5 Bridge Diagnostics",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = diag?.operatingMode ?: "DEMO_ONLY",
                        accentColor = if (diag?.mt5Connected == true) AegisEmerald else AegisTextMuted
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                if (diag == null) {
                    Text(
                        text = "Tap \"Test Bridge\" or connect to inspect verified broker, actual MT5 server, terminal build, and symbol resolution.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                } else {
                    DiagnosticRow("Terminal", "${diag.terminalName ?: "MetaTrader 5"} (Build ${diag.terminalBuild ?: "--"})")
                    DiagnosticRow("Expected Broker", diag.expectedBroker)
                    DiagnosticRow("MT5 Reported Broker", "${diag.actualBroker ?: "--"} ${if (diag.brokerVerified) "[VERIFIED]" else "[MISMATCH]"}")
                    DiagnosticRow("MT5 Reported Server", "${diag.actualServer ?: "--"} ${if (diag.serverVerified) "[VERIFIED]" else "[MISMATCH]"}")
                    DiagnosticRow("Account & Mode", "#${diag.accountLogin ?: "--"} • ${diag.accountType ?: "--"} • Demo=${diag.demoVerified}")
                    DiagnosticRow(
                        "Mapped Symbols",
                        if (diag.resolvedSymbols.isEmpty()) "Pending symbol discovery"
                        else diag.resolvedSymbols.entries.joinToString { "${it.key}->${it.value}" }
                    )
                    diag.lastError?.let {
                        DiagnosticRow("Last Diagnostic Note", it)
                    }
                }
            }
        }

        // 3. Bridge Safety Controls (Scanning vs Demo Execution)
        item {
            AegisGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("auto_execute_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.AutoMode, contentDescription = null, tint = AegisEmerald)
                        Text(
                            text = "Scanning & Execution Gate",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = if (acc.executionEnabled) "DEMO EXEC ARMED" else "EXEC DISABLED",
                        accentColor = if (acc.executionEnabled) AegisEmerald else AegisGold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Auto-scan and DEMO_ONLY auto-execution arm automatically on startup once broker (Deriv.com Limited) and demo status verify. Live/non-demo accounts are strictly rejected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisTextSecondary
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onStartScanning,
                        enabled = isConnected && !acc.scanningEnabled,
                        colors = ButtonDefaults.buttonColors(containerColor = AegisCyan, contentColor = AegisBackground),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("start_scanning_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Start Scan", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = onStopScanning,
                        enabled = isConnected && acc.scanningEnabled,
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("stop_scanning_button")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, tint = AegisTextPrimary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Stop Scan", color = AegisTextPrimary, style = MaterialTheme.typography.labelLarge)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { showDemoExecConfirm = true },
                        enabled = isConnected && acc.isVirtual && acc.brokerVerified && !acc.executionEnabled,
                        colors = ButtonDefaults.buttonColors(containerColor = AegisEmerald, contentColor = AegisBackground),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("authorize_demo_exec_button")
                    ) {
                        Text("Enable Demo Exec", style = MaterialTheme.typography.labelMedium)
                    }

                    OutlinedButton(
                        onClick = onDisableExecution,
                        enabled = isConnected && acc.executionEnabled,
                        border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("disable_exec_button")
                    ) {
                        Text("Disable Exec", color = AegisCrimson, style = MaterialTheme.typography.labelMedium)
                    }
                }

                state.controlFeedback?.let { msg ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisCyan
                    )
                }
            }
        }

        // 4. Real Chart Scanner & Signal Sharing
        item {
            AegisGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chart_scanner_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = null, tint = AegisCyan)
                        Text(
                            text = "Real Chart Scanner & Signal Sharing",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = if (cfg.chartScannerEnabled || acc.scanningEnabled) "SCANNING" else "STANDBY",
                        accentColor = if ((cfg.chartScannerEnabled || acc.scanningEnabled) && isConnected) AegisCyan else AegisTextMuted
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
                            text = "Continuous Live Chart Scan",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Analyzes live MT5 $activeInstrument candles alone without placing trades unless Demo Exec is enabled.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = cfg.chartScannerEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateAutomation(enabled, null, null)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisCyan),
                        modifier = Modifier.testTag("chart_scanner_switch")
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = AegisBorderSubtle)
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Share Signals to HTTPS Webhook",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Optionally forwards verified chart signals to a Discord/Slack/HTTPS endpoint.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = cfg.autoShareSignalsEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateAutomation(null, enabled, webhookUrl)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisCyan),
                        modifier = Modifier.testTag("auto_share_switch")
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = webhookUrl,
                        onValueChange = { webhookUrl = it },
                        label = { Text("HTTPS Signal Webhook (Optional)") },
                        placeholder = { Text("https://discord.com/api/webhooks/...") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("signal_webhook_input")
                    )
                    OutlinedButton(
                        onClick = {
                            onUpdateAutomation(null, null, webhookUrl)
                            scanFeedback = "Webhook URL saved."
                        },
                        border = BorderStroke(1.dp, AegisBorderSubtle),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("save_webhook_button")
                    ) {
                        Text("Save", color = AegisCyan)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            val result = onScanChartNow(state.selectedChartTimeframe)
                            scanFeedback = if (result != null) {
                                "Scanned ${result.symbol} (${result.timeframe}): ${result.direction.label} @ ${
                                    String.format(Locale.US, "%.2f", result.entryPrice)
                                }"
                            } else {
                                "Connect your MT5 Bridge with >= 30 live candles to scan."
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AegisCyan,
                            contentColor = AegisBackground
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("scan_chart_now_button")
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Scan Chart Now", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = {
                            val latest = activeScannedSignals.firstOrNull()
                            if (latest != null) {
                                shareTextIntent(context, onFormatSignalShareText(latest))
                            } else {
                                scanFeedback = "No scanned signal for $activeInstrument yet. Tap Scan Chart Now while connected."
                            }
                        },
                        enabled = activeScannedSignals.isNotEmpty(),
                        border = BorderStroke(1.dp, AegisBorderGlow),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("share_latest_signal_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, tint = AegisCyan, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share Signal", color = AegisCyan, style = MaterialTheme.typography.labelLarge)
                    }
                }

                if (scanFeedback != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = scanFeedback!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisCyan
                    )
                }
            }
        }

        // 5. Scanned Signals History & Per-Signal Share (Isolated to Active Locked Instrument)
        item {
            Text(
                text = "Scanned MT5 Chart Signals (${activeScannedSignals.size})",
                style = MaterialTheme.typography.titleMedium,
                color = AegisTextPrimary
            )
        }

        if (activeScannedSignals.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AegisInsetPanel)
                        .border(1.dp, AegisBorderSubtle, RoundedCornerShape(12.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = if (isConnected) {
                            "Monitoring live $activeInstrument candles. Tap \"Scan Chart Now\" for an immediate multi-agent snapshot."
                        } else {
                            "DISCONNECTED • Connect your Windows MT5 Bridge above to scan live $activeInstrument charts."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
            }
        } else {
            itemsIndexed(
                items = activeScannedSignals,
                key = { _, sig -> sig.id }
            ) { index, sig ->
                ScannedSignalItemCard(
                    signal = sig,
                    onShare = {
                        shareTextIntent(context, onFormatSignalShareText(sig))
                    },
                    modifier = Modifier.testTag("scanned_signal_card_$index")
                )
            }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = AegisTextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ScannedSignalItemCard(
    signal: ScannedSignal,
    onShare: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dirColor = when (signal.direction) {
        SignalDirection.BUY -> AegisEmerald
        SignalDirection.SELL -> AegisCrimson
        else -> AegisGold
    }
    AegisGlassCard(modifier = modifier.fillMaxWidth()) {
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
                    text = signal.direction.label,
                    accentColor = dirColor,
                    showDot = false
                )
                Column {
                    Text(
                        text = "${signal.symbol} (${signal.timeframe}) • ${(signal.confidence * 100).toInt()}%",
                        style = MaterialTheme.typography.titleSmall,
                        color = AegisTextPrimary
                    )
                    Text(
                        text = "${signal.sourceBroker} • ${DateFormatters.formatClosedTrade(signal.createdAtMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AegisTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(
                onClick = onShare,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = "Share ${signal.symbol} signal",
                    tint = AegisCyan
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Entry ${String.format(Locale.US, "%.2f", signal.entryPrice)} | SL ${
                signal.stopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
            } | TP ${
                signal.takeProfit?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
            }${signal.riskRewardRatio?.let { " | RR ${String.format(Locale.US, "%.2f", it)}" } ?: ""}",
            style = MaterialTheme.typography.labelMedium,
            color = AegisCyan
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "${signal.rationale} • ${signal.executionStatus}",
            style = MaterialTheme.typography.bodySmall,
            color = AegisTextSecondary
        )
    }
}

private fun shareTextIntent(context: Context, text: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        action = Intent.ACTION_SEND
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, "AEGIS Live MT5 Trading Signal")
        type = "text/plain"
    }
    val chooser = Intent.createChooser(sendIntent, "Share MT5 Trading Signal")
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
