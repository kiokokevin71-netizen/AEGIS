package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.MarketRegime
import com.example.domain.model.OpenPosition
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.StopStage
import com.example.ui.AegisUiState
import com.example.ui.components.ExecutedTradeStatus
import com.example.ui.components.buildLastTenExecutedTrades
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TradingDashboard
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
                dailyPnl = 45.0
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

        composeTestRule.onNodeWithTag("trading_dashboard_screen")
            .performScrollToNode(hasTestTag("historical_pnl_card"))
        composeTestRule.onNodeWithText("Historical Profit & Loss").assertIsDisplayed()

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
}
