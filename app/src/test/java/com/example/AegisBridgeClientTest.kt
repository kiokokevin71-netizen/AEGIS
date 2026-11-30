package com.example

import com.example.data.remote.AegisBridgeClient
import com.example.domain.model.BridgeOperatingState
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.SignalDirection
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AegisBridgeClientTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val validToken = "test-bridge-token-abc123"
    @Volatile private var executionEnabledState = false
    @Volatile private var scanningEnabledState = false
    @Volatile private var delayHealthMs = 0L
    @Volatile private var forceOrderConflict = false
    @Volatile private var remainingAmbiguousState = 0
    @Volatile private var forceAccountUnauthorized = false
    @Volatile private var accountEquity = 10125.5
    @Volatile private var accountDailyStart = 10000.0
    @Volatile private var accountPeakEquity = 10200.0
    @Volatile private var accountSyncedEpoch = 1764140000L
    @Volatile private var selectedInstrumentState = "XAUUSD"
    @Volatile private var lockGenerationState = 1
    @Volatile private var openPositionsForInstrumentState = 0
    @Volatile private var pendingIntentsState = 0
    @Volatile private var signalsJsonOverride: String? = null
    @Volatile private var archivedSignalsJsonOverride: String = """{"items":[],"total":0,"limit":50,"offset":0,"has_more":false}"""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/health") { ex ->
            if (delayHealthMs > 0) {
                Thread.sleep(delayHealthMs)
            }
            val state = when {
                executionEnabledState -> "DEMO_EXECUTION_ENABLED"
                scanningEnabledState -> "SCANNING"
                else -> "EXECUTION_DISABLED"
            }
            val json = """
                {
                  "status": "ok",
                  "mt5_connected": true,
                  "terminal_initialized": true,
                  "account_verified": true,
                  "broker_verified": true,
                  "server_verified": true,
                  "is_demo_account": true,
                  "operating_mode": "DEMO_ONLY",
                  "scanning_enabled": $scanningEnabledState,
                  "execution_enabled": $executionEnabledState,
                  "state_label": "$state",
                  "timestamp_epoch": 1764140000
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/diagnostics") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 403, """{"detail":"Invalid authentication token."}""")
                return@createContext
            }
            val json = """
                {
                  "mt5_connected": true,
                  "terminal_initialized": true,
                  "terminal_name": "MetaTrader 5 Deriv",
                  "terminal_build": 4620,
                  "terminal_trade_allowed": true,
                  "python_version": "3.11.9",
                  "operating_mode": "DEMO_ONLY",
                  "expected_broker": "Deriv.com Limited",
                  "actual_broker": "Deriv.com Limited",
                  "configured_server": null,
                  "actual_server": "Deriv-MT5-Demo01",
                  "account_login": 40192831,
                  "account_type": "DEMO",
                  "broker_verified": true,
                  "server_verified": true,
                  "demo_verified": true,
                  "scanning_enabled": $scanningEnabledState,
                  "execution_enabled": $executionEnabledState,
                  "selected_instrument": "$selectedInstrumentState",
                  "hard_lock_enforced": true,
                  "instrument_lock_generation": $lockGenerationState,
                  "selected_broker_symbol": "$selectedInstrumentState",
                  "selected_instrument_available": true,
                  "open_positions_for_instrument": $openPositionsForInstrumentState,
                  "pending_execution_intents": $pendingIntentsState,
                  "switch_eligible": ${openPositionsForInstrumentState == 0 && pendingIntentsState == 0},
                  "switch_blocked_reason": ${if (openPositionsForInstrumentState > 0) "\"Open position exists\"" else if (pendingIntentsState > 0) "\"Pending execution intent\"" else "null"},
                  "resolved_symbols": {"XAUUSD":"XAUUSD","EURUSD":"EURUSD"},
                  "uptime_sec": 42.5,
                  "last_error": null
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/account") { ex ->
            if (forceAccountUnauthorized || !isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            val state = when {
                executionEnabledState -> "DEMO_EXECUTION_ENABLED"
                scanningEnabledState -> "SCANNING"
                else -> "EXECUTION_DISABLED"
            }
            val dailyDd = kotlin.math.max(0.0, ((accountDailyStart - accountEquity) / accountDailyStart) * 100.0)
            val peakDd = kotlin.math.max(0.0, ((accountPeakEquity - accountEquity) / accountPeakEquity) * 100.0)
            val json = """
                {
                  "connected": true,
                  "login": 40192831,
                  "broker_company": "Deriv.com Limited",
                  "server": "Deriv-MT5-Demo01",
                  "currency": "USD",
                  "balance": 10000.0,
                  "equity": $accountEquity,
                  "margin": 140.0,
                  "free_margin": 9985.5,
                  "margin_level": 7232.5,
                  "leverage": 500,
                  "trade_allowed": true,
                  "expert_allowed": true,
                  "trade_mode": "DEMO",
                  "is_demo": true,
                  "broker_verified": true,
                  "server_verified": true,
                  "operating_mode": "DEMO_ONLY",
                  "execution_enabled": $executionEnabledState,
                  "scanning_enabled": $scanningEnabledState,
                  "state_label": "$state",
                  "synced_epoch": $accountSyncedEpoch,
                  "daily_start_equity": $accountDailyStart,
                  "peak_equity": $accountPeakEquity,
                  "daily_drawdown_pct": $dailyDd,
                  "peak_drawdown_pct": $peakDd,
                  "max_daily_drawdown_pct": 2.0,
                  "max_peak_drawdown_pct": 5.0,
                  "selected_instrument": "$selectedInstrumentState",
                  "hard_lock_enforced": true,
                  "instrument_lock_generation": $lockGenerationState,
                  "selected_broker_symbol": "$selectedInstrumentState",
                  "selected_instrument_available": true,
                  "open_positions_for_instrument": $openPositionsForInstrumentState,
                  "pending_execution_intents": $pendingIntentsState,
                  "switch_eligible": ${openPositionsForInstrumentState == 0 && pendingIntentsState == 0},
                  "switch_blocked_reason": ${if (openPositionsForInstrumentState > 0) "\"Open position exists\"" else if (pendingIntentsState > 0) "\"Pending execution intent\"" else "null"}
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/quotes/XAUUSD") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            val json = """
                {
                  "requested_symbol": "XAUUSD",
                  "broker_symbol": "XAUUSD",
                  "bid": 2701.10,
                  "ask": 2701.35,
                  "spread_points": 25.0,
                  "digits": 2,
                  "tick_epoch": 1764140000,
                  "quote_age_sec": 1,
                  "spec": {
                    "requested_symbol": "XAUUSD",
                    "broker_symbol": "XAUUSD",
                    "available": true,
                    "digits": 2,
                    "point": 0.01,
                    "spread_points": 25.0,
                    "contract_size": 100.0,
                    "volume_min": 0.01,
                    "volume_max": 20.0,
                    "volume_step": 0.01,
                    "tick_size": 0.01,
                    "tick_value": 1.0,
                    "stops_level": 10,
                    "trade_mode": "FULL",
                    "session_open": true
                  },
                  "candles_m1": [
                    {"time": 1764139940, "open": 2700.0, "high": 2701.2, "low": 2699.5, "close": 2701.0, "tick_volume": 100}
                  ],
                  "candles_m5": [],
                  "candles_m15": []
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/positions") { ex ->
            sendJson(
                ex,
                200,
                """[{"ticket":77001,"symbol":"XAUUSD","direction":"BUY","volume":0.02,"entry_price":2695.0,"current_price":2701.1,"sl":2688.0,"tp":2715.0,"profit":122.0,"swap":0.0,"open_time":1764135000,"magic":202611,"comment":"AEGIS"}]"""
            )
        }

        server.createContext("/orders") { ex ->
            sendJson(
                ex,
                200,
                """[{"ticket":88001,"symbol":"XAUUSD","order_type":"BUY_LIMIT","volume":0.01,"price_open":2690.0,"sl":2680.0,"tp":2710.0,"setup_time":1764136000,"comment":"LIMIT"}]"""
            )
        }

        server.createContext("/history") { ex ->
            sendJson(
                ex,
                200,
                """[{"deal_id":99001,"order_id":77000,"symbol":"XAUUSD","direction":"BUY","volume":0.01,"entry_price":2680.0,"exit_price":2685.5,"profit":55.0,"commission":0.0,"swap":0.0,"close_time":1764130000,"comment":"CLOSED"}]"""
            )
        }

        server.createContext("/quotes/EURUSD") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            sendJson(
                ex,
                200,
                """{"requested_symbol":"EURUSD","broker_symbol":"EURUSD","bid":1.0842,"ask":1.0844,"spread_points":20.0,"digits":4,"tick_epoch":1764140000,"quote_age_sec":1,"candles_m1":[{"time":1764139940,"open":1.084,"high":1.0845,"low":1.0839,"close":1.0842,"tick_volume":80}],"candles_m5":[],"candles_m15":[]}"""
            )
        }

        server.createContext("/instrument/select") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            val body = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val target = Regex("\"instrument\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1) ?: ""
            if (openPositionsForInstrumentState > 0) {
                sendJson(ex, 409, """{"detail":"Cannot switch instrument while $openPositionsForInstrumentState open position(s) remain on $selectedInstrumentState."}""")
                return@createContext
            }
            if (pendingIntentsState > 0) {
                sendJson(ex, 409, """{"detail":"Cannot switch instrument while $pendingIntentsState pending execution intent(s) remain unresolved."}""")
                return@createContext
            }
            selectedInstrumentState = target
            lockGenerationState += 1
            sendJson(
                ex,
                200,
                """{"selected_instrument":"$selectedInstrumentState","hard_lock_enforced":true,"instrument_lock_generation":$lockGenerationState,"selected_broker_symbol":"$selectedInstrumentState","selected_instrument_available":true,"open_positions_for_instrument":0,"pending_execution_intents":0,"switch_eligible":true,"switch_blocked_reason":null,"scanning_enabled":$scanningEnabledState,"execution_enabled":$executionEnabledState}"""
            )
        }

        server.createContext("/instrument") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            sendJson(
                ex,
                200,
                """{"selected_instrument":"$selectedInstrumentState","hard_lock_enforced":true,"instrument_lock_generation":$lockGenerationState,"selected_broker_symbol":"$selectedInstrumentState","selected_instrument_available":true,"open_positions_for_instrument":$openPositionsForInstrumentState,"pending_execution_intents":$pendingIntentsState,"switch_eligible":${openPositionsForInstrumentState == 0 && pendingIntentsState == 0},"switch_blocked_reason":${if (openPositionsForInstrumentState > 0) "\"Open position exists\"" else "null"}}"""
            )
        }

        server.createContext("/signals/archive") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            sendJson(ex, 200, archivedSignalsJsonOverride)
        }

        server.createContext("/signals") { ex ->
            sendJson(
                ex,
                200,
                signalsJsonOverride ?: """[{"signal_id":"sig_xau_1","symbol":"XAUUSD","timeframe":"M1","direction":"BUY","entry_price":2701.35,"stop_loss":2694.0,"take_profit":2714.0,"risk_reward_ratio":1.72,"strategy":"EMA_MOMENTUM_ATR_V1","confidence":0.84,"regime":"STRONG_BULLISH","rationale":"EMA aligned BUY","candle_epoch":1764139940,"created_epoch":1764140000,"expires_epoch":1764140180,"execution_status":"SCAN_ONLY","instrument_lock_generation":$lockGenerationState,"archived":false}]"""
            )
        }

        server.createContext("/control/start") { ex ->
            val reqBody = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            if (reqBody.contains("\"start_scanning\":true")) {
                scanningEnabledState = true
            }
            if (reqBody.contains("\"authorize_demo_execution\":true") && reqBody.contains(AegisBridgeClient.DEMO_AUTH_PHRASE)) {
                executionEnabledState = true
            }
            val state = if (executionEnabledState) "DEMO_EXECUTION_ENABLED" else if (scanningEnabledState) "SCANNING" else "EXECUTION_DISABLED"
            sendJson(
                ex,
                200,
                """{"scanning_enabled":$scanningEnabledState,"execution_enabled":$executionEnabledState,"operating_mode":"DEMO_ONLY","state_label":"$state","message":"Updated","timestamp_epoch":1764140001}"""
            )
        }

        server.createContext("/control/stop") { ex ->
            val reqBody = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            if (reqBody.contains("\"stop_scanning\":true")) scanningEnabledState = false
            if (reqBody.contains("\"disable_execution\":true")) executionEnabledState = false
            val state = if (executionEnabledState) "DEMO_EXECUTION_ENABLED" else if (scanningEnabledState) "SCANNING" else "EXECUTION_DISABLED"
            sendJson(
                ex,
                200,
                """{"scanning_enabled":$scanningEnabledState,"execution_enabled":$executionEnabledState,"operating_mode":"DEMO_ONLY","state_label":"$state","message":"Stopped","timestamp_epoch":1764140002}"""
            )
        }

        server.createContext("/orders/execute") { ex ->
            if (!executionEnabledState) {
                sendJson(ex, 400, """{"detail":"Execution is DISABLED by safety policy."}""")
                return@createContext
            }
            if (forceOrderConflict) {
                sendJson(ex, 409, """{"detail":"Signal already claimed or unresolved intent awaiting reconciliation."}""")
                return@createContext
            }
            sendJson(
                ex,
                200,
                """{"executed":true,"retcode":10009,"retcode_label":"TRADE_RETCODE_DONE","ticket":77123,"deal":78123,"broker_symbol":"XAUUSD","direction":"BUY","volume":0.01,"filled_price":2701.35,"stop_loss":2694.0,"take_profit":2714.0,"comment":"AEGIS_DEMO","timestamp_epoch":1764140005}"""
            )
        }

        server.createContext("/orders/reconcile") { ex ->
            if (!isAuthorized(ex.requestHeaders.getFirst("Authorization"))) {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            sendJson(
                ex,
                200,
                """{"checked_count":1,"resolved_count":1,"remaining_ambiguous":$remainingAmbiguousState,"resolved_intent_ids":["int_abc123"],"timestamp_epoch":1764140010}"""
            )
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun isAuthorized(header: String?): Boolean {
        return header == "Bearer $validToken"
    }

    private fun sendJson(ex: com.sun.net.httpserver.HttpExchange, code: Int, json: String) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `url validation blocks public cleartext http and permits private or https urls`() {
        assertTrue(AegisBridgeClient.validateBridgeUrl("").isFailure)
        assertTrue(AegisBridgeClient.validateBridgeUrl("ftp://127.0.0.1:8000").isFailure)
        assertTrue(AegisBridgeClient.validateBridgeUrl("http://example.com:8000").isFailure)

        assertTrue(AegisBridgeClient.validateBridgeUrl("https://my-pc.tailnet.ts.net").isSuccess)
        assertTrue(AegisBridgeClient.validateBridgeUrl("http://127.0.0.1:8000").isSuccess)
        assertTrue(AegisBridgeClient.validateBridgeUrl("http://10.0.2.2:8000").isSuccess)
        assertTrue(AegisBridgeClient.validateBridgeUrl("http://192.168.1.44:8000").isSuccess)
        assertTrue(AegisBridgeClient.validateBridgeUrl("http://100.101.102.103:8000").isSuccess)
    }

    @Test
    fun `testConnection verifies Deriv com Limited demo account and detects auth failures`() = runBlocking {
        val client = AegisBridgeClient()

        val okRes = client.testConnection(baseUrl, validToken)
        assertTrue(okRes.reachable)
        assertTrue(okRes.authenticated)
        assertTrue(okRes.mt5Connected)
        assertTrue(okRes.brokerVerified)
        assertTrue(okRes.serverVerified)
        assertTrue(okRes.isDemo)
        assertEquals("Deriv.com Limited", okRes.actualBroker)
        assertEquals("Deriv-MT5-Demo01", okRes.actualServer)
        assertEquals(BridgeOperatingState.EXECUTION_DISABLED, okRes.state)

        val badAuth = client.testConnection(baseUrl, "wrong-token")
        assertTrue(badAuth.reachable)
        assertFalse(badAuth.authenticated)
        assertTrue(badAuth.message.contains("403") || badAuth.message.contains("Invalid"))
    }

    @Test
    fun `testConnection reports timeout cleanly when bridge hangs`() = runBlocking {
        delayHealthMs = 600L
        val shortTimeoutHttp = OkHttpClient.Builder()
            .connectTimeout(150, TimeUnit.MILLISECONDS)
            .readTimeout(150, TimeUnit.MILLISECONDS)
            .build()
        val client = AegisBridgeClient(shortTimeoutHttp)

        val timeoutRes = client.testConnection(baseUrl, validToken)
        assertFalse(timeoutRes.reachable)
        assertEquals(BridgeOperatingState.DISCONNECTED, timeoutRes.state)
    }

    @Test
    fun `syncAllOnce hydrates account, positions, pending orders, deals, signals, and enforces execution safety`() = runBlocking {
        val client = AegisBridgeClient()
        assertTrue(client.configure(baseUrl, validToken, "Deriv.com Limited", "", "XAUUSD").isSuccess)

        val syncRes = client.syncAllOnce()
        assertTrue(syncRes.isSuccess)

        val acc = client.account.value
        assertEquals(ConnectionStatus.CONNECTED, acc.connectionStatus)
        assertEquals("Deriv.com Limited", acc.brokerName)
        assertEquals("Deriv-MT5-Demo01", acc.brokerServer)
        assertEquals("40192831", acc.loginId)
        assertTrue(acc.isVirtual)
        assertTrue(acc.brokerVerified)
        assertFalse(acc.executionEnabled)
        assertEquals(BridgeOperatingState.EXECUTION_DISABLED, acc.bridgeState)
        assertEquals(500, acc.leverage)
        assertEquals(1, client.openPositions.value.size)
        assertEquals(1, client.pendingOrders.value.size)
        assertEquals(1, client.closedTrades.value.size)
        assertEquals(1, client.bridgeSignals.value.size)
        assertNotNull(client.diagnostics.value)

        // Execution must fail while disabled
        val blockedExec = client.executeDemoOrder("XAUUSD", SignalDirection.BUY, 0.01, 2690.0, 2715.0)
        assertTrue(blockedExec.isFailure)

        // Start scanning only -> state SCANNING, execution remains disabled
        val scanCtrl = client.startControl(startScanning = true, authorizeDemoExecution = false).getOrThrow()
        assertTrue(scanCtrl.scanningEnabled)
        assertFalse(scanCtrl.executionEnabled)
        assertEquals(BridgeOperatingState.SCANNING, scanCtrl.state)

        // Explicitly authorize DEMO_ONLY execution -> execution succeeds
        val execCtrl = client.startControl(
            startScanning = true,
            authorizeDemoExecution = true,
            confirmationPhrase = AegisBridgeClient.DEMO_AUTH_PHRASE
        ).getOrThrow()
        assertTrue(execCtrl.executionEnabled)
        assertEquals(BridgeOperatingState.DEMO_EXECUTION_ENABLED, execCtrl.state)

        val receipt = client.executeDemoOrder("XAUUSD", SignalDirection.BUY, 0.01, 2694.0, 2714.0).getOrThrow()
        assertTrue(receipt.executed)
        assertEquals(77123L, receipt.ticket)

        // Stop disables execution cleanly
        val stopCtrl = client.stopControl(stopScanning = true, disableExecution = true).getOrThrow()
        assertFalse(stopCtrl.executionEnabled)
        assertEquals(BridgeOperatingState.EXECUTION_DISABLED, stopCtrl.state)
    }

    @Test
    fun `reconcileAmbiguousOrders 409 conflicts and account error resets scanning and execution state`() = runBlocking {
        val client = AegisBridgeClient()
        assertTrue(client.configure(baseUrl, validToken, "Deriv.com Limited", "", "XAUUSD").isSuccess)

        client.startControl(startScanning = true, authorizeDemoExecution = true, confirmationPhrase = AegisBridgeClient.DEMO_AUTH_PHRASE)
        assertTrue(client.syncAllOnce().isSuccess)
        assertTrue(client.account.value.scanningEnabled)
        assertTrue(client.account.value.executionEnabled)

        forceOrderConflict = true
        val conflictRes = client.executeDemoOrder("XAUUSD", SignalDirection.BUY, 0.01, 2694.0, 2714.0, signalId = "sig_xau_1")
        assertTrue(conflictRes.isFailure)
        assertTrue(conflictRes.exceptionOrNull()?.message?.contains("409") == true)

        remainingAmbiguousState = 0
        val reconcileRes = client.reconcileAmbiguousOrders()
        assertEquals(0, reconcileRes.getOrThrow())

        forceAccountUnauthorized = true
        val failedSync = client.syncAllOnce()
        assertTrue(failedSync.isFailure)
        assertEquals(ConnectionStatus.ERROR, client.account.value.connectionStatus)
        assertFalse(client.account.value.scanningEnabled)
        assertFalse(client.account.value.executionEnabled)
        assertEquals(BridgeOperatingState.DISCONNECTED, client.account.value.bridgeState)
    }

    @Test
    fun `bridge drawdown telemetry parses limits and tracks history until disconnect`() = runBlocking {
        val client = AegisBridgeClient()
        assertTrue(client.configure(baseUrl, validToken, "Deriv.com Limited", "", "XAUUSD").isSuccess)

        accountEquity = 9900.0
        accountDailyStart = 10000.0
        accountPeakEquity = 10200.0
        accountSyncedEpoch = 1764140010L
        assertTrue(client.syncAllOnce().isSuccess)

        val acc1 = client.account.value
        assertEquals(10000.0, acc1.dailyStartEquity ?: 0.0, 0.01)
        assertEquals(10200.0, acc1.peakEquity ?: 0.0, 0.01)
        assertEquals(1.0, acc1.bridgeDailyDrawdownPct ?: 0.0, 0.01)
        assertEquals(2.941, acc1.bridgePeakDrawdownPct ?: 0.0, 0.01)
        assertEquals(2.0, acc1.bridgeMaxDailyDrawdownPct ?: 0.0, 0.01)
        assertEquals(5.0, acc1.bridgeMaxPeakDrawdownPct ?: 0.0, 0.01)
        assertEquals(1, client.drawdownHistory.value.size)

        accountEquity = 9850.0
        accountSyncedEpoch = 1764140015L
        assertTrue(client.syncAllOnce().isSuccess)
        assertEquals(2, client.drawdownHistory.value.size)
        assertEquals(1.5, client.drawdownHistory.value.last().dailyDrawdownPct, 0.01)

        client.disconnect("Operator disconnected")
        assertTrue(client.drawdownHistory.value.isEmpty())
    }

    @Test
    fun `single-instrument hard lock blocks unselected orders and signals, blocks switch with open positions, and isolates feeds after switching`() = runBlocking {
        val client = AegisBridgeClient()
        assertTrue(client.configure(baseUrl, validToken, "Deriv.com Limited", "", "XAUUSD").isSuccess)
        client.startControl(startScanning = true, authorizeDemoExecution = true, confirmationPhrase = AegisBridgeClient.DEMO_AUTH_PHRASE)

        // Inject mixed XAUUSD + unselected BTCUSD + stale-generation signals
        signalsJsonOverride = """
            [
              {"signal_id":"sig_xau_active","symbol":"XAUUSD","timeframe":"M1","direction":"BUY","entry_price":2701.35,"stop_loss":2694.0,"take_profit":2714.0,"risk_reward_ratio":1.72,"strategy":"EMA_V1","confidence":0.84,"regime":"STRONG_BULLISH","rationale":"Valid","candle_epoch":1764139940,"created_epoch":1764140000,"expires_epoch":1764140180,"execution_status":"VALIDATED","instrument_lock_generation":1,"archived":false},
              {"signal_id":"sig_btc_blocked","symbol":"BTCUSD","timeframe":"M1","direction":"BUY","entry_price":90000.0,"stop_loss":89500.0,"take_profit":91000.0,"risk_reward_ratio":2.0,"strategy":"EMA_V1","confidence":0.84,"regime":"STRONG_BULLISH","rationale":"Unselected","candle_epoch":1764139940,"created_epoch":1764140000,"expires_epoch":1764140180,"execution_status":"VALIDATED","instrument_lock_generation":1,"archived":false},
              {"signal_id":"sig_xau_stale_gen","symbol":"XAUUSD","timeframe":"M1","direction":"SELL","entry_price":2700.0,"stop_loss":2705.0,"take_profit":2690.0,"risk_reward_ratio":2.0,"strategy":"EMA_V1","confidence":0.80,"regime":"STRONG_BEARISH","rationale":"Stale gen","candle_epoch":1764139940,"created_epoch":1764140000,"expires_epoch":1764140180,"execution_status":"VALIDATED","instrument_lock_generation":99,"archived":false}
            ]
        """.trimIndent()
        assertTrue(client.syncAllOnce().isSuccess)
        assertEquals(listOf("sig_xau_active"), client.bridgeSignals.value.map { it.id })

        // Unselected instrument orders must fail client-side BEFORE hitting /orders/execute
        val badValidation = client.validateOrder("BTCUSD", SignalDirection.BUY, 0.01, 89500.0, 91000.0)
        assertTrue(badValidation.isFailure)
        assertTrue(badValidation.exceptionOrNull()?.message?.contains("Hard Lock", ignoreCase = true) == true)

        val badExec = client.executeDemoOrder("EURUSD", SignalDirection.BUY, 0.01, 1.0800, 1.0900)
        assertTrue(badExec.isFailure)
        assertTrue(badExec.exceptionOrNull()?.message?.contains("Hard Lock", ignoreCase = true) == true)

        // Switching must be rejected while an open position remains on XAUUSD
        openPositionsForInstrumentState = 1
        val blockedSwitch = client.selectInstrument("EURUSD")
        assertTrue(blockedSwitch.isFailure)
        assertTrue(blockedSwitch.exceptionOrNull()?.message?.contains("open position", ignoreCase = true) == true)
        assertEquals("XAUUSD", client.currentActiveSymbol())

        // Once position closes, switching succeeds and bumps lock generation to 2
        openPositionsForInstrumentState = 0
        signalsJsonOverride = """[{"signal_id":"sig_eur_active","symbol":"EURUSD","timeframe":"M1","direction":"BUY","entry_price":1.0844,"stop_loss":1.0820,"take_profit":1.0890,"risk_reward_ratio":1.9,"strategy":"EMA_V1","confidence":0.85,"regime":"STRONG_BULLISH","rationale":"EUR active","candle_epoch":1764139940,"created_epoch":1764140000,"expires_epoch":1764140180,"execution_status":"VALIDATED","instrument_lock_generation":2,"archived":false}]"""
        val switched = client.selectInstrument("EURUSD").getOrThrow()
        assertEquals("EURUSD", switched.selectedInstrument)
        assertEquals(2, switched.instrumentLockGeneration)
        assertEquals("EURUSD", client.currentActiveSymbol())
        assertEquals(2, client.currentLockGeneration())
        assertEquals(listOf("sig_eur_active"), client.bridgeSignals.value.map { it.id })
    }
}
