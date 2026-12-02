package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.data.remote.AegisBridgeClient
import com.example.data.remote.BridgeConnectionManager
import com.example.domain.model.BridgeConnectionState
import com.example.domain.model.ConnectionType
import com.example.security.StoredConnectionConfig
import com.example.security.TokenCryptoStore
import com.example.worker.BridgeRecoveryWorker
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BridgeConnectionManagerTest {

    private lateinit var context: Context
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val validToken = "aegis-super-secret-bearer-token-9988"

    @Volatile private var bridgeAvailable = true
    @Volatile private var mt5Connected = true
    @Volatile private var forceUnauthorized = false
    @Volatile private var scanningEnabled = false
    @Volatile private var executionEnabled = false
    private val healthHits = AtomicInteger(0)
    private val diagHits = AtomicInteger(0)
    private val controlStartHits = AtomicInteger(0)

    private val createdManagers = mutableListOf<BridgeConnectionManager>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        (context.applicationContext as? AegisApplication)?.bridgeConnectionManager?.shutdown()
        healthHits.set(0)
        diagHits.set(0)
        controlStartHits.set(0)
        bridgeAvailable = true
        mt5Connected = true
        forceUnauthorized = false
        scanningEnabled = false
        executionEnabled = false

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/health") { ex ->
            healthHits.incrementAndGet()
            if (!bridgeAvailable) {
                sendJson(ex, 503, """{"detail":"Bridge restarting"}""")
                return@createContext
            }
            val stateLabel = when {
                !mt5Connected -> "DISCONNECTED"
                executionEnabled -> "DEMO_EXECUTION_ENABLED"
                scanningEnabled -> "SCANNING"
                else -> "EXECUTION_DISABLED"
            }
            val json = """
                {
                  "status": "${if (mt5Connected) "ok" else "degraded"}",
                  "mt5_connected": $mt5Connected,
                  "terminal_initialized": $mt5Connected,
                  "account_verified": $mt5Connected,
                  "broker_verified": $mt5Connected,
                  "server_verified": $mt5Connected,
                  "is_demo_account": true,
                  "operating_mode": "DEMO_ONLY",
                  "scanning_enabled": $scanningEnabled,
                  "execution_enabled": $executionEnabled,
                  "state_label": "$stateLabel",
                  "last_error": ${if (mt5Connected) "null" else "\"MT5 terminal closed\""},
                  "timestamp_epoch": 1764140000
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/diagnostics") { ex ->
            diagHits.incrementAndGet()
            if (!bridgeAvailable) {
                sendJson(ex, 503, """{"detail":"Bridge unavailable"}""")
                return@createContext
            }
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (forceUnauthorized || auth != "Bearer $validToken") {
                sendJson(ex, 401, """{"detail":"Invalid bearer token $auth"}""")
                return@createContext
            }
            val json = """
                {
                  "mt5_connected": $mt5Connected,
                  "terminal_initialized": $mt5Connected,
                  "terminal_name": "MetaTrader 5 Deriv",
                  "terminal_build": 4620,
                  "terminal_trade_allowed": $mt5Connected,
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
                  "scanning_enabled": $scanningEnabled,
                  "execution_enabled": $executionEnabled,
                  "resolved_symbols": {"XAUUSD":"XAUUSD"},
                  "uptime_sec": 12.0,
                  "last_error": ${if (mt5Connected) "null" else "\"Open MetaTrader 5 on Windows\""}
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/account") { ex ->
            if (!bridgeAvailable) {
                sendJson(ex, 503, """{"detail":"Bridge unavailable"}""")
                return@createContext
            }
            if (forceUnauthorized || ex.requestHeaders.getFirst("Authorization") != "Bearer $validToken") {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            if (!mt5Connected) {
                sendJson(ex, 503, """{"detail":"MT5 terminal is unavailable or disconnected."}""")
                return@createContext
            }
            sendJson(
                ex,
                200,
                """
                {
                  "connected": true,
                  "login": 40192831,
                  "broker_company": "Deriv.com Limited",
                  "server": "Deriv-MT5-Demo01",
                  "currency": "USD",
                  "balance": 10000.0,
                  "equity": 10050.0,
                  "margin": 100.0,
                  "free_margin": 9950.0,
                  "margin_level": 10050.0,
                  "leverage": 500,
                  "trade_allowed": true,
                  "expert_allowed": true,
                  "trade_mode": "DEMO",
                  "is_demo": true,
                  "broker_verified": true,
                  "server_verified": true,
                  "operating_mode": "DEMO_ONLY",
                  "execution_enabled": $executionEnabled,
                  "scanning_enabled": $scanningEnabled,
                  "state_label": "${if (executionEnabled) "DEMO_EXECUTION_ENABLED" else if (scanningEnabled) "SCANNING" else "EXECUTION_DISABLED"}",
                  "synced_epoch": 1764140000
                }
                """.trimIndent()
            )
        }

        server.createContext("/control/start") { ex ->
            if (forceUnauthorized || ex.requestHeaders.getFirst("Authorization") != "Bearer $validToken") {
                sendJson(ex, 401, """{"detail":"Unauthorized"}""")
                return@createContext
            }
            controlStartHits.incrementAndGet()
            val body = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            if (body.contains("\"start_scanning\":true")) scanningEnabled = true
            if (body.contains("\"authorize_demo_execution\":true") && body.contains(AegisBridgeClient.DEMO_AUTH_PHRASE)) {
                executionEnabled = true
            }
            val stateLabel = if (executionEnabled) "DEMO_EXECUTION_ENABLED" else if (scanningEnabled) "SCANNING" else "EXECUTION_DISABLED"
            sendJson(
                ex,
                200,
                """{"scanning_enabled":$scanningEnabled,"execution_enabled":$executionEnabled,"operating_mode":"DEMO_ONLY","state_label":"$stateLabel","message":"Updated","timestamp_epoch":1764140001}"""
            )
        }

        server.createContext("/quotes/XAUUSD") { ex ->
            sendJson(ex, 200, """{"requested_symbol":"XAUUSD","broker_symbol":"XAUUSD","bid":2701.1,"ask":2701.3,"spread_points":20.0,"tick_epoch":1764140000,"quote_age_sec":1,"candles_m1":[],"candles_m5":[],"candles_m15":[]}""")
        }
        server.createContext("/positions") { ex -> sendJson(ex, 200, "[]") }
        server.createContext("/orders") { ex -> sendJson(ex, 200, "[]") }
        server.createContext("/history") { ex -> sendJson(ex, 200, "[]") }
        server.createContext("/signals") { ex -> sendJson(ex, 200, "[]") }
        server.createContext("/alerts") { ex -> sendJson(ex, 200, """{"items":[],"total":0,"unread_count":0,"limit":150,"offset":0,"has_more":false}""") }

        server.start()
    }

    @After
    fun tearDown() {
        BridgeRecoveryWorker.testConnectionManagerOverride = null
        createdManagers.forEach { it.shutdown() }
        createdManagers.clear()
        server.stop(0)
    }

    private fun sendJson(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun newManager(
        store: TokenCryptoStore = TokenCryptoStore(context),
        client: AegisBridgeClient = AegisBridgeClient(),
        backoff: List<Long> = listOf(50L, 100L, 150L, 200L, 250L)
    ): BridgeConnectionManager {
        return BridgeConnectionManager(
            context = context,
            cryptoStore = store,
            bridgeClient = client,
            enableSystemCallbacks = false,
            backoffScheduleMs = backoff,
            healthyKeepAliveIntervalMs = 60_000L
        ).also { createdManagers += it }
    }

    private suspend fun waitUntil(
        timeoutMs: Long = 3_000L,
        stepMs: Long = 25L,
        predicate: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(stepMs)
        }
    }

    @Test
    fun `default backoff schedule follows 2 5 10 20 30 seconds`() {
        assertEquals(
            listOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L),
            BridgeConnectionManager.DEFAULT_BACKOFF_MS
        )
    }

    @Test
    fun `scenario 1 and 2 - app switch and lock unlock resume preserve healthy client and auto recover on outage`() = runBlocking {
        val store = TokenCryptoStore(context)
        val client = AegisBridgeClient()
        val manager = newManager(store, client)
        manager.initialize()

        val cfg = StoredConnectionConfig(
            connectionType = ConnectionType.AEGIS_BRIDGE,
            bridgeBaseUrl = baseUrl,
            bridgeAuthToken = validToken,
            bridgeSessionActive = true
        )
        assertTrue(manager.connectWithConfig(cfg))
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertNotNull(manager.snapshot.value.lastHeartbeatEpochMs)
        assertSame(client, manager.bridgeClient)

        // Simulate app switch / screen lock -> background then resume while bridge is healthy
        val beforeHealthHits = healthHits.get()
        manager.onAppBackgrounded()
        manager.onAppResumed()
        waitUntil {
            manager.snapshot.value.state == BridgeConnectionState.CONNECTED &&
                healthHits.get() >= beforeHealthHits + 1
        }
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertTrue(healthHits.get() >= beforeHealthHits + 1)

        // Simulate bridge outage while locked, then recovery before unlock/resume
        bridgeAvailable = false
        manager.performSingleHealthAndSync(triggerReconnectOnFailure = false)
        assertEquals(BridgeConnectionState.RECONNECTING, manager.snapshot.value.state)

        bridgeAvailable = true
        manager.onAppResumed()
        waitUntil {
            manager.snapshot.value.state == BridgeConnectionState.CONNECTED &&
                manager.snapshot.value.mt5Connected
        }
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertTrue(manager.snapshot.value.mt5Connected)
    }

    @Test
    fun `scenario 3 and 4 - network loss and bridge stop restart auto reconnect with backoff`() = runBlocking {
        val store = TokenCryptoStore(context)
        val manager = newManager(store, backoff = listOf(60L, 80L, 100L, 120L, 150L))
        manager.initialize()

        val cfg = StoredConnectionConfig(
            connectionType = ConnectionType.AEGIS_BRIDGE,
            bridgeBaseUrl = baseUrl,
            bridgeAuthToken = validToken,
            bridgeSessionActive = true
        )
        assertTrue(manager.connectWithConfig(cfg))

        // Scenario 3: Network lost -> RECONNECTING -> Network available -> CONNECTED
        manager.onNetworkLost()
        assertEquals(BridgeConnectionState.RECONNECTING, manager.snapshot.value.state)
        assertFalse(manager.snapshot.value.networkAvailable)

        manager.onNetworkAvailable()
        waitUntil {
            manager.snapshot.value.state == BridgeConnectionState.CONNECTED &&
                manager.snapshot.value.networkAvailable
        }
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertTrue(manager.snapshot.value.networkAvailable)

        // Scenario 4: Bridge stops, retry loop runs, bridge restarts -> automatic CONNECTED
        bridgeAvailable = false
        assertFalse(manager.performSingleHealthAndSync(triggerReconnectOnFailure = true))
        assertEquals(BridgeConnectionState.RECONNECTING, manager.snapshot.value.state)
        waitUntil { manager.snapshot.value.retryAttempt >= 1 }
        assertTrue(manager.snapshot.value.retryAttempt >= 1)

        bridgeAvailable = true
        waitUntil {
            manager.snapshot.value.state == BridgeConnectionState.CONNECTED &&
                manager.snapshot.value.retryAttempt == 0
        }
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertEquals(0, manager.snapshot.value.retryAttempt)
    }

    @Test
    fun `scenario 5 - app restart reloads persisted url and encrypted token cleanly without token exposure`() = runBlocking {
        val store1 = TokenCryptoStore(context)
        store1.saveBridgeCredentials(baseUrl, validToken)

        val reloadedCfg = store1.configFlow.first()
        assertEquals(baseUrl, reloadedCfg.bridgeBaseUrl)
        assertEquals(validToken, reloadedCfg.bridgeAuthToken)
        assertTrue(reloadedCfg.bridgeSessionActive)

        // Simulate fresh process creating new TokenCryptoStore and BridgeConnectionManager
        val store2 = TokenCryptoStore(context)
        val managerAfterRestart = newManager(store2)
        managerAfterRestart.initialize()

        waitUntil { managerAfterRestart.snapshot.value.state == BridgeConnectionState.CONNECTED }
        val snap = managerAfterRestart.snapshot.value
        assertEquals(BridgeConnectionState.CONNECTED, snap.state)
        assertFalse(snap.statusMessage.contains(validToken))
        assertFalse(managerAfterRestart.bridgeClient.account.value.statusMessage.contains(validToken))
    }

    @Test
    fun `scenario 6 - 401 or 403 sets AUTHENTICATION_FAILED, stops retry loop, and never leaks token`() = runBlocking {
        val store = TokenCryptoStore(context)
        val wrongToken = "wrong-secret-token-xyz"
        val manager = newManager(store)
        manager.initialize()

        val cfg = StoredConnectionConfig(
            connectionType = ConnectionType.AEGIS_BRIDGE,
            bridgeBaseUrl = baseUrl,
            bridgeAuthToken = wrongToken,
            bridgeSessionActive = true
        )
        assertFalse(manager.connectWithConfig(cfg))

        val snap = manager.snapshot.value
        assertEquals(BridgeConnectionState.AUTHENTICATION_FAILED, snap.state)
        assertFalse(snap.statusMessage.contains(wrongToken))
        assertFalse(snap.statusMessage.contains(validToken))

        // Confirm retry loop is NOT spinning after auth failure
        val hitsAfterFailure = diagHits.get()
        delay(300L)
        assertEquals(hitsAfterFailure, diagHits.get())
    }

    @Test
    fun `bridge connected with MT5 offline keeps bridge CONNECTED and marks mt5Connected false`() = runBlocking {
        mt5Connected = false
        val store = TokenCryptoStore(context)
        val manager = newManager(store)
        manager.initialize()

        val cfg = StoredConnectionConfig(
            connectionType = ConnectionType.AEGIS_BRIDGE,
            bridgeBaseUrl = baseUrl,
            bridgeAuthToken = validToken,
            bridgeSessionActive = true
        )
        assertTrue(manager.connectWithConfig(cfg))

        val snap = manager.snapshot.value
        assertEquals(BridgeConnectionState.CONNECTED, snap.state)
        assertFalse(snap.mt5Connected)
        assertTrue(snap.statusMessage.contains("MT5 terminal disconnected"))
    }

    @Test
    fun `workmanager BridgeRecoveryWorker returns success retry and failure appropriately`() = runBlocking {
        val store = TokenCryptoStore(context)
        store.saveBridgeCredentials(baseUrl, validToken)
        val manager = newManager(store)
        manager.initialize()
        BridgeRecoveryWorker.testConnectionManagerOverride = manager

        // 1. Bridge reachable -> Result.success()
        val workerOk = TestListenableWorkerBuilder<BridgeRecoveryWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), workerOk.doWork())

        // 2. Bridge unreachable -> Result.retry()
        bridgeAvailable = false
        val workerRetry = TestListenableWorkerBuilder<BridgeRecoveryWorker>(context).build()
        assertEquals(ListenableWorker.Result.retry(), workerRetry.doWork())

        // 3. Invalid token -> Result.failure()
        bridgeAvailable = true
        forceUnauthorized = true
        val workerAuthFail = TestListenableWorkerBuilder<BridgeRecoveryWorker>(context).build()
        assertEquals(ListenableWorker.Result.failure(), workerAuthFail.doWork())
    }

    @Test
    fun `manualReconnect recovers from AUTHENTICATION_FAILED after valid credentials saved and detects MT5 offline on resume`() = runBlocking {
        val store = TokenCryptoStore(context)
        val manager = newManager(store)
        manager.initialize()

        // Fail initially with wrong token
        store.saveBridgeCredentials(baseUrl, "bad-token")
        waitUntil { manager.snapshot.value.state == BridgeConnectionState.AUTHENTICATION_FAILED }
        assertEquals(BridgeConnectionState.AUTHENTICATION_FAILED, manager.snapshot.value.state)

        // Update credentials and invoke manualReconnect()
        store.saveBridgeCredentials(baseUrl, validToken)
        manager.manualReconnect()
        waitUntil {
            manager.snapshot.value.state == BridgeConnectionState.CONNECTED &&
                manager.snapshot.value.mt5Connected
        }
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertTrue(manager.snapshot.value.mt5Connected)

        // MT5 closes while bridge remains online -> onAppResumed syncs mt5Connected = false cleanly
        mt5Connected = false
        manager.onAppResumed()
        waitUntil {
            manager.snapshot.value.state == BridgeConnectionState.CONNECTED &&
                !manager.snapshot.value.mt5Connected
        }
        assertEquals(BridgeConnectionState.CONNECTED, manager.snapshot.value.state)
        assertFalse(manager.snapshot.value.mt5Connected)
    }

    @Test
    fun `startup config defaults enable auto scan and verified DEMO_ONLY auto execution immediately`() = runBlocking {
        val store = TokenCryptoStore(context)
        val defaults = store.configFlow.first()
        assertTrue(defaults.chartScannerEnabled)
        assertFalse(defaults.paperMode)
        assertTrue(defaults.demoArmed)

        val manager = newManager(store)
        manager.initialize()
        val cfg = StoredConnectionConfig(
            connectionType = ConnectionType.AEGIS_BRIDGE,
            bridgeBaseUrl = baseUrl,
            bridgeAuthToken = validToken,
            bridgeSessionActive = true
        )
        assertTrue(manager.connectWithConfig(cfg))
        assertEquals(1, controlStartHits.get())
        assertTrue(manager.bridgeClient.account.value.scanningEnabled)
        assertTrue(manager.bridgeClient.account.value.executionEnabled)
    }
}
