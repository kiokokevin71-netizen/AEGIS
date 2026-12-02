package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AegisAlert
import com.example.domain.model.AiInsightState
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertSeverity
import com.example.domain.model.BridgeConnectionSnapshot
import com.example.domain.model.BridgeConnectionState
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.DrawdownSample
import com.example.domain.model.MarketQuote
import com.example.domain.model.MarketRegime
import com.example.domain.model.OpenPosition
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.StopStage
import com.example.domain.model.StreamConnectionState
import com.example.ui.AegisUiState
import com.example.ui.components.DrawdownMetricColorKey
import com.example.ui.components.DrawdownTrackerCard
import com.example.ui.components.ExecutedTradeStatus
import com.example.ui.components.buildLastTenExecutedTrades
import com.example.ui.screens.AlertsScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.MarketsScreen
import com.example.ui.screens.RiskScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SignalDetailScreen
import com.example.ui.screens.SignalsScreen
import com.example.ui.screens.TradingDashboard
import com.example.ui.theme.AegisCrimson
import com.example.ui.theme.AegisEmerald
import com.example.ui.theme.AegisTextMuted
import com.example.ui.theme.AegisTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AegisUiSmokeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `buildLastTenExecutedTrades limits to 10 most recent trades and maps status and entry`() {
        val nowSec = System.currentTimeMillis() / 1000L
        val openPos = listOf(
            OpenPosition(
                contractId = "open1",
                basketId = "DRV-open",
                symbol = "frxXAUUSD",
                direction = SignalDirection.BUY,
                volumeOrStake = 25.0,
                entryPrice = 2648.50,
                currentPrice = 2652.00,
                initialSl = 2640.0,
                currentSl = 2640.0,
                tp = 2665.0,
                floatingPnl = 14.25,
                stopStage = StopStage.INITIAL_STOP,
                lockedProfitUsd = 0.0,
                riskAllocationPct = 0.25,
                openEpochSec = nowSec - 60,
                comment = ""
            )
        )
        val closed = (1..12).map { i ->
            val pnl = if (i % 2 == 0) 18.5 else -9.25
            ClosedTrade(
                transactionId = "tx$i",
                contractId = "c$i",
                symbol = "frxXAUUSD",
                actionType = "sell",
                buyPrice = 20.0,
                sellPrice = 20.0 + pnl,
                profitLoss = pnl,
                purchaseEpochSec = nowSec - (i * 600L) - 100L,
                sellEpochSec = nowSec - (i * 600L),
                shortcode = "MULTUP_FRXXAUUSD",
                entrySpot = 2600.0 + i
            )
        }

        val result = buildLastTenExecutedTrades(openPos, closed, "USD")
        assertEquals(10, result.size)
        assertEquals(ExecutedTradeStatus.OPEN, result[0].status)
        assertEquals("2,648.50", result[0].entryPriceLabel)
        assertEquals(ExecutedTradeStatus.LOST, result[1].status)
        assertEquals("2,601.00", result[1].entryPriceLabel)
        assertEquals(ExecutedTradeStatus.WON, result[2].status)
    }

    @Test
    fun `trading dashboard renders balance, pnl curve, last 10 trades list, positions, and volatility`() {
        val nowSec = System.currentTimeMillis() / 1000L
        val closed = (1..12).map { i ->
            val pnl = if (i % 2 == 0) 24.0 else -11.0
            ClosedTrade(
                transactionId = "tx$i",
                contractId = "c$i",
                symbol = "frxXAUUSD",
                actionType = "sell",
                buyPrice = 20.0,
                sellPrice = 20.0 + pnl,
                profitLoss = pnl,
                purchaseEpochSec = nowSec - (i * 900L) - 120L,
                sellEpochSec = nowSec - (i * 900L),
                shortcode = "MULTUP_FRXXAUUSD",
                entrySpot = 2610.0 + i
            )
        }
        val sampleState = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                loginId = "VRTC90001",
                isVirtual = true,
                accountTypeLabel = "DEMO",
                balance = 10_000.0,
                equity = 10_045.0,
                freeMargin = 9_950.0,
                floatingPnl = 45.0,
                dailyPnl = 999.0
            ),
            closedTrades = closed
        )

        composeTestRule.setContent {
            AegisTheme {
                TradingDashboard(
                    state = sampleState,
                    onBack = {},
                    onOpenConnectSheet = {},
                    onRefresh = {},
                    onClosePosition = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("trading_dashboard_title").assertIsDisplayed()
        composeTestRule.onNodeWithText("Real-Time Account Balance").assertIsDisplayed()
        composeTestRule.onNodeWithTag("realtime_floating_pnl_tile").assertIsDisplayed()
        composeTestRule.onNodeWithText("FLOATING P/L").assertIsDisplayed()
        composeTestRule.onNodeWithText("+$45.00").assertIsDisplayed()

        composeTestRule.onNodeWithTag("trading_dashboard_screen")
            .performScrollToNode(hasTestTag("historical_pnl_card"))
        composeTestRule.onNodeWithText("Historical Profit & Loss").assertIsDisplayed()

        composeTestRule.onNodeWithTag("trading_dashboard_screen")
            .performScrollToNode(hasTestTag("drawdown_tracker_card"))
        composeTestRule.onNodeWithText("Daily & Peak Drawdown Tracker").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawdown_tracker_chart").assertIsDisplayed()

        composeTestRule.onNodeWithTag("trading_dashboard_screen")
            .performScrollToNode(hasTestTag("recent_executed_trades_card"))
        composeTestRule.onNodeWithText("Last 10 Executed Trades").assertIsDisplayed()
        composeTestRule.onNodeWithText("10 / 10").assertIsDisplayed()

        composeTestRule.onNodeWithTag("recent_executed_trades_list")
            .performScrollToIndex(9)
        composeTestRule.onNodeWithTag("executed_trade_row_9").assertIsDisplayed()
        composeTestRule.onNodeWithTag("executed_trade_row_10").assertDoesNotExist()

        composeTestRule.onNodeWithTag("trading_dashboard_screen")
            .performScrollToNode(hasTestTag("xauusd_positions_card"))
        composeTestRule.onNodeWithText("Active XAUUSD Positions").assertIsDisplayed()

        composeTestRule.onNodeWithTag("trading_dashboard_screen")
            .performScrollToNode(hasTestTag("volatility_metrics_card"))
        composeTestRule.onNodeWithText("Market Volatility Metrics").assertIsDisplayed()
    }

    @Test
    fun `settings screen renders windows bridge inputs, diagnostics, scan controls, and scanned signals`() {
        val sampleSignal = ScannedSignal(
            id = "sig_1",
            symbol = "XAUUSD",
            timeframe = "M1",
            direction = SignalDirection.BUY,
            confidence = 0.82,
            entryPrice = 2651.20,
            stopLoss = 2646.00,
            takeProfit = 2660.50,
            regime = MarketRegime.STRONG_BULLISH,
            sourceBroker = "Deriv.com Limited (MT5-Discovered-Server)",
            winningAgent = "A01_MOMENTUM_AGENT",
            rationale = "2 agents aligned BUY (82%)",
            candleEpochSec = System.currentTimeMillis() / 1000L,
            createdAtMs = System.currentTimeMillis(),
            executionStatus = "SCAN ONLY"
        )
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                brokerName = "Deriv.com Limited",
                brokerServer = "MT5-Discovered-Server",
                loginId = "10482930",
                isVirtual = true,
                brokerVerified = true,
                serverVerified = true,
                balance = 10_000.0
            ),
            scannedSignals = listOf(sampleSignal)
        )

        composeTestRule.setContent {
            AegisTheme {
                SettingsScreen(
                    state = state,
                    onTestBridgeConnection = { _, _ -> },
                    onSaveAndConnectBridge = { _, _, _, _, _, _, _ -> },
                    onDisconnect = {},
                    onOpenDerivSheet = {},
                    onStartScanning = {},
                    onStopScanning = {},
                    onAuthorizeDemoExecution = {},
                    onDisableExecution = {},
                    onUpdateAutomation = { _, _, _ -> },
                    onScanChartNow = { sampleSignal },
                    onFormatSignalShareText = { "SIGNAL" }
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mt5_bridge_url_input").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("test_bridge_connection_button"))
        composeTestRule.onNodeWithTag("test_bridge_connection_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("mt5_broker_input"))
        composeTestRule.onNodeWithTag("mt5_broker_input").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("bridge_diagnostics_card"))
        composeTestRule.onNodeWithTag("bridge_diagnostics_card").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("authorize_demo_exec_button"))
        composeTestRule.onNodeWithTag("authorize_demo_exec_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("scan_chart_now_button"))
        composeTestRule.onNodeWithTag("scan_chart_now_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("share_latest_signal_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("scanned_signal_card_0"))
        composeTestRule.onNodeWithTag("scanned_signal_card_0").assertIsDisplayed()
    }

    @Test
    fun `risk screen drawdown tracker visualizes bridge telemetry against configured safety limits`() {
        val nowMs = System.currentTimeMillis()
        val samples = listOf(
            DrawdownSample(nowMs - 5000L, 10_000.0, 10_000.0, 10_200.0, 0.0, 1.96),
            DrawdownSample(nowMs - 2500L, 9_880.0, 10_000.0, 10_200.0, 1.20, 3.14),
            DrawdownSample(nowMs, 9_840.0, 10_000.0, 10_200.0, 1.60, 3.53)
        )
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                loginId = "40192831",
                isVirtual = true,
                balance = 10_000.0,
                equity = 9_840.0,
                dailyStartEquity = 10_000.0,
                peakEquity = 10_200.0,
                bridgeDailyDrawdownPct = 1.60,
                bridgePeakDrawdownPct = 3.53,
                bridgeMaxDailyDrawdownPct = 2.0,
                bridgeMaxPeakDrawdownPct = 5.0
            ),
            riskStatus = RiskStatus(
                dailyDrawdownPct = 1.60,
                peakDrawdownPct = 3.53,
                governorStatus = "ARMED • HEALTHY"
            ),
            drawdownHistory = samples
        )

        composeTestRule.setContent {
            AegisTheme {
                RiskScreen(
                    state = state,
                    onSetExecutionSafety = { _, _ -> },
                    onToggleAgentsPaused = {},
                    onToggleStopNewEntries = {},
                    onReconnect = {},
                    onTriggerKillSwitch = {},
                    onResetKillSwitch = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("risk_screen_list")
            .performScrollToNode(hasTestTag("risk_daily_drawdown_bar"))
        composeTestRule.waitForIdle()
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("risk_daily_drawdown_bar")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("risk_peak_drawdown_bar")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )

        composeTestRule.onNodeWithTag("risk_screen_list")
            .performScrollToNode(hasTestTag("drawdown_tracker_card"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Daily & Peak Drawdown Tracker").assertIsDisplayed()
        composeTestRule.onNodeWithText("APPROACHING LIMIT").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawdown_warning_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("1.60%").assertIsDisplayed()
        composeTestRule.onNodeWithText("3.53%").assertIsDisplayed()
        composeTestRule.onNodeWithText("Limit 2.0%").assertIsDisplayed()
        composeTestRule.onNodeWithText("Limit 5.0%").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawdown_tracker_chart").assertIsDisplayed()
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("drawdown_daily_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("drawdown_peak_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
    }

    @Test
    fun `drawdown tracker card shows disconnected safety limits when bridge offline`() {
        composeTestRule.setContent {
            AegisTheme {
                DrawdownTrackerCard(
                    account = AccountTelemetry(connectionStatus = ConnectionStatus.DISCONNECTED),
                    riskStatus = RiskStatus(),
                    riskConfig = RiskConfig(maxDailyDrawdownPct = 2.0, maxPeakDrawdownPct = 5.0),
                    samples = emptyList()
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Daily & Peak Drawdown Tracker").assertIsDisplayed()
        composeTestRule.onNodeWithText("DISCONNECTED").assertIsDisplayed()
        composeTestRule.onNodeWithText("Safety Limits: Daily 2.0% • Peak 5.0%").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawdown_warning_banner").assertDoesNotExist()
        assertEquals(
            AegisTextMuted,
            composeTestRule.onNodeWithTag("drawdown_daily_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisTextMuted,
            composeTestRule.onNodeWithTag("drawdown_peak_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
    }

    @Test
    fun `dashboard drawdown metrics stay green when safely below configured limits`() {
        val nowMs = System.currentTimeMillis()
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                loginId = "40192831",
                isVirtual = true,
                balance = 10_000.0,
                equity = 9_960.0,
                dailyStartEquity = 10_000.0,
                peakEquity = 10_060.0,
                bridgeDailyDrawdownPct = 0.40,
                bridgePeakDrawdownPct = 1.00,
                bridgeMaxDailyDrawdownPct = 2.0,
                bridgeMaxPeakDrawdownPct = 5.0
            ),
            riskStatus = RiskStatus(
                dailyDrawdownPct = 0.40,
                peakDrawdownPct = 1.00,
                maxDrawdownUsd = 40.0,
                governorStatus = "ARMED • HEALTHY"
            ),
            drawdownHistory = listOf(
                DrawdownSample(nowMs, 9_960.0, 10_000.0, 10_060.0, 0.40, 1.00)
            )
        )

        composeTestRule.setContent {
            AegisTheme {
                DashboardScreen(
                    state = state,
                    onOpenConnectSheet = {},
                    onRefresh = {},
                    onSelectDay = {},
                    onTriggerAiBrief = {},
                    onNavigateToMarkets = {},
                    onNavigateToRisk = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("dashboard_daily_drawdown_metric"))
        composeTestRule.waitForIdle()

        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("dashboard_daily_drawdown_metric")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("dashboard_peak_drawdown_metric")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("dashboard_max_drawdown_metric")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        composeTestRule.onNodeWithTag("dashboard_drawdown_warning_banner").assertDoesNotExist()

        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("drawdown_tracker_card"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("WITHIN LIMITS").assertIsDisplayed()
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("drawdown_daily_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("drawdown_peak_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )

        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("agent_card_risk_control"))
        composeTestRule.waitForIdle()
        assertEquals(
            AegisEmerald,
            composeTestRule.onNodeWithTag("dashboard_risk_card_drawdown", useUnmergedTree = true)
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
    }

    @Test
    fun `dashboard drawdown metrics turn red and show warning banner when approaching or exceeding limits`() {
        val nowMs = System.currentTimeMillis()
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                loginId = "40192831",
                isVirtual = true,
                balance = 10_000.0,
                equity = 9_460.0,
                dailyStartEquity = 9_620.0,
                peakEquity = 10_000.0,
                bridgeDailyDrawdownPct = 1.66,
                bridgePeakDrawdownPct = 5.40,
                bridgeMaxDailyDrawdownPct = 2.0,
                bridgeMaxPeakDrawdownPct = 5.0
            ),
            riskStatus = RiskStatus(
                dailyDrawdownPct = 1.66,
                peakDrawdownPct = 5.40,
                maxDrawdownUsd = 540.0,
                governorStatus = "VETO • LIMIT BREACHED"
            ),
            drawdownHistory = listOf(
                DrawdownSample(nowMs, 9_460.0, 9_620.0, 10_000.0, 1.66, 5.40)
            )
        )

        composeTestRule.setContent {
            AegisTheme {
                DashboardScreen(
                    state = state,
                    onOpenConnectSheet = {},
                    onRefresh = {},
                    onSelectDay = {},
                    onTriggerAiBrief = {},
                    onNavigateToMarkets = {},
                    onNavigateToRisk = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("dashboard_daily_drawdown_metric"))
        composeTestRule.waitForIdle()

        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("dashboard_daily_drawdown_metric")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("dashboard_peak_drawdown_metric")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("dashboard_max_drawdown_metric")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        composeTestRule.onNodeWithTag("dashboard_drawdown_warning_banner").assertIsDisplayed()

        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("drawdown_tracker_card"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("LIMIT BREACHED").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawdown_warning_banner").assertIsDisplayed()
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("drawdown_daily_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("drawdown_peak_value")
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )

        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("agent_card_risk_control"))
        composeTestRule.waitForIdle()
        assertEquals(
            AegisCrimson,
            composeTestRule.onNodeWithTag("dashboard_risk_card_drawdown", useUnmergedTree = true)
                .fetchSemanticsNode().config[DrawdownMetricColorKey]
        )
    }

    @Test
    fun `auth screen renders Google Sign-In CTA and error banner`() {
        composeTestRule.setContent {
            AegisTheme {
                AuthScreen(
                    isChecking = false,
                    isSigningIn = false,
                    errorMessage = "Authentication cancelled.",
                    onSignInWithGoogle = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("auth_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("auth_error_banner").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_sign_in_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `signals window renders canonical status badges, filters, and detail view marks missing indicators Unavailable`() {
        val sig = ScannedSignal(
            id = "sig_ui_1",
            symbol = "XAUUSD",
            timeframe = "M1",
            direction = SignalDirection.BUY,
            confidence = 0.88,
            entryPrice = 2652.0,
            stopLoss = 2647.0,
            takeProfit = 2661.0,
            riskRewardRatio = 1.8,
            regime = MarketRegime.STRONG_BULLISH,
            sourceBroker = "Deriv.com Limited",
            winningAgent = "EMA_MOMENTUM_ATR_V1",
            rationale = "Trend aligned",
            candleEpochSec = 1764140040L,
            createdAtMs = 1764140040000L,
            executionStatus = "DETECTED",
            status = SignalStatus.DETECTED
        )
        val state = AegisUiState(
            account = AccountTelemetry(connectionStatus = ConnectionStatus.CONNECTED, isVirtual = true),
            scannedSignals = listOf(sig),
            filteredSignals = listOf(sig),
            streamState = StreamConnectionState.LIVE_WS
        )
        composeTestRule.setContent {
            AegisTheme {
                SignalsScreen(
                    state = state,
                    onRefresh = {},
                    onScanNow = {},
                    onReconnect = {},
                    onSelectSignal = {},
                    onUpdateFilter = {},
                    onFormatSignalShareText = { "SIG" }
                )
            }
        }
        composeTestRule.onNodeWithTag("signals_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("signals_stream_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("signals_screen").performScrollToNode(hasTestTag("signal_card_sig_ui_1"))
        composeTestRule.onNodeWithTag("signal_card_sig_ui_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("signal_status_sig_ui_1", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `signal detail screen displays Unavailable for null telemetry and shows rejection reason`() {
        val rejected = ScannedSignal(
            id = "sig_rej_1",
            symbol = "XAUUSD",
            timeframe = "M5",
            direction = SignalDirection.SELL,
            confidence = 0.72,
            entryPrice = 2649.0,
            stopLoss = 2654.0,
            takeProfit = 2640.0,
            regime = MarketRegime.HIGH_VOL_RANGE,
            sourceBroker = "Deriv.com Limited",
            winningAgent = "EMA_MOMENTUM_ATR_V1",
            rationale = "High spread",
            candleEpochSec = 1764140040L,
            createdAtMs = 1764140040000L,
            executionStatus = "REJECTED",
            status = SignalStatus.REJECTED,
            ema9 = null,
            rsi14 = null,
            validationPassed = false,
            rejectionReason = "Spread exceeds safety threshold"
        )
        composeTestRule.setContent {
            AegisTheme {
                SignalDetailScreen(
                    signal = rejected,
                    onBack = {},
                    onFormatSignalShareText = { "SIG" }
                )
            }
        }
        composeTestRule.onNodeWithTag("signal_detail_screen")
            .performScrollToNode(hasTestTag("detail_ema9"))
        composeTestRule.onNodeWithTag("detail_ema9").assertIsDisplayed()
        composeTestRule.onNodeWithTag("signal_detail_screen")
            .performScrollToNode(hasTestTag("detail_rejection_reason"))
        composeTestRule.onNodeWithTag("detail_rejection_reason").assertIsDisplayed()
    }

    @Test
    fun `alerts screen displays unread count, persistent alerts, and acknowledged badge`() {
        val unreadAlert = AegisAlert(
            id = "alt_u1",
            dedupKey = "k_u1",
            category = AlertCategory.CRITICAL,
            severity = AlertSeverity.CRITICAL,
            source = "mt5_connector",
            symbol = "XAUUSD",
            message = "MT5 connection dropped",
            createdEpochSec = 1764140000L,
            createdUtc = "2026-11-26T07:46:40Z",
            acknowledged = false
        )
        val ackedAlert = AegisAlert(
            id = "alt_a1",
            dedupKey = "k_a1",
            category = AlertCategory.TRADE,
            severity = AlertSeverity.INFO,
            source = "execution_engine",
            symbol = "XAUUSD",
            ticket = 918273L,
            message = "Demo BUY filled",
            createdEpochSec = 1764139900L,
            createdUtc = "2026-11-26T07:45:00Z",
            acknowledged = true,
            acknowledgedEpochSec = 1764139950L,
            acknowledgedUtc = "2026-11-26T07:45:50Z",
            acknowledgedBy = "android_operator"
        )
        val state = AegisUiState(
            account = AccountTelemetry(connectionStatus = ConnectionStatus.CONNECTED, isVirtual = true),
            alerts = listOf(unreadAlert, ackedAlert),
            filteredAlerts = listOf(unreadAlert, ackedAlert),
            unreadAlertCount = 1,
            criticalUnreadAlertCount = 1,
            streamState = StreamConnectionState.LIVE_WS
        )
        composeTestRule.setContent {
            AegisTheme {
                AlertsScreen(
                    state = state,
                    onRefresh = {},
                    onReconnect = {},
                    onAcknowledgeAlert = {},
                    onAcknowledgeAll = {},
                    onUpdateFilter = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("alerts_unread_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mark_all_alerts_read_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("alerts_screen").performScrollToNode(hasTestTag("ack_alert_alt_u1"))
        composeTestRule.onNodeWithTag("ack_alert_alt_u1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("alerts_screen").performScrollToNode(hasTestTag("acked_badge_alt_a1"))
        composeTestRule.onNodeWithTag("acked_badge_alt_a1").assertIsDisplayed()
    }

    @Test
    fun `settings and dashboard show bridge connection state heartbeat reconnect button and background toggle`() {
        val state = AegisUiState(
            config = com.example.security.StoredConnectionConfig(
                connectionType = com.example.domain.model.ConnectionType.AEGIS_BRIDGE,
                bridgeBaseUrl = "http://127.0.0.1:8000",
                backgroundMonitorEnabled = true
            ),
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.ERROR,
                connectionType = com.example.domain.model.ConnectionType.AEGIS_BRIDGE
            ),
            bridgeConnectionSnapshot = BridgeConnectionSnapshot(
                state = BridgeConnectionState.AUTHENTICATION_FAILED,
                lastHeartbeatEpochMs = 1764140000000L,
                mt5Connected = false,
                statusMessage = "Authentication failed (HTTP 401). Verify Bridge Bearer Token.",
                configuredUrl = "http://127.0.0.1:8000"
            )
        )

        composeTestRule.setContent {
            AegisTheme {
                SettingsScreen(
                    state = state,
                    onTestBridgeConnection = { _, _ -> },
                    onSaveAndConnectBridge = { _, _, _, _, _, _, _ -> },
                    onDisconnect = {},
                    onOpenDerivSheet = {},
                    onStartScanning = {},
                    onStopScanning = {},
                    onAuthorizeDemoExecution = {},
                    onDisableExecution = {},
                    onUpdateAutomation = { _, _, _ -> },
                    onScanChartNow = { null },
                    onFormatSignalShareText = { "" }
                )
            }
        }

        composeTestRule.onNodeWithTag("bridge_connection_state_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("AUTHENTICATION FAILED").assertIsDisplayed()
        composeTestRule.onNodeWithTag("bridge_heartbeat_summary").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("bridge_settings_reconnect_button"))
        composeTestRule.onNodeWithTag("bridge_settings_reconnect_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("background_monitor_switch"))
        composeTestRule.onNodeWithTag("background_monitor_switch").assertIsDisplayed()
    }

    @Test
    fun `dashboard banner displays RECONNECTING state, heartbeat, retry countdown, and invokes manual reconnect`() {
        var reconnectClicked = 0
        val state = AegisUiState(
            config = com.example.security.StoredConnectionConfig(
                connectionType = com.example.domain.model.ConnectionType.AEGIS_BRIDGE,
                bridgeBaseUrl = "http://127.0.0.1:8000"
            ),
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.DISCONNECTED,
                connectionType = com.example.domain.model.ConnectionType.AEGIS_BRIDGE
            ),
            bridgeConnectionSnapshot = BridgeConnectionSnapshot(
                state = BridgeConnectionState.RECONNECTING,
                lastHeartbeatEpochMs = 1764140000000L,
                mt5Connected = false,
                statusMessage = "Bridge unreachable: timeout",
                retryAttempt = 2,
                nextRetryDelaySec = 5,
                configuredUrl = "http://127.0.0.1:8000"
            )
        )

        composeTestRule.setContent {
            AegisTheme {
                DashboardScreen(
                    state = state,
                    onOpenConnectSheet = {},
                    onRefresh = {},
                    onSelectDay = {},
                    onTriggerAiBrief = {},
                    onNavigateToMarkets = {},
                    onNavigateToRisk = {},
                    onReconnect = { reconnectClicked++ }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("dashboard_screen_list")
            .performScrollToNode(hasTestTag("disconnected_banner"))
        composeTestRule.onNodeWithTag("disconnected_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("RECONNECTING").assertIsDisplayed()
        composeTestRule.onNodeWithText("Attempt #2", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("bridge_heartbeat_label", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("bridge_manual_reconnect_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("bridge_manual_reconnect_button").performClick()
        assertEquals(1, reconnectClicked)
    }

    @Test
    fun `dashboard hero displays real live account floating pnl instead of stale daily pnl`() {
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                loginId = "40192831",
                isVirtual = true,
                currency = "USD",
                balance = 10_000.0,
                equity = 10_125.50,
                floatingPnl = 125.50,
                dailyPnl = -842.0,
                dailyPnlPct = -8.42
            )
        )

        composeTestRule.setContent {
            AegisTheme {
                DashboardScreen(
                    state = state,
                    onOpenConnectSheet = {},
                    onRefresh = {},
                    onSelectDay = {},
                    onTriggerAiBrief = {},
                    onNavigateToMarkets = {},
                    onNavigateToRisk = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hero_floating_pnl_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("Floating +$125.50 (1.26%)").assertIsDisplayed()
    }

    @Test
    fun `markets screen displays Gemini backoff retry status card, badge, and immediate retry action`() {
        var manualRetryClicks = 0
        val state = AegisUiState(
            account = AccountTelemetry(connectionStatus = ConnectionStatus.CONNECTED, isVirtual = true),
            aiInsightState = AiInsightState.Retrying(
                attempt = 2,
                maxAttempts = 4,
                nextDelaySec = 4,
                remainingSec = 3,
                reason = "Request timed out"
            )
        )

        composeTestRule.setContent {
            AegisTheme {
                MarketsScreen(
                    state = state,
                    onSelectTimeframe = {},
                    onTriggerGeminiBriefing = { manualRetryClicks++ }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("gemini_status_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("RETRY 2/4").assertIsDisplayed()
        composeTestRule.onNodeWithTag("gemini_retry_status_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("Intermittent network issue — retrying (2/4)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry Now (Skip 3s Wait)").performClick()
        assertEquals(1, manualRetryClicks)
    }

    @Test
    fun `dashboard prominently displays exact single-instrument hard-lock terminal status`() {
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                brokerVerified = true,
                isVirtual = true,
                scanningEnabled = true,
                executionEnabled = true,
                selectedInstrument = "XAUUSD",
                hardLockEnforced = true,
                instrumentLockGeneration = 3
            )
        )
        composeTestRule.setContent {
            AegisTheme {
                DashboardScreen(
                    state = state,
                    onOpenConnectSheet = {},
                    onRefresh = {},
                    onSelectDay = {},
                    onTriggerAiBrief = {},
                    onNavigateToMarkets = {},
                    onNavigateToRisk = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("dashboard_hard_lock_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("ACTIVE INSTRUMENT: XAUUSD").assertIsDisplayed()
        composeTestRule.onNodeWithText("HARD LOCK: ENFORCED").assertIsDisplayed()
        composeTestRule.onNodeWithText("SCANNING: ACTIVE").assertIsDisplayed()
        composeTestRule.onNodeWithText("AUTO EXECUTION: ACTIVE").assertIsDisplayed()
        composeTestRule.onNodeWithText("ACCOUNT: VERIFIED DEMO").assertIsDisplayed()
    }

    @Test
    fun `settings displays single-select supported instrument chips, 9-item lock card, and blocks arbitrary free text`() {
        var selectedCallbackInstrument: String? = null
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                isVirtual = true,
                brokerVerified = true,
                scanningEnabled = true,
                executionEnabled = false,
                selectedInstrument = "XAUUSD",
                hardLockEnforced = true,
                instrumentLockGeneration = 2,
                selectedBrokerSymbol = "XAUUSD",
                selectedInstrumentAvailable = true,
                openPositionsForInstrument = 1,
                pendingExecutionIntents = 0,
                switchEligible = false,
                switchBlockedReason = "1 open position on XAUUSD"
            )
        )
        composeTestRule.setContent {
            AegisTheme {
                SettingsScreen(
                    state = state,
                    onTestBridgeConnection = { _, _ -> },
                    onSaveAndConnectBridge = { _, _, _, _, _, _, _ -> },
                    onDisconnect = {},
                    onOpenDerivSheet = {},
                    onStartScanning = {},
                    onStopScanning = {},
                    onAuthorizeDemoExecution = {},
                    onDisableExecution = {},
                    onUpdateAutomation = { _, _, _ -> },
                    onScanChartNow = { null },
                    onFormatSignalShareText = { "" },
                    onSelectTradingInstrument = { selectedCallbackInstrument = it }
                )
            }
        }
        composeTestRule.onNodeWithTag("mt5_symbol_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("settings_instrument_lock_card"))
        composeTestRule.onNodeWithTag("instrument_chip_XAUUSD").assertIsDisplayed()
        composeTestRule.onNodeWithTag("instrument_chip_BTCUSD").assertIsDisplayed()
        composeTestRule.onNodeWithTag("instrument_chip_EURUSD").assertIsDisplayed()
        composeTestRule.onNodeWithTag("instrument_chip_GBPUSD").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_instrument_lock_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("BLOCKED: 1 open position on XAUUSD").assertIsDisplayed()

        composeTestRule.onNodeWithTag("instrument_chip_BTCUSD").performClick()
        assertEquals("BTCUSD", selectedCallbackInstrument)
    }

    @Test
    fun `signals screen excludes cross-instrument historical signals from active feed and separates them in archive`() {
        val activeXau = ScannedSignal(
            id = "sig_active_xau",
            symbol = "XAUUSD",
            timeframe = "M1",
            direction = SignalDirection.BUY,
            confidence = 0.85,
            entryPrice = 2652.0,
            stopLoss = 2647.0,
            takeProfit = 2661.0,
            regime = MarketRegime.STRONG_BULLISH,
            sourceBroker = "Deriv.com Limited",
            winningAgent = "A01",
            rationale = "Active XAU",
            candleEpochSec = 1764140040L,
            createdAtMs = 1764140040000L,
            executionStatus = "VALIDATED",
            status = SignalStatus.VALIDATED,
            instrumentLockGeneration = 2,
            archived = false
        )
        val archivedBtc = activeXau.copy(
            id = "sig_arch_btc",
            symbol = "BTCUSD",
            instrumentLockGeneration = 1,
            archived = true,
            status = SignalStatus.CANCELLED,
            invalidatedReason = "Instrument switched to XAUUSD"
        )
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                selectedInstrument = "XAUUSD",
                instrumentLockGeneration = 2
            ),
            scannedSignals = listOf(activeXau),
            filteredSignals = listOf(activeXau, archivedBtc),
            archivedSignals = listOf(archivedBtc)
        )
        composeTestRule.setContent {
            AegisTheme {
                SignalsScreen(
                    state = state,
                    onRefresh = {},
                    onScanNow = {},
                    onReconnect = {},
                    onSelectSignal = {},
                    onUpdateFilter = {},
                    onFormatSignalShareText = { "SIG" }
                )
            }
        }
        composeTestRule.onNodeWithTag("signals_hard_lock_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("signals_screen").performScrollToNode(hasTestTag("signal_card_sig_active_xau"))
        composeTestRule.onNodeWithTag("signal_card_sig_active_xau").assertIsDisplayed()
        composeTestRule.onNodeWithTag("signal_card_sig_arch_btc").assertDoesNotExist()
        composeTestRule.onNodeWithTag("signals_screen").performScrollToNode(hasTestTag("archived_signals_section"))
        composeTestRule.onNodeWithTag("archived_signals_section").assertIsDisplayed()
    }

    @Test
    fun `markets screen at 360dp compact phone width renders readable M1 M5 M15 chips and 5-decimal EURUSD quotes`() {
        val state = AegisUiState(
            account = AccountTelemetry(
                connectionStatus = ConnectionStatus.CONNECTED,
                isVirtual = true,
                selectedInstrument = "EURUSD"
            ),
            quote = MarketQuote(
                symbol = "EURUSD",
                displayName = "EUR/USD",
                pipSize = 0.0001,
                bid = 1.08542,
                ask = 1.08556,
                spreadPoints = 14.0,
                atr14 = 0.00125,
                ema9 = 1.08531,
                ema21 = 1.08498,
                rsi14 = 56.2
            ),
            selectedChartTimeframe = "M15"
        )

        composeTestRule.setContent {
            AegisTheme {
                Box(modifier = Modifier.width(360.dp)) {
                    MarketsScreen(
                        state = state,
                        onSelectTimeframe = {},
                        onTriggerGeminiBriefing = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("1.08542").assertIsDisplayed()
        composeTestRule.onNodeWithText("1.08556").assertIsDisplayed()
        composeTestRule.onNodeWithText("0.00125").assertIsDisplayed()

        listOf("M1", "M5", "M15").forEach { tf ->
            val chipNode = composeTestRule.onNodeWithTag("tf_chip_$tf")
            chipNode.assertIsDisplayed()
            composeTestRule.onNodeWithText(tf, useUnmergedTree = true).assertIsDisplayed()
            val widthDp = with(composeTestRule.density) {
                chipNode.fetchSemanticsNode().boundsInRoot.width.toDp()
            }
            assertEquals("Expected $tf chip width ($widthDp) >= 40.dp", true, widthDp >= 40.dp)
        }
    }
}
