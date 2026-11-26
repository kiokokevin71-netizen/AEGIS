package com.example.data.remote

import android.util.Log
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.BridgeConnectionCheckResult
import com.example.domain.model.BridgeDiagnostics
import com.example.domain.model.BridgeOperatingState
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.domain.model.MarketQuote
import com.example.domain.model.MarketRegime
import com.example.domain.model.OhlcCandle
import com.example.domain.model.OpenPosition
import com.example.domain.model.PendingOrder
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.StopStage
import com.example.domain.quant.Indicators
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
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null

    @Volatile private var baseUrl: String = ""
    @Volatile private var authToken: String = ""
    @Volatile private var expectedBroker: String = "Deriv.com Limited"
    @Volatile private var configuredServer: String = ""
    @Volatile private var activeSymbol: String = "XAUUSD"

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

    private val _diagnostics = MutableStateFlow<BridgeDiagnostics?>(null)
    val diagnostics: StateFlow<BridgeDiagnostics?> = _diagnostics.asStateFlow()

    private val _events = MutableSharedFlow<DerivEventLog>(extraBufferCapacity = 32)
    val events: SharedFlow<DerivEventLog> = _events.asSharedFlow()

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
        this.activeSymbol = symbol.trim().ifBlank { "XAUUSD" }.uppercase(Locale.US)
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
        pollingJob?.cancel()
        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTING,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = this.expectedBroker,
            brokerServer = this.configuredServer.ifBlank { "DISCOVERING..." },
            bridgeState = BridgeOperatingState.CONNECTING,
            statusMessage = "Connecting to AEGIS Windows Bridge at $normalizedUrl..."
        )

        pollingJob = scope.launch {
            var backoffMs = 2500L
            while (isActive) {
                val res = syncAllOnce()
                if (res.isSuccess) {
                    backoffMs = 2500L
                    delay(2500L)
                } else {
                    val msg = res.exceptionOrNull()?.message.orEmpty()
                    if (msg.contains("HTTP 401") || msg.contains("HTTP 403")) {
                        // Stop polling on invalid/missing token until operator updates credentials
                        break
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                }
            }
        }
    }

    fun disconnect(reason: String = "Disconnected") {
        pollingJob?.cancel()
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
        _diagnostics.value = null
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
            return@withContext Result.failure(IllegalStateException(msg))
        }

        // 1. Fetch diagnostics (non-fatal if MT5 offline)
        executeGetJson("$url/diagnostics", token, includeAuth = true).onSuccess { diagJson ->
            _diagnostics.value = parseDiagnostics(diagJson)
        }

        // 2. Fetch account telemetry
        val accountRes = executeGetJson("$url/account", token, includeAuth = true)
        if (accountRes.isFailure) {
            val msg = accountRes.exceptionOrNull()?.message ?: "Failed querying /account"
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                bridgeState = BridgeOperatingState.DISCONNECTED,
                executionEnabled = false,
                statusMessage = msg
            )
            return@withContext Result.failure(IllegalStateException(msg))
        }
        parseAccount(accountRes.getOrThrow())

        // 3. Fetch live quote + OHLC candles for selected symbol
        val encodedSym = URLEncoder.encode(activeSymbol, "UTF-8")
        executeGetJson("$url/quotes/$encodedSym", token, includeAuth = true).onSuccess { quoteJson ->
            parseQuote(quoteJson)
        }

        // 4. Fetch open positions, pending orders, history deals, and signals
        executeGetArray("$url/positions", token).onSuccess { arr ->
            parsePositions(arr)
        }
        executeGetArray("$url/orders", token).onSuccess { arr ->
            parsePendingOrders(arr)
        }
        executeGetArray("$url/history?days=14", token).onSuccess { arr ->
            parseHistory(arr)
        }
        executeGetArray("$url/signals?scan_now=false", token).onSuccess { arr ->
            parseSignals(arr)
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
        val payload = JSONObject()
            .put("symbol", symbol.uppercase(Locale.US))
            .put("direction", direction.label)
            .put("volume", volumeLots)
            .put("stop_loss", stopLoss ?: JSONObject.NULL)
            .put("take_profit", takeProfit ?: JSONObject.NULL)
            .put("signal_id", signalId ?: JSONObject.NULL)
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
        val payload = JSONObject()
            .put("symbol", symbol.uppercase(Locale.US))
            .put("direction", direction.label)
            .put("volume", volumeLots)
            .put("stop_loss", stopLoss ?: JSONObject.NULL)
            .put("take_profit", takeProfit ?: JSONObject.NULL)
            .put("signal_id", signalId ?: JSONObject.NULL)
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
                        receipt.filledPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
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

    suspend fun postSignalWebhook(webhookUrl: String, signal: ScannedSignal): Result<Unit> =
        withContext(Dispatchers.IO) {
            val url = webhookUrl.trim()
            if (url.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Webhook URL is blank"))
            }
            if (!url.startsWith("https://", ignoreCase = true)) {
                return@withContext Result.failure(IllegalArgumentException("Webhook URL must use https://"))
            }
            try {
                val summary = buildString {
                    append("AEGIS MT5 Signal: ${signal.direction.label} ${signal.symbol} (${signal.timeframe}) ")
                    append("@ ${String.format(Locale.US, "%.2f", signal.entryPrice)} | ")
                    append("SL: ${signal.stopLoss?.let { String.format(Locale.US, "%.2f", it) } ?: "--"} | ")
                    append("TP: ${signal.takeProfit?.let { String.format(Locale.US, "%.2f", it) } ?: "--"} | ")
                    append("Conf: ${(signal.confidence * 100).toInt()}% | ${signal.sourceBroker}")
                }
                val payload = JSONObject()
                    .put("content", summary)
                    .put("text", summary)
                    .put("symbol", signal.symbol)
                    .put("timeframe", signal.timeframe)
                    .put("direction", signal.direction.label)
                    .put("entry_price", signal.entryPrice)
                    .put("stop_loss", signal.stopLoss ?: JSONObject.NULL)
                    .put("take_profit", signal.takeProfit ?: JSONObject.NULL)
                    .put("confidence", signal.confidence)
                    .put("regime", signal.regime.label)
                    .put("broker", signal.sourceBroker)
                    .put("timestamp_ms", signal.createdAtMs)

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
                    return Result.failure(IllegalStateException(extractErrorDetail(resp.code, resp.message, body)))
                }
                Result.success(JSONObject(body.ifBlank { "{}" }))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Network timeout or unreachable bridge"))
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
                    return Result.failure(IllegalStateException(extractErrorDetail(resp.code, resp.message, body)))
                }
                Result.success(JSONArray(body.ifBlank { "[]" }))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Network error"))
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
                    return Result.failure(IllegalStateException(extractErrorDetail(resp.code, resp.message, body)))
                }
                Result.success(JSONObject(body.ifBlank { "{}" }))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Network request failed"))
        }
    }

    private fun extractErrorDetail(code: Int, httpMessage: String, body: String): String {
        val detail = runCatching {
            val obj = JSONObject(body)
            obj.optString("detail").ifBlank { obj.optString("message") }
        }.getOrNull().orEmpty()
        return if (detail.isNotBlank()) "HTTP $code: $detail" else "HTTP $code: ${httpMessage.ifBlank { "Request failed" }}"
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
            lastError = obj.optString("last_error").ifBlank { null }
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
        val floating = equity - balance
        val brokerCompany = acc.optString("broker_company", "Deriv.com Limited").ifBlank { "Deriv.com Limited" }
        val serverName = acc.optString("server", "").ifBlank { "UNKNOWN" }
        val loginId = acc.opt("login")?.toString().orEmpty()
        val state = parseBridgeState(acc.optString("state_label"))
        val scanning = acc.optBoolean("scanning_enabled", false)
        val exec = acc.optBoolean("execution_enabled", false)
        val opMode = acc.optString("operating_mode", "DEMO_ONLY")
        val tradeMode = acc.optString("trade_mode", if (isDemo) "DEMO" else "REAL")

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
            dailyPnl = floating,
            dailyPnlPct = if (balance > 0) (floating / balance) * 100.0 else 0.0,
            statusMessage = statusMsg,
            lastSyncedEpochMs = acc.optLong("synced_epoch", System.currentTimeMillis() / 1000L) * 1000L
        )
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
            val dir = when (s.optString("direction").uppercase(Locale.US)) {
                "BUY" -> SignalDirection.BUY
                "SELL" -> SignalDirection.SELL
                else -> SignalDirection.NO_TRADE
            }
            val regime = runCatching { MarketRegime.valueOf(s.optString("regime")) }
                .getOrDefault(MarketRegime.NO_DATA)
            out.add(
                ScannedSignal(
                    id = s.optString("signal_id"),
                    symbol = s.optString("symbol", "XAUUSD"),
                    timeframe = s.optString("timeframe", "M1"),
                    direction = dir,
                    confidence = s.optDouble("confidence", 0.0),
                    entryPrice = s.optDouble("entry_price", 0.0),
                    stopLoss = s.optDouble("stop_loss").takeIf { it.isFinite() && it > 0.0 },
                    takeProfit = s.optDouble("take_profit").takeIf { it.isFinite() && it > 0.0 },
                    regime = regime,
                    sourceBroker = sourceLabel,
                    winningAgent = s.optString("strategy", "BRIDGE_SCANNER"),
                    rationale = s.optString("rationale", ""),
                    candleEpochSec = s.optLong("candle_epoch", 0L),
                    createdAtMs = s.optLong("created_epoch", System.currentTimeMillis() / 1000L) * 1000L,
                    executionStatus = s.optString("execution_status", "SCAN_ONLY"),
                    riskRewardRatio = s.optDouble("risk_reward_ratio").takeIf { it.isFinite() },
                    expiresEpochSec = s.optLong("expires_epoch").takeIf { it > 0L },
                    strategy = s.optString("strategy", "EMA_MOMENTUM_ATR_V1")
                )
            )
        }
        _bridgeSignals.value = out
        return out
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
