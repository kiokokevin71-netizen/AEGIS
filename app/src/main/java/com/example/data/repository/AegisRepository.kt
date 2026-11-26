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
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.quant.AgentEngine
import com.example.domain.quant.Indicators
import com.example.security.StoredConnectionConfig
import com.example.security.TokenCryptoStore
import com.example.util.DateFormatters
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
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

    private val _scannedSignals = MutableStateFlow<List<ScannedSignal>>(emptyList())
    val scannedSignals: StateFlow<List<ScannedSignal>> = _scannedSignals

    private var lastAutoConnectedSignature: String? = null
    private var lastProcessedSignalKey: String? = null

    init {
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
        scope.launch {
            cryptoStore.configFlow.collect { cfg ->
                val sig = when (cfg.connectionType) {
                    ConnectionType.DERIV_WEBSOCKET -> "DRV:${cfg.derivAppId}:${cfg.derivApiToken.hashCode()}"
                    ConnectionType.AEGIS_BRIDGE ->
                        "BRG:${cfg.bridgeBaseUrl}:${cfg.bridgeAuthToken.hashCode()}:${cfg.mt5Login}:${cfg.mt5Broker}:${cfg.mt5Server}:${cfg.mt5Symbol}"
                }
                if (sig != lastAutoConnectedSignature) {
                    if (cfg.connectionType == ConnectionType.DERIV_WEBSOCKET && cfg.derivApiToken.isNotBlank()) {
                        lastAutoConnectedSignature = sig
                        bridgeClient.disconnect()
                        derivClient.connect(cfg.derivAppId, cfg.derivApiToken)
                    } else if (cfg.connectionType == ConnectionType.AEGIS_BRIDGE && cfg.bridgeBaseUrl.isNotBlank()) {
                        lastAutoConnectedSignature = sig
                        derivClient.disconnect()
                        bridgeClient.connectMt5(
                            url = cfg.bridgeBaseUrl,
                            bearerToken = cfg.bridgeAuthToken,
                            login = cfg.mt5Login,
                            password = cfg.mt5Password,
                            broker = cfg.mt5Broker,
                            server = cfg.mt5Server,
                            symbol = cfg.mt5Symbol,
                            autoExecute = cfg.autoExecuteEnabled
                        )
                    }
                }
            }
        }
    }

    val analyticsSummary: Flow<AnalyticsSummary> = closedTrades
        .map { trades -> AgentEngine.computeAnalytics(trades) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    val trailing7DayBuckets: Flow<List<DailyPerformanceBucket>> = closedTrades
        .map { trades -> AgentEngine.buildTrailing7DayBuckets(trades) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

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
    }.flowOn(Dispatchers.Default)

    val coordinatorDecision: Flow<CoordinatorDecision> = combine(
        agentProposals,
        marketQuote,
        accountTelemetry
    ) { proposals, quote, acc ->
        AgentEngine.arbitrate(proposals, quote, acc.connectionStatus == ConnectionStatus.CONNECTED)
    }.flowOn(Dispatchers.Default)

    val adaptiveStopTelemetry: Flow<AdaptiveStopTelemetry> = combine(
        marketQuote,
        openPositions
    ) { quote, positions ->
        AgentEngine.evaluateAdaptiveStop(quote, positions)
    }.flowOn(Dispatchers.Default)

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
    }.flowOn(Dispatchers.Default)

    init {
        observeLiveScannerAndAutoExecutor()
    }

    private fun observeLiveScannerAndAutoExecutor() {
        scope.launch {
            combine(
                accountTelemetry,
                marketQuote,
                coordinatorDecision,
                agentProposals,
                riskStatus,
                adaptiveStopTelemetry,
                storedConfig
            ) { arr ->
                @Suppress("UNCHECKED_CAST")
                ScannerSnapshot(
                    acc = arr[0] as AccountTelemetry,
                    quote = arr[1] as MarketQuote,
                    coord = arr[2] as CoordinatorDecision,
                    proposals = arr[3] as List<AgentProposal>,
                    risk = arr[4] as RiskStatus,
                    stop = arr[5] as AdaptiveStopTelemetry,
                    cfg = arr[6] as StoredConnectionConfig
                )
            }.collect { snap ->
                if (snap.acc.connectionStatus != ConnectionStatus.CONNECTED) return@collect
                if (!snap.cfg.chartScannerEnabled) return@collect
                if (snap.quote.m1Candles.size < 30 || snap.quote.bid == null) return@collect
                val action = snap.coord.action
                if (action != SignalDirection.BUY && action != SignalDirection.SELL) return@collect

                val latestCandleEpoch = snap.quote.m1Candles.last().epochSec
                val dedupKey = "${snap.quote.symbol}_${action.name}_$latestCandleEpoch"
                if (dedupKey == lastProcessedSignalKey) return@collect
                lastProcessedSignalKey = dedupKey

                val entry = if (action == SignalDirection.BUY) {
                    snap.quote.ask ?: snap.quote.bid
                } else {
                    snap.quote.bid
                } ?: return@collect
                val atr = snap.quote.atr14 ?: 1.0
                val slDist = atr * snap.stop.adaptiveMultiplier
                val leaderProposal = snap.proposals.firstOrNull { it.direction == action }
                val sl = leaderProposal?.initialStopProposal ?: if (action == SignalDirection.BUY) {
                    entry - slDist
                } else {
                    entry + slDist
                }
                val tp = leaderProposal?.targetProposal ?: if (action == SignalDirection.BUY) {
                    entry + slDist * 1.8
                } else {
                    entry - slDist * 1.8
                }

                val canAutoExec = snap.cfg.autoExecuteEnabled &&
                    !snap.cfg.agentsPaused &&
                    !snap.cfg.newEntriesStopped &&
                    !snap.cfg.killSwitchActive &&
                    snap.risk.vetoReason == null &&
                    snap.cfg.connectionType == ConnectionType.AEGIS_BRIDGE &&
                    (snap.acc.isVirtual || snap.cfg.allowLiveMt5AutoExecute)

                val execStatus = if (canAutoExec) {
                    val res = bridgeClient.executeMt5Trade(
                        symbol = snap.quote.symbol,
                        direction = action,
                        volumeLots = snap.cfg.mt5LotSize,
                        entryPrice = entry,
                        sl = sl,
                        tp = tp,
                        confidence = snap.coord.confidence,
                        comment = "AEGIS_${snap.coord.winningAgent.take(12)}"
                    )
                    res.fold(
                        onSuccess = { ticket -> "AUTO-EXECUTED #$ticket" },
                        onFailure = { err -> "EXEC FAILED: ${err.message?.take(28) ?: "error"}" }
                    )
                } else if (snap.cfg.autoExecuteEnabled && snap.risk.vetoReason != null) {
                    "RISK VETO: ${snap.risk.vetoReason.take(24)}"
                } else if (snap.cfg.autoExecuteEnabled && !snap.acc.isVirtual && !snap.cfg.allowLiveMt5AutoExecute) {
                    "LIVE LOCKED (ENABLE IN SETTINGS)"
                } else {
                    "SIGNAL SCANNED"
                }

                val signal = ScannedSignal(
                    id = dedupKey,
                    symbol = snap.quote.symbol,
                    timeframe = "M1",
                    direction = action,
                    confidence = snap.coord.confidence,
                    entryPrice = entry,
                    stopLoss = sl,
                    takeProfit = tp,
                    regime = snap.quote.regime,
                    sourceBroker = "${snap.acc.brokerName} (${snap.acc.brokerServer})",
                    winningAgent = snap.coord.winningAgent,
                    rationale = snap.coord.consensusSummary,
                    candleEpochSec = latestCandleEpoch,
                    createdAtMs = System.currentTimeMillis(),
                    executionStatus = execStatus
                )

                _scannedSignals.value = (listOf(signal) + _scannedSignals.value).distinctBy { it.id }.take(25)
                appendJournal(
                    category = if (execStatus.startsWith("AUTO-EXECUTED")) JournalCategory.EXECUTION else JournalCategory.SIGNAL,
                    severity = if (execStatus.startsWith("AUTO-EXECUTED")) JournalSeverity.SUCCESS else JournalSeverity.INFO,
                    title = "MT5 Chart Signal: ${action.label} ${snap.quote.symbol}",
                    details = "${snap.coord.consensusSummary} @ ${String.format(Locale.US, "%.2f", entry)} • $execStatus"
                )

                if (snap.cfg.autoShareSignalsEnabled && snap.cfg.signalWebhookUrl.isNotBlank()) {
                    val whRes = bridgeClient.postSignalWebhook(snap.cfg.signalWebhookUrl, signal)
                    if (whRes.isSuccess) {
                        _scannedSignals.value = _scannedSignals.value.map {
                            if (it.id == signal.id) it.copy(executionStatus = "${it.executionStatus} • SHARED") else it
                        }
                    }
                }
            }
        }
    }

    fun resolveExecutionMode(acc: AccountTelemetry, cfg: StoredConnectionConfig): ExecutionMode {
        if (cfg.connectionType == ConnectionType.AEGIS_BRIDGE && cfg.autoExecuteEnabled) {
            if (acc.connectionStatus != ConnectionStatus.CONNECTED || acc.isVirtual || cfg.allowLiveMt5AutoExecute) {
                return ExecutionMode.MT5_AUTO_EXECUTION
            }
            return ExecutionMode.LIVE_DISABLED
        }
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

    suspend fun connectMt5(
        login: String,
        password: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeBaseUrl: String,
        bridgeAuthToken: String
    ) {
        val currentCfg = storedConfig.value
        val effectivePassword = password.ifEmpty { currentCfg.mt5Password }
        cryptoStore.saveMt5Credentials(
            login = login,
            password = effectivePassword,
            broker = broker,
            server = server,
            symbol = symbol,
            lotSize = lotSize,
            bridgeBaseUrl = bridgeBaseUrl,
            bridgeAuthToken = bridgeAuthToken
        )
        derivClient.disconnect()
        bridgeClient.connectMt5(
            url = bridgeBaseUrl,
            bearerToken = bridgeAuthToken,
            login = login,
            password = effectivePassword,
            broker = broker,
            server = server,
            symbol = symbol,
            autoExecute = currentCfg.autoExecuteEnabled
        )
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.INFO,
            "MT5 Connect Initiated",
            "Connecting MT5 #$login on $broker ($server) for $symbol charts."
        )
    }

    suspend fun updateAutomationSettings(
        autoExecuteEnabled: Boolean? = null,
        allowLiveMt5AutoExecute: Boolean? = null,
        chartScannerEnabled: Boolean? = null,
        autoShareSignalsEnabled: Boolean? = null,
        signalWebhookUrl: String? = null
    ) {
        cryptoStore.updateAutomationSettings(
            autoExecuteEnabled = autoExecuteEnabled,
            allowLiveMt5AutoExecute = allowLiveMt5AutoExecute,
            chartScannerEnabled = chartScannerEnabled,
            autoShareSignalsEnabled = autoShareSignalsEnabled,
            signalWebhookUrl = signalWebhookUrl
        )
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.INFO,
            "MT5 Automation Updated",
            "Updated auto-execution / chart scanner / signal sharing preferences."
        )
    }

    fun scanChartNow(timeframe: String): ScannedSignal? {
        val acc = accountTelemetry.value
        val quote = marketQuote.value
        val connected = acc.connectionStatus == ConnectionStatus.CONNECTED
        if (!connected || quote.bid == null || quote.m1Candles.size < 30) {
            return null
        }
        val tfCandles = when (timeframe) {
            "M5" -> quote.m5Candles.ifEmpty { quote.m1Candles }
            "M15" -> quote.m15Candles.ifEmpty { quote.m1Candles }
            else -> quote.m1Candles
        }
        val scanQuote = quote.copy(m1Candles = tfCandles)
        val analytics = AgentEngine.computeAnalytics(closedTrades.value)
        val proposals = AgentEngine.evaluateAgents(scanQuote, analytics, true)
        val coord = AgentEngine.arbitrate(proposals, scanQuote, true)
        val atr = Indicators.latestAtr(tfCandles, 14) ?: quote.atr14 ?: 1.0
        val entry = if (coord.action == SignalDirection.BUY) (quote.ask ?: quote.bid) else quote.bid
        val slDist = atr * 1.5
        val sl = when (coord.action) {
            SignalDirection.BUY -> entry - slDist
            SignalDirection.SELL -> entry + slDist
            else -> null
        }
        val tp = when (coord.action) {
            SignalDirection.BUY -> entry + slDist * 1.8
            SignalDirection.SELL -> entry - slDist * 1.8
            else -> null
        }
        val epoch = tfCandles.lastOrNull()?.epochSec ?: (System.currentTimeMillis() / 1000L)
        val sig = ScannedSignal(
            id = "manual_${quote.symbol}_${timeframe}_$epoch",
            symbol = quote.symbol,
            timeframe = timeframe,
            direction = coord.action,
            confidence = coord.confidence,
            entryPrice = entry,
            stopLoss = sl,
            takeProfit = tp,
            regime = quote.regime,
            sourceBroker = "${acc.brokerName} (${acc.brokerServer})",
            winningAgent = coord.winningAgent,
            rationale = coord.consensusSummary,
            candleEpochSec = epoch,
            createdAtMs = System.currentTimeMillis(),
            executionStatus = "MANUAL SCAN ($timeframe)"
        )
        _scannedSignals.value = (listOf(sig) + _scannedSignals.value).distinctBy { it.id }.take(25)
        appendJournal(
            JournalCategory.SIGNAL,
            JournalSeverity.INFO,
            "Chart Scan ($timeframe): ${coord.action.label} ${quote.symbol}",
            "${coord.consensusSummary} @ ${String.format(Locale.US, "%.2f", entry)}"
        )
        return sig
    }

    fun formatSignalShareText(signal: ScannedSignal): String {
        val ts = DateFormatters.formatClosedTrade(signal.createdAtMs)
        return buildString {
            appendLine("AEGIS LIVE MT5 SIGNAL")
            appendLine("Symbol: ${signal.symbol} (${signal.timeframe})")
            appendLine("Direction: ${signal.direction.label}")
            appendLine("Entry: ${String.format(Locale.US, "%.2f", signal.entryPrice)}")
            appendLine("Stop Loss: ${signal.stopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}")
            appendLine("Take Profit: ${signal.takeProfit?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}")
            appendLine("Confidence: ${(signal.confidence * 100).toInt()}% • Regime: ${signal.regime.label}")
            appendLine("Source: ${signal.sourceBroker}")
            appendLine("Analysis: ${signal.rationale}")
            append("Time: $ts")
        }
    }

    suspend fun disconnectAndClear() {
        lastAutoConnectedSignature = null
        lastProcessedSignalKey = null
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
            ConnectionType.AEGIS_BRIDGE -> bridgeClient.connectMt5(
                url = cfg.bridgeBaseUrl,
                bearerToken = cfg.bridgeAuthToken,
                login = cfg.mt5Login,
                password = cfg.mt5Password,
                broker = cfg.mt5Broker,
                server = cfg.mt5Server,
                symbol = cfg.mt5Symbol,
                autoExecute = cfg.autoExecuteEnabled
            )
        }
        appendJournal(JournalCategory.CONNECTION, JournalSeverity.INFO, "Reconnect Triggered", "Re-establishing live data stream.")
    }

    fun refreshAccountData() {
        if (storedConfig.value.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            derivClient.refreshAccountData()
        }
    }

    private data class ScannerSnapshot(
        val acc: AccountTelemetry,
        val quote: MarketQuote,
        val coord: CoordinatorDecision,
        val proposals: List<AgentProposal>,
        val risk: RiskStatus,
        val stop: AdaptiveStopTelemetry,
        val cfg: StoredConnectionConfig
    )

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
        scope.launch(Dispatchers.Default) {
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
