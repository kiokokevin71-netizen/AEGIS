package com.example.data.repository

import android.content.Context
import com.example.data.ai.GeminiAnalystRepository
import com.example.data.local.AegisDatabase
import com.example.data.local.JournalEntity
import com.example.data.local.mapToDomain
import com.example.data.remote.AegisBridgeClient
import com.example.data.remote.DerivWebSocketClient
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AgentProposal
import com.example.domain.model.AiInsightState
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.BacktestReport
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.DailyPerformanceBucket
import com.example.domain.model.ExecutionMode
import com.example.domain.model.JournalCategory
import com.example.domain.model.JournalEntry
import com.example.domain.model.JournalSeverity
import com.example.domain.model.MarketQuote
import com.example.domain.model.OpenPosition
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.domain.quant.AgentEngine
import com.example.security.StoredConnectionConfig
import com.example.security.TokenCryptoStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class AegisRepository(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cryptoStore = TokenCryptoStore(context.applicationContext)
    private val db = AegisDatabase.getInstance(context.applicationContext)
    private val journalDao = db.journalDao()
    private val derivClient = DerivWebSocketClient()
    private val bridgeClient = AegisBridgeClient()
    private val geminiAnalyst = GeminiAnalystRepository()

    val storedConfig: StateFlow<StoredConnectionConfig> = cryptoStore.configFlow
        .stateIn(scope, SharingStarted.Eagerly, StoredConnectionConfig())

    val journalEntries: StateFlow<List<JournalEntry>> = journalDao.observeRecentEntries()
        .mapToDomain()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val accountTelemetry: StateFlow<AccountTelemetry> = storedConfig
        .flatMapLatest { cfg ->
            when (cfg.connectionType) {
                ConnectionType.DERIV_WEBSOCKET -> derivClient.account
                ConnectionType.AEGIS_BRIDGE -> bridgeClient.account
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, AccountTelemetry())

    val marketQuote: StateFlow<MarketQuote> = storedConfig
        .flatMapLatest { cfg ->
            when (cfg.connectionType) {
                ConnectionType.DERIV_WEBSOCKET -> derivClient.quote
                ConnectionType.AEGIS_BRIDGE -> bridgeClient.quote
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, MarketQuote())

    val openPositions: StateFlow<List<OpenPosition>> = storedConfig
        .flatMapLatest { cfg ->
            when (cfg.connectionType) {
                ConnectionType.DERIV_WEBSOCKET -> derivClient.openPositions
                ConnectionType.AEGIS_BRIDGE -> bridgeClient.openPositions
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val closedTrades: StateFlow<List<ClosedTrade>> = storedConfig
        .flatMapLatest { cfg ->
            when (cfg.connectionType) {
                ConnectionType.DERIV_WEBSOCKET -> derivClient.closedTrades
                ConnectionType.AEGIS_BRIDGE -> bridgeClient.closedTrades
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _aiState = MutableStateFlow<AiInsightState>(AiInsightState.Idle)
    val aiState: StateFlow<AiInsightState> = _aiState

    private val _backtestReport = MutableStateFlow<BacktestReport?>(null)
    val backtestReport: StateFlow<BacktestReport?> = _backtestReport

    private var lastAutoConnectedSignature: String? = null

    init {
        // Listen to remote socket/bridge events and persist to Room Journal
        scope.launch {
            derivClient.events.collect { ev ->
                appendJournal(
                    category = if (ev.isError) JournalCategory.CONNECTION else JournalCategory.SYSTEM,
                    severity = if (ev.isError) JournalSeverity.ERROR else JournalSeverity.INFO,
                    title = ev.title,
                    details = ev.details
                )
            }
        }
        scope.launch {
            bridgeClient.events.collect { ev ->
                appendJournal(
                    category = if (ev.isError) JournalCategory.CONNECTION else JournalCategory.SYSTEM,
                    severity = if (ev.isError) JournalSeverity.ERROR else JournalSeverity.INFO,
                    title = ev.title,
                    details = ev.details
                )
            }
        }
        // Auto-reconnect on startup when encrypted credentials are present
        scope.launch {
            cryptoStore.configFlow.collect { cfg ->
                val sig = when (cfg.connectionType) {
                    ConnectionType.DERIV_WEBSOCKET -> "DRV:${cfg.derivAppId}:${cfg.derivApiToken.hashCode()}"
                    ConnectionType.AEGIS_BRIDGE -> "BRG:${cfg.bridgeBaseUrl}:${cfg.bridgeAuthToken.hashCode()}"
                }
                if (sig != lastAutoConnectedSignature) {
                    if (cfg.connectionType == ConnectionType.DERIV_WEBSOCKET && cfg.derivApiToken.isNotBlank()) {
                        lastAutoConnectedSignature = sig
                        bridgeClient.disconnect()
                        derivClient.connect(cfg.derivAppId, cfg.derivApiToken)
                    } else if (cfg.connectionType == ConnectionType.AEGIS_BRIDGE && cfg.bridgeBaseUrl.isNotBlank()) {
                        lastAutoConnectedSignature = sig
                        derivClient.disconnect()
                        bridgeClient.connect(cfg.bridgeBaseUrl, cfg.bridgeAuthToken)
                    }
                }
            }
        }
    }

    val analyticsSummary: Flow<AnalyticsSummary> = closedTrades.map { trades ->
        AgentEngine.computeAnalytics(trades)
    }

    val trailing7DayBuckets: Flow<List<DailyPerformanceBucket>> = closedTrades.map { trades ->
        AgentEngine.buildTrailing7DayBuckets(trades)
    }

    val agentProposals: Flow<List<AgentProposal>> = combine(
        accountTelemetry,
        marketQuote,
        analyticsSummary,
        storedConfig
    ) { acc, quote, analytics, cfg ->
        val connected = acc.connectionStatus == ConnectionStatus.CONNECTED
        if (cfg.agentsPaused && connected) {
            AgentEngine.evaluateAgents(quote, analytics, false).map {
                it.copy(statusBadge = "PAUSED", rationale = "Specialist agents paused by operator.")
            }
        } else {
            AgentEngine.evaluateAgents(quote, analytics, connected)
        }
    }

    val coordinatorDecision: Flow<CoordinatorDecision> = combine(
        agentProposals,
        marketQuote,
        accountTelemetry
    ) { proposals, quote, acc ->
        AgentEngine.arbitrate(proposals, quote, acc.connectionStatus == ConnectionStatus.CONNECTED)
    }

    val adaptiveStopTelemetry: Flow<AdaptiveStopTelemetry> = combine(
        marketQuote,
        openPositions
    ) { quote, positions ->
        AgentEngine.evaluateAdaptiveStop(quote, positions)
    }

    val riskStatus: Flow<RiskStatus> = combine(
        accountTelemetry,
        marketQuote,
        openPositions,
        analyticsSummary,
        storedConfig
    ) { acc, quote, positions, analytics, cfg ->
        val execMode = resolveExecutionMode(acc, cfg)
        AgentEngine.evaluateRiskGovernor(
            account = acc,
            quote = quote,
            positions = positions,
            analytics = analytics,
            riskConfig = cfg.riskConfig,
            executionMode = execMode,
            killSwitchActive = cfg.killSwitchActive,
            newEntriesStopped = cfg.newEntriesStopped
        )
    }

    fun resolveExecutionMode(acc: AccountTelemetry, cfg: StoredConnectionConfig): ExecutionMode {
        if (acc.connectionStatus == ConnectionStatus.CONNECTED && !acc.isVirtual) {
            return ExecutionMode.LIVE_DISABLED
        }
        return if (!cfg.paperMode && cfg.demoArmed && acc.isVirtual) {
            ExecutionMode.DERIV_DEMO_EXECUTION
        } else {
            ExecutionMode.PAPER_MODE
        }
    }

    suspend fun connectDeriv(appId: String, apiToken: String) {
        cryptoStore.saveDerivCredentials(appId, apiToken)
        bridgeClient.disconnect()
        derivClient.connect(appId, apiToken)
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.INFO,
            "Deriv Connect Initiated",
            "Authorizing Deriv WebSocket App ID ${appId.ifBlank { "1089" }}."
        )
    }

    suspend fun connectBridge(baseUrl: String, authToken: String) {
        cryptoStore.saveBridgeCredentials(baseUrl, authToken)
        derivClient.disconnect()
        bridgeClient.connect(baseUrl, authToken)
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.INFO,
            "AEGIS Bridge Connect",
            "Connecting to FastAPI MT5 Bridge at $baseUrl."
        )
    }

    suspend fun disconnectAndClear() {
        lastAutoConnectedSignature = null
        derivClient.disconnect("Disconnected by operator")
        bridgeClient.disconnect("Disconnected by operator")
        cryptoStore.clearCredentials()
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.WARNING,
            "Account Disconnected",
            "Cleared stored credentials and closed active stream."
        )
    }

    fun reconnect() {
        val cfg = storedConfig.value
        when (cfg.connectionType) {
            ConnectionType.DERIV_WEBSOCKET -> derivClient.connect(cfg.derivAppId, cfg.derivApiToken)
            ConnectionType.AEGIS_BRIDGE -> bridgeClient.connect(cfg.bridgeBaseUrl, cfg.bridgeAuthToken)
        }
        appendJournal(JournalCategory.CONNECTION, JournalSeverity.INFO, "Reconnect Triggered", "Re-establishing live data stream.")
    }

    fun refreshAccountData() {
        if (storedConfig.value.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            derivClient.refreshAccountData()
        }
    }

    suspend fun updateExecutionSafety(paperMode: Boolean, demoArmed: Boolean) {
        cryptoStore.updateExecutionSafety(paperMode, demoArmed)
        val label = if (paperMode) "PAPER MODE" else if (demoArmed) "DERIV DEMO ARMED" else "PAPER MODE"
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.WARNING,
            "Execution Mode Changed",
            "Switched execution state to $label (Live Execution remains HARD DISABLED)."
        )
    }

    suspend fun setAgentsPaused(paused: Boolean) {
        cryptoStore.updateEngineControls(agentsPaused = paused)
        if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE) {
            bridgeClient.sendControlAction(if (paused) "pause_agents" else "resume_agents")
        }
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.INFO,
            if (paused) "Agents Paused" else "Agents Resumed",
            "Operator updated multi-agent evaluation state."
        )
    }

    suspend fun setNewEntriesStopped(stopped: Boolean) {
        cryptoStore.updateEngineControls(newEntriesStopped = stopped)
        if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE) {
            bridgeClient.sendControlAction(if (stopped) "stop_entries" else "start_engine")
        }
        appendJournal(
            JournalCategory.RISK_VETO,
            JournalSeverity.WARNING,
            if (stopped) "New Entries Halted" else "New Entries Enabled",
            "Risk entry gate updated by operator."
        )
    }

    suspend fun triggerEmergencyKillSwitch() {
        cryptoStore.updateEngineControls(
            agentsPaused = true,
            newEntriesStopped = true,
            killSwitchActive = true
        )
        if (storedConfig.value.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            openPositions.value.forEach { pos ->
                derivClient.closeContractEmergency(pos.contractId)
            }
        } else {
            bridgeClient.sendControlAction("kill_switch")
        }
        appendJournal(
            JournalCategory.RISK_VETO,
            JournalSeverity.ERROR,
            "EMERGENCY KILL SWITCH",
            "Halted all agents, blocked new entries, and issued emergency close on demo contracts."
        )
    }

    suspend fun resetKillSwitch() {
        cryptoStore.updateEngineControls(
            agentsPaused = false,
            newEntriesStopped = false,
            killSwitchActive = false
        )
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.INFO,
            "Kill Switch Reset",
            "System controls restored to normal monitoring posture."
        )
    }

    fun closePosition(contractId: String) {
        if (storedConfig.value.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            derivClient.closeContractEmergency(contractId)
        }
    }

    suspend fun updateRiskConfig(config: RiskConfig) {
        cryptoStore.updateRiskConfig(config)
        appendJournal(
            JournalCategory.RISK_VETO,
            JournalSeverity.INFO,
            "Risk Governor Updated",
            "Basket risk ${config.riskPerBasketPct}%, Max open ${config.maxTotalOpenRiskPct}%, Daily DD ${config.maxDailyDrawdownPct}%."
        )
    }

    fun runWalkForwardBacktest(timeframe: String) {
        val quote = marketQuote.value
        val candles = when (timeframe) {
            "M5" -> quote.m5Candles
            "M15" -> quote.m15Candles
            else -> quote.m1Candles
        }
        val initialEq = accountTelemetry.value.balance ?: 10_000.0
        val report = AgentEngine.runChronologicalWalkForwardBacktest(
            candles = candles,
            timeframeLabel = timeframe,
            riskConfig = storedConfig.value.riskConfig,
            initialEquity = initialEq
        )
        _backtestReport.value = report
        appendJournal(
            JournalCategory.SYSTEM,
            if (report.walkForwardPassed) JournalSeverity.SUCCESS else JournalSeverity.WARNING,
            "Walk-Forward Backtest ($timeframe)",
            "${report.totalTrades} trades across ${report.candleCount} real candles • OOS Win ${String.format(java.util.Locale.US, "%.1f%%", report.outOfSampleWinRatePct)}"
        )
    }

    fun requestGeminiBriefing(
        proposals: List<AgentProposal>,
        coordinator: CoordinatorDecision,
        riskStatus: RiskStatus,
        stopTelemetry: AdaptiveStopTelemetry,
        analytics: AnalyticsSummary
    ) {
        scope.launch {
            geminiAnalyst.streamMarketAndAccountAnalysis(
                account = accountTelemetry.value,
                quote = marketQuote.value,
                proposals = proposals,
                coordinator = coordinator,
                riskStatus = riskStatus,
                stopTelemetry = stopTelemetry,
                analytics = analytics,
                recentJournal = journalEntries.value
            ).collect { state ->
                _aiState.value = state
            }
        }
    }

    fun appendJournal(
        category: JournalCategory,
        severity: JournalSeverity,
        title: String,
        details: String
    ) {
        scope.launch {
            journalDao.insert(
                JournalEntity(
                    timestampMs = System.currentTimeMillis(),
                    category = category.name,
                    severity = severity.name,
                    title = title,
                    details = details
                )
            )
        }
    }

    suspend fun clearJournal() {
        journalDao.clearAll()
    }
}
