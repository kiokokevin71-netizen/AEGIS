package com.example.data.remote

import android.util.Log
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AegisAlert
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertSeverity
import com.example.domain.model.BridgeConnectionCheckResult
import com.example.domain.model.BridgeDiagnostics
import com.example.domain.model.BridgeOperatingState
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.domain.model.DrawdownSample
import com.example.domain.model.MarketQuote
import com.example.domain.model.MarketRegime
import com.example.domain.model.OhlcCandle
import com.example.domain.model.OpenPosition
import com.example.domain.model.PendingOrder
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.StopStage
import com.example.domain.model.StreamConnectionState
import com.example.domain.model.normalizeSupportedInstrument
import com.example.domain.quant.Indicators
import com.example.util.PriceFormatters
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class BridgeOrderValidation(
    val valid: Boolean,
    val reasons: List<String>,
    val brokerSymbol: String?,
    val normalizedVolume: Double?,
    val estimatedEntry: Double?,
    val spreadPoints: Double?,
    val executionEnabled: Boolean
)

data class BridgeExecutionReceipt(
    val executed: Boolean,
    val retcode: Int,
    val retcodeLabel: String,
    val ticket: Long?,
    val deal: Long?,
    val brokerSymbol: String,
    val direction: String,
    val volume: Double,
    val filledPrice: Double?,
    val stopLoss: Double?,
    val takeProfit: Double?,
    val comment: String,
    val timestampEpoch: Long
)

data class BridgeControlStatus(
    val scanningEnabled: Boolean,
    val executionEnabled: Boolean,
    val operatingMode: String,
    val state: BridgeOperatingState,
    val message: String
)

data class PaginatedSignalsPage(
    val items: List<ScannedSignal>,
    val total: Int,
    val limit: Int,
    val offset: Int,
    val hasMore: Boolean
)

data class PaginatedAlertsPage(
    val items: List<AegisAlert>,
    val total: Int,
    val unreadCount: Int,
    val limit: Int,
    val offset: Int,
    val hasMore: Boolean
)

data class BridgeHealthStatus(
    val status: String,
    val mt5Connected: Boolean,
    val terminalInitialized: Boolean,
    val accountVerified: Boolean,
    val brokerVerified: Boolean,
    val serverVerified: Boolean,
    val isDemoAccount: Boolean,
    val operatingMode: String,
    val scanningEnabled: Boolean,
    val executionEnabled: Boolean,
    val stateLabel: String,
    val lastError: String?,
    val timestampEpoch: Long,
    val selectedInstrument: String = "XAUUSD",
    val hardLockEnforced: Boolean = true,
    val instrumentLockGeneration: Int = 1
)

class BridgeAuthException(val httpCode: Int, message: String) : IllegalStateException(message)

class AegisBridgeClient(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "AegisBridgeClient"
        const val DEMO_AUTH_PHRASE = "AUTHORIZE_DEMO_EXECUTION"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun validateBridgeUrl(rawUrl: String): Result<String> {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isBlank()) {
                return Result.failure(IllegalArgumentException("Windows Bridge URL is required."))
            }
            val parsed = runCatching { URI(trimmed) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid Bridge URL format."))
            val scheme = parsed.scheme?.lowercase(Locale.US)
            if (scheme != "https" && scheme != "http") {
                return Result.failure(IllegalArgumentException("Bridge URL must use https:// or local http://."))
            }
            val host = parsed.host?.lowercase(Locale.US)
                ?: return Result.failure(IllegalArgumentException("Bridge URL must include a valid host or IP."))

            if (scheme == "http" && !isPrivateOrLocalHost(host)) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unencrypted http:// is only allowed for localhost, 10.0.2.2, private LAN, or Tailscale IPs. Use https:// for public hosts."
                    )
                )
            }
            return Result.success(trimmed)
        }

        private fun isPrivateOrLocalHost(host: String): Boolean {
            if (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host == "::1") {
                return true
            }
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b, _, _) = octets
            return when {
                a == 10 -> true
                a == 127 -> true
                a == 192 && b == 168 -> true
                a == 172 && b in 16..31 -> true
                a == 100 && b in 64..127 -> true // Tailscale CGNAT range
                else -> false
            }
        }

        internal fun parseBridgeState(raw: String?): BridgeOperatingState {
            return when (raw?.uppercase(Locale.US)) {
                "DISCONNECTED" -> BridgeOperatingState.DISCONNECTED
                "CONNECTING" -> BridgeOperatingState.CONNECTING
                "CONNECTED" -> BridgeOperatingState.CONNECTED
                "SCANNING" -> BridgeOperatingState.SCANNING
                "EXECUTION_DISABLED" -> BridgeOperatingState.EXECUTION_DISABLED
                "DEMO_EXECUTION_ENABLED" -> BridgeOperatingState.DEMO_EXECUTION_ENABLED
                "EXECUTION_ERROR" -> BridgeOperatingState.EXECUTION_ERROR
                else -> BridgeOperatingState.CONNECTED
            }
        }

        internal fun redactSecret(raw: String?, secret: String = ""): String {
            var cleaned = raw.orEmpty()
            if (secret.isNotBlank()) {
                cleaned = cleaned.replace(secret, "[REDACTED]")
            }
            cleaned = cleaned.replace(Regex("Bearer\\s+\\S+", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
            return cleaned
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var wsReconnectJob: Job? = null
    @Volatile private var activeWebSocket: WebSocket? = null
    @Volatile private var manuallyDisconnected: Boolean = false

    @Volatile private var baseUrl: String = ""
    @Volatile private var authToken: String = ""
    @Volatile private var expectedBroker: String = "Deriv.com Limited"
    @Volatile private var configuredServer: String = ""
    @Volatile private var activeSymbol: String = "XAUUSD"
    @Volatile private var activeLockGeneration: Int = 1

    fun currentActiveSymbol(): String = activeSymbol
    fun currentLockGeneration(): Int = activeLockGeneration

    private val _account = MutableStateFlow(AccountTelemetry(connectionType = ConnectionType.AEGIS_BRIDGE))
    val account: StateFlow<AccountTelemetry> = _account.asStateFlow()

    private val _quote = MutableStateFlow(MarketQuote(symbol = "XAUUSD", displayName = "XAUUSD (MT5)"))
    val quote: StateFlow<MarketQuote> = _quote.asStateFlow()

    private val _openPositions = MutableStateFlow<List<OpenPosition>>(emptyList())
    val openPositions: StateFlow<List<OpenPosition>> = _openPositions.asStateFlow()

    private val _pendingOrders = MutableStateFlow<List<PendingOrder>>(emptyList())
    val pendingOrders: StateFlow<List<PendingOrder>> = _pendingOrders.asStateFlow()

    private val _closedTrades = MutableStateFlow<List<ClosedTrade>>(emptyList())
    val closedTrades: StateFlow<List<ClosedTrade>> = _closedTrades.asStateFlow()

    private val _bridgeSignals = MutableStateFlow<List<ScannedSignal>>(emptyList())
    val bridgeSignals: StateFlow<List<ScannedSignal>> = _bridgeSignals.asStateFlow()

    private val _bridgeAlerts = MutableStateFlow<List<AegisAlert>>(emptyList())
    val bridgeAlerts: StateFlow<List<AegisAlert>> = _bridgeAlerts.asStateFlow()

    private val _liveAlertEvents = MutableSharedFlow<AegisAlert>(extraBufferCapacity = 32)
    val liveAlertEvents: SharedFlow<AegisAlert> = _liveAlertEvents.asSharedFlow()

    private val _streamState = MutableStateFlow(StreamConnectionState.DISCONNECTED)
    val streamState: StateFlow<StreamConnectionState> = _streamState.asStateFlow()

    private val _diagnostics = MutableStateFlow<BridgeDiagnostics?>(null)
    val diagnostics: StateFlow<BridgeDiagnostics?> = _diagnostics.asStateFlow()

    private val _lastHeartbeatEpochMs = MutableStateFlow<Long?>(null)
    val lastHeartbeatEpochMs: StateFlow<Long?> = _lastHeartbeatEpochMs.asStateFlow()

    private val _drawdownHistory = MutableStateFlow<List<DrawdownSample>>(emptyList())
    val drawdownHistory: StateFlow<List<DrawdownSample>> = _drawdownHistory.asStateFlow()

    @Volatile private var lastDrawdownAccountKey: String? = null

    private val _events = MutableSharedFlow<DerivEventLog>(extraBufferCapacity = 32)
    val events: SharedFlow<DerivEventLog> = _events.asSharedFlow()

    fun currentBaseUrl(): String = baseUrl

    fun hasCredentials(): Boolean = baseUrl.isNotBlank() && authToken.isNotBlank()

    fun isWebSocketLive(): Boolean = activeWebSocket != null && _streamState.value == StreamConnectionState.LIVE_WS

    fun configure(
        url: String,
        bearerToken: String,
        expectedBroker: String = "Deriv.com Limited",
        expectedServer: String = "",
        symbol: String = "XAUUSD"
    ): Result<String> {
        val validUrl = validateBridgeUrl(url).getOrElse { return Result.failure(it) }
        baseUrl = validUrl
        authToken = bearerToken.trim()
        this.expectedBroker = expectedBroker.trim().ifBlank { "Deriv.com Limited" }
        this.configuredServer = expectedServer.trim()
        this.activeSymbol = normalizeSupportedInstrument(symbol) ?: "XAUUSD"
        return Result.success(validUrl)
    }

    fun connect(
        url: String,
        bearerToken: String,
        expectedBroker: String = "Deriv.com Limited",
        expectedServer: String = "",
        symbol: String = "XAUUSD"
    ) {
        val configResult = configure(url, bearerToken, expectedBroker, expectedServer, symbol)
        if (configResult.isFailure) {
            val err = configResult.exceptionOrNull()?.message ?: "Invalid bridge URL"
            pollingJob?.cancel()
            _account.value = AccountTelemetry(
                connectionStatus = ConnectionStatus.ERROR,
                connectionType = ConnectionType.AEGIS_BRIDGE,
                brokerName = this.expectedBroker,
                brokerServer = "INVALID URL",
                bridgeState = BridgeOperatingState.DISCONNECTED,
                statusMessage = err
            )
            _events.tryEmit(DerivEventLog("Bridge Config Error", err, isError = true))
            return
        }

        val normalizedUrl = configResult.getOrThrow()
        manuallyDisconnected = false
        pollingJob?.cancel()
        wsReconnectJob?.cancel()
        activeWebSocket?.close(1000, "Reconnecting")
        activeWebSocket = null
        _streamState.value = StreamConnectionState.RECONNECTING
        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTING,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = this.expectedBroker,
            brokerServer = this.configuredServer.ifBlank { "DISCOVERING..." },
            bridgeState = BridgeOperatingState.CONNECTING,
            statusMessage = "Connecting to AEGIS Windows Bridge at $normalizedUrl..."
        )

        openStreamWebSocket(normalizedUrl, authToken, backoffMs = 2_000L)

        pollingJob = scope.launch {
            val backoffSteps = listOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L)
            var failureIndex = 0
            var lastLoggedError: String? = null
            while (isActive) {
                val res = syncAllOnce()
                if (res.isSuccess) {
                    failureIndex = 0
                    lastLoggedError = null
                    if (_streamState.value != StreamConnectionState.LIVE_WS) {
                        _streamState.value = StreamConnectionState.POLLING_FALLBACK
                    }
                    delay(if (_streamState.value == StreamConnectionState.LIVE_WS) 5000L else 2500L)
                } else {
                    val err = res.exceptionOrNull()
                    val msg = redactSecret(err?.message ?: "Bridge sync failed", authToken)
                    val isAuthErr = err is BridgeAuthException || msg.contains("HTTP 401") || msg.contains("HTTP 403")
                    _streamState.value = if (isAuthErr) {
                        StreamConnectionState.ERROR
                    } else {
                        StreamConnectionState.RECONNECTING
                    }
                    if (msg != lastLoggedError) {
                        lastLoggedError = msg
                        _events.tryEmit(DerivEventLog("Bridge Sync Error", msg, isError = true))
                    }
                    if (isAuthErr) {
                        break
                    }
                    val waitMs = backoffSteps[failureIndex.coerceAtMost(backoffSteps.lastIndex)]
                    failureIndex++
                    delay(waitMs)
                }
            }
        }
    }

    fun prepareManagedConnection(
        url: String,
        bearerToken: String,
        expectedBroker: String = "Deriv.com Limited",
        expectedServer: String = "",
        symbol: String = "XAUUSD"
    ): Result<String> {
        val configResult = configure(url, bearerToken, expectedBroker, expectedServer, symbol)
        if (configResult.isFailure) {
            val err = redactSecret(configResult.exceptionOrNull()?.message ?: "Invalid bridge URL", authToken)
            stopInternalPollingOnly()
            _account.value = AccountTelemetry(
                connectionStatus = ConnectionStatus.ERROR,
                connectionType = ConnectionType.AEGIS_BRIDGE,
                brokerName = this.expectedBroker,
                brokerServer = "INVALID URL",
                bridgeState = BridgeOperatingState.DISCONNECTED,
                statusMessage = err
            )
            return Result.failure(IllegalArgumentException(err))
        }
        manuallyDisconnected = false
        stopInternalPollingOnly()
        return configResult
    }

    fun ensureLiveWebSocketOpen() {
        val url = baseUrl
        val token = authToken
        if (manuallyDisconnected || url.isBlank() || token.isBlank()) return
        if (activeWebSocket != null) return
        openStreamWebSocket(url, token, backoffMs = 2_000L)
    }

    fun markStreamState(state: StreamConnectionState) {
        _streamState.value = state
    }

    fun stopInternalPollingOnly() {
        pollingJob?.cancel()
        pollingJob = null
    }

    private fun openStreamWebSocket(normalizedUrl: String, token: String, backoffMs: Long) {
        if (manuallyDisconnected || normalizedUrl.isBlank() || token.isBlank()) return
        val wsUrl = normalizedUrl
            .replaceFirst("https://", "wss://", ignoreCase = true)
            .replaceFirst("http://", "ws://", ignoreCase = true) + "/ws/stream"

        val req = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $token")
            .build()

        activeWebSocket = okHttpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _streamState.value = StreamConnectionState.LIVE_WS
                _lastHeartbeatEpochMs.value = System.currentTimeMillis()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                _lastHeartbeatEpochMs.value = System.currentTimeMillis()
                runCatching {
                    val obj = JSONObject(text)
                    when (obj.optString("type")) {
                        "connected" -> {
                            _streamState.value = StreamConnectionState.LIVE_WS
                        }
                        "signal" -> {
                            val data = obj.optJSONObject("data") ?: return
                            val parsed = parseSignalObject(data, "${_account.value.brokerName} (${_account.value.brokerServer})")
                            val sigInst = normalizeSupportedInstrument(parsed.symbol)
                            if (sigInst != activeSymbol || parsed.archived || parsed.instrumentLockGeneration != activeLockGeneration) {
                                return
                            }
                            val current = _bridgeSignals.value.toMutableList()
                            current.removeAll { it.id == parsed.id }
                            current.add(0, parsed)
                            _bridgeSignals.value = current.sortedByDescending { it.createdAtMs }
                        }
                        "instrument_changed" -> {
                            val data = obj.optJSONObject("data") ?: return
                            val newInst = normalizeSupportedInstrument(data.optString("selected_instrument")) ?: return
                            val newGen = data.optInt("instrument_lock_generation", activeLockGeneration + 1).coerceAtLeast(1)
                            activeSymbol = newInst
                            activeLockGeneration = newGen
                            _bridgeSignals.value = emptyList()
                            _quote.value = MarketQuote(symbol = newInst, displayName = "$newInst (MT5)")
                            _account.value = _account.value.copy(
                                selectedInstrument = newInst,
                                hardLockEnforced = true,
                                instrumentLockGeneration = newGen,
                                selectedBrokerSymbol = data.optString("selected_broker_symbol").ifBlank { newInst },
                                selectedInstrumentAvailable = data.optBoolean("selected_instrument_available", true)
                            )
                            _diagnostics.value = _diagnostics.value?.copy(
                                selectedInstrument = newInst,
                                hardLockEnforced = true,
                                instrumentLockGeneration = newGen,
                                selectedBrokerSymbol = data.optString("selected_broker_symbol").ifBlank { newInst },
                                selectedInstrumentAvailable = data.optBoolean("selected_instrument_available", true)
                            )
                        }
                        "alert" -> {
                            val data = obj.optJSONObject("data") ?: return
                            val alert = parseAlertObject(data)
                            val current = _bridgeAlerts.value.toMutableList()
                            current.removeAll { it.id == alert.id || it.dedupKey == alert.dedupKey }
                            current.add(0, alert)
                            _bridgeAlerts.value = current.sortedByDescending { it.createdEpochSec }
                            _liveAlertEvents.tryEmit(alert)
                        }
                        "alerts_ack_all" -> {
                            val nowSec = System.currentTimeMillis() / 1000L
                            _bridgeAlerts.value = _bridgeAlerts.value.map {
                                if (it.acknowledged) it else it.copy(acknowledged = true, acknowledgedEpochSec = nowSec)
                            }
                        }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Failed parsing WebSocket event", err)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                activeWebSocket = null
                scheduleWsReconnect(normalizedUrl, token, backoffMs, code)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                activeWebSocket = null
                val code = response?.code ?: 0
                scheduleWsReconnect(normalizedUrl, token, backoffMs, code)
            }
        })
    }

    private fun scheduleWsReconnect(normalizedUrl: String, token: String, currentBackoffMs: Long, code: Int) {
        if (manuallyDisconnected || code == 401 || code == 403 || code == 1008) {
            if (code == 401 || code == 403 || code == 1008) {
                _streamState.value = StreamConnectionState.ERROR
            }
            return
        }
        _streamState.value = StreamConnectionState.POLLING_FALLBACK
        wsReconnectJob?.cancel()
        wsReconnectJob = scope.launch {
            delay(currentBackoffMs)
            if (isActive && !manuallyDisconnected && baseUrl == normalizedUrl && authToken == token) {
                val nextBackoff = when {
                    currentBackoffMs < 5_000L -> 5_000L
                    currentBackoffMs < 10_000L -> 10_000L
                    currentBackoffMs < 20_000L -> 20_000L
                    else -> 30_000L
                }
                openStreamWebSocket(normalizedUrl, token, nextBackoff)
            }
        }
    }

    fun disconnect(reason: String = "Disconnected") {
        manuallyDisconnected = true
        pollingJob?.cancel()
        wsReconnectJob?.cancel()
        activeWebSocket?.close(1000, reason)
        activeWebSocket = null
        _streamState.value = StreamConnectionState.DISCONNECTED
        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.DISCONNECTED,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = "Deriv.com Limited",
            brokerServer = "DISCONNECTED",
            bridgeState = BridgeOperatingState.DISCONNECTED,
            executionEnabled = false,
            scanningEnabled = false,
            statusMessage = reason
        )
        _quote.value = MarketQuote(symbol = activeSymbol, displayName = "$activeSymbol (MT5)")
        _openPositions.value = emptyList()
        _pendingOrders.value = emptyList()
        _closedTrades.value = emptyList()
        _bridgeSignals.value = emptyList()
        _bridgeAlerts.value = emptyList()
        _diagnostics.value = null
        _drawdownHistory.value = emptyList()
        lastDrawdownAccountKey = null
    }

    suspend fun testConnection(
        url: String,
        bearerToken: String
    ): BridgeConnectionCheckResult = withContext(Dispatchers.IO) {
        val validUrl = validateBridgeUrl(url).getOrElse { err ->
            return@withContext BridgeConnectionCheckResult(
                reachable = false,
                authenticated = false,
                mt5Connected = false,
                brokerVerified = false,
                serverVerified = false,
                isDemo = false,
                actualBroker = null,
                actualServer = null,
                operatingMode = "DEMO_ONLY",
                state = BridgeOperatingState.DISCONNECTED,
                message = err.message ?: "Invalid URL"
            )
        }
        val cleanToken = bearerToken.trim()
        if (cleanToken.isBlank()) {
            return@withContext BridgeConnectionCheckResult(
                reachable = false,
                authenticated = false,
                mt5Connected = false,
                brokerVerified = false,
                serverVerified = false,
                isDemo = false,
                actualBroker = null,
                actualServer = null,
                operatingMode = "DEMO_ONLY",
                state = BridgeOperatingState.DISCONNECTED,
                message = "Bridge Bearer Token is required."
            )
        }

        try {
            val healthJson = executeGetJson("$validUrl/health", cleanToken, includeAuth = false).getOrElse { err ->
                return@withContext BridgeConnectionCheckResult(
                    reachable = false,
                    authenticated = false,
                    mt5Connected = false,
                    brokerVerified = false,
                    serverVerified = false,
                    isDemo = false,
                    actualBroker = null,
                    actualServer = null,
                    operatingMode = "DEMO_ONLY",
                    state = BridgeOperatingState.DISCONNECTED,
                    message = err.message ?: "Unable to reach Windows Bridge."
                )
            }

            val diagResult = executeGetJson("$validUrl/diagnostics", cleanToken, includeAuth = true)
            if (diagResult.isFailure) {
                val errMsg = diagResult.exceptionOrNull()?.message ?: "Authentication check failed"
                return@withContext BridgeConnectionCheckResult(
                    reachable = true,
                    authenticated = false,
                    mt5Connected = healthJson.optBoolean("mt5_connected", false),
                    brokerVerified = healthJson.optBoolean("broker_verified", false),
                    serverVerified = healthJson.optBoolean("server_verified", false),
                    isDemo = healthJson.optBoolean("is_demo_account", false),
                    actualBroker = null,
                    actualServer = null,
                    operatingMode = healthJson.optString("operating_mode", "DEMO_ONLY"),
                    state = parseBridgeState(healthJson.optString("state_label")),
                    message = errMsg
                )
            }

            val diag = parseDiagnostics(diagResult.getOrThrow())
            _diagnostics.value = diag
            val state = parseBridgeState(healthJson.optString("state_label"))
            val summary = buildString {
                if (!diag.mt5Connected) {
                    append("Bridge reachable & authenticated, but MT5 terminal is disconnected: ")
                    append(diag.lastError ?: "Open MetaTrader 5 on Windows.")
                } else {
                    append("Verified ${diag.actualBroker ?: "Unknown Broker"} • ")
                    append("Server: ${diag.actualServer ?: "Unknown"} • ")
                    append("Account #${diag.accountLogin ?: "--"} (${diag.accountType ?: "UNKNOWN"})")
                    if (!diag.brokerVerified || !diag.demoVerified) {
                        append(" • WARNING: ${diag.lastError ?: "Verification failed"}")
                    }
                }
            }

            BridgeConnectionCheckResult(
                reachable = true,
                authenticated = true,
                mt5Connected = diag.mt5Connected,
                brokerVerified = diag.brokerVerified,
                serverVerified = diag.serverVerified,
                isDemo = diag.demoVerified,
                actualBroker = diag.actualBroker,
                actualServer = diag.actualServer,
                operatingMode = diag.operatingMode,
                state = state,
                message = summary
            )
        } catch (e: Exception) {
            BridgeConnectionCheckResult(
                reachable = false,
                authenticated = false,
                mt5Connected = false,
                brokerVerified = false,
                serverVerified = false,
                isDemo = false,
                actualBroker = null,
                actualServer = null,
                operatingMode = "DEMO_ONLY",
                state = BridgeOperatingState.DISCONNECTED,
                message = e.localizedMessage ?: "Bridge test failed"
            )
        }
    }

    suspend fun checkHealth(url: String = baseUrl): Result<BridgeHealthStatus> = withContext(Dispatchers.IO) {
        val validUrl = validateBridgeUrl(url).getOrElse { return@withContext Result.failure(it) }
        executeGetJson("$validUrl/health", "", includeAuth = false).map { healthJson ->
            _lastHeartbeatEpochMs.value = System.currentTimeMillis()
            BridgeHealthStatus(
                status = healthJson.optString("status", "ok"),
                mt5Connected = healthJson.optBoolean("mt5_connected", false),
                terminalInitialized = healthJson.optBoolean("terminal_initialized", false),
                accountVerified = healthJson.optBoolean("account_verified", false),
                brokerVerified = healthJson.optBoolean("broker_verified", false),
                serverVerified = healthJson.optBoolean("server_verified", false),
                isDemoAccount = healthJson.optBoolean("is_demo_account", false),
                operatingMode = healthJson.optString("operating_mode", "DEMO_ONLY"),
                scanningEnabled = healthJson.optBoolean("scanning_enabled", false),
                executionEnabled = healthJson.optBoolean("execution_enabled", false),
                stateLabel = healthJson.optString("state_label", "DISCONNECTED"),
                lastError = healthJson.optString("last_error").ifBlank { null },
                timestampEpoch = healthJson.optLong("timestamp_epoch", System.currentTimeMillis() / 1000L),
                selectedInstrument = normalizeSupportedInstrument(healthJson.optString("selected_instrument")) ?: activeSymbol,
                hardLockEnforced = healthJson.optBoolean("hard_lock_enforced", true),
                instrumentLockGeneration = healthJson.optInt("instrument_lock_generation", activeLockGeneration).coerceAtLeast(1)
            )
        }
    }

    suspend fun checkDiagnostics(
        url: String = baseUrl,
        token: String = authToken
    ): Result<BridgeDiagnostics> = withContext(Dispatchers.IO) {
        val validUrl = validateBridgeUrl(url).getOrElse { return@withContext Result.failure(it) }
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) {
            return@withContext Result.failure(BridgeAuthException(401, "Bridge Bearer Token is required."))
        }
        executeGetJson("$validUrl/diagnostics", cleanToken, includeAuth = true).map { diagJson ->
            _lastHeartbeatEpochMs.value = System.currentTimeMillis()
            parseDiagnostics(diagJson).also { _diagnostics.value = it }
        }
    }

    suspend fun syncManagedOnce(): Result<BridgeDiagnostics> = withContext(Dispatchers.IO) {
        val url = baseUrl
        val token = authToken
        if (url.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge URL is not configured."))
        }
        if (token.isBlank()) {
            val msg = "Bridge Bearer Token is required."
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                bridgeState = BridgeOperatingState.DISCONNECTED,
                executionEnabled = false,
                statusMessage = msg
            )
            return@withContext Result.failure(BridgeAuthException(401, msg))
        }

        val diagRes = executeGetJson("$url/diagnostics", token, includeAuth = true)
        if (diagRes.isFailure) {
            val err = diagRes.exceptionOrNull()
            if (err is BridgeAuthException) {
                _account.value = _account.value.copy(
                    connectionStatus = ConnectionStatus.ERROR,
                    bridgeState = BridgeOperatingState.DISCONNECTED,
                    scanningEnabled = false,
                    executionEnabled = false,
                    statusMessage = "Authentication failed (HTTP ${err.httpCode}). Verify Bridge Bearer Token in Settings."
                )
                return@withContext Result.failure(err)
            }
            return@withContext Result.failure(err ?: IllegalStateException("Bridge diagnostics unreachable"))
        }

        val diag = parseDiagnostics(diagRes.getOrThrow())
        _diagnostics.value = diag
        _lastHeartbeatEpochMs.value = System.currentTimeMillis()

        if (!diag.mt5Connected) {
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                connectionType = ConnectionType.AEGIS_BRIDGE,
                brokerName = diag.actualBroker ?: expectedBroker,
                brokerServer = diag.actualServer ?: "MT5 DISCONNECTED",
                loginId = diag.accountLogin ?: "",
                bridgeState = BridgeOperatingState.DISCONNECTED,
                scanningEnabled = diag.scanningEnabled,
                executionEnabled = false,
                statusMessage = "Windows Bridge connected • MT5 terminal disconnected: ${diag.lastError ?: "Open MetaTrader 5 on Windows."}",
                lastSyncedEpochMs = System.currentTimeMillis()
            )
            syncSignalsAndAlertsOnly(url, token)
            return@withContext Result.success(diag)
        }

        val syncRes = syncAllOnce()
        if (syncRes.isFailure) {
            return@withContext Result.failure(syncRes.exceptionOrNull() ?: IllegalStateException("Bridge sync failed"))
        }
        Result.success(diag)
    }

    private fun syncSignalsAndAlertsOnly(url: String, token: String) {
        executeGetArray("$url/signals?scan_now=false&limit=100", token).onSuccess { arr ->
            parseSignals(arr)
        }
        executeGetJson("$url/alerts?limit=150&offset=0", token, includeAuth = true).onSuccess { obj ->
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { parseAlertObject(it) }
            }
            _bridgeAlerts.value = list
        }
    }

    suspend fun syncAllOnce(): Result<Unit> = withContext(Dispatchers.IO) {
        val url = baseUrl
        val token = authToken
        if (url.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge URL is not configured."))
        }
        if (token.isBlank()) {
            val msg = "Bridge Bearer Token is required."
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                bridgeState = BridgeOperatingState.DISCONNECTED,
                executionEnabled = false,
                statusMessage = msg
            )
            return@withContext Result.failure(BridgeAuthException(401, msg))
        }

        // 1. Fetch diagnostics (non-fatal unless HTTP 401/403)
        val diagRes = executeGetJson("$url/diagnostics", token, includeAuth = true)
        if (diagRes.isSuccess) {
            _diagnostics.value = parseDiagnostics(diagRes.getOrThrow())
            _lastHeartbeatEpochMs.value = System.currentTimeMillis()
        } else {
            val diagErr = diagRes.exceptionOrNull()
            if (diagErr is BridgeAuthException) {
                _account.value = _account.value.copy(
                    connectionStatus = ConnectionStatus.ERROR,
                    bridgeState = BridgeOperatingState.DISCONNECTED,
                    scanningEnabled = false,
                    executionEnabled = false,
                    statusMessage = diagErr.message ?: "Authentication failed"
                )
                return@withContext Result.failure(diagErr)
            }
        }

        // 2. Fetch account telemetry
        val accountRes = executeGetJson("$url/account", token, includeAuth = true)
        if (accountRes.isFailure) {
            val err = accountRes.exceptionOrNull()
            val msg = redactSecret(err?.message ?: "Failed querying /account", token)
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                bridgeState = BridgeOperatingState.DISCONNECTED,
                scanningEnabled = false,
                executionEnabled = false,
                statusMessage = msg
            )
            return@withContext Result.failure(err ?: IllegalStateException(msg))
        }
        _lastHeartbeatEpochMs.value = System.currentTimeMillis()
        parseAccount(accountRes.getOrThrow())

        // 3. Fetch live quote + OHLC candles for selected symbol
        val encodedSym = URLEncoder.encode(activeSymbol, "UTF-8")
        executeGetJson("$url/quotes/$encodedSym", token, includeAuth = true).onSuccess { quoteJson ->
            parseQuote(quoteJson)
        }

        // 4. Fetch open positions, pending orders, history deals, signals, and alerts
        executeGetArray("$url/positions", token).onSuccess { arr ->
            parsePositions(arr)
        }
        executeGetArray("$url/orders", token).onSuccess { arr ->
            parsePendingOrders(arr)
        }
        executeGetArray("$url/history?days=14", token).onSuccess { arr ->
            parseHistory(arr)
        }
        executeGetArray("$url/signals?scan_now=false&limit=100", token).onSuccess { arr ->
            parseSignals(arr)
        }
        executeGetJson("$url/alerts?limit=150&offset=0", token, includeAuth = true).onSuccess { obj ->
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { parseAlertObject(it) }
            }
            _bridgeAlerts.value = list
        }

        Result.success(Unit)
    }

    suspend fun startControl(
        startScanning: Boolean,
        authorizeDemoExecution: Boolean = false,
        confirmationPhrase: String? = null
    ): Result<BridgeControlStatus> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Configure Bridge URL and Bearer Token first."))
        }
        val payload = JSONObject()
            .put("start_scanning", startScanning)
            .put("authorize_demo_execution", authorizeDemoExecution)
            .put("confirmation_phrase", confirmationPhrase ?: JSONObject.NULL)

        executePostJson("$baseUrl/control/start", authToken, payload).map { json ->
            val status = parseControlResponse(json)
            _account.value = _account.value.copy(
                scanningEnabled = status.scanningEnabled,
                executionEnabled = status.executionEnabled,
                bridgeState = status.state,
                operatingMode = status.operatingMode
            )
            _events.tryEmit(DerivEventLog("Bridge Control", status.message))
            status
        }
    }

    suspend fun stopControl(
        stopScanning: Boolean = true,
        disableExecution: Boolean = true
    ): Result<BridgeControlStatus> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Bridge is not configured."))
        }
        val payload = JSONObject()
            .put("stop_scanning", stopScanning)
            .put("disable_execution", disableExecution)

        executePostJson("$baseUrl/control/stop", authToken, payload).map { json ->
            val status = parseControlResponse(json)
            _account.value = _account.value.copy(
                scanningEnabled = status.scanningEnabled,
                executionEnabled = status.executionEnabled,
                bridgeState = status.state,
                operatingMode = status.operatingMode
            )
            _events.tryEmit(DerivEventLog("Bridge Control Stop", status.message))
            status
        }
    }

    suspend fun selectInstrument(instrument: String): Result<BridgeDiagnostics> = withContext(Dispatchers.IO) {
        val normalized = normalizeSupportedInstrument(instrument)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Unsupported instrument '$instrument'. Select one of: XAUUSD, BTCUSD, EURUSD, GBPUSD.")
            )
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge must be connected to switch the locked instrument."))
        }
        val payload = JSONObject().put("instrument", normalized)
        val res = executePostJson("$baseUrl/instrument/select", authToken, payload)
        if (res.isFailure) {
            val errMsg = res.exceptionOrNull()?.message ?: "Instrument switch rejected by bridge"
            _events.tryEmit(DerivEventLog("Instrument Switch Rejected", errMsg, isError = true))
            return@withContext Result.failure(IllegalStateException(errMsg))
        }
        val statusObj = res.getOrThrow()
        val confirmedInst = normalizeSupportedInstrument(statusObj.optString("selected_instrument")) ?: normalized
        val confirmedGen = statusObj.optInt("instrument_lock_generation", activeLockGeneration + 1).coerceAtLeast(1)
        activeSymbol = confirmedInst
        activeLockGeneration = confirmedGen
        _bridgeSignals.value = emptyList()
        _quote.value = MarketQuote(symbol = confirmedInst, displayName = "$confirmedInst (MT5)")

        val updatedDiag = (_diagnostics.value ?: BridgeDiagnostics()).copy(
            selectedInstrument = confirmedInst,
            hardLockEnforced = statusObj.optBoolean("hard_lock_enforced", true),
            instrumentLockGeneration = confirmedGen,
            selectedBrokerSymbol = statusObj.optString("selected_broker_symbol").ifBlank { confirmedInst },
            selectedInstrumentAvailable = statusObj.optBoolean("selected_instrument_available", true),
            openPositionsForInstrument = statusObj.optInt("open_positions_for_instrument", 0),
            pendingExecutionIntents = statusObj.optInt("pending_execution_intents", 0),
            switchEligible = statusObj.optBoolean("switch_eligible", true),
            switchBlockedReason = statusObj.optString("switch_blocked_reason").ifBlank { null },
            scanningEnabled = statusObj.optBoolean("scanning_enabled", _account.value.scanningEnabled),
            executionEnabled = statusObj.optBoolean("execution_enabled", _account.value.executionEnabled)
        )
        _diagnostics.value = updatedDiag
        _account.value = _account.value.copy(
            selectedInstrument = updatedDiag.selectedInstrument,
            hardLockEnforced = updatedDiag.hardLockEnforced,
            instrumentLockGeneration = updatedDiag.instrumentLockGeneration,
            selectedBrokerSymbol = updatedDiag.selectedBrokerSymbol,
            selectedInstrumentAvailable = updatedDiag.selectedInstrumentAvailable,
            openPositionsForInstrument = updatedDiag.openPositionsForInstrument,
            pendingExecutionIntents = updatedDiag.pendingExecutionIntents,
            switchEligible = updatedDiag.switchEligible,
            switchBlockedReason = updatedDiag.switchBlockedReason
        )
        _events.tryEmit(DerivEventLog("Instrument Hard-Locked", "Switched locked instrument to $confirmedInst (Gen #$confirmedGen)."))
        syncAllOnce()
        Result.success(_diagnostics.value ?: updatedDiag)
    }

    suspend fun fetchInstrumentStatus(): Result<BridgeDiagnostics> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        executeGetJson("$baseUrl/instrument", authToken, includeAuth = true).map { statusObj ->
            val inst = normalizeSupportedInstrument(statusObj.optString("selected_instrument")) ?: activeSymbol
            val gen = statusObj.optInt("instrument_lock_generation", activeLockGeneration).coerceAtLeast(1)
            activeSymbol = inst
            activeLockGeneration = gen
            val updated = (_diagnostics.value ?: BridgeDiagnostics()).copy(
                selectedInstrument = inst,
                hardLockEnforced = statusObj.optBoolean("hard_lock_enforced", true),
                instrumentLockGeneration = gen,
                selectedBrokerSymbol = statusObj.optString("selected_broker_symbol").ifBlank { null },
                selectedInstrumentAvailable = statusObj.optBoolean("selected_instrument_available", false),
                openPositionsForInstrument = statusObj.optInt("open_positions_for_instrument", 0),
                pendingExecutionIntents = statusObj.optInt("pending_execution_intents", 0),
                switchEligible = statusObj.optBoolean("switch_eligible", false),
                switchBlockedReason = statusObj.optString("switch_blocked_reason").ifBlank { null }
            )
            _diagnostics.value = updated
            updated
        }
    }

    suspend fun validateOrder(
        symbol: String,
        direction: SignalDirection,
        volumeLots: Double,
        stopLoss: Double?,
        takeProfit: Double?,
        signalId: String? = null,
        comment: String = "AEGIS_DEMO"
    ): Result<BridgeOrderValidation> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val reqInst = normalizeSupportedInstrument(symbol)
        if (reqInst == null || reqInst != activeSymbol) {
            return@withContext Result.failure(
                IllegalStateException("Single-instrument hard lock rejected order validation for '$symbol'. Active locked instrument is $activeSymbol.")
            )
        }
        val payload = JSONObject()
            .put("symbol", reqInst)
            .put("direction", direction.label)
            .put("volume", volumeLots)
            .put("stop_loss", stopLoss ?: JSONObject.NULL)
            .put("take_profit", takeProfit ?: JSONObject.NULL)
            .put("signal_id", signalId ?: JSONObject.NULL)
            .put("instrument_lock_generation", activeLockGeneration)
            .put("comment", comment.take(31))

        executePostJson("$baseUrl/orders/validate", authToken, payload).map { obj ->
            val reasonsArr = obj.optJSONArray("reasons") ?: JSONArray()
            val reasons = (0 until reasonsArr.length()).map { reasonsArr.optString(it) }.filter { it.isNotBlank() }
            BridgeOrderValidation(
                valid = obj.optBoolean("valid", false),
                reasons = reasons,
                brokerSymbol = obj.optString("broker_symbol").ifBlank { null },
                normalizedVolume = obj.optDouble("normalized_volume").takeIf { it.isFinite() },
                estimatedEntry = obj.optDouble("estimated_entry").takeIf { it.isFinite() },
                spreadPoints = obj.optDouble("spread_points").takeIf { it.isFinite() },
                executionEnabled = obj.optBoolean("execution_enabled", false)
            )
        }
    }

    suspend fun executeDemoOrder(
        symbol: String,
        direction: SignalDirection,
        volumeLots: Double,
        stopLoss: Double?,
        takeProfit: Double?,
        signalId: String? = null,
        comment: String = "AEGIS_DEMO"
    ): Result<BridgeExecutionReceipt> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val reqInst = normalizeSupportedInstrument(symbol)
        if (reqInst == null || reqInst != activeSymbol) {
            val msg = "Single-instrument hard lock rejected order submission for '$symbol'. Active locked instrument is $activeSymbol."
            _events.tryEmit(DerivEventLog("MT5 Execution Rejected", msg, isError = true))
            return@withContext Result.failure(IllegalStateException(msg))
        }
        val payload = JSONObject()
            .put("symbol", reqInst)
            .put("direction", direction.label)
            .put("volume", volumeLots)
            .put("stop_loss", stopLoss ?: JSONObject.NULL)
            .put("take_profit", takeProfit ?: JSONObject.NULL)
            .put("signal_id", signalId ?: JSONObject.NULL)
            .put("instrument_lock_generation", activeLockGeneration)
            .put("comment", comment.take(31))

        executePostJson("$baseUrl/orders/execute", authToken, payload).map { obj ->
            val receipt = BridgeExecutionReceipt(
                executed = obj.optBoolean("executed", false),
                retcode = obj.optInt("retcode", -1),
                retcodeLabel = obj.optString("retcode_label", "UNKNOWN"),
                ticket = obj.optLong("ticket").takeIf { it > 0L },
                deal = obj.optLong("deal").takeIf { it > 0L },
                brokerSymbol = obj.optString("broker_symbol", symbol),
                direction = obj.optString("direction", direction.label),
                volume = obj.optDouble("volume", volumeLots),
                filledPrice = obj.optDouble("filled_price").takeIf { it.isFinite() && it > 0.0 },
                stopLoss = obj.optDouble("stop_loss").takeIf { it.isFinite() && it > 0.0 },
                takeProfit = obj.optDouble("take_profit").takeIf { it.isFinite() && it > 0.0 },
                comment = obj.optString("comment", ""),
                timestampEpoch = obj.optLong("timestamp_epoch", System.currentTimeMillis() / 1000L)
            )
            _events.tryEmit(
                DerivEventLog(
                    "MT5 Demo Order Executed",
                    "${receipt.direction} ${receipt.volume} ${receipt.brokerSymbol} #${receipt.ticket ?: "--"} @ ${
                        PriceFormatters.formatPrice(receipt.filledPrice, receipt.brokerSymbol)
                    }"
                )
            )
            receipt
        }.onFailure { err ->
            _events.tryEmit(DerivEventLog("MT5 Execution Rejected", err.message ?: "Rejected", isError = true))
        }
    }

    suspend fun closePosition(ticket: Long, comment: String = "AEGIS_CLOSE"): Result<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val payload = JSONObject().put("ticket", ticket).put("comment", comment.take(31))
        executePostJson("$baseUrl/positions/close", authToken, payload).map { obj ->
            val msg = obj.optString("message", "Closed #$ticket")
            _events.tryEmit(DerivEventLog("MT5 Position Closed", "Ticket #$ticket: $msg"))
            msg
        }
    }

    suspend fun modifyPosition(ticket: Long, sl: Double?, tp: Double?): Result<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val payload = JSONObject()
            .put("ticket", ticket)
            .put("sl", sl ?: JSONObject.NULL)
            .put("tp", tp ?: JSONObject.NULL)
        executePostJson("$baseUrl/positions/modify", authToken, payload).map { obj ->
            obj.optString("message", "Modified #$ticket")
        }
    }

    suspend fun triggerSignalScanNow(): Result<List<ScannedSignal>> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        executeGetArray("$baseUrl/signals?scan_now=true", authToken).map { arr ->
            parseSignals(arr)
        }
    }

    suspend fun reconcileAmbiguousOrders(): Result<Int> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        executePostJson("$baseUrl/orders/reconcile", authToken, JSONObject()).map { obj ->
            obj.optInt("remaining_ambiguous", 0)
        }
    }

    suspend fun fetchSignalsHistory(
        symbol: String? = null,
        direction: String? = null,
        timeframe: String? = null,
        status: String? = null,
        limit: Int = 50,
        offset: Int = 0
    ): Result<PaginatedSignalsPage> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val params = buildList {
            add("limit=$limit")
            add("offset=$offset")
            symbol?.takeIf { it.isNotBlank() }?.let { add("symbol=${URLEncoder.encode(it, "UTF-8")}") }
            direction?.takeIf { it.isNotBlank() }?.let { add("direction=${URLEncoder.encode(it, "UTF-8")}") }
            timeframe?.takeIf { it.isNotBlank() }?.let { add("timeframe=${URLEncoder.encode(it, "UTF-8")}") }
            status?.takeIf { it.isNotBlank() }?.let { add("status=${URLEncoder.encode(it, "UTF-8")}") }
        }.joinToString("&")
        executeGetJson("$baseUrl/signals/history?$params", authToken, includeAuth = true).map { obj ->
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val acc = _account.value
            val sourceLabel = "${acc.brokerName} (${acc.brokerServer})"
            val items = (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { parseSignalObject(it, sourceLabel) }
            }.filter { sig ->
                normalizeSupportedInstrument(sig.symbol) == activeSymbol &&
                    !sig.archived &&
                    sig.instrumentLockGeneration == activeLockGeneration
            }
            if (offset == 0 && symbol == null && direction == null && timeframe == null && status == null) {
                _bridgeSignals.value = items
            }
            PaginatedSignalsPage(
                items = items,
                total = obj.optInt("total", items.size),
                limit = obj.optInt("limit", limit),
                offset = obj.optInt("offset", offset),
                hasMore = obj.optBoolean("has_more", false)
            )
        }
    }

    suspend fun fetchArchivedSignals(
        limit: Int = 50,
        offset: Int = 0
    ): Result<PaginatedSignalsPage> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        executeGetJson("$baseUrl/signals/archive?limit=$limit&offset=$offset", authToken, includeAuth = true).map { obj ->
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val acc = _account.value
            val sourceLabel = "${acc.brokerName} (${acc.brokerServer})"
            val items = (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { parseSignalObject(it, sourceLabel).copy(archived = true) }
            }
            PaginatedSignalsPage(
                items = items,
                total = obj.optInt("total", items.size),
                limit = obj.optInt("limit", limit),
                offset = obj.optInt("offset", offset),
                hasMore = obj.optBoolean("has_more", false)
            )
        }
    }

    suspend fun fetchSignalDetail(signalId: String): Result<ScannedSignal> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val encodedId = URLEncoder.encode(signalId, "UTF-8")
        executeGetJson("$baseUrl/signals/$encodedId", authToken, includeAuth = true).map { obj ->
            val acc = _account.value
            val fallbackLabel = "${acc.brokerName} (${acc.brokerServer})"
            val brokerLabel = obj.optString("source_broker").ifBlank { fallbackLabel }
            parseSignalObject(obj, brokerLabel)
        }
    }

    suspend fun fetchAlerts(
        category: String? = null,
        severity: String? = null,
        symbol: String? = null,
        dateUtc: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): Result<PaginatedAlertsPage> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
        }
        val params = buildList {
            add("limit=$limit")
            add("offset=$offset")
            category?.takeIf { it.isNotBlank() }?.let { add("category=${URLEncoder.encode(it, "UTF-8")}") }
            severity?.takeIf { it.isNotBlank() }?.let { add("severity=${URLEncoder.encode(it, "UTF-8")}") }
            symbol?.takeIf { it.isNotBlank() }?.let { add("symbol=${URLEncoder.encode(it, "UTF-8")}") }
            dateUtc?.takeIf { it.isNotBlank() }?.let { add("date_utc=${URLEncoder.encode(it, "UTF-8")}") }
        }.joinToString("&")
        executeGetJson("$baseUrl/alerts?$params", authToken, includeAuth = true).map { obj ->
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { parseAlertObject(it) }
            }
            if (offset == 0 && category == null && severity == null && symbol == null && dateUtc == null) {
                _bridgeAlerts.value = items
            }
            PaginatedAlertsPage(
                items = items,
                total = obj.optInt("total", items.size),
                unreadCount = obj.optInt("unread_count", items.count { !it.acknowledged }),
                limit = obj.optInt("limit", limit),
                offset = obj.optInt("offset", offset),
                hasMore = obj.optBoolean("has_more", false)
            )
        }
    }

    suspend fun acknowledgeAlert(alertId: String, by: String = "android_operator"): Result<AegisAlert> =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank() || authToken.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
            }
            val encodedId = URLEncoder.encode(alertId, "UTF-8")
            val payload = JSONObject().put("acknowledged_by", by)
            executePostJson("$baseUrl/alerts/$encodedId/acknowledge", authToken, payload).map { obj ->
                val alertJson = obj.optJSONObject("alert")
                    ?: throw IllegalStateException("Bridge acknowledgement response missing alert payload")
                val parsed = parseAlertObject(alertJson)
                _bridgeAlerts.value = _bridgeAlerts.value.map { if (it.id == parsed.id) parsed else it }
                parsed
            }
        }

    suspend fun acknowledgeAllAlerts(by: String = "android_operator"): Result<Int> =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank() || authToken.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Windows Bridge is not connected."))
            }
            val payload = JSONObject().put("acknowledged_by", by)
            executePostJson("$baseUrl/alerts/acknowledge-all", authToken, payload).map { obj ->
                val count = obj.optInt("acknowledged_count", 0)
                val nowSec = System.currentTimeMillis() / 1000L
                _bridgeAlerts.value = _bridgeAlerts.value.map {
                    if (it.acknowledged) it else it.copy(acknowledged = true, acknowledgedEpochSec = nowSec, acknowledgedBy = by)
                }
                count
            }
        }

    suspend fun postSignalWebhook(webhookUrl: String, signal: ScannedSignal): Result<Unit> =
        withContext(Dispatchers.IO) {
            val sigInst = normalizeSupportedInstrument(signal.symbol)
            if (sigInst != activeSymbol || signal.archived || signal.instrumentLockGeneration != activeLockGeneration) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Signal sharing blocked by single-instrument hard lock (${signal.symbol} Gen #${signal.instrumentLockGeneration} != $activeSymbol Gen #$activeLockGeneration)."
                    )
                )
            }
            val url = webhookUrl.trim()
            if (url.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Webhook URL is blank"))
            }
            if (!url.startsWith("https://", ignoreCase = true)) {
                return@withContext Result.failure(IllegalArgumentException("Webhook URL must use https://"))
            }
            try {
                val rrStr = signal.riskRewardRatio?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
                val summary = buildString {
                    append("AEGIS MT5 Signal [${signal.id}]: ${signal.direction.label} ${signal.symbol} (${signal.timeframe}) ")
                    append("@ ${PriceFormatters.formatPrice(signal.entryPrice, signal.symbol)} | ")
                    append("SL: ${PriceFormatters.formatPrice(signal.stopLoss, signal.symbol)} | ")
                    append("TP: ${PriceFormatters.formatPrice(signal.takeProfit, signal.symbol)} | ")
                    append("R:R: $rrStr | Strategy: ${signal.strategy} | Conf: ${(signal.confidence * 100).toInt()}% | ")
                    append("LockGen: #${signal.instrumentLockGeneration} | ${signal.sourceBroker}")
                }
                val payload = JSONObject()
                    .put("content", summary)
                    .put("text", summary)
                    .put("signal_id", signal.id)
                    .put("instrument", signal.symbol)
                    .put("symbol", signal.symbol)
                    .put("timeframe", signal.timeframe)
                    .put("direction", signal.direction.label)
                    .put("entry_price", signal.entryPrice)
                    .put("stop_loss", signal.stopLoss ?: JSONObject.NULL)
                    .put("take_profit", signal.takeProfit ?: JSONObject.NULL)
                    .put("risk_reward_ratio", signal.riskRewardRatio ?: JSONObject.NULL)
                    .put("strategy", signal.strategy)
                    .put("confidence", signal.confidence)
                    .put("regime", signal.regime.label)
                    .put("broker", signal.sourceBroker)
                    .put("timestamp_ms", signal.createdAtMs)
                    .put("instrument_lock_generation", signal.instrumentLockGeneration)

                val req = Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("Webhook HTTP ${resp.code}"))
                    }
                }
                _events.tryEmit(DerivEventLog("Signal Auto-Shared", "Dispatched ${signal.direction.label} ${signal.symbol} signal to webhook."))
                Result.success(Unit)
            } catch (e: Exception) {
                Log.e(TAG, "Signal webhook dispatch failed", e)
                Result.failure(e)
            }
        }

    private fun executeGetJson(fullUrl: String, token: String, includeAuth: Boolean): Result<JSONObject> {
        return try {
            val reqBuilder = Request.Builder().url(fullUrl).get()
            if (includeAuth && token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = extractErrorDetail(resp.code, resp.message, body, token)
                    return if (resp.code == 401 || resp.code == 403) {
                        Result.failure(BridgeAuthException(resp.code, detail))
                    } else {
                        Result.failure(IllegalStateException(detail))
                    }
                }
                Result.success(JSONObject(body.ifBlank { "{}" }))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(redactSecret(e.localizedMessage ?: "Network timeout or unreachable bridge", token)))
        }
    }

    private fun executeGetArray(fullUrl: String, token: String): Result<JSONArray> {
        return try {
            val reqBuilder = Request.Builder().url(fullUrl).get()
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = extractErrorDetail(resp.code, resp.message, body, token)
                    return if (resp.code == 401 || resp.code == 403) {
                        Result.failure(BridgeAuthException(resp.code, detail))
                    } else {
                        Result.failure(IllegalStateException(detail))
                    }
                }
                Result.success(JSONArray(body.ifBlank { "[]" }))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(redactSecret(e.localizedMessage ?: "Network error", token)))
        }
    }

    private fun executePostJson(fullUrl: String, token: String, payload: JSONObject): Result<JSONObject> {
        return try {
            val req = Request.Builder()
                .url(fullUrl)
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = extractErrorDetail(resp.code, resp.message, body, token)
                    return if (resp.code == 401 || resp.code == 403) {
                        Result.failure(BridgeAuthException(resp.code, detail))
                    } else {
                        Result.failure(IllegalStateException(detail))
                    }
                }
                Result.success(JSONObject(body.ifBlank { "{}" }))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(redactSecret(e.localizedMessage ?: "Network request failed", token)))
        }
    }

    private fun extractErrorDetail(code: Int, httpMessage: String, body: String, token: String = authToken): String {
        val detail = runCatching {
            val obj = JSONObject(body)
            obj.optString("detail").ifBlank { obj.optString("message") }
        }.getOrNull().orEmpty()
        val raw = if (detail.isNotBlank()) "HTTP $code: $detail" else "HTTP $code: ${httpMessage.ifBlank { "Request failed" }}"
        return redactSecret(raw, token)
    }

    private fun parseDiagnostics(obj: JSONObject): BridgeDiagnostics {
        val symObj = obj.optJSONObject("resolved_symbols")
        val symMap = buildMap<String, String> {
            if (symObj != null) {
                symObj.keys().forEach { key ->
                    put(key, symObj.optString(key))
                }
            }
        }
        val parsedSelected = normalizeSupportedInstrument(obj.optString("selected_instrument")) ?: activeSymbol
        val parsedGen = obj.optInt("instrument_lock_generation", activeLockGeneration).coerceAtLeast(1)
        if (obj.has("selected_instrument")) {
            if (parsedSelected != activeSymbol || parsedGen != activeLockGeneration) {
                _bridgeSignals.value = emptyList()
            }
            activeSymbol = parsedSelected
            activeLockGeneration = parsedGen
        }
        return BridgeDiagnostics(
            mt5Connected = obj.optBoolean("mt5_connected", false),
            terminalInitialized = obj.optBoolean("terminal_initialized", false),
            terminalName = obj.optString("terminal_name").ifBlank { null },
            terminalBuild = obj.optInt("terminal_build").takeIf { it > 0 },
            terminalTradeAllowed = obj.optBoolean("terminal_trade_allowed", false),
            operatingMode = obj.optString("operating_mode", "DEMO_ONLY"),
            expectedBroker = obj.optString("expected_broker", "Deriv.com Limited"),
            actualBroker = obj.optString("actual_broker").ifBlank { null },
            configuredServer = obj.optString("configured_server").ifBlank { null },
            actualServer = obj.optString("actual_server").ifBlank { null },
            accountLogin = obj.opt("account_login")?.takeIf { it != JSONObject.NULL }?.toString(),
            accountType = obj.optString("account_type").ifBlank { null },
            brokerVerified = obj.optBoolean("broker_verified", false),
            serverVerified = obj.optBoolean("server_verified", false),
            demoVerified = obj.optBoolean("demo_verified", false),
            scanningEnabled = obj.optBoolean("scanning_enabled", false),
            executionEnabled = obj.optBoolean("execution_enabled", false),
            resolvedSymbols = symMap,
            uptimeSec = obj.optDouble("uptime_sec", 0.0),
            lastError = obj.optString("last_error").ifBlank { null },
            selectedInstrument = parsedSelected,
            hardLockEnforced = obj.optBoolean("hard_lock_enforced", true),
            instrumentLockGeneration = parsedGen,
            selectedBrokerSymbol = obj.optString("selected_broker_symbol").ifBlank { null },
            selectedInstrumentAvailable = obj.optBoolean("selected_instrument_available", false),
            openPositionsForInstrument = obj.optInt("open_positions_for_instrument", 0),
            pendingExecutionIntents = obj.optInt("pending_execution_intents", 0),
            switchEligible = obj.optBoolean("switch_eligible", false),
            switchBlockedReason = obj.optString("switch_blocked_reason").ifBlank { null }
        )
    }

    private fun parseAccount(acc: JSONObject) {
        val isDemo = acc.optBoolean("is_demo", false)
        val brokerVerified = acc.optBoolean("broker_verified", false)
        val serverVerified = acc.optBoolean("server_verified", false)
        val balance = acc.optDouble("balance", 0.0).takeIf { it.isFinite() } ?: 0.0
        val equity = acc.optDouble("equity", balance).takeIf { it.isFinite() } ?: balance
        val margin = acc.optDouble("margin", 0.0).takeIf { it.isFinite() } ?: 0.0
        val freeMargin = acc.optDouble("free_margin", equity).takeIf { it.isFinite() } ?: equity
        val marginLevel = acc.optDouble("margin_level", 0.0).takeIf { it.isFinite() } ?: 0.0
        val leverage = acc.optInt("leverage", 0)
        val explicitFloating = acc.optDouble("floating_pnl").takeIf { it.isFinite() }
            ?: acc.optDouble("profit").takeIf { it.isFinite() }
        val floating = explicitFloating ?: (equity - balance)
        val brokerCompany = acc.optString("broker_company", "Deriv.com Limited").ifBlank { "Deriv.com Limited" }
        val serverName = acc.optString("server", "").ifBlank { "UNKNOWN" }
        val loginId = acc.opt("login")?.toString().orEmpty()
        val state = parseBridgeState(acc.optString("state_label"))
        val scanning = acc.optBoolean("scanning_enabled", false)
        val exec = acc.optBoolean("execution_enabled", false)
        val opMode = acc.optString("operating_mode", "DEMO_ONLY")
        val tradeMode = acc.optString("trade_mode", if (isDemo) "DEMO" else "REAL")
        val parsedSelected = normalizeSupportedInstrument(acc.optString("selected_instrument")) ?: activeSymbol
        val parsedGen = acc.optInt("instrument_lock_generation", activeLockGeneration).coerceAtLeast(1)
        if (acc.has("selected_instrument")) {
            if (parsedSelected != activeSymbol || parsedGen != activeLockGeneration) {
                _bridgeSignals.value = emptyList()
            }
            activeSymbol = parsedSelected
            activeLockGeneration = parsedGen
        }
        val diag = _diagnostics.value

        val syncedEpochMs = acc.optLong("synced_epoch", System.currentTimeMillis() / 1000L) * 1000L
        val accountKey = "$loginId@$serverName"
        if (lastDrawdownAccountKey != null && lastDrawdownAccountKey != accountKey) {
            _drawdownHistory.value = emptyList()
        }
        lastDrawdownAccountKey = accountKey

        val rawDailyStart = acc.optDouble("daily_start_equity").takeIf { it.isFinite() && it > 0.0 }
        val rawPeakEq = acc.optDouble("peak_equity").takeIf { it.isFinite() && it > 0.0 }
        val rawDailyDdPct = acc.optDouble("daily_drawdown_pct").takeIf { it.isFinite() && it >= 0.0 }
        val rawPeakDdPct = acc.optDouble("peak_drawdown_pct").takeIf { it.isFinite() && it >= 0.0 }
        val rawMaxDailyDd = acc.optDouble("max_daily_drawdown_pct").takeIf { it.isFinite() && it > 0.0 }
        val rawMaxPeakDd = acc.optDouble("max_peak_drawdown_pct").takeIf { it.isFinite() && it > 0.0 }

        val effectiveDailyStart = rawDailyStart ?: if (balance > 0.0) balance else equity
        val priorMaxPeak = _drawdownHistory.value.maxOfOrNull { it.peakEquity } ?: 0.0
        val effectivePeak = rawPeakEq ?: maxOf(priorMaxPeak, balance, equity)

        val computedDailyDd = rawDailyDdPct ?: if (effectiveDailyStart > 0.0) {
            kotlin.math.max(0.0, ((effectiveDailyStart - equity) / effectiveDailyStart) * 100.0)
        } else 0.0
        val computedPeakDd = rawPeakDdPct ?: if (effectivePeak > 0.0) {
            kotlin.math.max(0.0, ((effectivePeak - equity) / effectivePeak) * 100.0)
        } else 0.0

        val effectiveDailyPnl = if (rawDailyStart != null) equity - rawDailyStart else floating
        val effectiveDailyPnlBase = rawDailyStart ?: balance

        val statusMsg = buildString {
            append("$brokerCompany ($serverName) • #$loginId • $tradeMode")
            if (!brokerVerified) append(" • BROKER MISMATCH")
            if (!serverVerified) append(" • SERVER MISMATCH")
            if (!isDemo) append(" • LIVE EXECUTION REJECTED")
        }

        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTED,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = brokerCompany,
            brokerServer = serverName,
            loginId = loginId,
            accountTypeLabel = if (isDemo) "MT5 DEMO" else "MT5 LIVE (LOCKED)",
            isVirtual = isDemo,
            currency = acc.optString("currency", "USD").ifBlank { "USD" },
            balance = balance,
            equity = equity,
            margin = margin,
            freeMargin = freeMargin,
            marginLevel = marginLevel,
            leverage = leverage,
            tradeAllowed = acc.optBoolean("trade_allowed", false),
            brokerVerified = brokerVerified,
            serverVerified = serverVerified,
            operatingMode = opMode,
            bridgeState = state,
            scanningEnabled = scanning,
            executionEnabled = exec,
            floatingPnl = floating,
            dailyPnl = effectiveDailyPnl,
            dailyPnlPct = if (effectiveDailyPnlBase > 0) (effectiveDailyPnl / effectiveDailyPnlBase) * 100.0 else 0.0,
            dailyStartEquity = rawDailyStart ?: effectiveDailyStart,
            peakEquity = rawPeakEq ?: effectivePeak,
            bridgeDailyDrawdownPct = computedDailyDd,
            bridgePeakDrawdownPct = computedPeakDd,
            bridgeMaxDailyDrawdownPct = rawMaxDailyDd,
            bridgeMaxPeakDrawdownPct = rawMaxPeakDd,
            statusMessage = statusMsg,
            lastSyncedEpochMs = syncedEpochMs,
            selectedInstrument = parsedSelected,
            hardLockEnforced = acc.optBoolean("hard_lock_enforced", true),
            instrumentLockGeneration = parsedGen,
            selectedBrokerSymbol = diag?.selectedBrokerSymbol ?: parsedSelected,
            selectedInstrumentAvailable = diag?.selectedInstrumentAvailable ?: false,
            openPositionsForInstrument = diag?.openPositionsForInstrument ?: 0,
            pendingExecutionIntents = diag?.pendingExecutionIntents ?: 0,
            switchEligible = diag?.switchEligible ?: false,
            switchBlockedReason = diag?.switchBlockedReason
        )

        val currentHistory = _drawdownHistory.value
        val lastSample = currentHistory.lastOrNull()
        val sampleTs = if (lastSample != null && syncedEpochMs <= lastSample.timestampMs) {
            lastSample.timestampMs + 1L
        } else {
            syncedEpochMs
        }
        val changed = lastSample == null ||
            kotlin.math.abs(lastSample.equity - equity) > 1e-4 ||
            kotlin.math.abs(lastSample.dailyDrawdownPct - computedDailyDd) > 1e-4 ||
            kotlin.math.abs(lastSample.peakDrawdownPct - computedPeakDd) > 1e-4 ||
            (syncedEpochMs - lastSample.timestampMs) >= 2_500L

        if (changed) {
            val newSample = DrawdownSample(
                timestampMs = sampleTs,
                equity = equity,
                dailyStartEquity = effectiveDailyStart,
                peakEquity = effectivePeak,
                dailyDrawdownPct = computedDailyDd,
                peakDrawdownPct = computedPeakDd
            )
            _drawdownHistory.value = (currentHistory + newSample).takeLast(120)
        }
    }

    private fun parseQuote(mkt: JSONObject) {
        val m1 = parseCandles(mkt.optJSONArray("candles_m1"))
        val m5 = parseCandles(mkt.optJSONArray("candles_m5"))
        val m15 = parseCandles(mkt.optJSONArray("candles_m15"))
        val spec = mkt.optJSONObject("spec")
        val bid = mkt.optDouble("bid").takeIf { it.isFinite() }
        val ask = mkt.optDouble("ask").takeIf { it.isFinite() }
        val spreadPts = mkt.optDouble("spread_points", 0.0).takeIf { it.isFinite() } ?: 0.0
        val point = spec?.optDouble("point", 0.01)?.takeIf { it.isFinite() && it > 0.0 } ?: 0.01
        val reqSym = mkt.optString("requested_symbol", activeSymbol)
        val brokerSym = mkt.optString("broker_symbol", reqSym)
        val sessionOpen = spec?.optBoolean("session_open", true) ?: true

        _quote.value = MarketQuote(
            symbol = brokerSym,
            displayName = "$reqSym (MT5)",
            bid = bid,
            ask = ask,
            spreadPoints = spreadPts,
            pipSize = point,
            exchangeOpen = sessionOpen,
            quoteEpochMs = mkt.optLong("tick_epoch", System.currentTimeMillis() / 1000L) * 1000L,
            quoteAgeSec = mkt.optLong("quote_age_sec", 0L),
            m1Candles = m1,
            m5Candles = m5,
            m15Candles = m15,
            atr14 = Indicators.latestAtr(m1, 14),
            historicalAtr = Indicators.historicalAtrBaseline(m1, 14, 60),
            rsi14 = Indicators.latestRsi(m1, 14),
            ema9 = Indicators.latestEma(m1, 9),
            ema21 = Indicators.latestEma(m1, 21),
            ema50 = Indicators.latestEma(m1, 50),
            swingHigh = Indicators.swingHigh(m1, 20),
            swingLow = Indicators.swingLow(m1, 20),
            regime = Indicators.detectMarketRegime(m1, m5, spreadPts, sessionOpen)
        )
    }

    private fun parseCandles(arr: JSONArray?): List<OhlcCandle> {
        if (arr == null) return emptyList()
        val out = ArrayList<OhlcCandle>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val o = c.optDouble("open")
            val h = c.optDouble("high")
            val l = c.optDouble("low")
            val cl = c.optDouble("close")
            if (o.isFinite() && h.isFinite() && l.isFinite() && cl.isFinite()) {
                out.add(OhlcCandle(c.optLong("time"), o, h, l, cl))
            }
        }
        return out
    }

    private fun parsePositions(arr: JSONArray) {
        val list = ArrayList<OpenPosition>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val dir = if (p.optString("direction").equals("SELL", true)) SignalDirection.SELL else SignalDirection.BUY
            val entry = p.optDouble("entry_price", 0.0).takeIf { it.isFinite() } ?: 0.0
            val curr = p.optDouble("current_price", entry).takeIf { it.isFinite() } ?: entry
            list.add(
                OpenPosition(
                    contractId = p.opt("ticket")?.toString().orEmpty(),
                    basketId = "MT5-${p.optString("symbol", "XAUUSD")}",
                    symbol = p.optString("symbol", "XAUUSD"),
                    direction = dir,
                    volumeOrStake = p.optDouble("volume", 0.01).takeIf { it.isFinite() } ?: 0.01,
                    entryPrice = entry,
                    currentPrice = curr,
                    initialSl = p.optDouble("sl").takeIf { it.isFinite() && it > 0.0 },
                    currentSl = p.optDouble("sl").takeIf { it.isFinite() && it > 0.0 },
                    tp = p.optDouble("tp").takeIf { it.isFinite() && it > 0.0 },
                    floatingPnl = p.optDouble("profit", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    stopStage = StopStage.INITIAL_STOP,
                    lockedProfitUsd = 0.0,
                    riskAllocationPct = 0.10,
                    openEpochSec = p.optLong("open_time", System.currentTimeMillis() / 1000L),
                    comment = p.optString("comment", "AEGIS")
                )
            )
        }
        _openPositions.value = list
    }

    private fun parsePendingOrders(arr: JSONArray) {
        val list = ArrayList<PendingOrder>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                PendingOrder(
                    ticket = o.optLong("ticket", 0L),
                    symbol = o.optString("symbol", ""),
                    orderType = o.optString("order_type", "LIMIT"),
                    volume = o.optDouble("volume", 0.01).takeIf { it.isFinite() } ?: 0.01,
                    priceOpen = o.optDouble("price_open", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    sl = o.optDouble("sl").takeIf { it.isFinite() && it > 0.0 },
                    tp = o.optDouble("tp").takeIf { it.isFinite() && it > 0.0 },
                    setupTimeEpochSec = o.optLong("setup_time", 0L),
                    comment = o.optString("comment", "")
                )
            )
        }
        _pendingOrders.value = list
    }

    private fun parseHistory(arr: JSONArray) {
        val list = ArrayList<ClosedTrade>(arr.length())
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val closeSec = t.optLong("close_time", 0L)
            list.add(
                ClosedTrade(
                    transactionId = t.opt("deal_id")?.toString().orEmpty(),
                    contractId = t.opt("order_id")?.toString().orEmpty(),
                    symbol = t.optString("symbol", "XAUUSD"),
                    actionType = t.optString("direction", "BUY"),
                    buyPrice = t.optDouble("entry_price", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    sellPrice = t.optDouble("exit_price", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    profitLoss = t.optDouble("profit", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    purchaseEpochSec = closeSec,
                    sellEpochSec = closeSec,
                    shortcode = t.optString("comment", "MT5_DEAL"),
                    entrySpot = t.optDouble("entry_price").takeIf { it.isFinite() && it > 0.0 }
                )
            )
        }
        _closedTrades.value = list
    }

    private fun parseSignals(arr: JSONArray): List<ScannedSignal> {
        val acc = _account.value
        val sourceLabel = "${acc.brokerName} (${acc.brokerServer})"
        val out = ArrayList<ScannedSignal>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val parsed = parseSignalObject(s, sourceLabel)
            val sigInst = normalizeSupportedInstrument(parsed.symbol)
            if (sigInst == activeSymbol && !parsed.archived && parsed.instrumentLockGeneration == activeLockGeneration) {
                out.add(parsed)
            }
        }
        _bridgeSignals.value = out
        return out
    }

    private fun parseSignalObject(s: JSONObject, sourceLabel: String): ScannedSignal {
        val dir = when (s.optString("direction").uppercase(Locale.US)) {
            "BUY" -> SignalDirection.BUY
            "SELL" -> SignalDirection.SELL
            else -> SignalDirection.NO_TRADE
        }
        val regime = runCatching { MarketRegime.valueOf(s.optString("regime")) }
            .getOrDefault(MarketRegime.NO_DATA)
        val rawStatus = s.optString("status").ifBlank { s.optString("execution_status", "DETECTED") }
        val status = SignalStatus.fromRaw(rawStatus)
        val reasonsArr = s.optJSONArray("validation_reasons")
        val reasons = if (reasonsArr != null) {
            (0 until reasonsArr.length()).mapNotNull { idx -> reasonsArr.optString(idx).takeIf { it.isNotBlank() } }
        } else {
            emptyList()
        }
        val createdSec = s.optLong("created_epoch", System.currentTimeMillis() / 1000L)
        val updatedSec = if (!s.isNull("updated_epoch")) s.optLong("updated_epoch", createdSec) else createdSec
        fun optFiniteDouble(key: String): Double? {
            if (s.isNull(key) || !s.has(key)) return null
            val v = s.optDouble(key)
            return v.takeIf { it.isFinite() }
        }
        val rawSym = s.optString("symbol").ifBlank { s.optString("instrument", activeSymbol) }
        val strat = s.optString("strategy").ifBlank { s.optString("strategy_id", "EMA_MOMENTUM_ATR_V1") }

        return ScannedSignal(
            id = s.optString("signal_id"),
            symbol = rawSym,
            timeframe = s.optString("timeframe", "M1"),
            direction = dir,
            confidence = s.optDouble("confidence", 0.0).takeIf { it.isFinite() } ?: 0.0,
            entryPrice = s.optDouble("entry_price", 0.0).takeIf { it.isFinite() } ?: 0.0,
            stopLoss = optFiniteDouble("stop_loss")?.takeIf { it > 0.0 },
            takeProfit = optFiniteDouble("take_profit")?.takeIf { it > 0.0 },
            regime = regime,
            sourceBroker = sourceLabel,
            winningAgent = strat,
            rationale = s.optString("rationale", ""),
            candleEpochSec = s.optLong("candle_epoch", 0L),
            createdAtMs = createdSec * 1000L,
            executionStatus = status.label,
            riskRewardRatio = optFiniteDouble("risk_reward_ratio") ?: optFiniteDouble("risk_reward"),
            expiresEpochSec = if (!s.isNull("expires_epoch")) s.optLong("expires_epoch").takeIf { it > 0L } else null,
            strategy = strat,
            status = status,
            ema9 = optFiniteDouble("ema9"),
            ema21 = optFiniteDouble("ema21"),
            ema50 = optFiniteDouble("ema50"),
            rsi14 = optFiniteDouble("rsi14"),
            atr14 = optFiniteDouble("atr14"),
            spreadPoints = optFiniteDouble("spread_points"),
            quoteAgeSec = if (!s.isNull("quote_age_sec") && s.has("quote_age_sec")) s.optInt("quote_age_sec") else null,
            validationPassed = if (!s.isNull("validation_passed") && s.has("validation_passed")) s.optBoolean("validation_passed") else null,
            validationReasons = reasons,
            rejectionReason = if (!s.isNull("rejection_reason")) s.optString("rejection_reason").ifBlank { null } else null,
            updatedAtMs = updatedSec * 1000L,
            executionTicket = if (!s.isNull("execution_ticket")) s.optLong("execution_ticket").takeIf { it > 0L } else null,
            executionIntentId = if (!s.isNull("execution_intent_id")) s.optString("execution_intent_id").ifBlank { null } else null,
            executionError = if (!s.isNull("execution_error")) s.optString("execution_error").ifBlank { null } else null,
            instrumentLockGeneration = s.optInt("instrument_lock_generation", 1).coerceAtLeast(1),
            archived = s.optBoolean("archived", false),
            invalidatedReason = if (!s.isNull("invalidated_reason")) s.optString("invalidated_reason").ifBlank { null } else null
        )
    }

    private fun parseAlertObject(obj: JSONObject): AegisAlert {
        val createdSec = obj.optLong("created_epoch", System.currentTimeMillis() / 1000L)
        val createdUtc = obj.optString("created_utc").ifBlank {
            java.time.Instant.ofEpochSecond(createdSec).toString()
        }
        val ackEpoch = if (!obj.isNull("acknowledged_epoch")) obj.optLong("acknowledged_epoch").takeIf { it > 0L } else null
        val ackUtc = if (!obj.isNull("acknowledged_utc")) obj.optString("acknowledged_utc").ifBlank { null } else null
        return AegisAlert(
            id = obj.optString("alert_id"),
            dedupKey = obj.optString("dedup_key", obj.optString("alert_id")),
            category = AlertCategory.fromRaw(obj.optString("category")),
            severity = AlertSeverity.fromRaw(obj.optString("severity")),
            source = obj.optString("source", "bridge"),
            symbol = if (!obj.isNull("symbol")) obj.optString("symbol").ifBlank { null } else null,
            signalId = if (!obj.isNull("signal_id")) obj.optString("signal_id").ifBlank { null } else null,
            ticket = if (!obj.isNull("ticket")) obj.optLong("ticket").takeIf { it > 0L } else null,
            message = obj.optString("message", ""),
            createdEpochSec = createdSec,
            createdUtc = createdUtc,
            acknowledged = obj.optBoolean("acknowledged", false),
            acknowledgedEpochSec = ackEpoch,
            acknowledgedUtc = ackUtc,
            acknowledgedBy = if (!obj.isNull("acknowledged_by")) obj.optString("acknowledged_by").ifBlank { null } else null
        )
    }

    private fun parseControlResponse(obj: JSONObject): BridgeControlStatus {
        return BridgeControlStatus(
            scanningEnabled = obj.optBoolean("scanning_enabled", false),
            executionEnabled = obj.optBoolean("execution_enabled", false),
            operatingMode = obj.optString("operating_mode", "DEMO_ONLY"),
            state = parseBridgeState(obj.optString("state_label")),
            message = obj.optString("message", "Bridge control updated")
        )
    }
}
