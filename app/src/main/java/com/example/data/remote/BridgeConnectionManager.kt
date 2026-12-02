package com.example.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.domain.model.BridgeConnectionSnapshot
import com.example.domain.model.BridgeConnectionState
import com.example.domain.model.BridgeDiagnostics
import com.example.domain.model.ConnectionType
import com.example.domain.model.StreamConnectionState
import com.example.security.StoredConnectionConfig
import com.example.security.TokenCryptoStore
import com.example.service.BridgeMonitorForegroundService
import com.example.worker.BridgeRecoveryWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

enum class BackgroundRecoveryOutcome {
    HEALTHY_OR_NOOP,
    RECOVERED,
    TRANSIENT_FAILURE,
    AUTH_FAILURE
}

/**
 * Application-scoped persistent connection supervisor for the Windows AEGIS MT5 Bridge.
 *
 * Lifecycle & authority invariants:
 * - Independent of Activity, Navigation, and ViewModel lifecycle; owns a single shared AegisBridgeClient.
 * - Windows AEGIS Bridge on port 8000 remains the sole MT5 execution authority.
 * - Automatically reloads Keystore-encrypted credentials on startup and restores connection state.
 * - Checks /health on app resume and network restoration; never duplicates concurrent connection loops.
 * - Uses exponential backoff (2s, 5s, 10s, 20s, 30s) and halts immediately on HTTP 401/403 auth failures.
 * - Never logs or exposes the bearer token in diagnostics or UI messages.
 */
class BridgeConnectionManager(
    context: Context,
    val cryptoStore: TokenCryptoStore,
    val bridgeClient: AegisBridgeClient = AegisBridgeClient(),
    private val enableSystemCallbacks: Boolean = true,
    private val backoffScheduleMs: List<Long> = DEFAULT_BACKOFF_MS,
    private val healthyKeepAliveIntervalMs: Long = 10_000L
) {

    companion object {
        private const val TAG = "BridgeConnManager"
        private const val RECOVERY_WORK_NAME = "aegis_bridge_recovery_work"
        val DEFAULT_BACKOFF_MS = listOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L)
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val checkMutex = Mutex()

    private val _snapshot = MutableStateFlow(BridgeConnectionSnapshot())
    val snapshot: StateFlow<BridgeConnectionSnapshot> = _snapshot.asStateFlow()

    @Volatile private var started = false
    @Volatile private var isAppInForeground = true
    @Volatile private var lastConfig: StoredConnectionConfig = StoredConnectionConfig()
    @Volatile private var lastConnectedSignature: String? = null
    @Volatile private var startupAutomationSynced: Boolean = false
    @Volatile private var operatorDisabledExecution: Boolean = false
    @Volatile private var reconnectLoopJob: Job? = null
    @Volatile private var keepAliveJob: Job? = null
    @Volatile private var networkCallbackRegistered = false

    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            onNetworkAvailable()
        }

        override fun onLost(network: Network) {
            if (!isNetworkCurrentlyAvailable()) {
                onNetworkLost()
            }
        }

        override fun onUnavailable() {
            onNetworkLost()
        }
    }

    fun initialize() {
        if (started) return
        started = true

        if (enableSystemCallbacks) {
            registerNetworkCallbackSafe()
        }

        scope.launch {
            bridgeClient.lastHeartbeatEpochMs.collect { hb ->
                if (hb != null && _snapshot.value.state == BridgeConnectionState.CONNECTED) {
                    _snapshot.value = _snapshot.value.copy(lastHeartbeatEpochMs = hb)
                }
            }
        }

        scope.launch {
            cryptoStore.configFlow.collect { cfg ->
                // Preserve direct connectWithConfig() overrides if DataStore is still blank
                if (cfg.bridgeBaseUrl.isBlank() && lastConfig.bridgeBaseUrl.isNotBlank()) {
                    return@collect
                }
                lastConfig = cfg
                handleConfigUpdate(cfg)
            }
        }
    }

    private suspend fun handleConfigUpdate(cfg: StoredConnectionConfig) {
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE) {
            pauseForNonBridgeMode()
            return
        }

        if (cfg.bridgeBaseUrl.isBlank()) {
            stopLoopsOnly()
            lastConnectedSignature = null
            _snapshot.value = BridgeConnectionSnapshot(
                state = BridgeConnectionState.DISCONNECTED,
                statusMessage = "Windows Bridge URL not configured.",
                networkAvailable = _snapshot.value.networkAvailable,
                configuredUrl = ""
            )
            syncForegroundServiceState(cfg.backgroundMonitorEnabled, active = false)
            return
        }

        if (!cfg.bridgeSessionActive) {
            stopLoopsOnly()
            lastConnectedSignature = null
            _snapshot.value = _snapshot.value.copy(
                state = BridgeConnectionState.DISCONNECTED,
                statusMessage = "Disconnected by operator.",
                retryAttempt = 0,
                nextRetryDelaySec = null,
                configuredUrl = cfg.bridgeBaseUrl
            )
            syncForegroundServiceState(enabled = false, active = false)
            return
        }

        val sig = buildConfigSignature(cfg)
        if (sig != lastConnectedSignature) {
            lastConnectedSignature = sig
            connectWithConfig(cfg, resetAuthFailure = true)
        } else if (cfg.backgroundMonitorEnabled) {
            syncForegroundServiceState(enabled = true, active = true)
        }
    }

    suspend fun connectWithConfig(
        cfg: StoredConnectionConfig,
        resetAuthFailure: Boolean = true
    ): Boolean = connectMutex.withLock {
        val newSig = buildConfigSignature(cfg)
        if (newSig != lastConnectedSignature) {
            startupAutomationSynced = false
        }
        lastConfig = cfg
        lastConnectedSignature = newSig
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE || !cfg.bridgeSessionActive || cfg.bridgeBaseUrl.isBlank()) {
            return@withLock false
        }

        val prep = bridgeClient.prepareManagedConnection(
            url = cfg.bridgeBaseUrl,
            bearerToken = cfg.bridgeAuthToken,
            expectedBroker = cfg.mt5Broker,
            expectedServer = cfg.mt5Server,
            symbol = cfg.mt5Symbol
        )
        if (prep.isFailure) {
            val errMsg = AegisBridgeClient.redactSecret(
                prep.exceptionOrNull()?.message ?: "Invalid Bridge URL",
                cfg.bridgeAuthToken
            )
            stopLoopsOnly()
            _snapshot.value = _snapshot.value.copy(
                state = BridgeConnectionState.DISCONNECTED,
                statusMessage = errMsg,
                retryAttempt = 0,
                nextRetryDelaySec = null,
                configuredUrl = cfg.bridgeBaseUrl
            )
            return@withLock false
        }

        if (cfg.bridgeAuthToken.isBlank()) {
            stopLoopsOnly()
            _snapshot.value = _snapshot.value.copy(
                state = BridgeConnectionState.AUTHENTICATION_FAILED,
                statusMessage = "Bridge Bearer Token is required. Enter token in Settings.",
                retryAttempt = 0,
                nextRetryDelaySec = null,
                configuredUrl = cfg.bridgeBaseUrl
            )
            return@withLock false
        }

        if (_snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED && !resetAuthFailure) {
            return@withLock false
        }

        _snapshot.value = _snapshot.value.copy(
            state = BridgeConnectionState.CONNECTING,
            statusMessage = "Connecting to Windows Bridge at ${cfg.bridgeBaseUrl}...",
            retryAttempt = 0,
            nextRetryDelaySec = null,
            configuredUrl = cfg.bridgeBaseUrl
        )

        val ok = performSingleHealthAndSync(triggerReconnectOnFailure = true)
        syncForegroundServiceState(cfg.backgroundMonitorEnabled, active = cfg.bridgeSessionActive)
        ok
    }

    fun manualReconnect() {
        scope.launch {
            val stored = runCatching { cryptoStore.configFlow.first() }.getOrNull()
            val cfg = if (stored != null && stored.bridgeBaseUrl.isNotBlank()) stored else lastConfig
            if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE || cfg.bridgeBaseUrl.isBlank()) {
                _snapshot.value = _snapshot.value.copy(
                    state = BridgeConnectionState.DISCONNECTED,
                    statusMessage = "Configure Windows Bridge URL and token before reconnecting."
                )
                return@launch
            }
            if (!cfg.bridgeSessionActive) {
                cryptoStore.updateBridgeSessionActive(true)
            }
            val updatedCfg = cfg.copy(bridgeSessionActive = true)
            lastConnectedSignature = buildConfigSignature(updatedCfg)
            connectWithConfig(updatedCfg, resetAuthFailure = true)
        }
    }

    suspend fun disconnectAndClearSession() {
        stopLoopsOnly()
        cancelRecoveryWork()
        lastConnectedSignature = null
        startupAutomationSynced = false
        operatorDisabledExecution = false
        bridgeClient.disconnect("Disconnected by operator")
        cryptoStore.clearCredentials()
        lastConfig = lastConfig.copy(
            derivApiToken = "",
            bridgeAuthToken = "",
            bridgeSessionActive = false
        )
        _snapshot.value = BridgeConnectionSnapshot(
            state = BridgeConnectionState.DISCONNECTED,
            statusMessage = "Disconnected by operator.",
            networkAvailable = _snapshot.value.networkAvailable,
            configuredUrl = lastConfig.bridgeBaseUrl
        )
        syncForegroundServiceState(enabled = false, active = false)
    }

    fun pauseForNonBridgeMode() {
        stopLoopsOnly()
        cancelRecoveryWork()
        lastConnectedSignature = null
        bridgeClient.disconnect("Switched to Deriv WebSocket mode")
        _snapshot.value = _snapshot.value.copy(
            state = BridgeConnectionState.DISCONNECTED,
            statusMessage = "Using Deriv WebSocket mode.",
            retryAttempt = 0,
            nextRetryDelaySec = null
        )
        syncForegroundServiceState(enabled = false, active = false)
    }

    /**
     * Triggered automatically when the app resumes or unlocks back into foreground.
     * - If healthy: verifies /health without tearing down active streams.
     * - If disconnected/reconnecting: automatically triggers reconnect without user action.
     */
    fun onAppResumed() {
        isAppInForeground = true
        scope.launch {
            val stored = runCatching { cryptoStore.configFlow.first() }.getOrNull()
            val cfg = if (stored != null && stored.bridgeBaseUrl.isNotBlank()) stored else lastConfig
            lastConfig = cfg
            if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE ||
                !cfg.bridgeSessionActive ||
                cfg.bridgeBaseUrl.isBlank()
            ) {
                return@launch
            }

            if (cfg.bridgeAuthToken.isBlank()) {
                _snapshot.value = _snapshot.value.copy(
                    state = BridgeConnectionState.AUTHENTICATION_FAILED,
                    statusMessage = "Bridge Bearer Token missing. Update credentials in Settings."
                )
                return@launch
            }

            val currentState = _snapshot.value.state
            if (currentState == BridgeConnectionState.AUTHENTICATION_FAILED) {
                // Do not auto-loop invalid auth until credentials change or operator taps Reconnect
                return@launch
            }

            if (!bridgeClient.hasCredentials()) {
                bridgeClient.prepareManagedConnection(
                    url = cfg.bridgeBaseUrl,
                    bearerToken = cfg.bridgeAuthToken,
                    expectedBroker = cfg.mt5Broker,
                    expectedServer = cfg.mt5Server,
                    symbol = cfg.mt5Symbol
                )
            }

            if (cfg.backgroundMonitorEnabled) {
                syncForegroundServiceState(enabled = true, active = true)
            }

            val healthCheckOk = verifyHealthThenRecoverIfNeeded(cfg)
            if (healthCheckOk) {
                cancelRecoveryWork()
                startKeepAliveLoop()
            }
        }
    }

    fun onAppBackgrounded() {
        isAppInForeground = false
        val cfg = lastConfig
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE || !cfg.bridgeSessionActive || cfg.bridgeBaseUrl.isBlank()) {
            return
        }
        val state = _snapshot.value.state
        if (state == BridgeConnectionState.RECONNECTING || state == BridgeConnectionState.DISCONNECTED) {
            scheduleBackgroundRecoveryWork()
        }
    }

    fun onNetworkLost() {
        val cfg = lastConfig
        _snapshot.value = _snapshot.value.copy(networkAvailable = false)
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE || !cfg.bridgeSessionActive || cfg.bridgeBaseUrl.isBlank()) {
            return
        }
        val state = _snapshot.value.state
        if (state == BridgeConnectionState.AUTHENTICATION_FAILED || state == BridgeConnectionState.DISCONNECTED) {
            return
        }
        bridgeClient.markStreamState(StreamConnectionState.RECONNECTING)
        _snapshot.value = _snapshot.value.copy(
            state = BridgeConnectionState.RECONNECTING,
            statusMessage = "Network connectivity lost. Waiting for network restoration...",
            networkAvailable = false
        )
        scheduleBackgroundRecoveryWork()
    }

    fun onNetworkAvailable() {
        _snapshot.value = _snapshot.value.copy(networkAvailable = true)
        val cfg = lastConfig
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE ||
            !cfg.bridgeSessionActive ||
            cfg.bridgeBaseUrl.isBlank() ||
            cfg.bridgeAuthToken.isBlank()
        ) {
            return
        }
        if (_snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED) {
            return
        }
        scope.launch {
            verifyHealthThenRecoverIfNeeded(cfg)
        }
    }

    suspend fun setBackgroundMonitoringEnabled(enabled: Boolean) {
        cryptoStore.updateBackgroundMonitorEnabled(enabled)
        lastConfig = lastConfig.copy(backgroundMonitorEnabled = enabled)
        syncForegroundServiceState(
            enabled = enabled,
            active = lastConfig.connectionType == ConnectionType.AEGIS_BRIDGE &&
                lastConfig.bridgeSessionActive &&
                lastConfig.bridgeBaseUrl.isNotBlank()
        )
    }

    fun markOperatorExecutionControl(enabled: Boolean) {
        operatorDisabledExecution = !enabled
        startupAutomationSynced = true
    }

    /**
     * Executed by WorkManager [BridgeRecoveryWorker] when deferrable network/background recovery runs.
     */
    suspend fun performBackgroundRecoveryCheck(): BackgroundRecoveryOutcome {
        val stored = runCatching { cryptoStore.configFlow.first() }.getOrNull()
        val cfg = if (stored != null && stored.bridgeBaseUrl.isNotBlank()) stored else lastConfig
        lastConfig = cfg
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE ||
            !cfg.bridgeSessionActive ||
            cfg.bridgeBaseUrl.isBlank()
        ) {
            return BackgroundRecoveryOutcome.HEALTHY_OR_NOOP
        }
        if (cfg.bridgeAuthToken.isBlank()) {
            _snapshot.value = _snapshot.value.copy(
                state = BridgeConnectionState.AUTHENTICATION_FAILED,
                statusMessage = "Bridge Bearer Token is missing."
            )
            return BackgroundRecoveryOutcome.AUTH_FAILURE
        }
        if (_snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED) {
            return BackgroundRecoveryOutcome.AUTH_FAILURE
        }

        bridgeClient.prepareManagedConnection(
            url = cfg.bridgeBaseUrl,
            bearerToken = cfg.bridgeAuthToken,
            expectedBroker = cfg.mt5Broker,
            expectedServer = cfg.mt5Server,
            symbol = cfg.mt5Symbol
        )

        val ok = performSingleHealthAndSync(triggerReconnectOnFailure = false)
        return when {
            _snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED -> BackgroundRecoveryOutcome.AUTH_FAILURE
            ok -> BackgroundRecoveryOutcome.RECOVERED
            else -> BackgroundRecoveryOutcome.TRANSIENT_FAILURE
        }
    }

    private suspend fun verifyHealthThenRecoverIfNeeded(cfg: StoredConnectionConfig): Boolean {
        val currentState = _snapshot.value.state
        if (currentState == BridgeConnectionState.CONNECTED) {
            // Fast /health probe first so healthy connections are never unnecessarily reset
            val healthRes = bridgeClient.checkHealth(cfg.bridgeBaseUrl)
            if (healthRes.isSuccess) {
                val health = healthRes.getOrThrow()
                val now = System.currentTimeMillis()
                bridgeClient.ensureLiveWebSocketOpen()
                val syncRes = bridgeClient.syncManagedOnce()
                if (syncRes.isFailure && syncRes.exceptionOrNull() is BridgeAuthException) {
                    transitionToAuthFailed(syncRes.exceptionOrNull() as BridgeAuthException, cfg.bridgeAuthToken)
                    return false
                }
                _snapshot.value = _snapshot.value.copy(
                    state = BridgeConnectionState.CONNECTED,
                    lastHeartbeatEpochMs = now,
                    lastHealthCheckEpochMs = now,
                    mt5Connected = health.mt5Connected,
                    brokerVerified = health.brokerVerified,
                    isDemo = health.isDemoAccount,
                    statusMessage = if (health.mt5Connected) {
                        "Bridge healthy • MT5 connected"
                    } else {
                        "Bridge connected • MT5 terminal disconnected (${health.lastError ?: "Open MetaTrader 5"})"
                    },
                    retryAttempt = 0,
                    nextRetryDelaySec = null,
                    consecutiveFailures = 0
                )
                return true
            }
        }

        // Either previously disconnected/reconnecting, or /health failed -> run full managed recovery
        return performSingleHealthAndSync(triggerReconnectOnFailure = true)
    }

    /**
     * Executes a single guarded health + auth + telemetry check.
     * Single-flight [checkMutex] guarantees duplicate concurrent checks never collide.
     */
    suspend fun performSingleHealthAndSync(triggerReconnectOnFailure: Boolean = true): Boolean = checkMutex.withLock {
        val cfg = lastConfig
        if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE || !cfg.bridgeSessionActive || cfg.bridgeBaseUrl.isBlank()) {
            return@withLock false
        }
        val now = System.currentTimeMillis()
        if (!bridgeClient.hasCredentials()) {
            bridgeClient.prepareManagedConnection(
                url = cfg.bridgeBaseUrl,
                bearerToken = cfg.bridgeAuthToken,
                expectedBroker = cfg.mt5Broker,
                expectedServer = cfg.mt5Server,
                symbol = cfg.mt5Symbol
            )
        }

        val healthRes = bridgeClient.checkHealth(cfg.bridgeBaseUrl)
        if (healthRes.isFailure) {
            val errMsg = AegisBridgeClient.redactSecret(
                healthRes.exceptionOrNull()?.message ?: "Windows Bridge unreachable",
                cfg.bridgeAuthToken
            )
            handleTransientFailure(errMsg, now, triggerReconnectOnFailure)
            return@withLock false
        }

        val syncRes = bridgeClient.syncManagedOnce()
        if (syncRes.isFailure) {
            val err = syncRes.exceptionOrNull()
            if (err is BridgeAuthException) {
                transitionToAuthFailed(err, cfg.bridgeAuthToken)
                return@withLock false
            }
            val msg = AegisBridgeClient.redactSecret(err?.message ?: "Bridge sync failed", cfg.bridgeAuthToken)
            handleTransientFailure(msg, now, triggerReconnectOnFailure)
            return@withLock false
        }

        var diag: BridgeDiagnostics = syncRes.getOrThrow()
        if (diag.selectedInstrument != cfg.mt5Symbol || diag.instrumentLockGeneration != cfg.instrumentLockGeneration) {
            cryptoStore.updateSelectedInstrument(diag.selectedInstrument, diag.instrumentLockGeneration)
            lastConfig = cfg.copy(
                mt5Symbol = diag.selectedInstrument,
                instrumentLockGeneration = diag.instrumentLockGeneration
            )
            lastConnectedSignature = buildConfigSignature(lastConfig)
        }
        if (!startupAutomationSynced &&
            !operatorDisabledExecution &&
            diag.mt5Connected &&
            diag.brokerVerified &&
            diag.serverVerified &&
            diag.demoVerified
        ) {
            val wantScan = cfg.chartScannerEnabled && !cfg.killSwitchActive
            val wantExec = !cfg.paperMode && cfg.demoArmed && !cfg.killSwitchActive && !cfg.newEntriesStopped
            val needsScanStart = wantScan && !diag.scanningEnabled
            val needsExecStart = wantExec && !diag.executionEnabled
            if (needsScanStart || needsExecStart) {
                val ctrlRes = bridgeClient.startControl(
                    startScanning = wantScan || needsExecStart,
                    authorizeDemoExecution = wantExec,
                    confirmationPhrase = AegisBridgeClient.DEMO_AUTH_PHRASE
                )
                if (ctrlRes.isSuccess) {
                    diag = bridgeClient.syncManagedOnce().getOrElse { diag }
                }
            }
            startupAutomationSynced = true
        }
        reconnectLoopJob?.cancel()
        reconnectLoopJob = null
        bridgeClient.ensureLiveWebSocketOpen()
        if (!bridgeClient.isWebSocketLive()) {
            bridgeClient.markStreamState(StreamConnectionState.POLLING_FALLBACK)
        }

        val connectedMsg = if (diag.mt5Connected) {
            val brokerLabel = diag.actualBroker ?: cfg.mt5Broker
            val serverLabel = diag.actualServer ?: "Active Server"
            "Bridge connected • $brokerLabel ($serverLabel)"
        } else {
            "Bridge connected • MT5 terminal disconnected: ${diag.lastError ?: "Open MetaTrader 5 on Windows."}"
        }

        val successTs = System.currentTimeMillis()
        _snapshot.value = BridgeConnectionSnapshot(
            state = BridgeConnectionState.CONNECTED,
            lastHeartbeatEpochMs = successTs,
            lastHealthCheckEpochMs = successTs,
            mt5Connected = diag.mt5Connected,
            brokerVerified = diag.brokerVerified,
            isDemo = diag.demoVerified,
            statusMessage = connectedMsg,
            retryAttempt = 0,
            nextRetryDelaySec = null,
            consecutiveFailures = 0,
            networkAvailable = _snapshot.value.networkAvailable,
            configuredUrl = cfg.bridgeBaseUrl
        )
        startKeepAliveLoop()
        true
    }

    private fun handleTransientFailure(errMsg: String, checkedAtMs: Long, triggerReconnect: Boolean) {
        val nextFailures = _snapshot.value.consecutiveFailures + 1
        bridgeClient.markStreamState(StreamConnectionState.RECONNECTING)
        _snapshot.value = _snapshot.value.copy(
            state = BridgeConnectionState.RECONNECTING,
            lastHealthCheckEpochMs = checkedAtMs,
            statusMessage = "Bridge unreachable: $errMsg",
            consecutiveFailures = nextFailures,
            configuredUrl = lastConfig.bridgeBaseUrl
        )
        if (triggerReconnect) {
            ensureReconnectLoop()
        }
    }

    private fun transitionToAuthFailed(err: BridgeAuthException, token: String) {
        stopLoopsOnly()
        cancelRecoveryWork()
        bridgeClient.markStreamState(StreamConnectionState.ERROR)
        val safeDetail = AegisBridgeClient.redactSecret(err.message ?: "Unauthorized", token)
        _snapshot.value = _snapshot.value.copy(
            state = BridgeConnectionState.AUTHENTICATION_FAILED,
            lastHealthCheckEpochMs = System.currentTimeMillis(),
            statusMessage = "Authentication failed (HTTP ${err.httpCode}). Verify Bridge Bearer Token. ($safeDetail)",
            retryAttempt = 0,
            nextRetryDelaySec = null,
            configuredUrl = lastConfig.bridgeBaseUrl
        )
        Log.w(TAG, "Bridge authentication failed (HTTP ${err.httpCode}); automatic retry halted.")
    }

    private fun ensureReconnectLoop() {
        val existing = reconnectLoopJob
        if (existing != null && existing.isActive) {
            return
        }
        reconnectLoopJob = scope.launch {
            var attempt = 0
            while (isActive) {
                val cfg = lastConfig
                if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE ||
                    !cfg.bridgeSessionActive ||
                    cfg.bridgeBaseUrl.isBlank() ||
                    _snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED ||
                    _snapshot.value.state == BridgeConnectionState.CONNECTED
                ) {
                    break
                }

                val delayMs = backoffScheduleMs[attempt.coerceAtMost(backoffScheduleMs.lastIndex)]
                val delaySec = ((delayMs + 999L) / 1000L).toInt()
                attempt++
                _snapshot.value = _snapshot.value.copy(
                    state = BridgeConnectionState.RECONNECTING,
                    retryAttempt = attempt,
                    nextRetryDelaySec = delaySec
                )

                delay(delayMs)
                if (!isActive) break

                val recovered = performSingleHealthAndSync(triggerReconnectOnFailure = false)
                if (recovered || _snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED) {
                    break
                }
            }
        }
    }

    private fun startKeepAliveLoop() {
        val existing = keepAliveJob
        if (existing != null && existing.isActive) {
            return
        }
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(healthyKeepAliveIntervalMs)
                val cfg = lastConfig
                if (cfg.connectionType != ConnectionType.AEGIS_BRIDGE ||
                    !cfg.bridgeSessionActive ||
                    cfg.bridgeBaseUrl.isBlank() ||
                    _snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED
                ) {
                    break
                }
                if (_snapshot.value.state == BridgeConnectionState.CONNECTED &&
                    (isAppInForeground || cfg.backgroundMonitorEnabled)
                ) {
                    performSingleHealthAndSync(triggerReconnectOnFailure = true)
                }
            }
        }
    }

    private fun stopLoopsOnly() {
        reconnectLoopJob?.cancel()
        reconnectLoopJob = null
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    private fun scheduleBackgroundRecoveryWork() {
        if (!enableSystemCallbacks) return
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val work = OneTimeWorkRequestBuilder<BridgeRecoveryWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                RECOVERY_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                work
            )
        }
    }

    private fun cancelRecoveryWork() {
        if (!enableSystemCallbacks) return
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork(RECOVERY_WORK_NAME)
        }
    }

    private fun syncForegroundServiceState(enabled: Boolean, active: Boolean) {
        if (!enableSystemCallbacks) return
        runCatching {
            if (enabled && active) {
                if (isAppInForeground) {
                    BridgeMonitorForegroundService.start(appContext)
                }
            } else {
                BridgeMonitorForegroundService.stop(appContext)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to sync foreground service state (enabled=$enabled, active=$active)", err)
        }
    }

    private fun registerNetworkCallbackSafe() {
        if (networkCallbackRegistered) return
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun isNetworkCurrentlyAvailable(): Boolean {
        val cm = connectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun shutdown() {
        stopLoopsOnly()
        if (networkCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        bridgeClient.disconnect("Connection manager shutdown")
        scope.cancel()
        started = false
    }

    private fun buildConfigSignature(cfg: StoredConnectionConfig): String {
        val tokenHash = cfg.bridgeAuthToken.hashCode()
        return "${cfg.bridgeBaseUrl}:$tokenHash:${cfg.mt5Broker}:${cfg.mt5Server}:${cfg.mt5Symbol}"
    }
}
