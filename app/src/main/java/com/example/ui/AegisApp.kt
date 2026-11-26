package com.example.ui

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.CandlestickChart
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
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
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.domain.model.ConnectionStatus
import com.example.ui.components.ConnectAccountSheet
import com.example.ui.components.StatusPillBadge
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.MarketsScreen
import com.example.ui.screens.PortfolioScreen
import com.example.ui.screens.RiskScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TradingDashboard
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
    TRADING_DASHBOARD("trading_dashboard", "Trading", "Trading", Icons.Filled.Speed, Icons.Outlined.Speed),
    MARKETS("markets", "Markets", "Markets", Icons.Filled.CandlestickChart, Icons.Outlined.CandlestickChart),
    RISK("risk", "Risk", "Risk", Icons.Filled.Shield, Icons.Outlined.Shield),
    PORTFOLIO("portfolio", "Portfolio", "Trades", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
    LOGS("logs", "Logs", "Logs", Icons.Filled.ListAlt, Icons.Outlined.ListAlt),
    SETTINGS("settings", "Settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

@Composable
fun AegisApp(viewModel: AegisViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AegisDestination.DASHBOARD.route
    var showConnectSheet by remember { mutableStateOf(false) }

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

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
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
                    onToggleTradingDashboard = {
                        if (currentRoute == AegisDestination.TRADING_DASHBOARD.route) {
                            navigateTo(AegisDestination.DASHBOARD.route)
                        } else {
                            navigateTo(AegisDestination.TRADING_DASHBOARD.route)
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
                            AegisDestination.MARKETS,
                            AegisDestination.RISK,
                            AegisDestination.PORTFOLIO,
                            AegisDestination.LOGS,
                            AegisDestination.SETTINGS
                        )
                        barDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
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
                            .border(1.dp, AegisBorderSubtle)
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AegisDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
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
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(
                            onClick = { navigateTo(AegisDestination.SETTINGS.route) },
                            modifier = Modifier.padding(bottom = 16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "MT5 & Automation Settings",
                                tint = AegisTextSecondary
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
                            onSelectDay = { viewModel.selectPerformanceDay(it) },
                            onTriggerAiBrief = {
                                viewModel.requestGeminiBriefing()
                                navigateTo(AegisDestination.MARKETS.route)
                            },
                            onNavigateToMarkets = { navigateTo(AegisDestination.MARKETS.route) },
                            onNavigateToRisk = { navigateTo(AegisDestination.RISK.route) }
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
                            onFormatSignalShareText = { sig -> viewModel.formatSignalShareText(sig) }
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
    onToggleTradingDashboard: () -> Unit,
    onOpenConnect: () -> Unit
) {
    val acc = state.account
    val isConnected = acc.connectionStatus == ConnectionStatus.CONNECTED
    val statusColor = when (acc.connectionStatus) {
        ConnectionStatus.CONNECTED -> if (acc.isVirtual) AegisEmerald else AegisGold
        ConnectionStatus.CONNECTING -> AegisGold
        ConnectionStatus.ERROR -> AegisCrimson
        ConnectionStatus.DISCONNECTED -> AegisTextMuted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AegisSurfaceDark.copy(alpha = 0.92f))
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenConnect)
                .padding(vertical = 2.dp)
                .testTag("header_account_badge")
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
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
            Column {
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
                    text = if (isConnected) {
                        "${acc.brokerServer} • ${acc.loginId}"
                    } else {
                        "Tap to connect Deriv / MT5"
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
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPillBadge(
                text = "Trading",
                accentColor = if (isOnTradingDashboard) AegisCyan else AegisTextSecondary,
                showDot = false,
                modifier = Modifier
                    .clickable(onClick = onToggleTradingDashboard)
                    .padding(vertical = 4.dp)
                    .testTag("header_trading_dashboard_button")
            )
            StatusPillBadge(
                text = when (acc.connectionStatus) {
                    ConnectionStatus.CONNECTED -> "LIVE"
                    ConnectionStatus.CONNECTING -> "SYNC"
                    ConnectionStatus.ERROR -> "ERR"
                    ConnectionStatus.DISCONNECTED -> "OFFLINE"
                },
                accentColor = statusColor,
                modifier = Modifier
                    .clickable(onClick = onOpenConnect)
                    .padding(vertical = 4.dp)
                    .testTag("header_status_pill")
            )
        }
    }
}
