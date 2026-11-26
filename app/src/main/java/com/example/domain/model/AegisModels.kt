package com.example.domain.model

enum class ConnectionType {
    DERIV_WEBSOCKET,
    AEGIS_BRIDGE
}

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

enum class ExecutionMode(val label: String) {
    PAPER_MODE("PAPER MODE"),
    DERIV_DEMO_EXECUTION("DERIV DEMO ARMED"),
    MT5_AUTO_EXECUTION("MT5 AUTO-EXEC"),
    LIVE_DISABLED("LIVE HARD DISABLED")
}

enum class BridgeOperatingState(val label: String) {
    DISCONNECTED("DISCONNECTED"),
    CONNECTING("CONNECTING"),
    CONNECTED("CONNECTED"),
    SCANNING("SCANNING"),
    EXECUTION_DISABLED("EXECUTION DISABLED"),
    DEMO_EXECUTION_ENABLED("DEMO EXECUTION ENABLED"),
    EXECUTION_ERROR("EXECUTION ERROR")
}

enum class SignalDirection(val label: String) {
    BUY("BUY"),
    SELL("SELL"),
    HOLD("HOLD"),
    NO_TRADE("NO TRADE"),
    EXIT("EXIT"),
    REDUCE_EXPOSURE("REDUCE")
}

enum class MarketRegime(val label: String) {
    STRONG_BULLISH("Strong Bullish"),
    STRONG_BEARISH("Strong Bearish"),
    WEAK_TREND("Weak Trend"),
    RANGE("Range"),
    HIGH_VOL_RANGE("High-Vol Range"),
    VOL_EXPANSION("Vol Expansion"),
    VOL_CONTRACTION("Vol Contraction"),
    ABNORMAL_VOLATILITY("Abnormal Vol"),
    UNTRADABLE("Untradable"),
    NO_DATA("No Data")
}

enum class AgentId(val code: String, val displayName: String) {
    A01_MOMENTUM("A01", "Momentum Agent"),
    A02_LIQUIDITY("A02", "Liquidity Agent"),
    A03_BREAKOUT("A03", "Breakout Agent"),
    A04_REVERSAL("A04", "Reversal Agent"),
    A05_QUANTITATIVE("A05", "Quant Agent"),
    A06_REGIME("A06", "Regime Agent")
}

enum class StopStage(val label: String) {
    INITIAL_STOP("Initial Stop"),
    BREAK_EVEN_ACTIVE("Break-Even"),
    PROFIT_LOCKING("Profit-Locking"),
    TRAILING_ACTIVE("Trailing Active"),
    CLOSED("Closed")
}

enum class JournalSeverity {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

enum class JournalCategory {
    CONNECTION,
    SIGNAL,
    ARBITRATION,
    RISK_VETO,
    EXECUTION,
    ADAPTIVE_STOP,
    SYSTEM
}

data class OhlcCandle(
    val epochSec: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double
)

data class AccountTelemetry(
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val connectionType: ConnectionType = ConnectionType.DERIV_WEBSOCKET,
    val brokerName: String = "Deriv.com Limited",
    val brokerServer: String = "DISCONNECTED",
    val loginId: String = "",
    val accountTypeLabel: String = "DISCONNECTED",
    val isVirtual: Boolean = false,
    val currency: String = "USD",
    val balance: Double? = null,
    val equity: Double? = null,
    val margin: Double? = null,
    val freeMargin: Double? = null,
    val marginLevel: Double? = null,
    val leverage: Int? = null,
    val tradeAllowed: Boolean = false,
    val brokerVerified: Boolean = false,
    val serverVerified: Boolean = false,
    val operatingMode: String = "DEMO_ONLY",
    val bridgeState: BridgeOperatingState = BridgeOperatingState.DISCONNECTED,
    val scanningEnabled: Boolean = false,
    val executionEnabled: Boolean = false,
    val floatingPnl: Double = 0.0,
    val dailyPnl: Double? = null,
    val dailyPnlPct: Double? = null,
    val fullName: String = "",
    val email: String = "",
    val statusMessage: String = "Not connected. Add your Deriv API token or AEGIS Windows Bridge URL.",
    val lastSyncedEpochMs: Long? = null
)

data class PendingOrder(
    val ticket: Long,
    val symbol: String,
    val orderType: String,
    val volume: Double,
    val priceOpen: Double,
    val sl: Double?,
    val tp: Double?,
    val setupTimeEpochSec: Long,
    val comment: String = ""
)

data class BridgeDiagnostics(
    val mt5Connected: Boolean = false,
    val terminalInitialized: Boolean = false,
    val terminalName: String? = null,
    val terminalBuild: Int? = null,
    val terminalTradeAllowed: Boolean = false,
    val operatingMode: String = "DEMO_ONLY",
    val expectedBroker: String = "Deriv.com Limited",
    val actualBroker: String? = null,
    val configuredServer: String? = null,
    val actualServer: String? = null,
    val accountLogin: String? = null,
    val accountType: String? = null,
    val brokerVerified: Boolean = false,
    val serverVerified: Boolean = false,
    val demoVerified: Boolean = false,
    val scanningEnabled: Boolean = false,
    val executionEnabled: Boolean = false,
    val resolvedSymbols: Map<String, String> = emptyMap(),
    val uptimeSec: Double = 0.0,
    val lastError: String? = null
)

data class BridgeConnectionCheckResult(
    val reachable: Boolean,
    val authenticated: Boolean,
    val mt5Connected: Boolean,
    val brokerVerified: Boolean,
    val serverVerified: Boolean,
    val isDemo: Boolean,
    val actualBroker: String?,
    val actualServer: String?,
    val operatingMode: String,
    val state: BridgeOperatingState,
    val message: String,
    val checkedAtMs: Long = System.currentTimeMillis()
)

data class MarketQuote(
    val symbol: String = "frxXAUUSD",
    val displayName: String = "XAU/USD",
    val bid: Double? = null,
    val ask: Double? = null,
    val spreadPoints: Double? = null,
    val pipSize: Double = 0.01,
    val exchangeOpen: Boolean = false,
    val quoteEpochMs: Long? = null,
    val quoteAgeSec: Long? = null,
    val m1Candles: List<OhlcCandle> = emptyList(),
    val m5Candles: List<OhlcCandle> = emptyList(),
    val m15Candles: List<OhlcCandle> = emptyList(),
    val atr14: Double? = null,
    val historicalAtr: Double? = null,
    val rsi14: Double? = null,
    val ema9: Double? = null,
    val ema21: Double? = null,
    val ema50: Double? = null,
    val swingHigh: Double? = null,
    val swingLow: Double? = null,
    val regime: MarketRegime = MarketRegime.NO_DATA
)

data class AgentProposal(
    val agentId: AgentId,
    val direction: SignalDirection,
    val confidence: Double,
    val statusBadge: String,
    val entryProposal: Double?,
    val initialStopProposal: Double?,
    val targetProposal: Double?,
    val regime: MarketRegime,
    val rationale: String,
    val invalidatingConditions: String,
    val metric1Label: String,
    val metric1Value: String,
    val metric2Label: String,
    val metric2Value: String,
    val timestampMs: Long
)

data class CoordinatorDecision(
    val action: SignalDirection = SignalDirection.NO_TRADE,
    val confidence: Double = 0.0,
    val winningAgent: String = "STANDBY",
    val conflictDetected: Boolean = false,
    val consensusSummary: String = "Awaiting live market & account stream",
    val rationale: String = "Connect a Deriv account or AEGIS backend to activate multi-agent arbitration.",
    val timestampMs: Long = System.currentTimeMillis()
)

data class OpenPosition(
    val contractId: String,
    val basketId: String,
    val symbol: String,
    val direction: SignalDirection,
    val volumeOrStake: Double,
    val entryPrice: Double,
    val currentPrice: Double,
    val initialSl: Double?,
    val currentSl: Double?,
    val tp: Double?,
    val floatingPnl: Double,
    val stopStage: StopStage,
    val lockedProfitUsd: Double,
    val riskAllocationPct: Double,
    val openEpochSec: Long,
    val comment: String
)

data class ClosedTrade(
    val transactionId: String,
    val contractId: String,
    val symbol: String,
    val actionType: String,
    val buyPrice: Double,
    val sellPrice: Double,
    val profitLoss: Double,
    val purchaseEpochSec: Long,
    val sellEpochSec: Long,
    val shortcode: String,
    val entrySpot: Double? = null
)

data class DailyPerformanceBucket(
    val dayKey: String,          // yyyy-MM-dd
    val displayLabel: String,    // e.g. "Thu, 26"
    val fullDateLabel: String,   // e.g. "Nov 26, 2026"
    val netPnl: Double,
    val tradeCount: Int,
    val winCount: Int,
    val isToday: Boolean,
    val hasTrades: Boolean
)

data class RiskConfig(
    val riskPerBasketPct: Double = 0.10,
    val maxTotalOpenRiskPct: Double = 0.30,
    val maxConcurrentPositions: Int = 3,
    val maxEntriesPerBasket: Int = 3,
    val maxDailyDrawdownPct: Double = 2.0,
    val maxPeakDrawdownPct: Double = 5.0,
    val maxSpreadPoints: Double = 85.0,
    val staleQuoteTimeoutSec: Long = 15L
)

data class RiskStatus(
    val openRiskPct: Double = 0.0,
    val dailyDrawdownPct: Double = 0.0,
    val peakDrawdownPct: Double = 0.0,
    val openPositionCount: Int = 0,
    val activeBasketCount: Int = 0,
    val governorStatus: String = "DISCONNECTED",
    val circuitBreakerTripped: Boolean = false,
    val vetoReason: String? = null,
    val breachesCount: Int = 0,
    val activeExposureUsd: Double = 0.0,
    val kellyCriterion: Double? = null,
    val sharpeEstimate: Double? = null,
    val var95Pct: Double? = null,
    val maxDrawdownUsd: Double? = null
)

data class AdaptiveStopTelemetry(
    val currentAtr: Double? = null,
    val volatilityState: String = "NO DATA",
    val adaptiveMultiplier: Double = 1.5,
    val initialStopDistance: Double? = null,
    val currentStopDistance: Double? = null,
    val breakEvenActive: Boolean = false,
    val trailingActive: Boolean = false,
    val lockedProfitUsd: Double = 0.0,
    val basketProtectionState: String = "IDLE",
    val lastModificationResult: String = "No modifications yet"
)

data class AnalyticsSummary(
    val totalTrades: Int = 0,
    val winningTrades: Int = 0,
    val losingTrades: Int = 0,
    val winRatePct: Double = 0.0,
    val netProfit: Double = 0.0,
    val grossProfit: Double = 0.0,
    val grossLoss: Double = 0.0,
    val profitFactor: Double = 0.0,
    val expectancy: Double = 0.0,
    val avgWin: Double = 0.0,
    val avgLoss: Double = 0.0,
    val maxDrawdownUsd: Double = 0.0,
    val avgHoldingMinutes: Double = 0.0,
    val hasData: Boolean = false
)

data class JournalEntry(
    val id: Long = 0,
    val timestampMs: Long,
    val category: JournalCategory,
    val severity: JournalSeverity,
    val title: String,
    val details: String
)

data class BacktestReport(
    val timeframeLabel: String,
    val candleCount: Int,
    val startDateLabel: String,
    val endDateLabel: String,
    val totalTrades: Int,
    val winRatePct: Double,
    val netProfitUsd: Double,
    val profitFactor: Double,
    val maxDrawdownPct: Double,
    val expectancyUsd: Double,
    val inSampleWinRatePct: Double,
    val outOfSampleWinRatePct: Double,
    val walkForwardPassed: Boolean,
    val equityCurve: List<Double>,
    val validationSummary: String
)

sealed interface AiInsightState {
    data object Idle : AiInsightState
    data object Loading : AiInsightState
    data class Streaming(val text: String) : AiInsightState
    data class Success(val text: String, val generatedAtMs: Long) : AiInsightState
    data class Error(val message: String) : AiInsightState
}

data class ScannedSignal(
    val id: String,
    val symbol: String,
    val timeframe: String,
    val direction: SignalDirection,
    val confidence: Double,
    val entryPrice: Double,
    val stopLoss: Double?,
    val takeProfit: Double?,
    val regime: MarketRegime,
    val sourceBroker: String,
    val winningAgent: String,
    val rationale: String,
    val candleEpochSec: Long,
    val createdAtMs: Long,
    val executionStatus: String,
    val riskRewardRatio: Double? = null,
    val expiresEpochSec: Long? = null,
    val strategy: String = "EMA_MOMENTUM_ATR_V1"
)
