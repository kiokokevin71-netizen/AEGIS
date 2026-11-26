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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class AegisBridgeClient(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "AegisBridgeClient"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var baseUrl: String = ""
    private var authToken: String = ""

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
        val cleanUrl = url.trim().trimEnd('/')
        if (cleanUrl.isBlank()) {
            disconnect("AEGIS Bridge URL is required.")
            return
        }
        pollingJob?.cancel()
        baseUrl = cleanUrl
        authToken = bearerToken.trim()

        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTING,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            statusMessage = "Connecting to AEGIS FastAPI Bridge ($cleanUrl)..."
        )

        pollingJob = scope.launch {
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

    suspend fun sendControlAction(action: String): Boolean {
        if (baseUrl.isBlank()) return false
        return try {
            val reqBuilder = Request.Builder()
                .url("$baseUrl/api/control/$action")
                .post("{}".toRequestBody())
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
            val reqBuilder = Request.Builder().url("$baseUrl/api/telemetry").get()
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
        val isDemo = acc.optBoolean("is_demo", true)
        val balance = acc.optDouble("balance", 0.0)
        val equity = acc.optDouble("equity", balance)
        val freeMargin = acc.optDouble("free_margin", equity)
        val floating = acc.optDouble("floating_pnl", equity - balance)
        val dailyPnl = acc.optDouble("daily_pnl", floating)

        _account.value = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTED,
            connectionType = ConnectionType.AEGIS_BRIDGE,
            brokerName = acc.optString("broker", "Deriv MT5"),
            brokerServer = acc.optString("server", "Deriv-Demo"),
            loginId = acc.optString("login", "MT5-DEMO"),
            accountTypeLabel = if (isDemo) "MT5 DEMO" else "MT5 REAL (EXEC BLOCKED)",
            isVirtual = isDemo,
            currency = acc.optString("currency", "USD"),
            balance = balance,
            equity = equity,
            freeMargin = freeMargin,
            floatingPnl = floating,
            dailyPnl = dailyPnl,
            dailyPnlPct = if (balance > 0) (dailyPnl / balance) * 100.0 else 0.0,
            statusMessage = "Connected to AEGIS MT5 Bridge",
            lastSyncedEpochMs = System.currentTimeMillis()
        )

        json.optJSONObject("market")?.let { mkt ->
            val candlesArr = mkt.optJSONArray("m1_candles")
            val candles = mutableListOf<OhlcCandle>()
            if (candlesArr != null) {
                for (i in 0 until candlesArr.length()) {
                    val c = candlesArr.optJSONObject(i) ?: continue
                    candles.add(
                        OhlcCandle(
                            epochSec = c.optLong("time"),
                            open = c.optDouble("open"),
                            high = c.optDouble("high"),
                            low = c.optDouble("low"),
                            close = c.optDouble("close")
                        )
                    )
                }
            }
            val bid = mkt.optDouble("bid").takeIf { !it.isNaN() }
            val ask = mkt.optDouble("ask").takeIf { !it.isNaN() }
            val spreadPts = mkt.optDouble("spread_points", 0.0)
            _quote.value = MarketQuote(
                symbol = mkt.optString("symbol", "XAUUSD"),
                displayName = "XAU/USD (MT5)",
                bid = bid,
                ask = ask,
                spreadPoints = spreadPts,
                pipSize = mkt.optDouble("point", 0.01),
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
                positions.add(
                    OpenPosition(
                        contractId = p.optString("ticket"),
                        basketId = p.optString("basket_id", "BSK-1"),
                        symbol = p.optString("symbol", "XAUUSD"),
                        direction = dir,
                        volumeOrStake = p.optDouble("volume", 0.01),
                        entryPrice = p.optDouble("entry_price"),
                        currentPrice = p.optDouble("current_price"),
                        initialSl = p.optDouble("initial_sl").takeIf { !it.isNaN() && it > 0 },
                        currentSl = p.optDouble("sl").takeIf { !it.isNaN() && it > 0 },
                        tp = p.optDouble("tp").takeIf { !it.isNaN() && it > 0 },
                        floatingPnl = p.optDouble("profit", 0.0),
                        stopStage = runCatching { StopStage.valueOf(p.optString("stop_stage")) }.getOrDefault(StopStage.INITIAL_STOP),
                        lockedProfitUsd = p.optDouble("locked_profit", 0.0),
                        riskAllocationPct = p.optDouble("risk_pct", 0.10),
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
                        buyPrice = t.optDouble("entry_price", 0.0),
                        sellPrice = t.optDouble("exit_price", 0.0),
                        profitLoss = t.optDouble("profit", 0.0),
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
