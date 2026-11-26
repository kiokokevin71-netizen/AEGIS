package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AegisRepository
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AgentProposal
import com.example.domain.model.AiInsightState
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.BacktestReport
import com.example.domain.model.ClosedTrade
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.DailyPerformanceBucket
import com.example.domain.model.ExecutionMode
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketQuote
import com.example.domain.model.OpenPosition
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.domain.model.ScannedSignal
import com.example.security.StoredConnectionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    val closedTrades: List<ClosedTrade> = emptyList(),
    val scannedSignals: List<ScannedSignal> = emptyList(),
    val analytics: AnalyticsSummary = AnalyticsSummary(),
    val trailing7Days: List<DailyPerformanceBucket> = emptyList(),
    val selectedDayKey: String? = null,
    val selectedChartTimeframe: String = "M1",
    val journalEntries: List<JournalEntry> = emptyList(),
    val backtestReport: BacktestReport? = null,
    val aiInsightState: AiInsightState = AiInsightState.Idle,
    val searchQuery: String = ""
)

class AegisViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = AegisRepository(application)

    private val _selectedDayKey = MutableStateFlow<String?>(null)
    private val _selectedTimeframe = MutableStateFlow("M1")
    private val _searchQuery = MutableStateFlow("")

    private val coreMarketFlow = combine(
        repository.storedConfig,
        repository.accountTelemetry,
        repository.marketQuote,
        repository.openPositions,
        repository.closedTrades
    ) { cfg, acc, quote, positions, trades ->
        CoreBundle(cfg, acc, quote, positions, trades)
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

    private val metaFlow = combine(
        _selectedDayKey,
        _selectedTimeframe,
        _searchQuery,
        repository.journalEntries,
        repository.backtestReport,
        repository.aiState,
        repository.scannedSignals
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        MetaBundle(
            selectedDayKey = arr[0] as String?,
            selectedTimeframe = arr[1] as String,
            searchQuery = arr[2] as String,
            journalEntries = arr[3] as List<JournalEntry>,
            backtestReport = arr[4] as BacktestReport?,
            aiState = arr[5] as AiInsightState,
            scannedSignals = arr[6] as List<ScannedSignal>
        )
    }

    val uiState: StateFlow<AegisUiState> = combine(
        coreMarketFlow,
        quantFlow,
        metaFlow
    ) { core, quant, meta ->
        val defaultToday = quant.trailing7Days.lastOrNull()?.dayKey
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
            closedTrades = core.trades,
            scannedSignals = meta.scannedSignals,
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

    fun connectMt5(
        login: String,
        password: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeBaseUrl: String,
        bridgeAuthToken: String
    ) {
        viewModelScope.launch {
            repository.connectMt5(
                login = login,
                password = password,
                broker = broker,
                server = server,
                symbol = symbol,
                lotSize = lotSize,
                bridgeBaseUrl = bridgeBaseUrl,
                bridgeAuthToken = bridgeAuthToken
            )
        }
    }

    fun updateAutomationSettings(
        autoExecuteEnabled: Boolean? = null,
        allowLiveMt5AutoExecute: Boolean? = null,
        chartScannerEnabled: Boolean? = null,
        autoShareSignalsEnabled: Boolean? = null,
        signalWebhookUrl: String? = null
    ) {
        viewModelScope.launch {
            repository.updateAutomationSettings(
                autoExecuteEnabled = autoExecuteEnabled,
                allowLiveMt5AutoExecute = allowLiveMt5AutoExecute,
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

    fun disconnectAccount() {
        viewModelScope.launch {
            repository.disconnectAndClear()
        }
    }

    fun reconnect() {
        repository.reconnect()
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

    private data class CoreBundle(
        val cfg: StoredConnectionConfig,
        val acc: AccountTelemetry,
        val quote: MarketQuote,
        val positions: List<OpenPosition>,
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

    private data class MetaBundle(
        val selectedDayKey: String?,
        val selectedTimeframe: String,
        val searchQuery: String,
        val journalEntries: List<JournalEntry>,
        val backtestReport: BacktestReport?,
        val aiState: AiInsightState,
        val scannedSignals: List<ScannedSignal>
    )
}
