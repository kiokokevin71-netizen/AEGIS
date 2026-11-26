package com.example.data.remote

import android.util.Log
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ConnectionType
import com.example.domain.model.MarketQuote
import com.example.domain.model.OhlcCandle
import com.example.domain.model.OpenPosition
import com.example.domain.model.SignalDirection
import com.example.domain.model.StopStage
import com.example.domain.quant.Indicators
import com.example.util.DateFormatters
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class DerivEventLog(
    val title: String,
    val details: String,
    val isError: Boolean = false
)

class DerivWebSocketClient(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "DerivWsClient"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webSocket: WebSocket? = null
    private var keepAliveJob: Job? = null
    private var currentToken: String = ""
    private var currentAppId: String = "1089"
    @Volatile
    private var resolvedSymbol: String = "frxXAUUSD"

    private val positionsLock = Any()
    private val openPositionsMap = LinkedHashMap<String, OpenPosition>()

    private val _account = MutableStateFlow(AccountTelemetry())
    val account: StateFlow<AccountTelemetry> = _account.asStateFlow()

    private val _quote = MutableStateFlow(MarketQuote())
    val quote: StateFlow<MarketQuote> = _quote.asStateFlow()

    private val _openPositions = MutableStateFlow<List<OpenPosition>>(emptyList())
    val openPositions: StateFlow<List<OpenPosition>> = _openPositions.asStateFlow()

    private val _closedTrades = MutableStateFlow<List<ClosedTrade>>(emptyList())
    val closedTrades: StateFlow<List<ClosedTrade>> = _closedTrades.asStateFlow()

    private val _events = MutableSharedFlow<DerivEventLog>(extraBufferCapacity = 32)
    val events: SharedFlow<DerivEventLog> = _events.asSharedFlow()

    fun connect(appId: String, apiToken: String) {
        val cleanToken = apiToken.trim()
        val cleanAppId = appId.trim().ifBlank { "1089" }
        if (cleanToken.isEmpty()) {
            disconnect("Deriv API token is required to read live account data.")
            return
        }

        disconnectInternal(emitDisconnected = false)
        currentToken = cleanToken
        currentAppId = cleanAppId

        _account.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                connectionType = ConnectionType.DERIV_WEBSOCKET,
                statusMessage = "Connecting to Deriv WebSocket (App ID $cleanAppId)..."
            )
        }

        val request = Request.Builder()
            .url("wss://ws.derivws.com/websockets/v3?app_id=$cleanAppId")
            .build()

        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket opened")
                sendJson(JSONObject().put("authorize", currentToken))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "WebSocket closing: $code $reason")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "WebSocket closed: $code $reason")
                keepAliveJob?.cancel()
                if (this@DerivWebSocketClient.webSocket === webSocket) {
                    _account.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.DISCONNECTED,
                            accountTypeLabel = "DISCONNECTED",
                            brokerServer = "DISCONNECTED",
                            statusMessage = reason.ifBlank { "Connection closed ($code)." }
                        )
                    }
                    _events.tryEmit(DerivEventLog("Deriv Disconnected", "Socket closed ($code): $reason", isError = true))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failure", t)
                keepAliveJob?.cancel()
                if (this@DerivWebSocketClient.webSocket === webSocket) {
                    val msg = t.localizedMessage ?: "Network connection failure"
                    _account.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.ERROR,
                            accountTypeLabel = "DISCONNECTED",
                            brokerServer = "ERROR",
                            statusMessage = msg
                        )
                    }
                    _events.tryEmit(DerivEventLog("Connection Failure", msg, isError = true))
                }
            }
        })
    }

    fun disconnect(reason: String = "Disconnected by user") {
        disconnectInternal(emitDisconnected = true, reason = reason)
    }

    private fun disconnectInternal(emitDisconnected: Boolean, reason: String = "Disconnected") {
        keepAliveJob?.cancel()
        val oldSocket = webSocket
        webSocket = null
        oldSocket?.close(1000, "Client closing")
        synchronized(positionsLock) {
            openPositionsMap.clear()
        }
        if (emitDisconnected) {
            _account.value = AccountTelemetry(
                connectionStatus = ConnectionStatus.DISCONNECTED,
                statusMessage = reason
            )
            _quote.value = MarketQuote()
            _openPositions.value = emptyList()
            _closedTrades.value = emptyList()
        }
    }

    fun refreshAccountData() {
        if (_account.value.connectionStatus != ConnectionStatus.CONNECTED) return
        sendJson(JSONObject().put("portfolio", 1))
        sendJson(
            JSONObject()
                .put("profit_table", 1)
                .put("description", 1)
                .put("limit", 100)
                .put("sort", "DESC")
        )
    }

    fun closeContractEmergency(contractId: String): Boolean {
        val acc = _account.value
        if (acc.connectionStatus != ConnectionStatus.CONNECTED) return false
        if (!acc.isVirtual) {
            _events.tryEmit(
                DerivEventLog(
                    "LIVE EXECUTION BLOCKED",
                    "Refused order action on non-demo account ${acc.loginId}.",
                    isError = true
                )
            )
            return false
        }
        val cid = contractId.toLongOrNull() ?: return false
        sendJson(JSONObject().put("sell", cid).put("price", 0))
        _events.tryEmit(DerivEventLog("Emergency Close Sent", "Closing demo contract #$contractId"))
        return true
    }

    private fun sendJson(obj: JSONObject) {
        try {
            webSocket?.send(obj.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send WS message", e)
        }
    }

    private fun handleMessage(raw: String) {
        try {
            val json = JSONObject(raw)
            val msgType = json.optString("msg_type")

            if (json.has("error")) {
                val err = json.getJSONObject("error")
                val code = err.optString("code")
                val message = err.optString("message", "Deriv API error")
                Log.w(TAG, "Deriv API error [$msgType / $code]: $message")
                if (msgType == "authorize") {
                    _account.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.ERROR,
                            statusMessage = "Authorization failed ($code): $message"
                        )
                    }
                    _events.tryEmit(DerivEventLog("Authorization Failed", message, isError = true))
                } else if (msgType != "proposal_open_contract" && code != "AlreadySubscribed") {
                    _events.tryEmit(DerivEventLog("Deriv API [$code]", message, isError = true))
                }
                return
            }

            when (msgType) {
                "authorize" -> onAuthorize(json.getJSONObject("authorize"))
                "balance" -> onBalance(json.getJSONObject("balance"))
                "active_symbols" -> onActiveSymbols(json.optJSONArray("active_symbols"))
                "candles" -> onCandles(json)
                "ohlc" -> onOhlcUpdate(json.getJSONObject("ohlc"))
                "tick" -> onTick(json.getJSONObject("tick"))
                "portfolio" -> onPortfolio(json.getJSONObject("portfolio"))
                "proposal_open_contract" -> onOpenContractUpdate(json.optJSONObject("proposal_open_contract"))
                "profit_table" -> onProfitTable(json.getJSONObject("profit_table"))
                "sell" -> {
                    _events.tryEmit(DerivEventLog("Contract Closed", "Sell confirmed by Deriv."))
                    refreshAccountData()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed parsing WS message", e)
        }
    }

    private fun onAuthorize(auth: JSONObject) {
        val loginId = auth.optString("loginid")
        val isVirtual = auth.optInt("is_virtual", 0) == 1 || loginId.startsWith("VRTC", ignoreCase = true)
        val balance = auth.optDouble("balance", 0.0).takeIf { it.isFinite() } ?: 0.0
        val currency = auth.optString("currency", "USD").ifBlank { "USD" }
        val fullName = auth.optString("fullname", "")
        val email = auth.optString("email", "")
        val company = auth.optString("landing_company_name", "Deriv")

        _account.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTED,
                connectionType = ConnectionType.DERIV_WEBSOCKET,
                brokerName = "Deriv ($company)",
                brokerServer = if (isVirtual) "Deriv-Demo (WS v3)" else "Deriv-Real (EXEC BLOCKED)",
                loginId = loginId,
                accountTypeLabel = if (isVirtual) "DEMO" else "REAL (READ-ONLY)",
                isVirtual = isVirtual,
                currency = currency,
                balance = balance,
                equity = balance,
                freeMargin = balance,
                fullName = fullName,
                email = email,
                statusMessage = if (isVirtual) {
                    "Connected to Deriv Demo ($loginId)"
                } else {
                    "Connected to Real account ($loginId) in Read-Only mode (Live execution hard-disabled)"
                },
                lastSyncedEpochMs = System.currentTimeMillis()
            )
        }

        _events.tryEmit(
            DerivEventLog(
                "Account Authorized",
                "Connected $loginId (${if (isVirtual) "DEMO" else "REAL READ-ONLY"}) • Balance $currency ${String.format(Locale.US, "%.2f", balance)}"
            )
        )

        sendJson(JSONObject().put("balance", 1).put("subscribe", 1))
        sendJson(JSONObject().put("active_symbols", "brief").put("product_type", "basic"))
        subscribeMarketStreams(resolvedSymbol, forgetPrevious = false)
        sendJson(JSONObject().put("portfolio", 1))
        sendJson(JSONObject().put("proposal_open_contract", 1).put("subscribe", 1))
        sendJson(
            JSONObject()
                .put("profit_table", 1)
                .put("description", 1)
                .put("limit", 100)
                .put("sort", "DESC")
        )

        startKeepAlive()
    }

    private fun subscribeMarketStreams(symbol: String, forgetPrevious: Boolean) {
        if (forgetPrevious) {
            sendJson(JSONObject().put("forget_all", JSONArray().put("candles").put("ticks")))
        }
        sendJson(
            JSONObject()
                .put("ticks_history", symbol)
                .put("adjust_start_time", 1)
                .put("count", 150)
                .put("end", "latest")
                .put("granularity", 60)
                .put("style", "candles")
                .put("subscribe", 1)
        )
        sendJson(
            JSONObject()
                .put("ticks_history", symbol)
                .put("adjust_start_time", 1)
                .put("count", 100)
                .put("end", "latest")
                .put("granularity", 300)
                .put("style", "candles")
        )
        sendJson(
            JSONObject()
                .put("ticks_history", symbol)
                .put("adjust_start_time", 1)
                .put("count", 80)
                .put("end", "latest")
                .put("granularity", 900)
                .put("style", "candles")
        )
        sendJson(JSONObject().put("ticks", symbol).put("subscribe", 1))
    }

    private fun onBalance(bal: JSONObject) {
        val rawBal = bal.optDouble("balance")
        val value = if (rawBal.isFinite()) rawBal else (_account.value.balance ?: 0.0)
        val currency = bal.optString("currency", _account.value.currency).ifBlank { _account.value.currency }
        val floating = _account.value.floatingPnl
        _account.update {
            it.copy(
                balance = value,
                equity = value + floating,
                currency = currency,
                lastSyncedEpochMs = System.currentTimeMillis()
            )
        }
    }

    private fun onActiveSymbols(symbols: JSONArray?) {
        if (symbols == null) return
        for (i in 0 until symbols.length()) {
            val item = symbols.optJSONObject(i) ?: continue
            val sym = item.optString("symbol")
            val display = item.optString("display_name")
            if (sym.contains("XAUUSD", ignoreCase = true) || display.contains("Gold/USD", ignoreCase = true)) {
                val isOpen = item.optInt("exchange_is_open", 1) == 1
                val pip = item.optDouble("pip", 0.01).takeIf { it.isFinite() && it > 0 } ?: 0.01
                if (sym != resolvedSymbol) {
                    resolvedSymbol = sym
                    subscribeMarketStreams(sym, forgetPrevious = true)
                }
                _quote.update {
                    it.copy(
                        symbol = sym,
                        displayName = display.ifBlank { "XAU/USD" },
                        pipSize = pip,
                        exchangeOpen = isOpen
                    )
                }
                break
            }
        }
    }

    private fun onCandles(json: JSONObject) {
        val arr = json.optJSONArray("candles") ?: return
        val parsed = ArrayList<OhlcCandle>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val o = c.optDouble("open")
            val h = c.optDouble("high")
            val l = c.optDouble("low")
            val cl = c.optDouble("close")
            if (o.isFinite() && h.isFinite() && l.isFinite() && cl.isFinite()) {
                parsed.add(OhlcCandle(c.optLong("epoch"), o, h, l, cl))
            }
        }
        if (parsed.isEmpty()) return

        val echoReq = json.optJSONObject("echo_req")
        val gran = echoReq?.optInt("granularity", 60) ?: 60

        _quote.update { current ->
            val updated = when (gran) {
                300 -> current.copy(m5Candles = parsed)
                900 -> current.copy(m15Candles = parsed)
                else -> current.copy(m1Candles = parsed)
            }
            recomputeIndicators(updated)
        }
    }

    private fun onOhlcUpdate(ohlc: JSONObject) {
        val gran = ohlc.optInt("granularity", 60)
        if (gran != 60) return
        val o = ohlc.optDouble("open")
        val h = ohlc.optDouble("high")
        val l = ohlc.optDouble("low")
        val cl = ohlc.optDouble("close")
        if (!o.isFinite() || !h.isFinite() || !l.isFinite() || !cl.isFinite()) return

        val bar = OhlcCandle(
            epochSec = ohlc.optLong("open_time", ohlc.optLong("epoch")),
            open = o,
            high = h,
            low = l,
            close = cl
        )
        _quote.update { current ->
            val list = current.m1Candles.toMutableList()
            if (list.isNotEmpty() && list.last().epochSec == bar.epochSec) {
                list[list.lastIndex] = bar
            } else {
                list.add(bar)
                if (list.size > 200) list.removeAt(0)
            }
            recomputeIndicators(current.copy(m1Candles = list))
        }
    }

    private fun onTick(tick: JSONObject) {
        val quotePrice = tick.optDouble("quote").takeIf { it.isFinite() } ?: return
        val bid = tick.optDouble("bid").takeIf { it.isFinite() } ?: quotePrice
        val ask = tick.optDouble("ask").takeIf { it.isFinite() } ?: quotePrice
        val epochMs = tick.optLong("epoch", System.currentTimeMillis() / 1000L) * 1000L
        val pip = _quote.value.pipSize.takeIf { it > 0 && it.isFinite() } ?: 0.01
        val spreadPts = abs(ask - bid) / pip

        _quote.update { current ->
            val updated = current.copy(
                bid = bid,
                ask = ask,
                spreadPoints = spreadPts,
                exchangeOpen = true,
                quoteEpochMs = epochMs,
                quoteAgeSec = maxOf(0L, (System.currentTimeMillis() - epochMs) / 1000L)
            )
            recomputeIndicators(updated)
        }
    }

    private fun recomputeIndicators(q: MarketQuote): MarketQuote {
        val m1 = q.m1Candles
        if (m1.size < 20) return q
        return q.copy(
            atr14 = Indicators.latestAtr(m1, 14),
            historicalAtr = Indicators.historicalAtrBaseline(m1, 14, 60),
            rsi14 = Indicators.latestRsi(m1, 14),
            ema9 = Indicators.latestEma(m1, 9),
            ema21 = Indicators.latestEma(m1, 21),
            ema50 = Indicators.latestEma(m1, 50),
            swingHigh = Indicators.swingHigh(m1, 20),
            swingLow = Indicators.swingLow(m1, 20),
            regime = Indicators.detectMarketRegime(m1, q.m5Candles, q.spreadPoints, q.exchangeOpen)
        )
    }

    private fun onPortfolio(portfolio: JSONObject) {
        val contracts = portfolio.optJSONArray("contracts") ?: return
        synchronized(positionsLock) {
            openPositionsMap.clear()
            for (i in 0 until contracts.length()) {
                val c = contracts.optJSONObject(i) ?: continue
                val contractId = c.optString("contract_id")
                if (contractId.isBlank()) continue
                val sym = c.optString("symbol")
                val buyPrice = c.optDouble("buy_price", 0.0).takeIf { it.isFinite() } ?: 0.0
                val typeStr = c.optString("contract_type", "")
                val dir = if (typeStr.contains("PUT", true) || typeStr.contains("DOWN", true) || typeStr.contains("SELL", true)) {
                    SignalDirection.SELL
                } else {
                    SignalDirection.BUY
                }
                val bal = _account.value.balance
                val pos = OpenPosition(
                    contractId = contractId,
                    basketId = "DRV-${contractId.takeLast(4)}",
                    symbol = sym,
                    direction = dir,
                    volumeOrStake = buyPrice,
                    entryPrice = 0.0,
                    currentPrice = 0.0,
                    initialSl = null,
                    currentSl = null,
                    tp = null,
                    floatingPnl = 0.0,
                    stopStage = StopStage.INITIAL_STOP,
                    lockedProfitUsd = 0.0,
                    riskAllocationPct = if (bal != null && bal > 0) (buyPrice / bal) * 100.0 else 0.0,
                    openEpochSec = c.optLong("purchase_time", System.currentTimeMillis() / 1000L),
                    comment = c.optString("shortcode", "")
                )
                openPositionsMap[contractId] = pos
            }
        }
        publishPositions()
    }

    private fun onOpenContractUpdate(c: JSONObject?) {
        if (c == null) return
        val contractId = c.optString("contract_id")
        if (contractId.isBlank()) return
        val isSold = c.optInt("is_sold", 0) == 1
        if (isSold) {
            synchronized(positionsLock) {
                openPositionsMap.remove(contractId)
            }
            refreshAccountData()
        } else {
            val buyPrice = c.optDouble("buy_price", 0.0).takeIf { it.isFinite() } ?: 0.0
            val profit = c.optDouble("profit", 0.0).takeIf { it.isFinite() } ?: 0.0
            val entrySpot = c.optDouble("entry_spot", 0.0).takeIf { it.isFinite() } ?: 0.0
            val currentSpot = c.optDouble("current_spot", entrySpot).takeIf { it.isFinite() } ?: entrySpot
            val typeStr = c.optString("contract_type", "")
            val dir = if (typeStr.contains("PUT", true) || typeStr.contains("DOWN", true) || typeStr.contains("SELL", true)) {
                SignalDirection.SELL
            } else {
                SignalDirection.BUY
            }
            val sl = c.optJSONObject("limit_order")?.optJSONObject("stop_loss")?.optDouble("order_amount")?.takeIf { it.isFinite() }
            val tp = c.optJSONObject("limit_order")?.optJSONObject("take_profit")?.optDouble("order_amount")?.takeIf { it.isFinite() }
            val bal = _account.value.balance
            val pos = OpenPosition(
                contractId = contractId,
                basketId = "DRV-${contractId.takeLast(4)}",
                symbol = c.optString("underlying", resolvedSymbol),
                direction = dir,
                volumeOrStake = buyPrice,
                entryPrice = entrySpot,
                currentPrice = currentSpot,
                initialSl = sl,
                currentSl = sl,
                tp = tp,
                floatingPnl = profit,
                stopStage = if (profit > 0) StopStage.PROFIT_LOCKING else StopStage.INITIAL_STOP,
                lockedProfitUsd = maxOf(0.0, profit * 0.5),
                riskAllocationPct = if (bal != null && bal > 0) (buyPrice / bal) * 100.0 else 0.0,
                openEpochSec = c.optLong("date_start", System.currentTimeMillis() / 1000L),
                comment = c.optString("shortcode", "")
            )
            synchronized(positionsLock) {
                openPositionsMap[contractId] = pos
            }
        }
        publishPositions()
    }

    private fun publishPositions() {
        val list = synchronized(positionsLock) {
            openPositionsMap.values.toList()
        }
        _openPositions.value = list
        val floating = list.sumOf { it.floatingPnl }
        _account.update { acc ->
            val bal = acc.balance
            acc.copy(
                floatingPnl = floating,
                equity = if (bal != null) bal + floating else null,
                freeMargin = if (bal != null) maxOf(0.0, bal - list.sumOf { it.volumeOrStake }) else null,
                lastSyncedEpochMs = System.currentTimeMillis()
            )
        }
    }

    private fun onProfitTable(table: JSONObject) {
        val txArray = table.optJSONArray("transactions") ?: return
        val list = ArrayList<ClosedTrade>(txArray.length())
        for (i in 0 until txArray.length()) {
            val t = txArray.optJSONObject(i) ?: continue
            val buy = t.optDouble("buy_price", 0.0).takeIf { it.isFinite() } ?: 0.0
            val sell = t.optDouble("sell_price", 0.0).takeIf { it.isFinite() } ?: 0.0
            val entrySpot = t.optDouble("entry_spot").takeIf { it.isFinite() && it > 0.0 }
            val pnl = sell - buy
            val shortcode = t.optString("shortcode", "")
            val symbol = t.optString("underlying_symbol").ifBlank {
                shortcode.split("_").getOrNull(1) ?: "DERIV"
            }
            list.add(
                ClosedTrade(
                    transactionId = t.optString("transaction_id"),
                    contractId = t.optString("contract_id"),
                    symbol = symbol,
                    actionType = t.optString("action_type", "sell"),
                    buyPrice = buy,
                    sellPrice = sell,
                    profitLoss = pnl,
                    purchaseEpochSec = t.optLong("purchase_time"),
                    sellEpochSec = t.optLong("sell_time"),
                    shortcode = shortcode,
                    entrySpot = entrySpot
                )
            )
        }
        _closedTrades.value = list

        val todayKey = DateFormatters.formatDayKey(System.currentTimeMillis())
        val todayRealized = list.filter { trade ->
            DateFormatters.formatDayKey(trade.sellEpochSec * 1000L) == todayKey
        }.sumOf { it.profitLoss }

        _account.update { acc ->
            val dailyTotal = todayRealized + acc.floatingPnl
            val bal = acc.balance
            acc.copy(
                dailyPnl = dailyTotal,
                dailyPnlPct = if (bal != null && bal > 0) (dailyTotal / bal) * 100.0 else 0.0,
                lastSyncedEpochMs = System.currentTimeMillis()
            )
        }
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(25_000L)
                sendJson(JSONObject().put("ping", 1))
                _quote.update { q ->
                    q.quoteEpochMs?.let { ts ->
                        q.copy(quoteAgeSec = maxOf(0L, (System.currentTimeMillis() - ts) / 1000L))
                    } ?: q
                }
            }
        }
    }
}
