package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.security.StoredConnectionConfig
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectAccountSheet(
    currentConfig: StoredConnectionConfig,
    connectionStatus: ConnectionStatus,
    onDismiss: () -> Unit,
    onConnectDeriv: (appId: String, token: String) -> Unit,
    onConnectBridge: (baseUrl: String, bearerToken: String) -> Unit,
    onDisconnect: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedType by remember { mutableStateOf(currentConfig.connectionType) }
    var derivAppId by remember { mutableStateOf(currentConfig.derivAppId.ifBlank { "1089" }) }
    var derivToken by remember { mutableStateOf(currentConfig.derivApiToken) }
    var bridgeUrl by remember { mutableStateOf(currentConfig.bridgeBaseUrl) }
    var bridgeToken by remember { mutableStateOf(currentConfig.bridgeAuthToken) }
    var showToken by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AegisPanel,
        contentColor = AegisTextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Connect Real Account",
                        style = MaterialTheme.typography.titleLarge,
                        color = AegisTextPrimary
                    )
                    Text(
                        text = "Tokens are encrypted on-device via Android Keystore AES-256.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisTextSecondary
                    )
                }
                StatusPillBadge(
                    text = "LIVE LOCKED",
                    accentColor = AegisGold,
                    showDot = true
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(
                    selected = selectedType == ConnectionType.DERIV_WEBSOCKET,
                    onClick = { selectedType = ConnectionType.DERIV_WEBSOCKET },
                    label = { Text("Deriv WebSocket API") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AegisPanelElevated,
                        selectedLabelColor = AegisCyan
                    ),
                    modifier = Modifier.testTag("tab_deriv_ws")
                )
                FilterChip(
                    selected = selectedType == ConnectionType.AEGIS_BRIDGE,
                    onClick = { selectedType = ConnectionType.AEGIS_BRIDGE },
                    label = { Text("AEGIS MT5 Bridge") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AegisPanelElevated,
                        selectedLabelColor = AegisCyan
                    ),
                    modifier = Modifier.testTag("tab_aegis_bridge")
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

            if (selectedType == ConnectionType.DERIV_WEBSOCKET) {
                AegisGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = AegisCyan)
                        Text(
                            text = "Generate an API token in Deriv (Settings -> API Token with Read & Trade scopes). Demo (VRTC) accounts are supported for full telemetry; Real (CR) accounts are locked to Read-Only.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                }

                OutlinedTextField(
                    value = derivAppId,
                    onValueChange = { derivAppId = it },
                    label = { Text("Deriv App ID") },
                    placeholder = { Text("1089") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("deriv_app_id_input")
                )

                OutlinedTextField(
                    value = derivToken,
                    onValueChange = { derivToken = it },
                    label = { Text("Deriv API Token") },
                    placeholder = { Text("Paste your Deriv API token") },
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
                        .testTag("deriv_token_input")
                )
            } else {
                AegisGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, tint = AegisCyan)
                        Text(
                            text = "Connect to your Windows AEGIS FastAPI + MetaTrader 5 Bridge (/health, /account, /signals). MT5 credentials stay strictly on your Windows host; Android uses only the Bearer token.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AegisTextSecondary
                        )
                    }
                }

                OutlinedTextField(
                    value = bridgeUrl,
                    onValueChange = { bridgeUrl = it },
                    label = { Text("Windows Bridge Base URL") },
                    placeholder = { Text("https://pc.tailnet.ts.net or http://10.0.2.2:8000") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bridge_url_input")
                )

                OutlinedTextField(
                    value = bridgeToken,
                    onValueChange = { bridgeToken = it },
                    label = { Text("Bridge Bearer Token (Required)") },
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showToken) "Hide token" else "Show token",
                                tint = AegisTextSecondary
                            )
                        }
                    },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bridge_token_input")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (connectionStatus == ConnectionStatus.CONNECTED || currentConfig.derivApiToken.isNotBlank() || currentConfig.bridgeBaseUrl.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            onDisconnect()
                            onDismiss()
                        },
                        border = BorderStroke(1.dp, AegisCrimson.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("disconnect_button")
                    ) {
                        Text("Disconnect", color = AegisCrimson)
                    }
                }

                Button(
                    onClick = {
                        if (selectedType == ConnectionType.DERIV_WEBSOCKET) {
                            onConnectDeriv(derivAppId, derivToken)
                        } else {
                            onConnectBridge(bridgeUrl, bridgeToken)
                        }
                        onDismiss()
                    },
                    enabled = if (selectedType == ConnectionType.DERIV_WEBSOCKET) {
                        derivToken.isNotBlank()
                    } else {
                        bridgeUrl.isNotBlank()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AegisCyan,
                        contentColor = AegisBackground
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("connect_submit_button")
                ) {
                    Text(
                        text = "Connect & Stream Live",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
