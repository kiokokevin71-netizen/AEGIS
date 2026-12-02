package com.example.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.CandlestickChart
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.domain.model.BridgeConnectionState
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.ui.components.ConnectAccountSheet
import com.example.ui.components.StatusPillBadge
import com.example.ui.screens.AlertsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.MarketsScreen
import com.example.ui.screens.PortfolioScreen
import com.example.ui.screens.RiskScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SignalDetailScreen
import com.example.ui.screens.SignalsScreen
import com.example.ui.screens.TradingDashboard
import com.example.ui.theme.AegisBackground
import com.example.ui.theme.AegisBorderGlow
import com.example.ui.theme.AegisBorderSubtle
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisCyan
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisPanel
import com.example.ui.theme.AegisPanelElevated
import com.example.ui.theme.AegisSurfaceDark
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTextPrimary
import com.example.ui.theme.AegisTextSecondary

private enum class AegisDestination(
    val route: String,
    val label: String,
    val compactLabel: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    DASHBOARD("dashboard", "Dashboard", "Dash", Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
    SIGNALS("signals", "Signals", "Signals", Icons.Filled.Radar, Icons.Outlined.Radar),
    TRADING_DASHBOARD("trading_dashboard", "Trading", "Trading", Icons.Filled.Speed, Icons.Outlined.Speed),
    MARKETS("markets", "Markets", "Markets", Icons.Filled.CandlestickChart, Icons.Outlined.CandlestickChart),
    RISK("risk", "Risk", "Risk", Icons.Filled.Shield, Icons.Outlined.Shield),
    PORTFOLIO("portfolio", "Portfolio", "Trades", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
    ALERTS("alerts", "Alerts", "Alerts", Icons.Filled.Notifications, Icons.Outlined.Notifications),
    LOGS("logs", "Logs", "Logs", Icons.AutoMirrored.Filled.ListAlt, Icons.AutoMirrored.Outlined.ListAlt),
    SETTINGS("settings", "Settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

private const val ROUTE_SIGNAL_DETAIL = "signal_detail/{signalId}"

@Composable
fun AegisApp(
    viewModel: AegisViewModel,
    signedInEmail: String? = null,
    initialRoute: String? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AegisDestination.DASHBOARD.route
    var showConnectSheet by remember { mutableStateOf(false) }

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(initialRoute) {
        if (!initialRoute.isNullOrBlank()) {
            navigateTo(initialRoute)
        }
    }

    if (showConnectSheet) {
        ConnectAccountSheet(
            currentConfig = state.config,
            connectionStatus = state.account.connectionStatus,
            onDismiss = { showConnectSheet = false },
            onConnectDeriv = { appId, token -> viewModel.connectDeriv(appId, token) },
            onConnectBridge = { url, token -> viewModel.connectBridge(url, token) },
            onDisconnect = { viewModel.disconnectAccount() }
        )
    }

    val ambientBg = Brush.radialGradient(
        colors = listOf(Color(0xFF0C1A2E), AegisBackground),
        radius = 1400f
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ambientBg)
    ) {
        val useRail = maxWidth >= 720.dp

        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                AegisTopHeader(
                    state = state,
                    isOnTradingDashboard = currentRoute == AegisDestination.TRADING_DASHBOARD.route,
                    isOnAlerts = currentRoute == AegisDestination.ALERTS.route,
                    isOnLogs = currentRoute == AegisDestination.LOGS.route,
                    onToggleTradingDashboard = {
                        if (currentRoute == AegisDestination.TRADING_DASHBOARD.route) {
                            navigateTo(AegisDestination.DASHBOARD.route)
                        } else {
                            navigateTo(AegisDestination.TRADING_DASHBOARD.route)
                        }
                    },
                    onOpenAlerts = {
                        if (currentRoute == AegisDestination.ALERTS.route) {
                            navigateTo(AegisDestination.DASHBOARD.route)
                        } else {
                            navigateTo(AegisDestination.ALERTS.route)
                        }
                    },
                    onOpenLogs = {
                        if (currentRoute == AegisDestination.LOGS.route) {
                            navigateTo(AegisDestination.DASHBOARD.route)
                        } else {
                            navigateTo(AegisDestination.LOGS.route)
                        }
                    },
                    onOpenConnect = { showConnectSheet = true }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = AegisSurfaceDark,
                        contentColor = AegisTextPrimary,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        val barDestinations = listOf(
                            AegisDestination.DASHBOARD,
                            AegisDestination.SIGNALS,
                            AegisDestination.MARKETS,
                            AegisDestination.RISK,
                            AegisDestination.PORTFOLIO,
                            AegisDestination.SETTINGS
                        )
                        barDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route ||
                                (dest == AegisDestination.SIGNALS && currentRoute.startsWith("signal_detail"))
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = dest.compactLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = AegisCyan,
                                    selectedTextColor = AegisCyan,
                                    indicatorColor = AegisPanelElevated,
                                    unselectedIconColor = AegisTextMuted,
                                    unselectedTextColor = AegisTextMuted
                                ),
                                modifier = Modifier.testTag("nav_${dest.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = AegisSurfaceDark,
                        contentColor = AegisTextPrimary,
                        modifier = Modifier
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .border(1.dp, AegisBorderSubtle)
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AegisDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route ||
                                (dest == AegisDestination.SIGNALS && currentRoute.startsWith("signal_detail"))
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    if (dest == AegisDestination.ALERTS && state.unreadAlertCount > 0) {
                                        BadgedBox(
                                            badge = {
                                                Badge(
                                                    containerColor = if (state.criticalUnreadAlertCount > 0) AegisCrimson else AegisGold,
                                                    contentColor = AegisBackground
                                                ) {
                                                    Text(
                                                        text = state.unreadAlertCount.coerceAtMost(99).toString(),
                                                        style = MaterialTheme.typography.labelSmall
                                                    )
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = dest.label
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label
                                        )
                                    }
                                },
                                label = {
                                    Text(text = dest.label, style = MaterialTheme.typography.labelSmall)
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = AegisCyan,
                                    selectedTextColor = AegisCyan,
                                    indicatorColor = AegisPanelElevated,
                                    unselectedIconColor = AegisTextMuted,
                                    unselectedTextColor = AegisTextMuted
                                ),
                                modifier = Modifier.testTag("rail_${dest.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = AegisDestination.DASHBOARD.route,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(AegisDestination.DASHBOARD.route) {
                        DashboardScreen(
                            state = state,
                            onOpenConnectSheet = { showConnectSheet = true },
                            onRefresh = { viewModel.refreshAccountData() },
                            onReconnect = { viewModel.reconnect() },
                            onSelectDay = { viewModel.selectPerformanceDay(it) },
                            onTriggerAiBrief = {
                                viewModel.requestGeminiBriefing()
                                navigateTo(AegisDestination.MARKETS.route)
                            },
                            onNavigateToMarkets = { navigateTo(AegisDestination.MARKETS.route) },
                            onNavigateToRisk = { navigateTo(AegisDestination.RISK.route) }
                        )
                    }
                    composable(AegisDestination.SIGNALS.route) {
                        SignalsScreen(
                            state = state,
                            onRefresh = { viewModel.refreshSignalsAndAlerts() },
                            onScanNow = { tf -> viewModel.scanChartNow(tf) },
                            onReconnect = { viewModel.reconnect() },
                            onSelectSignal = { signalId ->
                                viewModel.openSignalDetail(signalId)
                                navController.navigate("signal_detail/${Uri.encode(signalId)}")
                            },
                            onUpdateFilter = { viewModel.updateSignalsFilter(it) },
                            onFormatSignalShareText = { sig -> viewModel.formatSignalShareText(sig) }
                        )
                    }
                    composable(
                        route = ROUTE_SIGNAL_DETAIL,
                        arguments = listOf(navArgument("signalId") { type = NavType.StringType })
                    ) { backEntry ->
                        val encodedId = backEntry.arguments?.getString("signalId").orEmpty()
                        val decodedId = Uri.decode(encodedId)
                        LaunchedEffect(decodedId) {
                            if (decodedId.isNotBlank() && state.selectedSignalDetail?.id != decodedId) {
                                viewModel.openSignalDetail(decodedId)
                            }
                        }
                        SignalDetailScreen(
                            signal = state.selectedSignalDetail,
                            onBack = {
                                viewModel.closeSignalDetail()
                                navController.popBackStack()
                            },
                            onFormatSignalShareText = { sig -> viewModel.formatSignalShareText(sig) }
                        )
                    }
                    composable(AegisDestination.ALERTS.route) {
                        AlertsScreen(
                            state = state,
                            onRefresh = { viewModel.refreshSignalsAndAlerts() },
                            onReconnect = { viewModel.reconnect() },
                            onAcknowledgeAlert = { id -> viewModel.acknowledgeAlert(id) },
                            onAcknowledgeAll = { viewModel.acknowledgeAllAlerts() },
                            onUpdateFilter = { viewModel.updateAlertsFilter(it) }
                        )
                    }
                    composable(AegisDestination.TRADING_DASHBOARD.route) {
                        TradingDashboard(
                            state = state,
                            onBack = { navigateTo(AegisDestination.DASHBOARD.route) },
                            onOpenConnectSheet = { showConnectSheet = true },
                            onRefresh = { viewModel.refreshAccountData() },
                            onClosePosition = { viewModel.closePosition(it) }
                        )
                    }
                    composable(AegisDestination.MARKETS.route) {
                        MarketsScreen(
                            state = state,
                            onSelectTimeframe = { viewModel.selectChartTimeframe(it) },
                            onTriggerGeminiBriefing = { viewModel.requestGeminiBriefing() }
                        )
                    }
                    composable(AegisDestination.RISK.route) {
                        RiskScreen(
                            state = state,
                            onSetExecutionSafety = { paper, armed -> viewModel.setExecutionSafety(paper, armed) },
                            onToggleAgentsPaused = { viewModel.toggleAgentsPaused() },
                            onToggleStopNewEntries = { viewModel.toggleStopNewEntries() },
                            onReconnect = { viewModel.reconnect() },
                            onTriggerKillSwitch = { viewModel.triggerKillSwitch() },
                            onResetKillSwitch = { viewModel.resetKillSwitch() }
                        )
                    }
                    composable(AegisDestination.PORTFOLIO.route) {
                        PortfolioScreen(
                            state = state,
                            onClosePosition = { viewModel.closePosition(it) }
                        )
                    }
                    composable(AegisDestination.LOGS.route) {
                        LogsScreen(
                            state = state,
                            onRunBacktest = { viewModel.runWalkForwardBacktest(it) },
                            onClearJournal = { viewModel.clearJournal() }
                        )
                    }
                    composable(AegisDestination.SETTINGS.route) {
                        SettingsScreen(
                            state = state,
                            onTestBridgeConnection = { bridgeUrl, bridgeToken ->
                                viewModel.testBridgeConnection(bridgeUrl, bridgeToken)
                            },
                            onSaveAndConnectBridge = { login, broker, server, symbol, lotSize, bridgeUrl, bridgeToken ->
                                viewModel.saveAndConnectBridgeSettings(
                                    login = login,
                                    broker = broker,
                                    server = server,
                                    symbol = symbol,
                                    lotSize = lotSize,
                                    bridgeBaseUrl = bridgeUrl,
                                    bridgeAuthToken = bridgeToken
                                )
                            },
                            onDisconnect = { viewModel.disconnectAccount() },
                            onReconnectBridge = { viewModel.reconnect() },
                            onToggleBackgroundMonitoring = { enabled ->
                                viewModel.setBackgroundMonitoringEnabled(enabled)
                            },
                            onSelectTradingInstrument = { instrument ->
                                viewModel.selectTradingInstrument(instrument)
                            },
                            onOpenDerivSheet = { showConnectSheet = true },
                            onStartScanning = { viewModel.startBridgeScanning() },
                            onStopScanning = { viewModel.stopBridgeScanning() },
                            onAuthorizeDemoExecution = { viewModel.authorizeDemoExecution() },
                            onDisableExecution = { viewModel.disableBridgeExecution() },
                            onUpdateAutomation = { scanner, autoShare, webhook ->
                                viewModel.updateAutomationSettings(
                                    chartScannerEnabled = scanner,
                                    autoShareSignalsEnabled = autoShare,
                                    signalWebhookUrl = webhook
                                )
                            },
                            onScanChartNow = { tf -> viewModel.scanChartNow(tf) },
                            onFormatSignalShareText = { sig -> viewModel.formatSignalShareText(sig) },
                            signedInEmail = signedInEmail,
                            onSignOut = if (signedInEmail != null) {
                                { viewModel.signOut() }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AegisTopHeader(
    state: AegisUiState,
    isOnTradingDashboard: Boolean,
    isOnAlerts: Boolean,
    isOnLogs: Boolean,
    onToggleTradingDashboard: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenConnect: () -> Unit
) {
    val acc = state.account
    val isBridgeMode = state.config.connectionType == ConnectionType.AEGIS_BRIDGE
    val bridgeSnap = state.bridgeConnectionSnapshot
    val isConnected = acc.connectionStatus == ConnectionStatus.CONNECTED
    val statusColor = if (isBridgeMode) {
        when (bridgeSnap.state) {
            BridgeConnectionState.CONNECTED -> when {
                !bridgeSnap.mt5Connected -> AegisGold
                acc.isVirtual -> AegisEmerald
                else -> AegisGold
            }
            BridgeConnectionState.CONNECTING,
            BridgeConnectionState.RECONNECTING -> AegisGold
            BridgeConnectionState.AUTHENTICATION_FAILED -> AegisCrimson
            BridgeConnectionState.DISCONNECTED -> AegisTextMuted
        }
    } else {
        when (acc.connectionStatus) {
            ConnectionStatus.CONNECTED -> if (acc.isVirtual) AegisEmerald else AegisGold
            ConnectionStatus.CONNECTING -> AegisGold
            ConnectionStatus.ERROR -> AegisCrimson
            ConnectionStatus.DISCONNECTED -> AegisTextMuted
        }
    }

    val statusPillLabel = if (isBridgeMode) {
        when (bridgeSnap.state) {
            BridgeConnectionState.CONNECTED -> if (bridgeSnap.mt5Connected) "MT5" else "BRIDGE"
            BridgeConnectionState.CONNECTING -> "SYNC"
            BridgeConnectionState.RECONNECTING -> "RETRY"
            BridgeConnectionState.DISCONNECTED -> "OFFLINE"
            BridgeConnectionState.AUTHENTICATION_FAILED -> "AUTH"
        }
    } else {
        when (acc.connectionStatus) {
            ConnectionStatus.CONNECTED -> "LIVE"
            ConnectionStatus.CONNECTING -> "SYNC"
            ConnectionStatus.ERROR -> "ERR"
            ConnectionStatus.DISCONNECTED -> "OFFLINE"
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AegisSurfaceDark.copy(alpha = 0.92f))
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenConnect)
                .padding(vertical = 2.dp)
                .testTag("header_account_badge")
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(AegisPanel)
                    .border(1.dp, AegisBorderGlow, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "A",
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisCyan
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isConnected) {
                        acc.fullName.ifBlank { acc.loginId.ifBlank { "AEGIS Account" } }
                    } else {
                        "AEGIS Terminal"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = AegisTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        isConnected -> "${acc.brokerServer} • ${acc.loginId}"
                        isBridgeMode && bridgeSnap.state == BridgeConnectionState.CONNECTED && !bridgeSnap.mt5Connected ->
                            "Bridge OK • MT5 offline"
                        isBridgeMode && bridgeSnap.state == BridgeConnectionState.RECONNECTING ->
                            "Reconnecting Bridge..."
                        isBridgeMode && bridgeSnap.state == BridgeConnectionState.AUTHENTICATION_FAILED ->
                            "Auth failed • Check token"
                        else -> "Tap to connect Deriv / MT5"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AegisTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = onOpenAlerts,
                modifier = Modifier
                    .size(width = 40.dp, height = 48.dp)
                    .testTag("header_alerts_button")
            ) {
                BadgedBox(
                    badge = {
                        if (state.unreadAlertCount > 0) {
                            Badge(
                                containerColor = if (state.criticalUnreadAlertCount > 0) AegisCrimson else AegisGold,
                                contentColor = AegisBackground
                            ) {
                                Text(
                                    text = state.unreadAlertCount.coerceAtMost(99).toString(),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (isOnAlerts) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                        contentDescription = "Alerts Centre",
                        tint = if (isOnAlerts) AegisCyan else AegisTextSecondary
                    )
                }
            }

            IconButton(
                onClick = onOpenLogs,
                modifier = Modifier
                    .size(width = 40.dp, height = 48.dp)
                    .testTag("header_logs_button")
            ) {
                Icon(
                    imageVector = if (isOnLogs) Icons.AutoMirrored.Filled.ListAlt else Icons.AutoMirrored.Outlined.ListAlt,
                    contentDescription = "Journal & Backtest Logs",
                    tint = if (isOnLogs) AegisCyan else AegisTextSecondary
                )
            }

            StatusPillBadge(
                text = "Trade",
                accentColor = if (isOnTradingDashboard) AegisCyan else AegisTextSecondary,
                showDot = false,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(onClick = onToggleTradingDashboard)
                    .padding(vertical = 10.dp)
                    .testTag("header_trading_dashboard_button")
            )

            StatusPillBadge(
                text = statusPillLabel,
                accentColor = statusColor,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(onClick = onOpenConnect)
                    .padding(vertical = 10.dp)
                    .testTag("header_status_pill")
            )
        }
    }
}
