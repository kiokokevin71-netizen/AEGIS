package com.example.data.repository

import android.content.Context
import com.example.AegisApplication
import com.example.data.ai.GeminiAnalystRepository
import com.example.data.local.AegisDatabase
import com.example.data.local.ExecutionHistoryEntity
import com.example.data.local.JournalEntity
import com.example.data.local.mapToDomain
import com.example.data.local.toDomain
import com.example.data.local.toEntity
import com.example.data.remote.AegisBridgeClient
import com.example.data.remote.BridgeConnectionManager
import com.example.data.remote.DerivWebSocketClient
import com.example.data.remote.FirestoreSyncRepository
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AegisAlert
import com.example.domain.model.AgentProposal
import com.example.domain.model.AiInsightState
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertSeverity
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.BacktestReport
import com.example.domain.model.BridgeConnectionCheckResult
import com.example.domain.model.BridgeConnectionSnapshot
import com.example.domain.model.BridgeConnectionState
import com.example.domain.model.BridgeDiagnostics
import com.example.domain.model.BridgeOperatingState
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.DailyPerformanceBucket
import com.example.domain.model.DrawdownSample
import com.example.domain.model.ExecutionMode
import com.example.domain.model.JournalCategory
import com.example.domain.model.JournalEntry
import com.example.domain.model.JournalSeverity
import com.example.domain.model.MarketQuote
import com.example.domain.model.OpenPosition
import com.example.domain.model.PendingOrder
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.domain.model.SUPPORTED_TRADING_INSTRUMENTS
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.StreamConnectionState
import com.example.domain.model.normalizeSupportedInstrument
import com.example.domain.quant.AgentEngine
import com.example.domain.quant.Indicators
import com.example.security.StoredConnectionConfig
import com.example.security.TokenCryptoStore
import com.example.util.AlertNotificationManager
import com.example.util.DateFormatters
import com.example.util.PriceFormatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.time.Instant
import java.util.Collections
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class AegisRepository(
    context: Context,
    private var firestoreSync: FirestoreSyncRepository? = null,
    initialUid: String? = null
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appInstance = context.applicationContext as? AegisApplication
    private val cryptoStore: TokenCryptoStore = appInstance?.cryptoStore ?: TokenCryptoStore(context.applicationContext)
    private val db = AegisDatabase.getInstance(context.applicationContext)
    private val journalDao = db.journalDao()
    private val signalHistoryDao = db.signalHistoryDao()
    private val executionHistoryDao = db.executionHistoryDao()
    private val alertDao = db.alertDao()
    private val notificationManager = AlertNotificationManager(context.applicationContext)
    private val derivClient = DerivWebSocketClient()
    private val bridgeConnectionManager: BridgeConnectionManager = appInstance?.bridgeConnectionManager
        ?: BridgeConnectionManager(
            context = context.applicationContext,
            cryptoStore = cryptoStore,
            bridgeClient = AegisBridgeClient(),
            enableSystemCallbacks = false
        ).also { it.initialize() }
    private val bridgeClient: AegisBridgeClient = bridgeConnectionManager.bridgeClient
    private val geminiAnalyst = GeminiAnalystRepository(context.applicationContext)

    val storedConfig: StateFlow<StoredConnectionConfig> = cryptoStore.configFlow
        .stateIn(scope, SharingStarted.Eagerly, StoredConnectionConfig())

    val bridgeConnectionSnapshot: StateFlow<BridgeConnectionSnapshot> = bridgeConnectionManager.snapshot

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

    val pendingOrders: StateFlow<List<PendingOrder>> = storedConfig
        .flatMapLatest { cfg ->
            when (cfg.connectionType) {
                ConnectionType.AEGIS_BRIDGE -> {
                    val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
                    bridgeClient.pendingOrders.map { orders ->
                        orders.filter { o ->
                            val oInst = normalizeSupportedInstrument(o.symbol)
                            oInst == null || oInst == activeInst
                        }
                    }
                }
                ConnectionType.DERIV_WEBSOCKET -> flowOf(emptyList())
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val bridgeDiagnostics: StateFlow<BridgeDiagnostics?> = bridgeClient.diagnostics
        .stateIn(scope, SharingStarted.Eagerly, null)

    val drawdownHistory: StateFlow<List<DrawdownSample>> = storedConfig
        .flatMapLatest { cfg ->
            when (cfg.connectionType) {
                ConnectionType.AEGIS_BRIDGE -> bridgeClient.drawdownHistory
                ConnectionType.DERIV_WEBSOCKET -> derivClient.account.map { acc ->
                    val bal = acc.balance
                    val eq = acc.equity
                    if (acc.connectionStatus == ConnectionStatus.CONNECTED && bal != null && bal > 0.0 && eq != null) {
                        val dailyDd = if ((acc.dailyPnl ?: 0.0) < 0.0) {
                            (kotlin.math.abs(acc.dailyPnl ?: 0.0) / bal) * 100.0
                        } else 0.0
                        listOf(
                            DrawdownSample(
                                timestampMs = acc.lastSyncedEpochMs ?: System.currentTimeMillis(),
                                equity = eq,
                                dailyStartEquity = bal,
                                peakEquity = kotlin.math.max(bal, eq),
                                dailyDrawdownPct = dailyDd,
                                peakDrawdownPct = dailyDd
                            )
                        )
                    } else {
                        emptyList()
                    }
                }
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

    private val _connectionCheckResult = MutableStateFlow<BridgeConnectionCheckResult?>(null)
    val connectionCheckResult: StateFlow<BridgeConnectionCheckResult?> = _connectionCheckResult.asStateFlow()

    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    private val _aiState = MutableStateFlow<AiInsightState>(AiInsightState.Idle)
    val aiState: StateFlow<AiInsightState> = _aiState

    private val _backtestReport = MutableStateFlow<BacktestReport?>(null)
    val backtestReport: StateFlow<BacktestReport?> = _backtestReport

    private val _localSignals = MutableStateFlow<List<ScannedSignal>>(emptyList())
    private val _archivedRemoteSignals = MutableStateFlow<List<ScannedSignal>>(emptyList())

    val scannedSignals: StateFlow<List<ScannedSignal>> = storedConfig.flatMapLatest { cfg ->
        val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
        val activeGen = cfg.instrumentLockGeneration.coerceAtLeast(1)
        combine(
            bridgeClient.bridgeSignals,
            _localSignals,
            signalHistoryDao.observeActiveSignalsForLock(activeInst, activeGen).map { rows -> rows.map { it.toDomain() } }
        ) { remote, local, persisted ->
            (remote + persisted + local)
                .filter { sig ->
                    normalizeSupportedInstrument(sig.symbol) == activeInst &&
                        !sig.archived &&
                        sig.instrumentLockGeneration == activeGen
                }
                .distinctBy { it.id }
                .sortedByDescending { it.createdAtMs }
                .take(100)
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val archivedSignals: StateFlow<List<ScannedSignal>> = combine(
        _archivedRemoteSignals,
        signalHistoryDao.observeArchivedSignals().map { rows -> rows.map { it.toDomain() } }
    ) { remoteArchived, localArchived ->
        (remoteArchived + localArchived)
            .map { if (it.archived) it else it.copy(archived = true) }
            .distinctBy { it.id }
            .sortedByDescending { it.createdAtMs }
            .take(200)
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val alerts: StateFlow<List<AegisAlert>> = alertDao.observeAllAlerts()
        .map { rows -> rows.map { it.toDomain() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val unreadAlertCount: StateFlow<Int> = alertDao.observeUnreadCount()
        .stateIn(scope, SharingStarted.Eagerly, 0)

    val criticalUnreadAlertCount: StateFlow<Int> = alertDao.observeCriticalUnreadCount()
        .stateIn(scope, SharingStarted.Eagerly, 0)

    val streamState: StateFlow<StreamConnectionState> = bridgeClient.streamState

    private var lastAutoConnectedSignature: String? = null
    private var lastProcessedSignalKey: String? = null
    private var aiAnalysisJob: Job? = null
    private var firestoreSignalsJob: Job? = null
    private var firestoreAlertsJob: Job? = null
    private var activeUid: String? = initialUid
    private var lastDecryptionWarningLogged: Boolean = false
    private var wasBridgeConnected: Boolean = false
    private val sharedSignalIds = Collections.synchronizedSet(mutableSetOf<String>())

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
            bridgeClient.bridgeSignals.collect { remoteSignals ->
                val cfg = storedConfig.value
                val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
                val activeGen = cfg.instrumentLockGeneration.coerceAtLeast(1)
                val activeOnly = remoteSignals.filter { sig ->
                    normalizeSupportedInstrument(sig.symbol) == activeInst &&
                        !sig.archived &&
                        sig.instrumentLockGeneration == activeGen
                }
                if (activeOnly.isNotEmpty()) {
                    signalHistoryDao.upsertAll(activeOnly.map { it.toEntity() })
                    val sync = firestoreSync
                    if (sync != null && !activeUid.isNullOrBlank()) {
                        activeOnly.take(25).forEach { sig -> sync.upsertSignal(sig) }
                    }
                }
            }
        }
        scope.launch {
            bridgeClient.bridgeAlerts.collect { remoteAlerts ->
                if (remoteAlerts.isNotEmpty()) {
                    val inserted = alertDao.upsertAuthoritative(remoteAlerts.map { it.toEntity() })
                    val sync = firestoreSync
                    val activeInst = storedConfig.value.mt5Symbol
                    inserted.forEach { entity ->
                        val domain = entity.toDomain()
                        notificationManager.notifyIfEligible(domain, activeInst)
                        if (sync != null && !activeUid.isNullOrBlank()) {
                            sync.upsertAlert(domain)
                        }
                    }
                }
            }
        }
        scope.launch {
            bridgeClient.liveAlertEvents.collect { liveAlert ->
                val inserted = alertDao.upsertAuthoritative(listOf(liveAlert.toEntity()))
                val sync = firestoreSync
                if (inserted.isNotEmpty()) {
                    notificationManager.notifyIfEligible(liveAlert, storedConfig.value.mt5Symbol)
                }
                if (sync != null && !activeUid.isNullOrBlank()) {
                    sync.upsertAlert(liveAlert)
                }
            }
        }
        scope.launch {
            combine(
                bridgeConnectionManager.snapshot,
                storedConfig
            ) { snap, cfg ->
                snap to cfg
            }.collect { (snap, cfg) ->
                if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE) {
                    wasBridgeConnected = false
                    return@collect
                }
                if (snap.state == BridgeConnectionState.CONNECTED) {
                    wasBridgeConnected = true
                } else if (wasBridgeConnected &&
                    (snap.state == BridgeConnectionState.RECONNECTING || snap.state == BridgeConnectionState.AUTHENTICATION_FAILED)
                ) {
                    wasBridgeConnected = false
                    emitClientEdgeAlert(
                        dedupKey = "client_bridge_unreachable:${snap.configuredUrl}:${snap.lastHeartbeatEpochMs ?: 0L}",
                        category = AlertCategory.CRITICAL,
                        severity = AlertSeverity.CRITICAL,
                        source = "android_bridge_client",
                        message = snap.statusMessage.ifBlank { "Windows AEGIS Bridge connection lost." }
                    )
                }
            }
        }
        if (!initialUid.isNullOrBlank() && firestoreSync != null) {
            attachFirestoreSync(initialUid, firestoreSync)
        }
        scope.launch {
            cryptoStore.configFlow.collect { cfg ->
                if (cfg.tokenDecryptionError) {
                    if (!lastDecryptionWarningLogged) {
                        lastDecryptionWarningLogged = true
                        appendJournal(
                            category = JournalCategory.CONNECTION,
                            severity = JournalSeverity.ERROR,
                            title = "Stored Token Decryption Failed",
                            details = "Android Keystore could not decrypt saved API or Bridge tokens. Re-enter and save your tokens in Settings."
                        )
                    }
                } else {
                    lastDecryptionWarningLogged = false
                }

                if (cfg.connectionType == ConnectionType.DERIV_WEBSOCKET && cfg.derivApiToken.isNotBlank()) {
                    val sig = "DRV:${cfg.derivAppId}:${sha256Short(cfg.derivApiToken)}"
                    if (sig != lastAutoConnectedSignature) {
                        lastAutoConnectedSignature = sig
                        bridgeConnectionManager.pauseForNonBridgeMode()
                        derivClient.connect(cfg.derivAppId, cfg.derivApiToken)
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
        // Authoritative Windows Bridge signal forwarding: bridge owns scanning, claiming, risk checks & execution.
        scope.launch {
            combine(
                bridgeClient.bridgeSignals,
                accountTelemetry,
                storedConfig
            ) { signals, acc, cfg ->
                Triple(signals, acc, cfg)
            }.collect { (signals, acc, cfg) ->
                if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE) return@collect
                if (acc.connectionStatus != ConnectionStatus.CONNECTED) return@collect
                if (!cfg.autoShareSignalsEnabled || cfg.signalWebhookUrl.isBlank()) return@collect

                val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
                val activeGen = cfg.instrumentLockGeneration.coerceAtLeast(1)
                val nowSec = System.currentTimeMillis() / 1000L
                for (signal in signals) {
                    if (signal.archived) continue
                    if (normalizeSupportedInstrument(signal.symbol) != activeInst) continue
                    if (signal.instrumentLockGeneration != activeGen) continue
                    if (signal.direction != SignalDirection.BUY && signal.direction != SignalDirection.SELL) continue
                    val expires = signal.expiresEpochSec
                    if (expires != null && expires < nowSec) continue
                    if (!sharedSignalIds.add(signal.id)) continue

                    val whRes = bridgeClient.postSignalWebhook(cfg.signalWebhookUrl, signal)
                    if (whRes.isSuccess) {
                        val updated = signal.copy(
                            rationale = if (signal.rationale.contains("Webhook shared")) {
                                signal.rationale
                            } else {
                                "${signal.rationale} • Webhook shared"
                            }
                        )
                        signalHistoryDao.upsert(updated.toEntity())
                    }
                }
            }
        }

        // Deriv WebSocket observation only (no client-side competing MT5 /orders/execute calls)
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
                if (snap.cfg.connectionType == ConnectionType.AEGIS_BRIDGE) return@collect
                if (snap.acc.connectionStatus != ConnectionStatus.CONNECTED) return@collect
                if (!snap.cfg.chartScannerEnabled) return@collect
                if (snap.quote.m1Candles.size < 30 || snap.quote.bid == null) return@collect
                val action = snap.coord.action
                if (action != SignalDirection.BUY && action != SignalDirection.SELL) return@collect

                val latestCandleEpoch = snap.quote.m1Candles.last().epochSec
                val dedupKey = "${snap.quote.symbol}_${action.name}_$latestCandleEpoch"
                if (dedupKey == lastProcessedSignalKey) return@collect
                lastProcessedSignalKey = dedupKey

                val bid = snap.quote.bid
                val entry = if (action == SignalDirection.BUY) {
                    snap.quote.ask ?: bid
                } else {
                    bid
                }
                val atr = snap.quote.atr14?.takeIf { it.isFinite() && it > 0.0 }
                    ?: kotlin.math.max(snap.quote.pipSize * 15.0, 0.0005)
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

                val validGeometry = if (action == SignalDirection.BUY) {
                    sl > 0.0 && tp > 0.0 && sl < entry && tp > entry
                } else {
                    sl > 0.0 && tp > 0.0 && tp < entry && sl > entry
                }
                if (!validGeometry) {
                    appendJournal(
                        category = JournalCategory.RISK_VETO,
                        severity = JournalSeverity.WARNING,
                        title = "Invalid Signal Geometry Rejected",
                        details = "${action.label} ${snap.quote.symbol} rejected (entry=$entry, sl=$sl, tp=$tp)."
                    )
                    return@collect
                }

                val execStatus = SignalStatus.DETECTED.label
                val rr = if (sl != entry) kotlin.math.abs(tp - entry) / kotlin.math.abs(entry - sl) else null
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
                    executionStatus = execStatus,
                    riskRewardRatio = rr,
                    expiresEpochSec = (System.currentTimeMillis() / 1000L) + 180L,
                    strategy = "MULTI_AGENT_ARBITRATION",
                    status = SignalStatus.DETECTED,
                    ema9 = snap.quote.ema9,
                    ema21 = snap.quote.ema21,
                    ema50 = snap.quote.ema50,
                    rsi14 = snap.quote.rsi14,
                    atr14 = snap.quote.atr14,
                    spreadPoints = snap.quote.spreadPoints,
                    quoteAgeSec = snap.quote.quoteAgeSec?.toInt()
                )

                _localSignals.value = (listOf(signal) + _localSignals.value).distinctBy { it.id }.take(25)
                signalHistoryDao.upsert(signal.toEntity())
                appendJournal(
                    category = JournalCategory.SIGNAL,
                    severity = JournalSeverity.INFO,
                    title = "Chart Signal: ${action.label} ${snap.quote.symbol}",
                    details = "${snap.coord.consensusSummary} @ ${PriceFormatters.formatPrice(entry, snap.quote.symbol, snap.quote.pipSize)} • $execStatus"
                )

                if (snap.cfg.autoShareSignalsEnabled && snap.cfg.signalWebhookUrl.isNotBlank() && sharedSignalIds.add(signal.id)) {
                    val whRes = bridgeClient.postSignalWebhook(snap.cfg.signalWebhookUrl, signal)
                    if (whRes.isSuccess) {
                        val updated = signal.copy(
                            rationale = if (signal.rationale.contains("Webhook shared")) {
                                signal.rationale
                            } else {
                                "${signal.rationale} • Webhook shared"
                            }
                        )
                        _localSignals.value = _localSignals.value.map { if (it.id == signal.id) updated else it }
                        signalHistoryDao.upsert(updated.toEntity())
                    }
                }
            }
        }
    }

    fun resolveExecutionMode(acc: AccountTelemetry, cfg: StoredConnectionConfig): ExecutionMode {
        if (cfg.connectionType == ConnectionType.AEGIS_BRIDGE) {
            if (acc.connectionStatus == ConnectionStatus.CONNECTED && !acc.isVirtual) {
                return ExecutionMode.LIVE_DISABLED
            }
            return if (acc.executionEnabled && acc.isVirtual && acc.brokerVerified) {
                ExecutionMode.MT5_AUTO_EXECUTION
            } else {
                ExecutionMode.PAPER_MODE
            }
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

    suspend fun testBridgeConnection(url: String, bearerToken: String): BridgeConnectionCheckResult {
        _isTestingConnection.value = true
        return try {
            val res = bridgeClient.testConnection(url, bearerToken)
            _connectionCheckResult.value = res
            appendJournal(
                JournalCategory.CONNECTION,
                if (res.reachable && res.authenticated && res.mt5Connected) JournalSeverity.SUCCESS else JournalSeverity.WARNING,
                "Bridge Connection Check",
                res.message
            )
            res
        } finally {
            _isTestingConnection.value = false
        }
    }

    suspend fun connectDeriv(appId: String, apiToken: String) {
        cryptoStore.saveDerivCredentials(appId, apiToken)
        bridgeConnectionManager.pauseForNonBridgeMode()
        derivClient.connect(appId, apiToken)
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.INFO,
            "Deriv Connect Initiated",
            "Authorizing Deriv WebSocket App ID ${appId.ifBlank { "1089" }}."
        )
    }

    suspend fun connectBridge(baseUrl: String, authToken: String) {
        val cfg = storedConfig.value
        val effectiveToken = authToken.trim().ifBlank { cfg.bridgeAuthToken }
        cryptoStore.saveBridgeCredentials(baseUrl, effectiveToken)
        derivClient.disconnect()
        bridgeConnectionManager.connectWithConfig(
            cfg.copy(
                connectionType = ConnectionType.AEGIS_BRIDGE,
                bridgeBaseUrl = baseUrl.trim().trimEnd('/'),
                bridgeAuthToken = effectiveToken,
                bridgeSessionActive = true
            ),
            resetAuthFailure = true
        )
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.INFO,
            "AEGIS Windows Bridge Connect",
            "Connecting to FastAPI MT5 Bridge at ${baseUrl.trim().trimEnd('/')}."
        )
    }

    suspend fun saveAndConnectBridgeSettings(
        login: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeBaseUrl: String,
        bridgeAuthToken: String
    ) {
        val currentCfg = storedConfig.value
        val normalizedSym = normalizeSupportedInstrument(symbol) ?: currentCfg.mt5Symbol
        val alreadyConnected = currentCfg.connectionType == ConnectionType.AEGIS_BRIDGE &&
            accountTelemetry.value.connectionStatus == ConnectionStatus.CONNECTED
        val effectiveSymbol = if (alreadyConnected) currentCfg.mt5Symbol else normalizedSym
        val cleanBroker = broker.trim().ifBlank { "Deriv.com Limited" }
        val cleanServer = server.trim()
        val effectiveToken = bridgeAuthToken.trim().ifBlank { currentCfg.bridgeAuthToken }
        cryptoStore.saveBridgeSettings(
            login = login,
            broker = cleanBroker,
            server = cleanServer,
            symbol = effectiveSymbol,
            lotSize = lotSize,
            bridgeBaseUrl = bridgeBaseUrl,
            bridgeAuthToken = effectiveToken
        )
        derivClient.disconnect()
        bridgeConnectionManager.connectWithConfig(
            currentCfg.copy(
                connectionType = ConnectionType.AEGIS_BRIDGE,
                mt5Login = login.trim(),
                mt5Broker = cleanBroker,
                mt5Server = cleanServer,
                mt5Symbol = effectiveSymbol,
                mt5LotSize = lotSize.coerceIn(0.01, 50.0),
                bridgeBaseUrl = bridgeBaseUrl.trim().trimEnd('/'),
                bridgeAuthToken = effectiveToken,
                bridgeSessionActive = true
            ),
            resetAuthFailure = true
        )
        if (alreadyConnected && normalizedSym != effectiveSymbol) {
            selectTradingInstrument(normalizedSym)
        }
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.INFO,
            "Windows MT5 Bridge Connected",
            "Bridge URL ${bridgeBaseUrl.trim().trimEnd('/')} • Broker: $cleanBroker • Server: ${cleanServer.ifBlank { "MT5 Terminal Active" }} • Locked Instrument: ${storedConfig.value.mt5Symbol}"
        )
    }

    suspend fun selectTradingInstrument(instrument: String): Result<String> {
        val normalized = normalizeSupportedInstrument(instrument)
            ?: return Result.failure(
                IllegalArgumentException(
                    "Unsupported instrument '$instrument'. Select one of: ${SUPPORTED_TRADING_INSTRUMENTS.joinToString(", ")}."
                )
            )
        val cfg = storedConfig.value
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE ||
            !bridgeClient.hasCredentials() ||
            accountTelemetry.value.connectionStatus != ConnectionStatus.CONNECTED
        ) {
            val msg = "Instrument switch rejected: Windows MT5 bridge must be connected and verified before switching instruments."
            appendJournal(JournalCategory.RISK_VETO, JournalSeverity.WARNING, "Instrument Switch Blocked", msg)
            return Result.failure(IllegalStateException(msg))
        }

        val switchRes = bridgeClient.selectInstrument(normalized)
        if (switchRes.isFailure) {
            val errMsg = switchRes.exceptionOrNull()?.message ?: "Instrument switch rejected by Windows bridge."
            appendJournal(JournalCategory.RISK_VETO, JournalSeverity.ERROR, "Instrument Switch Rejected", errMsg)
            return Result.failure(IllegalStateException(errMsg))
        }

        val diag = switchRes.getOrThrow()
        val confirmedInst = normalizeSupportedInstrument(diag.selectedInstrument) ?: normalized
        val confirmedGen = diag.instrumentLockGeneration.coerceAtLeast(1)

        cryptoStore.updateSelectedInstrument(confirmedInst, confirmedGen)
        signalHistoryDao.invalidateAndArchiveSignalsBeforeSwitch(
            newSymbol = confirmedInst,
            newGeneration = confirmedGen,
            reason = "Instrument switched to $confirmedInst (Gen #$confirmedGen)"
        )
        _localSignals.value = _localSignals.value.filter { sig ->
            !sig.archived &&
                normalizeSupportedInstrument(sig.symbol) == confirmedInst &&
                sig.instrumentLockGeneration == confirmedGen
        }
        lastProcessedSignalKey = null
        sharedSignalIds.clear()
        bridgeClient.fetchArchivedSignals(limit = 50, offset = 0).onSuccess { page ->
            _archivedRemoteSignals.value = page.items
            if (page.items.isNotEmpty()) {
                signalHistoryDao.upsertAll(page.items.map { it.toEntity() })
            }
        }
        val brokerLabel = diag.selectedBrokerSymbol ?: confirmedInst
        val summary = "Hard-locked to $confirmedInst ($brokerLabel) • Lock Gen #$confirmedGen"
        appendJournal(JournalCategory.SYSTEM, JournalSeverity.SUCCESS, "Instrument Hard-Locked", summary)
        return Result.success(summary)
    }

    suspend fun setBackgroundMonitoringEnabled(enabled: Boolean) {
        bridgeConnectionManager.setBackgroundMonitoringEnabled(enabled)
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.INFO,
            if (enabled) "Background Monitoring Enabled" else "Background Monitoring Disabled",
            if (enabled) {
                "Foreground dataSync monitor started. Android Doze/OEM restrictions may still apply."
            } else {
                "Foreground bridge monitoring service stopped."
            }
        )
    }

    suspend fun startBridgeScanning(): Result<String> {
        cryptoStore.updateAutomationSettings(chartScannerEnabled = true)
        val res = bridgeClient.startControl(startScanning = true, authorizeDemoExecution = false)
        return res.map { status ->
            appendJournal(
                JournalCategory.SIGNAL,
                JournalSeverity.INFO,
                "Chart Scanning Started",
                "MT5 signal scanner active (${status.state.label}). Order execution remains DISABLED."
            )
            status.message
        }
    }

    suspend fun stopBridgeScanning(): Result<String> {
        cryptoStore.updateAutomationSettings(chartScannerEnabled = false)
        val res = bridgeClient.stopControl(stopScanning = true, disableExecution = false)
        return res.map { status ->
            appendJournal(
                JournalCategory.SYSTEM,
                JournalSeverity.INFO,
                "Chart Scanning Stopped",
                status.message
            )
            status.message
        }
    }

    suspend fun authorizeDemoExecution(): Result<String> {
        val acc = accountTelemetry.value
        if (!acc.isVirtual) {
            val msg = "Execution rejected: Only verified Deriv.com Limited DEMO accounts can authorize execution."
            appendJournal(JournalCategory.RISK_VETO, JournalSeverity.ERROR, "Live Execution Blocked", msg)
            return Result.failure(IllegalStateException(msg))
        }
        bridgeConnectionManager.markOperatorExecutionControl(enabled = true)
        cryptoStore.updateExecutionSafety(paperMode = false, demoArmed = true)
        val res = bridgeClient.startControl(
            startScanning = true,
            authorizeDemoExecution = true,
            confirmationPhrase = AegisBridgeClient.DEMO_AUTH_PHRASE
        )
        return res.map { status ->
            appendJournal(
                JournalCategory.EXECUTION,
                JournalSeverity.WARNING,
                "Demo Execution Authorized",
                "DEMO_ONLY execution enabled on ${acc.brokerName} (${acc.brokerServer}) #${acc.loginId}."
            )
            status.message
        }
    }

    suspend fun disableBridgeExecution(): Result<String> {
        bridgeConnectionManager.markOperatorExecutionControl(enabled = false)
        cryptoStore.updateExecutionSafety(paperMode = true, demoArmed = false)
        val res = bridgeClient.stopControl(stopScanning = false, disableExecution = true)
        return res.map { status ->
            appendJournal(
                JournalCategory.RISK_VETO,
                JournalSeverity.INFO,
                "Demo Execution Disabled",
                "Bridge returned to safe scan-only / execution-disabled posture."
            )
            status.message
        }
    }

    suspend fun updateAutomationSettings(
        chartScannerEnabled: Boolean? = null,
        autoShareSignalsEnabled: Boolean? = null,
        signalWebhookUrl: String? = null
    ) {
        cryptoStore.updateAutomationSettings(
            chartScannerEnabled = chartScannerEnabled,
            autoShareSignalsEnabled = autoShareSignalsEnabled,
            signalWebhookUrl = signalWebhookUrl
        )
        if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE && chartScannerEnabled != null) {
            if (chartScannerEnabled) {
                bridgeClient.startControl(startScanning = true, authorizeDemoExecution = false)
            } else {
                bridgeClient.stopControl(stopScanning = true, disableExecution = false)
            }
        }
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.INFO,
            "Automation Preferences Updated",
            "Updated scanner / webhook sharing settings."
        )
    }

    fun scanChartNow(timeframe: String): ScannedSignal? {
        val acc = accountTelemetry.value
        val quote = marketQuote.value
        val cfg = storedConfig.value
        val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
        val quoteInst = normalizeSupportedInstrument(quote.symbol)
        val connected = acc.connectionStatus == ConnectionStatus.CONNECTED
        if (!connected || quote.bid == null || quote.m1Candles.size < 30) {
            return null
        }
        if (quoteInst != null && quoteInst != activeInst) {
            appendJournal(
                JournalCategory.RISK_VETO,
                JournalSeverity.WARNING,
                "Scan Blocked by Hard Lock",
                "Quote symbol ${quote.symbol} does not match locked instrument $activeInst."
            )
            return null
        }
        if (acc.connectionType == ConnectionType.AEGIS_BRIDGE) {
            scope.launch {
                bridgeClient.triggerSignalScanNow().onSuccess { remoteSigs ->
                    val matching = remoteSigs.filter { sig ->
                        !sig.archived &&
                            normalizeSupportedInstrument(sig.symbol) == activeInst &&
                            sig.instrumentLockGeneration == cfg.instrumentLockGeneration.coerceAtLeast(1)
                    }
                    if (matching.isNotEmpty()) {
                        signalHistoryDao.upsertAll(matching.map { it.toEntity() })
                    }
                }
            }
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
        val atr = Indicators.latestAtr(tfCandles, 14)
            ?: quote.atr14?.takeIf { it.isFinite() && it > 0.0 }
            ?: kotlin.math.max(quote.pipSize * 15.0, 0.0005)
        val entry = if (coord.action == SignalDirection.BUY) (quote.ask ?: quote.bid) else quote.bid
        val slDist = atr * 1.5
        val rawSl = when (coord.action) {
            SignalDirection.BUY -> entry - slDist
            SignalDirection.SELL -> entry + slDist
            else -> null
        }
        val rawTp = when (coord.action) {
            SignalDirection.BUY -> entry + slDist * 1.8
            SignalDirection.SELL -> entry - slDist * 1.8
            else -> null
        }
        val validOrderStops = when (coord.action) {
            SignalDirection.BUY -> rawSl != null && rawTp != null && rawSl > 0.0 && rawTp > 0.0 && rawSl < entry && rawTp > entry
            SignalDirection.SELL -> rawSl != null && rawTp != null && rawSl > 0.0 && rawTp > 0.0 && rawTp < entry && rawSl > entry
            else -> true
        }
        val sl = if (validOrderStops) rawSl else null
        val tp = if (validOrderStops) rawTp else null
        val epoch = tfCandles.lastOrNull()?.epochSec ?: (System.currentTimeMillis() / 1000L)
        val rr = if (sl != null && sl != entry && tp != null) kotlin.math.abs(tp - entry) / kotlin.math.abs(entry - sl) else null
        val sig = ScannedSignal(
            id = "manual_${activeInst}_${timeframe}_$epoch",
            symbol = activeInst,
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
            executionStatus = SignalStatus.DETECTED.label,
            riskRewardRatio = rr,
            expiresEpochSec = (System.currentTimeMillis() / 1000L) + 180L,
            strategy = "MULTI_AGENT_ARBITRATION",
            status = SignalStatus.DETECTED,
            ema9 = quote.ema9,
            ema21 = quote.ema21,
            ema50 = quote.ema50,
            rsi14 = quote.rsi14,
            atr14 = atr,
            spreadPoints = quote.spreadPoints,
            quoteAgeSec = quote.quoteAgeSec?.toInt(),
            instrumentLockGeneration = cfg.instrumentLockGeneration.coerceAtLeast(1),
            archived = false
        )
        _localSignals.value = (listOf(sig) + _localSignals.value).distinctBy { it.id }.take(25)
        scope.launch { signalHistoryDao.upsert(sig.toEntity()) }
        appendJournal(
            JournalCategory.SIGNAL,
            JournalSeverity.INFO,
            "Chart Scan ($timeframe): ${coord.action.label} $activeInst",
            "${coord.consensusSummary} @ ${PriceFormatters.formatPrice(entry, activeInst, quote.pipSize)}"
        )
        return sig
    }

    fun formatSignalShareText(signal: ScannedSignal): String {
        val cfg = storedConfig.value
        val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
        val activeGen = cfg.instrumentLockGeneration.coerceAtLeast(1)
        val sigInst = normalizeSupportedInstrument(signal.symbol)
        if (signal.archived || sigInst != activeInst || signal.instrumentLockGeneration != activeGen) {
            return "[BLOCKED BY HARD LOCK] Signal ${signal.id} (${signal.symbol}, Gen #${signal.instrumentLockGeneration}) cannot be shared while locked to $activeInst (Gen #$activeGen)."
        }
        val ts = DateFormatters.formatUtcDateTime(signal.createdAtMs)
        val rrText = signal.riskRewardRatio?.let { String.format(Locale.US, "1 : %.2f", it) } ?: "--"
        return buildString {
            appendLine("AEGIS LIVE MT5 SIGNAL")
            appendLine("Signal ID: ${signal.id}")
            appendLine("Instrument: ${signal.symbol} (${signal.timeframe})")
            appendLine("Lock Generation: #$activeGen")
            appendLine("Direction: ${signal.direction.label}")
            appendLine("Entry: ${PriceFormatters.formatPrice(signal.entryPrice, signal.symbol)}")
            appendLine("Stop Loss: ${signal.stopLoss?.let { PriceFormatters.formatPrice(it, signal.symbol) } ?: "--"}")
            appendLine("Take Profit: ${signal.takeProfit?.let { PriceFormatters.formatPrice(it, signal.symbol) } ?: "--"}")
            appendLine("Risk/Reward: $rrText")
            appendLine("Strategy: ${signal.strategy}")
            appendLine("Confidence: ${(signal.confidence * 100).toInt()}% • Regime: ${signal.regime.label}")
            appendLine("Source: ${signal.sourceBroker}")
            appendLine("Analysis: ${signal.rationale}")
            append("Timestamp: $ts")
        }
    }

    suspend fun disconnectAndClear() {
        lastAutoConnectedSignature = null
        lastProcessedSignalKey = null
        lastDecryptionWarningLogged = false
        sharedSignalIds.clear()
        aiAnalysisJob?.cancel()
        aiAnalysisJob = null
        _aiState.value = AiInsightState.Idle
        _connectionCheckResult.value = null
        if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE) {
            bridgeClient.stopControl(stopScanning = true, disableExecution = true)
        }
        derivClient.disconnect("Disconnected by operator")
        bridgeConnectionManager.disconnectAndClearSession()
        appendJournal(
            JournalCategory.CONNECTION,
            JournalSeverity.WARNING,
            "Account Disconnected",
            "Cleared stored tokens and disabled execution."
        )
    }

    fun attachFirestoreSync(uid: String, sync: FirestoreSyncRepository?) {
        if (sync == null || uid.isBlank()) return
        detachFirestoreSync()
        activeUid = uid
        firestoreSync = sync
        firestoreSignalsJob = scope.launch {
            sync.observeSignals(uid).collect { cloudSignals ->
                if (cloudSignals.isNotEmpty()) {
                    val cfg = storedConfig.value
                    val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
                    val activeGen = cfg.instrumentLockGeneration.coerceAtLeast(1)
                    val isolated = cloudSignals.map { sig ->
                        val mismatch = normalizeSupportedInstrument(sig.symbol) != activeInst ||
                            sig.instrumentLockGeneration != activeGen
                        if (mismatch && !sig.archived) sig.copy(archived = true) else sig
                    }
                    signalHistoryDao.upsertAll(isolated.map { it.toEntity() })
                }
            }
        }
        firestoreAlertsJob = scope.launch {
            sync.observeAlerts(uid).collect { cloudAlerts ->
                if (cloudAlerts.isNotEmpty()) {
                    alertDao.upsertAuthoritative(cloudAlerts.map { it.toEntity() })
                }
            }
        }
    }

    fun detachFirestoreSync() {
        firestoreSignalsJob?.cancel()
        firestoreSignalsJob = null
        firestoreAlertsJob?.cancel()
        firestoreAlertsJob = null
        activeUid = null
    }

    suspend fun refreshSignalsAndAlerts(): Result<Unit> {
        val cfg = storedConfig.value
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE || cfg.bridgeBaseUrl.isBlank()) {
            return Result.success(Unit)
        }
        val sigRes = bridgeClient.fetchSignalsHistory(limit = 50, offset = 0)
        val archRes = bridgeClient.fetchArchivedSignals(limit = 50, offset = 0)
        val alertRes = bridgeClient.fetchAlerts(limit = 100, offset = 0)
        bridgeClient.syncAllOnce()

        val activeInst = normalizeSupportedInstrument(cfg.mt5Symbol) ?: "XAUUSD"
        val activeGen = cfg.instrumentLockGeneration.coerceAtLeast(1)

        sigRes.onSuccess { page ->
            val matching = page.items.filter { sig ->
                !sig.archived &&
                    normalizeSupportedInstrument(sig.symbol) == activeInst &&
                    sig.instrumentLockGeneration == activeGen
            }
            if (matching.isNotEmpty()) {
                signalHistoryDao.upsertAll(matching.map { it.toEntity() })
                val sync = firestoreSync
                if (sync != null && !activeUid.isNullOrBlank()) {
                    matching.take(25).forEach { sig -> sync.upsertSignal(sig) }
                }
            }
        }
        archRes.onSuccess { page ->
            _archivedRemoteSignals.value = page.items
            if (page.items.isNotEmpty()) {
                signalHistoryDao.upsertAll(page.items.map { it.toEntity() })
            }
        }
        alertRes.onSuccess { page ->
            if (page.items.isNotEmpty()) {
                val inserted = alertDao.upsertAuthoritative(page.items.map { it.toEntity() })
                val sync = firestoreSync
                inserted.forEach { entity ->
                    val domain = entity.toDomain()
                    notificationManager.notifyIfEligible(domain, cfg.mt5Symbol)
                    if (sync != null && !activeUid.isNullOrBlank()) {
                        sync.upsertAlert(domain)
                    }
                }
            }
        }
        return when {
            sigRes.isFailure -> Result.failure(sigRes.exceptionOrNull() ?: IllegalStateException("Signal refresh failed"))
            alertRes.isFailure -> Result.failure(alertRes.exceptionOrNull() ?: IllegalStateException("Alert refresh failed"))
            else -> Result.success(Unit)
        }
    }

    suspend fun loadSignalDetail(signalId: String): Result<ScannedSignal> {
        val cfg = storedConfig.value
        if (cfg.connectionType == ConnectionType.AEGIS_BRIDGE && cfg.bridgeBaseUrl.isNotBlank()) {
            val remote = bridgeClient.fetchSignalDetail(signalId)
            if (remote.isSuccess) {
                val detail = remote.getOrThrow()
                signalHistoryDao.upsert(detail.toEntity())
                return Result.success(detail)
            }
        }
        val local = signalHistoryDao.getById(signalId)?.toDomain()
            ?: scannedSignals.value.firstOrNull { it.id == signalId }
        return if (local != null) {
            Result.success(local)
        } else {
            Result.failure(IllegalStateException("Signal detail unavailable"))
        }
    }

    suspend fun acknowledgeAlert(alertId: String, by: String = "android_operator"): Result<Unit> {
        val nowSec = System.currentTimeMillis() / 1000L
        val nowUtc = Instant.ofEpochSecond(nowSec).toString()
        alertDao.markAcknowledged(alertId, nowSec, nowUtc, by)
        if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE && storedConfig.value.bridgeBaseUrl.isNotBlank()) {
            bridgeClient.acknowledgeAlert(alertId, by)
        }
        firestoreSync?.takeIf { !activeUid.isNullOrBlank() }?.acknowledgeAlert(alertId, nowSec, by)
        return Result.success(Unit)
    }

    suspend fun acknowledgeAllAlerts(by: String = "android_operator"): Result<Int> {
        val nowSec = System.currentTimeMillis() / 1000L
        val nowUtc = Instant.ofEpochSecond(nowSec).toString()
        val unackedIds = alerts.value.filter { !it.acknowledged }.map { it.id }
        alertDao.markAllAcknowledged(nowSec, nowUtc, by)
        if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE && storedConfig.value.bridgeBaseUrl.isNotBlank()) {
            bridgeClient.acknowledgeAllAlerts(by)
        }
        val sync = firestoreSync
        if (sync != null && !activeUid.isNullOrBlank()) {
            unackedIds.take(50).forEach { id -> sync.acknowledgeAlert(id, nowSec, by) }
        }
        return Result.success(unackedIds.size)
    }

    private suspend fun emitClientEdgeAlert(
        dedupKey: String,
        category: AlertCategory,
        severity: AlertSeverity,
        source: String,
        message: String,
        symbol: String? = null
    ) {
        val nowSec = System.currentTimeMillis() / 1000L
        val nowUtc = Instant.ofEpochSecond(nowSec).toString()
        val alert = AegisAlert(
            id = "client_${sha256Short(dedupKey)}_$nowSec",
            dedupKey = dedupKey,
            category = category,
            severity = severity,
            source = source,
            symbol = symbol,
            message = message,
            createdEpochSec = nowSec,
            createdUtc = nowUtc
        )
        val inserted = alertDao.upsertAuthoritative(listOf(alert.toEntity()))
        if (inserted.isNotEmpty()) {
            notificationManager.notifyIfEligible(alert, storedConfig.value.mt5Symbol)
            firestoreSync?.takeIf { !activeUid.isNullOrBlank() }?.upsertAlert(alert)
        }
    }

    fun reconnect() {
        val cfg = storedConfig.value
        when (cfg.connectionType) {
            ConnectionType.DERIV_WEBSOCKET -> derivClient.connect(cfg.derivAppId, cfg.derivApiToken)
            ConnectionType.AEGIS_BRIDGE -> bridgeConnectionManager.manualReconnect()
        }
        appendJournal(JournalCategory.CONNECTION, JournalSeverity.INFO, "Reconnect Triggered", "Re-establishing live data stream.")
    }

    fun refreshAccountData() {
        val cfg = storedConfig.value
        if (cfg.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            derivClient.refreshAccountData()
        } else {
            scope.launch {
                bridgeConnectionManager.performSingleHealthAndSync(triggerReconnectOnFailure = true)
                refreshSignalsAndAlerts()
            }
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
        val label = if (paperMode) "PAPER MODE" else if (demoArmed) "DEMO ARMED" else "PAPER MODE"
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.WARNING,
            "Execution Mode Changed",
            "Switched execution state to $label (Live Execution remains HARD DISABLED)."
        )
    }

    suspend fun setAgentsPaused(paused: Boolean) {
        cryptoStore.updateEngineControls(agentsPaused = paused)
        appendJournal(
            JournalCategory.SYSTEM,
            JournalSeverity.INFO,
            if (paused) "Agents Paused" else "Agents Resumed",
            "Operator updated multi-agent evaluation state."
        )
    }

    suspend fun setNewEntriesStopped(stopped: Boolean) {
        cryptoStore.updateEngineControls(newEntriesStopped = stopped)
        if (stopped) {
            bridgeConnectionManager.markOperatorExecutionControl(enabled = false)
            if (storedConfig.value.connectionType == ConnectionType.AEGIS_BRIDGE) {
                bridgeClient.stopControl(stopScanning = false, disableExecution = true)
            }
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
        bridgeConnectionManager.markOperatorExecutionControl(enabled = false)
        if (storedConfig.value.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            openPositions.value.forEach { pos ->
                derivClient.closeContractEmergency(pos.contractId)
            }
        } else {
            bridgeClient.stopControl(stopScanning = true, disableExecution = true)
            if (accountTelemetry.value.isVirtual) {
                openPositions.value.forEach { pos ->
                    pos.contractId.toLongOrNull()?.let { ticket ->
                        bridgeClient.closePosition(ticket, "AEGIS_KILL")
                    }
                }
            }
        }
        appendJournal(
            JournalCategory.RISK_VETO,
            JournalSeverity.ERROR,
            "EMERGENCY KILL SWITCH",
            "Halted scanning, disabled execution, and closed open demo contracts where permitted."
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
            "System controls restored to safe scan/monitor posture (Execution remains DISABLED)."
        )
    }

    fun closePosition(contractId: String) {
        if (storedConfig.value.connectionType == ConnectionType.DERIV_WEBSOCKET) {
            derivClient.closeContractEmergency(contractId)
        } else if (accountTelemetry.value.isVirtual) {
            contractId.toLongOrNull()?.let { ticket ->
                scope.launch {
                    bridgeClient.closePosition(ticket)
                    bridgeClient.syncAllOnce()
                }
            }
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
                "${report.totalTrades} trades across ${report.candleCount} real candles • OOS Win ${String.format(Locale.US, "%.1f%%", report.outOfSampleWinRatePct)}"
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
        aiAnalysisJob?.cancel()
        aiAnalysisJob = scope.launch {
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

    private fun sha256Short(value: String): String {
        if (value.isEmpty()) return "empty"
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
