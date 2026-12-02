package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.remote.AuthRepository
import com.example.data.remote.FirestoreSyncRepository
import com.example.data.repository.AegisRepository
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AegisAlert
import com.example.domain.model.AgentProposal
import com.example.domain.model.AiInsightState
import com.example.domain.model.AlertDateFilter
import com.example.domain.model.AlertsFilterState
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.BacktestReport
import com.example.domain.model.BridgeConnectionCheckResult
import com.example.domain.model.BridgeConnectionSnapshot
import com.example.domain.model.BridgeDiagnostics
import com.example.domain.model.ClosedTrade
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.DailyPerformanceBucket
import com.example.domain.model.DrawdownSample
import com.example.domain.model.ExecutionMode
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketQuote
import com.example.domain.model.OpenPosition
import com.example.domain.model.PendingOrder
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalsFilterState
import com.example.domain.model.StreamConnectionState
import com.example.security.StoredConnectionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneOffset

data class AegisUiState(
    val config: StoredConnectionConfig = StoredConnectionConfig(),
    val account: AccountTelemetry = AccountTelemetry(),
    val executionMode: ExecutionMode = ExecutionMode.PAPER_MODE,
    val quote: MarketQuote = MarketQuote(),
    val proposals: List<AgentProposal> = emptyList(),
    val coordinator: CoordinatorDecision = CoordinatorDecision(),
    val adaptiveStop: AdaptiveStopTelemetry = AdaptiveStopTelemetry(),
    val riskStatus: RiskStatus = RiskStatus(),
    val openPositions: List<OpenPosition> = emptyList(),
    val pendingOrders: List<PendingOrder> = emptyList(),
    val closedTrades: List<ClosedTrade> = emptyList(),
    val scannedSignals: List<ScannedSignal> = emptyList(),
    val archivedSignals: List<ScannedSignal> = emptyList(),
    val filteredSignals: List<ScannedSignal> = emptyList(),
    val signalsFilter: SignalsFilterState = SignalsFilterState(),
    val selectedSignalDetail: ScannedSignal? = null,
    val alerts: List<AegisAlert> = emptyList(),
    val filteredAlerts: List<AegisAlert> = emptyList(),
    val alertsFilter: AlertsFilterState = AlertsFilterState(),
    val unreadAlertCount: Int = 0,
    val criticalUnreadAlertCount: Int = 0,
    val streamState: StreamConnectionState = StreamConnectionState.DISCONNECTED,
    val isLoadingSignalsAlerts: Boolean = false,
    val signalsAlertsError: String? = null,
    val drawdownHistory: List<DrawdownSample> = emptyList(),
    val bridgeDiagnostics: BridgeDiagnostics? = null,
    val bridgeConnectionSnapshot: BridgeConnectionSnapshot = BridgeConnectionSnapshot(),
    val connectionCheckResult: BridgeConnectionCheckResult? = null,
    val isTestingConnection: Boolean = false,
    val controlFeedback: String? = null,
    val instrumentSwitchFeedback: String? = null,
    val analytics: AnalyticsSummary = AnalyticsSummary(),
    val trailing7Days: List<DailyPerformanceBucket> = emptyList(),
    val selectedDayKey: String? = null,
    val selectedChartTimeframe: String = "M1",
    val journalEntries: List<JournalEntry> = emptyList(),
    val backtestReport: BacktestReport? = null,
    val aiInsightState: AiInsightState = AiInsightState.Idle,
    val searchQuery: String = ""
)

class AegisViewModel @JvmOverloads constructor(
    application: Application,
    private val authRepository: AuthRepository? = null,
    firestoreSync: FirestoreSyncRepository? = null,
    activeUid: String? = null
) : AndroidViewModel(application) {

    private val repository = AegisRepository(
        context = application,
        firestoreSync = firestoreSync,
        initialUid = activeUid
    )

    private val _selectedDayKey = MutableStateFlow<String?>(null)
    private val _selectedTimeframe = MutableStateFlow("M1")
    private val _searchQuery = MutableStateFlow("")
    private val _controlFeedback = MutableStateFlow<String?>(null)
    private val _instrumentSwitchFeedback = MutableStateFlow<String?>(null)
    private val _signalsFilter = MutableStateFlow(SignalsFilterState())
    private val _alertsFilter = MutableStateFlow(AlertsFilterState())
    private val _selectedSignalId = MutableStateFlow<String?>(null)
    private val _fetchedSignalDetail = MutableStateFlow<ScannedSignal?>(null)
    private val _isLoadingSignalsAlerts = MutableStateFlow(false)
    private val _signalsAlertsError = MutableStateFlow<String?>(null)

    private val coreMarketFlow = combine(
        repository.storedConfig,
        repository.accountTelemetry,
        repository.marketQuote,
        repository.openPositions,
        repository.pendingOrders,
        repository.closedTrades
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        CoreBundle(
            cfg = arr[0] as StoredConnectionConfig,
            acc = arr[1] as AccountTelemetry,
            quote = arr[2] as MarketQuote,
            positions = arr[3] as List<OpenPosition>,
            pendingOrders = arr[4] as List<PendingOrder>,
            trades = arr[5] as List<ClosedTrade>
        )
    }

    private val quantFlow = combine(
        repository.agentProposals,
        repository.coordinatorDecision,
        repository.adaptiveStopTelemetry,
        repository.riskStatus,
        repository.analyticsSummary,
        repository.trailing7DayBuckets
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        QuantBundle(
            proposals = arr[0] as List<AgentProposal>,
            coordinator = arr[1] as CoordinatorDecision,
            adaptiveStop = arr[2] as AdaptiveStopTelemetry,
            riskStatus = arr[3] as RiskStatus,
            analytics = arr[4] as AnalyticsSummary,
            trailing7Days = arr[5] as List<DailyPerformanceBucket>
        )
    }

    private val bridgeStatusFlow = combine(
        repository.bridgeDiagnostics,
        repository.bridgeConnectionSnapshot,
        repository.connectionCheckResult,
        repository.isTestingConnection,
        _controlFeedback,
        repository.drawdownHistory
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        BridgeBundle(
            diagnostics = arr[0] as BridgeDiagnostics?,
            connectionSnapshot = arr[1] as BridgeConnectionSnapshot,
            checkResult = arr[2] as BridgeConnectionCheckResult?,
            isTesting = arr[3] as Boolean,
            controlFeedback = arr[4] as String?,
            drawdownHistory = arr[5] as List<DrawdownSample>
        )
    }

    private val metaFlow = combine(
        _selectedDayKey,
        _selectedTimeframe,
        _searchQuery,
        repository.journalEntries,
        repository.backtestReport,
        repository.aiState,
        repository.scannedSignals,
        repository.archivedSignals,
        _instrumentSwitchFeedback
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        MetaBundle(
            selectedDayKey = arr[0] as String?,
            selectedTimeframe = arr[1] as String,
            searchQuery = arr[2] as String,
            journalEntries = arr[3] as List<JournalEntry>,
            backtestReport = arr[4] as BacktestReport?,
            aiState = arr[5] as AiInsightState,
            scannedSignals = arr[6] as List<ScannedSignal>,
            archivedSignals = arr[7] as List<ScannedSignal>,
            instrumentSwitchFeedback = arr[8] as String?
        )
    }

    private val signalsAlertsFlow = combine(
        _signalsFilter,
        _selectedSignalId,
        _fetchedSignalDetail,
        repository.alerts,
        _alertsFilter,
        repository.unreadAlertCount,
        repository.criticalUnreadAlertCount,
        repository.streamState,
        _isLoadingSignalsAlerts,
        _signalsAlertsError
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        SignalsAlertsBundle(
            signalsFilter = arr[0] as SignalsFilterState,
            selectedSignalId = arr[1] as String?,
            fetchedDetail = arr[2] as ScannedSignal?,
            alerts = arr[3] as List<AegisAlert>,
            alertsFilter = arr[4] as AlertsFilterState,
            unreadAlertCount = arr[5] as Int,
            criticalUnreadAlertCount = arr[6] as Int,
            streamState = arr[7] as StreamConnectionState,
            isLoading = arr[8] as Boolean,
            error = arr[9] as String?
        )
    }

    val uiState: StateFlow<AegisUiState> = combine(
        coreMarketFlow,
        quantFlow,
        bridgeStatusFlow,
        metaFlow,
        signalsAlertsFlow
    ) { core, quant, bridge, meta, sa ->
        val defaultToday = quant.trailing7Days.lastOrNull()?.dayKey
        val filteredSigs = filterSignals(meta.scannedSignals, sa.signalsFilter)
        val filteredAlerts = filterAlerts(sa.alerts, sa.alertsFilter)
        val detail = sa.selectedSignalId?.let { targetId ->
            meta.scannedSignals.firstOrNull { it.id == targetId }
                ?: sa.fetchedDetail?.takeIf { it.id == targetId }
        }
        AegisUiState(
            config = core.cfg,
            account = core.acc,
            executionMode = repository.resolveExecutionMode(core.acc, core.cfg),
            quote = core.quote,
            proposals = quant.proposals,
            coordinator = quant.coordinator,
            adaptiveStop = quant.adaptiveStop,
            riskStatus = quant.riskStatus,
            openPositions = core.positions,
            pendingOrders = core.pendingOrders,
            closedTrades = core.trades,
            scannedSignals = meta.scannedSignals,
            archivedSignals = meta.archivedSignals,
            filteredSignals = filteredSigs,
            signalsFilter = sa.signalsFilter,
            selectedSignalDetail = detail,
            alerts = sa.alerts,
            filteredAlerts = filteredAlerts,
            alertsFilter = sa.alertsFilter,
            unreadAlertCount = sa.unreadAlertCount,
            criticalUnreadAlertCount = sa.criticalUnreadAlertCount,
            streamState = sa.streamState,
            isLoadingSignalsAlerts = sa.isLoading,
            signalsAlertsError = sa.error,
            drawdownHistory = bridge.drawdownHistory,
            bridgeDiagnostics = bridge.diagnostics,
            bridgeConnectionSnapshot = bridge.connectionSnapshot,
            connectionCheckResult = bridge.checkResult,
            isTestingConnection = bridge.isTesting,
            controlFeedback = bridge.controlFeedback,
            instrumentSwitchFeedback = meta.instrumentSwitchFeedback,
            analytics = quant.analytics,
            trailing7Days = quant.trailing7Days,
            selectedDayKey = meta.selectedDayKey ?: defaultToday,
            selectedChartTimeframe = meta.selectedTimeframe,
            journalEntries = meta.journalEntries,
            backtestReport = meta.backtestReport,
            aiInsightState = meta.aiState,
            searchQuery = meta.searchQuery
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), AegisUiState())

    fun connectDeriv(appId: String, apiToken: String) {
        viewModelScope.launch {
            repository.connectDeriv(appId, apiToken)
        }
    }

    fun connectBridge(baseUrl: String, authToken: String) {
        viewModelScope.launch {
            repository.connectBridge(baseUrl, authToken)
        }
    }

    fun testBridgeConnection(baseUrl: String, authToken: String) {
        viewModelScope.launch {
            _controlFeedback.value = null
            repository.testBridgeConnection(baseUrl, authToken)
        }
    }

    fun saveAndConnectBridgeSettings(
        login: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeBaseUrl: String,
        bridgeAuthToken: String
    ) {
        viewModelScope.launch {
            _controlFeedback.value = null
            _instrumentSwitchFeedback.value = null
            repository.saveAndConnectBridgeSettings(
                login = login,
                broker = broker,
                server = server,
                symbol = symbol,
                lotSize = lotSize,
                bridgeBaseUrl = bridgeBaseUrl,
                bridgeAuthToken = bridgeAuthToken
            )
        }
    }

    fun selectTradingInstrument(instrument: String) {
        viewModelScope.launch {
            _instrumentSwitchFeedback.value = null
            val res = repository.selectTradingInstrument(instrument)
            _instrumentSwitchFeedback.value = res.fold(
                onSuccess = { it },
                onFailure = { it.message ?: "Instrument switch rejected." }
            )
        }
    }

    fun startBridgeScanning() {
        viewModelScope.launch {
            val res = repository.startBridgeScanning()
            _controlFeedback.value = res.fold(
                onSuccess = { it },
                onFailure = { "Scan failed: ${it.message}" }
            )
        }
    }

    fun stopBridgeScanning() {
        viewModelScope.launch {
            val res = repository.stopBridgeScanning()
            _controlFeedback.value = res.fold(
                onSuccess = { it },
                onFailure = { "Stop failed: ${it.message}" }
            )
        }
    }

    fun authorizeDemoExecution() {
        viewModelScope.launch {
            val res = repository.authorizeDemoExecution()
            _controlFeedback.value = res.fold(
                onSuccess = { "DEMO_ONLY execution authorized." },
                onFailure = { "Authorization rejected: ${it.message}" }
            )
        }
    }

    fun disableBridgeExecution() {
        viewModelScope.launch {
            val res = repository.disableBridgeExecution()
            _controlFeedback.value = res.fold(
                onSuccess = { "Execution disabled safely." },
                onFailure = { "Disable failed: ${it.message}" }
            )
        }
    }

    fun updateAutomationSettings(
        chartScannerEnabled: Boolean? = null,
        autoShareSignalsEnabled: Boolean? = null,
        signalWebhookUrl: String? = null
    ) {
        viewModelScope.launch {
            repository.updateAutomationSettings(
                chartScannerEnabled = chartScannerEnabled,
                autoShareSignalsEnabled = autoShareSignalsEnabled,
                signalWebhookUrl = signalWebhookUrl
            )
        }
    }

    fun scanChartNow(timeframe: String = uiState.value.selectedChartTimeframe): ScannedSignal? {
        return repository.scanChartNow(timeframe)
    }

    fun formatSignalShareText(signal: ScannedSignal): String {
        return repository.formatSignalShareText(signal)
    }

    fun refreshSignalsAndAlerts() {
        viewModelScope.launch {
            _isLoadingSignalsAlerts.value = true
            _signalsAlertsError.value = null
            val res = repository.refreshSignalsAndAlerts()
            if (res.isFailure) {
                _signalsAlertsError.value = res.exceptionOrNull()?.message ?: "Unable to refresh signals and alerts."
            }
            _isLoadingSignalsAlerts.value = false
        }
    }

    fun openSignalDetail(signalId: String) {
        if (_fetchedSignalDetail.value?.id != signalId) {
            _fetchedSignalDetail.value = null
        }
        _selectedSignalId.value = signalId
        viewModelScope.launch {
            repository.loadSignalDetail(signalId).onSuccess { detail ->
                if (_selectedSignalId.value == signalId) {
                    _fetchedSignalDetail.value = detail
                }
            }
        }
    }

    fun closeSignalDetail() {
        _selectedSignalId.value = null
    }

    fun updateSignalsFilter(filter: SignalsFilterState) {
        _signalsFilter.value = filter
    }

    fun updateAlertsFilter(filter: AlertsFilterState) {
        _alertsFilter.value = filter
    }

    fun acknowledgeAlert(alertId: String) {
        viewModelScope.launch {
            repository.acknowledgeAlert(alertId)
        }
    }

    fun acknowledgeAllAlerts() {
        viewModelScope.launch {
            repository.acknowledgeAllAlerts()
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authRepository?.signOut {
                repository.detachFirestoreSync()
            }
        }
    }

    fun disconnectAccount() {
        viewModelScope.launch {
            _controlFeedback.value = null
            _instrumentSwitchFeedback.value = null
            repository.disconnectAndClear()
        }
    }

    fun reconnect() {
        repository.reconnect()
    }

    fun setBackgroundMonitoringEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setBackgroundMonitoringEnabled(enabled)
        }
    }

    fun refreshAccountData() {
        repository.refreshAccountData()
    }

    fun setExecutionSafety(paperMode: Boolean, demoArmed: Boolean) {
        viewModelScope.launch {
            repository.updateExecutionSafety(paperMode, demoArmed)
        }
    }

    fun toggleAgentsPaused() {
        viewModelScope.launch {
            repository.setAgentsPaused(!uiState.value.config.agentsPaused)
        }
    }

    fun toggleStopNewEntries() {
        viewModelScope.launch {
            repository.setNewEntriesStopped(!uiState.value.config.newEntriesStopped)
        }
    }

    fun triggerKillSwitch() {
        viewModelScope.launch {
            repository.triggerEmergencyKillSwitch()
        }
    }

    fun resetKillSwitch() {
        viewModelScope.launch {
            repository.resetKillSwitch()
        }
    }

    fun closePosition(contractId: String) {
        repository.closePosition(contractId)
    }

    fun updateRiskConfig(config: RiskConfig) {
        viewModelScope.launch {
            repository.updateRiskConfig(config)
        }
    }

    fun selectPerformanceDay(dayKey: String) {
        _selectedDayKey.value = dayKey
    }

    fun selectChartTimeframe(timeframe: String) {
        _selectedTimeframe.value = timeframe
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun runWalkForwardBacktest(timeframe: String = uiState.value.selectedChartTimeframe) {
        repository.runWalkForwardBacktest(timeframe)
    }

    fun requestGeminiBriefing() {
        val s = uiState.value
        repository.requestGeminiBriefing(
            proposals = s.proposals,
            coordinator = s.coordinator,
            riskStatus = s.riskStatus,
            stopTelemetry = s.adaptiveStop,
            analytics = s.analytics
        )
    }

    fun clearJournal() {
        viewModelScope.launch {
            repository.clearJournal()
        }
    }

    override fun onCleared() {
        repository.detachFirestoreSync()
        super.onCleared()
    }

    private data class CoreBundle(
        val cfg: StoredConnectionConfig,
        val acc: AccountTelemetry,
        val quote: MarketQuote,
        val positions: List<OpenPosition>,
        val pendingOrders: List<PendingOrder>,
        val trades: List<ClosedTrade>
    )

    private data class QuantBundle(
        val proposals: List<AgentProposal>,
        val coordinator: CoordinatorDecision,
        val adaptiveStop: AdaptiveStopTelemetry,
        val riskStatus: RiskStatus,
        val analytics: AnalyticsSummary,
        val trailing7Days: List<DailyPerformanceBucket>
    )

    private data class BridgeBundle(
        val diagnostics: BridgeDiagnostics?,
        val connectionSnapshot: BridgeConnectionSnapshot,
        val checkResult: BridgeConnectionCheckResult?,
        val isTesting: Boolean,
        val controlFeedback: String?,
        val drawdownHistory: List<DrawdownSample>
    )

    private data class MetaBundle(
        val selectedDayKey: String?,
        val selectedTimeframe: String,
        val searchQuery: String,
        val journalEntries: List<JournalEntry>,
        val backtestReport: BacktestReport?,
        val aiState: AiInsightState,
        val scannedSignals: List<ScannedSignal>,
        val archivedSignals: List<ScannedSignal>,
        val instrumentSwitchFeedback: String?
    )

    private data class SignalsAlertsBundle(
        val signalsFilter: SignalsFilterState,
        val selectedSignalId: String?,
        val fetchedDetail: ScannedSignal?,
        val alerts: List<AegisAlert>,
        val alertsFilter: AlertsFilterState,
        val unreadAlertCount: Int,
        val criticalUnreadAlertCount: Int,
        val streamState: StreamConnectionState,
        val isLoading: Boolean,
        val error: String?
    )

    companion object {
        fun factory(
            application: Application,
            authRepository: AuthRepository,
            firestoreSync: FirestoreSyncRepository,
            activeUid: String
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AegisViewModel(
                    application = application,
                    authRepository = authRepository,
                    firestoreSync = firestoreSync,
                    activeUid = activeUid
                ) as T
            }
        }

        fun filterSignals(
            signals: List<ScannedSignal>,
            filter: SignalsFilterState
        ): List<ScannedSignal> {
            return signals.filter { sig ->
                val matchSym = filter.symbol.isNullOrBlank() || sig.symbol.equals(filter.symbol, ignoreCase = true)
                val matchDir = filter.direction == null || sig.direction == filter.direction
                val matchTf = filter.timeframe.isNullOrBlank() || sig.timeframe.equals(filter.timeframe, ignoreCase = true)
                val matchStatus = filter.status == null || sig.status == filter.status
                matchSym && matchDir && matchTf && matchStatus
            }
        }

        fun filterAlerts(
            alerts: List<AegisAlert>,
            filter: AlertsFilterState,
            nowEpochSec: Long = System.currentTimeMillis() / 1000L
        ): List<AegisAlert> {
            val todayPrefix = Instant.ofEpochSecond(nowEpochSec)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .toString()
            return alerts.filter { alert ->
                val matchCat = filter.category == null || alert.category == filter.category
                val matchSev = filter.severity == null || alert.severity == filter.severity
                val matchSym = filter.symbol.isNullOrBlank() || (alert.symbol?.equals(filter.symbol, ignoreCase = true) == true)
                val matchAck = !filter.unacknowledgedOnly || !alert.acknowledged
                val matchDate = when (filter.dateFilter) {
                    AlertDateFilter.ALL -> true
                    AlertDateFilter.TODAY -> alert.createdUtc.startsWith(todayPrefix) ||
                        Instant.ofEpochSecond(alert.createdEpochSec).atZone(ZoneOffset.UTC).toLocalDate().toString() == todayPrefix
                    AlertDateFilter.LAST_24H -> alert.createdEpochSec >= nowEpochSec - 86_400L
                    AlertDateFilter.LAST_7D -> alert.createdEpochSec >= nowEpochSec - (7L * 86_400L)
                }
                matchCat && matchSev && matchSym && matchAck && matchDate
            }
        }
    }
}
