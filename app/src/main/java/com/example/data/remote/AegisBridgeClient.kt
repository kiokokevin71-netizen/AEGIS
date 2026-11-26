package com.example.data.remote

import android.util.Log
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.domain.model.MarketQuote
import com.example.domain.model.OhlcCandle
import com.example.domain.model.OpenPosition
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
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

class AegisBridgeClient(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "AegisBridgeClient"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    @Volatile private var baseUrl: String = ""
    @Volatile private var authToken: String = ""
    @Volatile private var mt5Login: String = ""
    @Volatile private var mt5Password: String = ""
    @Volatile private var mt5Broker: String = ""
    @Volatile private var mt5Server: String = ""
    @Volatile private var mt5Symbol: String = "XAUUSD"

    private val _account = MutableStateFlow(AccountTelemetry(connectionType = ConnectionType.AEGIS_BRIDGE))
    val account: StateFlow<AccountTelemetry> = _account.asStateFlow()

    private val _quote = MutableStateFlow(MarketQuote())
    val quote: StateFlow<MarketQuote> = _quote.asStateFlow()

    private val _openPositions = MutableStateFlow<List<OpenPosition>>(emptyList())
    val openPositions: StateFlow<List<OpenPosition>> = _openPositions.asStateFlow()

    private val _closedTrades = MutableStateFlow<List<ClosedTrade>>(emptyList())
    val closedTrades: StateFlow<List<ClosedTrade>> = _closedTrades.asStateFlow()

    private val _events = MutableSharedFlow<DerivEventLog>(extraBufferCapacity = 32)
    val events: SharedFlow<DerivEventLog> = _events.asSharedFlow()

    fun connect(url: String, bearerToken: String) {
        connectMt5(
            url = url,
            bearerToken = bearerToken,
            login = mt5Login,
            password = mt5Password,
            broker = mt5Broker,
            server = mt5Server,
            symbol = mt5Symbol,
            autoExecute = false
        )
    }

    fun connectMt5(
        url: String,
        bearerToken: String,
        login: String,
        password: String,
        broker: String,
        server: String,
        symbol: String,
        autoExecute: Boolean
    ) {
        val raw = url.trim().trimEnd('/')
        if (raw.isBlank()) {
            disconnect("MT5 Bridge URL is required to connect your MetaTrader 5 terminal.")
            return
        }
        val normalized = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
            raw
        } else {
            "http://$raw"
        }

        pollingJob?.cancel()
        baseUrl = normalized
        authToken = bearerToken.trim()
        mt5Login = login.trim()
        mt5Password = password
        mt5Broker = broker.trim()
        mt5Server = server.trim()
        mt5Symbol = symbol.trim().ifBlank { "XAUUSD" }.uppercase(Locale.US)

        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTING,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = mt5Broker.ifBlank { "MT5 Bridge" },
            brokerServer = mt5Server.ifBlank { "CONNECTING" },
            loginId = mt5Login,
            statusMessage = "Authorizing MT5 account ${mt5Login.ifBlank { "session" }} on ${mt5Broker.ifBlank { normalized }}..."
        )

        pollingJob = scope.launch {
            if (mt5Login.isNotBlank()) {
                val handshakeOk = performMt5ConnectHandshake(autoExecute)
                if (!handshakeOk) return@launch
            }
            while (isActive) {
                fetchOnce()
                delay(2500L)
            }
        }
    }

    fun disconnect(reason: String = "Disconnected") {
        pollingJob?.cancel()
        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.DISCONNECTED,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            statusMessage = reason
        )
        _quote.value = MarketQuote()
        _openPositions.value = emptyList()
        _closedTrades.value = emptyList()
    }

    private fun performMt5ConnectHandshake(autoExecute: Boolean): Boolean {
        return try {
            val payload = JSONObject()
                .put("login", mt5Login)
                .put("password", mt5Password)
                .put("broker", mt5Broker)
                .put("server", mt5Server)
                .put("symbol", mt5Symbol)
                .put("auto_execute", autoExecute)
            val reqBuilder = Request.Builder()
                .url("$baseUrl/api/mt5/connect")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
            if (authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $authToken")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                when {
                    resp.isSuccessful -> {
                        val body = resp.body?.string().orEmpty()
                        if (body.isNotBlank() && body.trimStart().startsWith("{")) {
                            val json = JSONObject(body)
                            if (json.has("account") || json.has("balance")) {
                                parseTelemetry(json)
                            }
                        }
                        _events.tryEmit(
                            DerivEventLog(
                                "MT5 Account Connected",
                                "Authorized MT5 #$mt5Login on ${mt5Broker.ifBlank { "Broker" }} (${mt5Server.ifBlank { "Default" }})."
                            )
                        )
                        true
                    }
                    resp.code == 404 -> {
                        // Lightweight bridge without /api/mt5/connect route: proceed directly to /api/telemetry polling
                        _events.tryEmit(
                            DerivEventLog(
                                "MT5 Telemetry Poll",
                                "Bridge uses /api/telemetry directly; polling live charts for $mt5Symbol."
                            )
                        )
                        true
                    }
                    else -> {
                        val errMsg = "MT5 authorization failed (HTTP ${resp.code}): ${resp.message}"
                        _account.value = _account.value.copy(
                            connectionStatus = ConnectionStatus.ERROR,
                            statusMessage = errMsg
                        )
                        _events.tryEmit(DerivEventLog("MT5 Auth Failed", errMsg, isError = true))
                        false
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "MT5 connect handshake failed", e)
            val msg = e.localizedMessage ?: "Failed reaching MT5 Bridge at $baseUrl"
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                statusMessage = msg
            )
            _events.tryEmit(DerivEventLog("MT5 Connect Error", msg, isError = true))
            false
        }
    }

    suspend fun executeMt5Trade(
        symbol: String,
        direction: SignalDirection,
        volumeLots: Double,
        entryPrice: Double,
        sl: Double?,
        tp: Double?,
        confidence: Double,
        comment: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("MT5 Bridge URL is not configured"))
        }
        try {
            val payload = JSONObject()
                .put("login", mt5Login)
                .put("broker", mt5Broker)
                .put("server", mt5Server)
                .put("symbol", symbol)
                .put("action", direction.label)
                .put("volume", volumeLots)
                .put("price", entryPrice)
                .put("sl", sl ?: JSONObject.NULL)
                .put("tp", tp ?: JSONObject.NULL)
                .put("confidence", confidence)
                .put("comment", comment.take(31))

            val reqBuilder = Request.Builder()
                .url("$baseUrl/api/trade/execute")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
            if (authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $authToken")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = "HTTP ${resp.code}: ${body.ifBlank { resp.message }}"
                    _events.tryEmit(DerivEventLog("MT5 Auto-Exec Failed", msg, isError = true))
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                val ticket = runCatching {
                    val obj = JSONObject(body)
                    obj.optString("ticket").ifBlank { obj.optString("order", "EXECUTED") }
                }.getOrDefault("EXECUTED")
                _events.tryEmit(
                    DerivEventLog(
                        "MT5 Auto-Trade Executed",
                        "${direction.label} $volumeLots $symbol @ ${String.format(Locale.US, "%.2f", entryPrice)} (#$ticket)"
                    )
                )
                Result.success(ticket)
            }
        } catch (e: Exception) {
            Log.e(TAG, "MT5 trade execution error", e)
            val msg = e.localizedMessage ?: "MT5 execution request failed"
            _events.tryEmit(DerivEventLog("MT5 Auto-Exec Error", msg, isError = true))
            Result.failure(e)
        }
    }

    suspend fun postSignalWebhook(webhookUrl: String, signal: ScannedSignal): Result<Unit> =
        withContext(Dispatchers.IO) {
            val url = webhookUrl.trim()
            if (url.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Webhook URL is blank"))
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
                    .put("content", summary) // Discord compatible
                    .put("text", summary)    // Slack / generic compatible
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

    suspend fun sendControlAction(action: String): Boolean {
        if (baseUrl.isBlank()) return false
        return try {
            val reqBuilder = Request.Builder()
                .url("$baseUrl/api/control/$action")
                .post("{}".toRequestBody(JSON_MEDIA))
            if (authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $authToken")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                resp.isSuccessful
            }
        } catch (e: Exception) {
            Log.e(TAG, "Bridge control action failed: $action", e)
            false
        }
    }

    private fun fetchOnce() {
        try {
            val encodedSym = URLEncoder.encode(mt5Symbol, "UTF-8")
            val reqBuilder = Request.Builder().url("$baseUrl/api/telemetry?symbol=$encodedSym").get()
            if (authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $authToken")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _account.value = _account.value.copy(
                        connectionStatus = ConnectionStatus.ERROR,
                        statusMessage = "Bridge HTTP ${resp.code}: ${resp.message}"
                    )
                    return
                }
                val body = resp.body?.string().orEmpty()
                if (body.isNotBlank()) {
                    parseTelemetry(JSONObject(body))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Bridge polling error", e)
            _account.value = _account.value.copy(
                connectionStatus = ConnectionStatus.ERROR,
                statusMessage = e.localizedMessage ?: "Failed reaching AEGIS Bridge"
            )
        }
    }

    private fun parseTelemetry(json: JSONObject) {
        val acc = json.optJSONObject("account") ?: json
        val isDemo = acc.optBoolean("is_demo", mt5Server.contains("demo", true) || mt5Server.contains("trial", true))
        val balance = acc.optDouble("balance", 0.0).takeIf { it.isFinite() } ?: 0.0
        val equity = acc.optDouble("equity", balance).takeIf { it.isFinite() } ?: balance
        val freeMargin = acc.optDouble("free_margin", equity).takeIf { it.isFinite() } ?: equity
        val floating = acc.optDouble("floating_pnl", equity - balance).takeIf { it.isFinite() } ?: 0.0
        val dailyPnl = acc.optDouble("daily_pnl", floating).takeIf { it.isFinite() } ?: floating
        val resolvedBroker = acc.optString("broker", "").ifBlank { mt5Broker.ifBlank { "MT5 Broker" } }
        val resolvedServer = acc.optString("server", "").ifBlank { mt5Server.ifBlank { "MT5-Server" } }
        val resolvedLogin = acc.optString("login", "").ifBlank { mt5Login.ifBlank { "MT5" } }

        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTED,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = resolvedBroker,
            brokerServer = resolvedServer,
            loginId = resolvedLogin,
            accountTypeLabel = if (isDemo) "MT5 DEMO" else "MT5 LIVE",
            isVirtual = isDemo,
            currency = acc.optString("currency", "USD").ifBlank { "USD" },
            balance = balance,
            equity = equity,
            freeMargin = freeMargin,
            floatingPnl = floating,
            dailyPnl = dailyPnl,
            dailyPnlPct = if (balance > 0) (dailyPnl / balance) * 100.0 else 0.0,
            statusMessage = "Connected to $resolvedBroker ($resolvedServer) #$resolvedLogin",
            lastSyncedEpochMs = System.currentTimeMillis()
        )

        json.optJSONObject("market")?.let { mkt ->
            val candlesArr = mkt.optJSONArray("m1_candles")
            val candles = mutableListOf<OhlcCandle>()
            if (candlesArr != null) {
                for (i in 0 until candlesArr.length()) {
                    val c = candlesArr.optJSONObject(i) ?: continue
                    val o = c.optDouble("open")
                    val h = c.optDouble("high")
                    val l = c.optDouble("low")
                    val cl = c.optDouble("close")
                    if (o.isFinite() && h.isFinite() && l.isFinite() && cl.isFinite()) {
                        candles.add(OhlcCandle(c.optLong("time"), o, h, l, cl))
                    }
                }
            }
            val bid = mkt.optDouble("bid").takeIf { it.isFinite() }
            val ask = mkt.optDouble("ask").takeIf { it.isFinite() }
            val spreadPts = mkt.optDouble("spread_points", 0.0).takeIf { it.isFinite() } ?: 0.0
            val pip = mkt.optDouble("point", 0.01).takeIf { it.isFinite() && it > 0 } ?: 0.01
            _quote.value = MarketQuote(
                symbol = mkt.optString("symbol", "XAUUSD"),
                displayName = "XAU/USD (MT5)",
                bid = bid,
                ask = ask,
                spreadPoints = spreadPts,
                pipSize = pip,
                exchangeOpen = mkt.optBoolean("tradable", true),
                quoteEpochMs = System.currentTimeMillis(),
                quoteAgeSec = mkt.optLong("quote_age_sec", 0L),
                m1Candles = candles,
                atr14 = Indicators.latestAtr(candles, 14),
                historicalAtr = Indicators.historicalAtrBaseline(candles, 14, 60),
                rsi14 = Indicators.latestRsi(candles, 14),
                ema9 = Indicators.latestEma(candles, 9),
                ema21 = Indicators.latestEma(candles, 21),
                ema50 = Indicators.latestEma(candles, 50),
                swingHigh = Indicators.swingHigh(candles, 20),
                swingLow = Indicators.swingLow(candles, 20),
                regime = Indicators.detectMarketRegime(candles, emptyList(), spreadPts, true)
            )
        }

        json.optJSONArray("positions")?.let { arr ->
            val positions = mutableListOf<OpenPosition>()
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                val dir = if (p.optString("direction").equals("SELL", true)) SignalDirection.SELL else SignalDirection.BUY
                val entry = p.optDouble("entry_price", 0.0).takeIf { it.isFinite() } ?: 0.0
                val curr = p.optDouble("current_price", entry).takeIf { it.isFinite() } ?: entry
                positions.add(
                    OpenPosition(
                        contractId = p.optString("ticket"),
                        basketId = p.optString("basket_id", "BSK-1"),
                        symbol = p.optString("symbol", "XAUUSD"),
                        direction = dir,
                        volumeOrStake = p.optDouble("volume", 0.01).takeIf { it.isFinite() } ?: 0.01,
                        entryPrice = entry,
                        currentPrice = curr,
                        initialSl = p.optDouble("initial_sl").takeIf { it.isFinite() && it > 0 },
                        currentSl = p.optDouble("sl").takeIf { it.isFinite() && it > 0 },
                        tp = p.optDouble("tp").takeIf { it.isFinite() && it > 0 },
                        floatingPnl = p.optDouble("profit", 0.0).takeIf { it.isFinite() } ?: 0.0,
                        stopStage = runCatching { StopStage.valueOf(p.optString("stop_stage")) }.getOrDefault(StopStage.INITIAL_STOP),
                        lockedProfitUsd = p.optDouble("locked_profit", 0.0).takeIf { it.isFinite() } ?: 0.0,
                        riskAllocationPct = p.optDouble("risk_pct", 0.10).takeIf { it.isFinite() } ?: 0.10,
                        openEpochSec = p.optLong("open_time", System.currentTimeMillis() / 1000L),
                        comment = p.optString("comment", "AEGIS")
                    )
                )
            }
            _openPositions.value = positions
        }

        json.optJSONArray("trades")?.let { arr ->
            val trades = mutableListOf<ClosedTrade>()
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                trades.add(
                    ClosedTrade(
                        transactionId = t.optString("deal_id"),
                        contractId = t.optString("order_id"),
                        symbol = t.optString("symbol", "XAUUSD"),
                        actionType = t.optString("direction", "BUY"),
                        buyPrice = t.optDouble("entry_price", 0.0).takeIf { it.isFinite() } ?: 0.0,
                        sellPrice = t.optDouble("exit_price", 0.0).takeIf { it.isFinite() } ?: 0.0,
                        profitLoss = t.optDouble("profit", 0.0).takeIf { it.isFinite() } ?: 0.0,
                        purchaseEpochSec = t.optLong("open_time"),
                        sellEpochSec = t.optLong("close_time"),
                        shortcode = t.optString("comment", "AEGIS")
                    )
                )
            }
            _closedTrades.value = trades
        }
    }
}
