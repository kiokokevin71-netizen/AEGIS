package com.example.ui.screens

import android.content.Context
import android.content.Intent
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
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ExecutionMode
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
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

private data class BrokerPreset(
    val brokerName: String,
    val defaultServer: String
)

private val BROKER_PRESETS = listOf(
    BrokerPreset("Deriv (SVG) LLC", "Deriv-Demo"),
    BrokerPreset("Exness", "Exness-MT5Trial"),
    BrokerPreset("IC Markets", "ICMarketsSC-Demo"),
    BrokerPreset("XM Global", "XMGlobal-MT5"),
    BrokerPreset("Pepperstone", "Pepperstone-Demo")
)

private val SCAN_SYMBOL_PRESETS = listOf("XAUUSD", "EURUSD", "GBPUSD", "BTCUSD")

@Composable
fun SettingsScreen(
    state: AegisUiState,
    onConnectMt5: (
        login: String,
        password: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeUrl: String,
        bridgeToken: String
    ) -> Unit,
    onDisconnect: () -> Unit,
    onOpenDerivSheet: () -> Unit,
    onUpdateAutomation: (
        autoExecuteEnabled: Boolean?,
        allowLiveMt5AutoExecute: Boolean?,
        chartScannerEnabled: Boolean?,
        autoShareSignalsEnabled: Boolean?,
        signalWebhookUrl: String?
    ) -> Unit,
    onScanChartNow: (String) -> ScannedSignal?,
    onFormatSignalShareText: (ScannedSignal) -> String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cfg = state.config
    val acc = state.account
    val isConnected = acc.connectionStatus == ConnectionStatus.CONNECTED

    var mt5Login by remember { mutableStateOf(cfg.mt5Login) }
    var mt5Password by remember { mutableStateOf(cfg.mt5Password) }
    var mt5Broker by remember { mutableStateOf(cfg.mt5Broker) }
    var mt5Server by remember { mutableStateOf(cfg.mt5Server) }
    var mt5Symbol by remember { mutableStateOf(cfg.mt5Symbol) }
    var mt5LotText by remember { mutableStateOf(String.format(Locale.US, "%.2f", cfg.mt5LotSize)) }
    var bridgeUrl by remember { mutableStateOf(cfg.bridgeBaseUrl) }
    var bridgeToken by remember { mutableStateOf(cfg.bridgeAuthToken) }
    var webhookUrl by remember { mutableStateOf(cfg.signalWebhookUrl) }
    var showPassword by remember { mutableStateOf(false) }
    var showLiveExecConfirm by remember { mutableStateOf(false) }
    var scanFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(cfg.mt5Login, cfg.mt5Broker, cfg.mt5Server, cfg.bridgeBaseUrl, cfg.signalWebhookUrl) {
        if (mt5Login.isBlank() && cfg.mt5Login.isNotBlank()) mt5Login = cfg.mt5Login
        if (mt5Broker.isBlank() && cfg.mt5Broker.isNotBlank()) mt5Broker = cfg.mt5Broker
        if (mt5Server.isBlank() && cfg.mt5Server.isNotBlank()) mt5Server = cfg.mt5Server
        if (bridgeUrl.isBlank() && cfg.bridgeBaseUrl.isNotBlank()) bridgeUrl = cfg.bridgeBaseUrl
        if (webhookUrl.isBlank() && cfg.signalWebhookUrl.isNotBlank()) webhookUrl = cfg.signalWebhookUrl
    }

    if (showLiveExecConfirm) {
        AlertDialog(
            onDismissRequest = { showLiveExecConfirm = false },
            containerColor = AegisPanel,
            title = {
                Text("Enable Live MT5 Auto-Execution?", color = AegisGold)
            },
            text = {
                Text(
                    "Enabling Live MT5 execution permits AEGIS to submit automated BUY/SELL orders to a real-money MT5 account whenever Multi-Agent Consensus and Risk Governor clear an entry. Verify your lot size (${mt5LotText}) and Risk Governor limits before proceeding.",
                    color = AegisTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLiveExecConfirm = false
                        onUpdateAutomation(null, true, null, null, null)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AegisGold, contentColor = AegisBackground)
                ) {
                    Text("ENABLE LIVE MT5")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLiveExecConfirm = false }) {
                    Text("Keep Demo Only", color = AegisTextSecondary)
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

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Screen Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "MT5 & Automation Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        color = AegisTextPrimary,
                        modifier = Modifier.testTag("settings_title")
                    )
                    Text(
                        text = "Configure MT5 logins, broker server, auto-execution & signal sharing",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
            }
        }

        // 1. MT5 Broker & Login Card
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
                            text = "MT5 Account & Broker",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = acc.connectionStatus.name,
                        accentColor = when (acc.connectionStatus) {
                            ConnectionStatus.CONNECTED -> AegisEmerald
                            ConnectionStatus.CONNECTING -> AegisGold
                            ConnectionStatus.ERROR -> AegisCrimson
                            ConnectionStatus.DISCONNECTED -> AegisTextMuted
                        }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = if (isConnected) {
                        "${acc.brokerName} • ${acc.brokerServer} • #${acc.loginId} • Balance ${acc.currency} ${
                            acc.balance?.let { String.format(Locale.US, "%,.2f", it) } ?: "--"
                        }"
                    } else {
                        acc.statusMessage
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (acc.connectionStatus == ConnectionStatus.ERROR) AegisCrimson else AegisTextSecondary
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Quick-Select MT5 Broker",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BROKER_PRESETS.forEach { preset ->
                        FilterChip(
                            selected = mt5Broker.equals(preset.brokerName, ignoreCase = true),
                            onClick = {
                                mt5Broker = preset.brokerName
                                mt5Server = preset.defaultServer
                            },
                            label = { Text(preset.brokerName, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AegisPanelElevated,
                                selectedLabelColor = AegisCyan
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = mt5Broker,
                    onValueChange = { mt5Broker = it },
                    label = { Text("MT5 Broker Name") },
                    placeholder = { Text("e.g. Deriv (SVG) LLC / Exness") },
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
                    label = { Text("MT5 Broker Server") },
                    placeholder = { Text("e.g. Deriv-Demo / Deriv-Server") },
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
                        label = { Text("MT5 Login ID") },
                        placeholder = { Text("Account #") },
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

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = mt5Password,
                    onValueChange = { mt5Password = it },
                    label = { Text("MT5 Account Password") },
                    placeholder = { Text("Encrypted via Android Keystore AES-256") },
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = AegisCyan) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                                tint = AegisTextSecondary
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_password_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = bridgeUrl,
                    onValueChange = { bridgeUrl = it },
                    label = { Text("MT5 Terminal Bridge URL") },
                    placeholder = { Text("http://192.168.1.50:8000") },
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
                    label = { Text("Bridge Auth Token (Optional)") },
                    leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, tint = AegisTextMuted) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_bridge_token_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Target MT5 Chart Symbol",
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SCAN_SYMBOL_PRESETS.forEach { sym ->
                        FilterChip(
                            selected = mt5Symbol.equals(sym, ignoreCase = true),
                            onClick = { mt5Symbol = sym },
                            label = { Text(sym, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AegisPanelElevated,
                                selectedLabelColor = AegisCyan
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                OutlinedTextField(
                    value = mt5Symbol,
                    onValueChange = { mt5Symbol = it.uppercase(Locale.US) },
                    label = { Text("Scan & Execute Symbol") },
                    placeholder = { Text("XAUUSD") },
                    leadingIcon = { Icon(Icons.Default.CandlestickChart, contentDescription = null, tint = AegisGold) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mt5_symbol_input")
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isConnected || cfg.mt5Login.isNotBlank() || cfg.bridgeBaseUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("mt5_disconnect_button")
                        ) {
                            Text("Disconnect", color = AegisCrimson)
                        }
                    }

                    Button(
                        onClick = {
                            val parsedLot = mt5LotText.toDoubleOrNull()?.coerceIn(0.01, 50.0) ?: 0.01
                            onConnectMt5(
                                mt5Login,
                                mt5Password,
                                mt5Broker,
                                mt5Server,
                                mt5Symbol,
                                parsedLot,
                                bridgeUrl,
                                bridgeToken
                            )
                        },
                        enabled = mt5Login.isNotBlank() && mt5Broker.isNotBlank() && bridgeUrl.isNotBlank(),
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
                        Text("Connect MT5 Account", style = MaterialTheme.typography.titleSmall)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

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

        // 2. Auto-Execution Engine Controls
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
                            text = "MT5 Auto-Execution Engine",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisTextPrimary
                        )
                    }
                    StatusPillBadge(
                        text = state.executionMode.label,
                        accentColor = when (state.executionMode) {
                            ExecutionMode.MT5_AUTO_EXECUTION, ExecutionMode.DERIV_DEMO_EXECUTION -> AegisEmerald
                            ExecutionMode.LIVE_DISABLED -> AegisCrimson
                            ExecutionMode.PAPER_MODE -> AegisCyan
                        }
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
                            text = "Auto-Execute MT5 Trades",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Automatically execute BUY/SELL orders on your connected MT5 account when Risk Governor & Multi-Agent Consensus align.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = cfg.autoExecuteEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateAutomation(enabled, null, null, null, null)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisEmerald),
                        modifier = Modifier.testTag("auto_execute_switch")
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
                            text = "Allow Live (Real Money) MT5 Execution",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (cfg.allowLiveMt5AutoExecute) AegisGold else AegisTextPrimary
                        )
                        Text(
                            text = "Keep OFF to restrict auto-execution strictly to MT5 Demo/Trial accounts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = cfg.allowLiveMt5AutoExecute,
                        onCheckedChange = { allow ->
                            if (allow) {
                                showLiveExecConfirm = true
                            } else {
                                onUpdateAutomation(null, false, null, null, null)
                            }
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisGold),
                        modifier = Modifier.testTag("allow_live_mt5_switch")
                    )
                }
            }
        }

        // 3. Real Chart Scanner & Signal Sharing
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
                        text = if (cfg.chartScannerEnabled) "SCANNING" else "PAUSED",
                        accentColor = if (cfg.chartScannerEnabled && isConnected) AegisCyan else AegisTextMuted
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
                            text = "Scans real MT5 ${state.quote.symbol} M1/M5/M15 candles via 6 quant agents.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = cfg.chartScannerEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateAutomation(null, null, enabled, null, null)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = AegisCyan),
                        modifier = Modifier.testTag("chart_scanner_switch")
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Share Signals to Webhook",
                            style = MaterialTheme.typography.titleSmall,
                            color = AegisTextPrimary
                        )
                        Text(
                            text = "Automatically push new chart signals to Telegram/Discord/HTTP webhook.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                    Switch(
                        checked = cfg.autoShareSignalsEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateAutomation(null, null, null, enabled, webhookUrl)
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
                        label = { Text("Signal Webhook URL (Optional)") },
                        placeholder = { Text("https://discord.com/api/webhooks/...") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("signal_webhook_input")
                    )
                    OutlinedButton(
                        onClick = {
                            onUpdateAutomation(null, null, null, null, webhookUrl)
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
                                "Connect your MT5 / Deriv account with >= 30 live candles to scan."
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
                            val latest = state.scannedSignals.firstOrNull()
                            if (latest != null) {
                                shareTextIntent(context, onFormatSignalShareText(latest))
                            } else {
                                scanFeedback = "No scanned signal yet. Tap Scan Chart Now while connected."
                            }
                        },
                        enabled = state.scannedSignals.isNotEmpty(),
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

        // 4. Scanned Signals History & Per-Signal Share
        item {
            Text(
                text = "Scanned MT5 Chart Signals (${state.scannedSignals.size})",
                style = MaterialTheme.typography.titleMedium,
                color = AegisTextPrimary
            )
        }

        if (state.scannedSignals.isEmpty()) {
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
                            "Monitoring live ${state.quote.symbol} candles. Tap \"Scan Chart Now\" for an immediate multi-agent snapshot or wait for directional consensus."
                        } else {
                            "DISCONNECTED • Connect your MT5 account above to scan real charts and share live signals."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
            }
        } else {
            itemsIndexed(
                items = state.scannedSignals,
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
            }",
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
