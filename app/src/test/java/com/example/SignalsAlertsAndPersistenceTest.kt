package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AegisDatabase
import com.example.data.local.AlertEntity
import com.example.data.local.toDomain
import com.example.data.local.toEntity
import com.example.data.remote.AegisBridgeClient
import com.example.domain.model.AegisAlert
import com.example.util.AlertNotificationManager
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertDateFilter
import com.example.domain.model.AlertSeverity
import com.example.domain.model.AlertsFilterState
import com.example.domain.model.MarketRegime
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.SignalsFilterState
import com.example.ui.AegisViewModel
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SignalsAlertsAndPersistenceTest {

    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val validToken = "bridge-test-token-xyz"
    @Volatile private var alertAcked = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = File(context.cacheDir, "test_aegis_${System.nanoTime()}.db")
        alertAcked = false

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/signals/history") { ex ->
            if (!checkAuth(ex)) return@createContext
            val json = """
                {
                  "items": [
                    {
                      "signal_id": "XAUUSD:M1:BUY:1764140040",
                      "symbol": "XAUUSD",
                      "timeframe": "M1",
                      "direction": "BUY",
                      "entry_price": 2652.10,
                      "stop_loss": 2647.50,
                      "take_profit": 2660.38,
                      "risk_reward": 1.8,
                      "strategy": "EMA_MOMENTUM_ATR_V1",
                      "confidence": 0.84,
                      "regime": "STRONG_BULLISH",
                      "rationale": "EMA9 > EMA21 > EMA50",
                      "status": "VALIDATED",
                      "source_broker": "Deriv.com Limited (Deriv-Demo)",
                      "ema9": 2651.9,
                      "ema21": 2650.2,
                      "ema50": 2648.0,
                      "rsi14": 61.4,
                      "atr14": 3.05,
                      "spread_points": 22.0,
                      "quote_age_sec": 2,
                      "validation_passed": true,
                      "validation_reasons": ["Spread OK", "Risk budget OK"],
                      "candle_epoch": 1764140040,
                      "created_epoch": 1764140042,
                      "expires_epoch": 1764140222,
                      "updated_epoch": 1764140042
                    }
                  ],
                  "total": 1,
                  "limit": 50,
                  "offset": 0,
                  "has_more": false
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/signals/XAUUSD:M1:BUY:1764140040") { ex ->
            if (!checkAuth(ex)) return@createContext
            val json = """
                {
                  "signal_id": "XAUUSD:M1:BUY:1764140040",
                  "symbol": "XAUUSD",
                  "timeframe": "M1",
                  "direction": "BUY",
                  "entry_price": 2652.10,
                  "stop_loss": 2647.50,
                  "take_profit": 2660.38,
                  "risk_reward": 1.8,
                  "strategy": "EMA_MOMENTUM_ATR_V1",
                  "confidence": 0.84,
                  "regime": "STRONG_BULLISH",
                  "rationale": "EMA9 > EMA21 > EMA50",
                  "status": "REJECTED",
                  "source_broker": "Deriv.com Limited (Deriv-Demo)",
                  "ema9": 2651.9,
                  "ema21": 2650.2,
                  "ema50": 2648.0,
                  "rsi14": 61.4,
                  "atr14": 3.05,
                      "spread_points": 95.0,
                  "quote_age_sec": 2,
                  "validation_passed": false,
                  "validation_reasons": ["Spread exceeds max threshold"],
                  "rejection_reason": "Spread 95.0 > 85.0",
                  "candle_epoch": 1764140040,
                  "created_epoch": 1764140042,
                  "expires_epoch": 1764140222,
                  "updated_epoch": 1764140050
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.createContext("/alerts") { ex ->
            if (!checkAuth(ex)) return@createContext
            val path = ex.requestURI.path
            if (path.endsWith("/acknowledge")) {
                alertAcked = true
                val json = """
                    {
                      "acknowledged": true,
                      "alert": {
                        "alert_id": "alt_1",
                        "dedup_key": "mt5_disconnected:1764140000",
                        "category": "CRITICAL",
                        "severity": "CRITICAL",
                        "source": "mt5_connector",
                        "symbol": "XAUUSD",
                        "message": "MT5 terminal disconnected",
                        "created_epoch": 1764140000,
                        "created_utc": "2026-11-26T07:46:40Z",
                        "acknowledged": true,
                        "acknowledged_epoch": 1764140060,
                        "acknowledged_utc": "2026-11-26T07:47:40Z",
                        "acknowledged_by": "android_operator"
                      }
                    }
                """.trimIndent()
                sendJson(ex, 200, json)
                return@createContext
            }
            if (path.endsWith("/acknowledge-all")) {
                alertAcked = true
                sendJson(ex, 200, """{"acknowledged_count": 1}""")
                return@createContext
            }
            val unread = if (alertAcked) 0 else 1
            val json = """
                {
                  "items": [
                    {
                      "alert_id": "alt_1",
                      "dedup_key": "mt5_disconnected:1764140000",
                      "category": "CRITICAL",
                      "severity": "CRITICAL",
                      "source": "mt5_connector",
                      "symbol": "XAUUSD",
                      "message": "MT5 terminal disconnected",
                      "created_epoch": 1764140000,
                      "created_utc": "2026-11-26T07:46:40Z",
                      "acknowledged": $alertAcked,
                      "acknowledged_epoch": ${if (alertAcked) 1764140060 else "null"},
                      "acknowledged_utc": ${if (alertAcked) "\"2026-11-26T07:47:40Z\"" else "null"},
                      "acknowledged_by": ${if (alertAcked) "\"android_operator\"" else "null"}
                    }
                  ],
                  "total": 1,
                  "unread_count": $unread,
                  "limit": 100,
                  "offset": 0,
                  "has_more": false
                }
            """.trimIndent()
            sendJson(ex, 200, json)
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        dbFile.delete()
    }

    @Test
    fun `canonical SignalStatus mapping preserves detected and validated as non-executed`() {
        assertEquals(SignalStatus.DETECTED, SignalStatus.fromRaw("SCAN_ONLY"))
        assertEquals(SignalStatus.DETECTED, SignalStatus.fromRaw("SCAN_ONLY_DEMO"))
        assertEquals(SignalStatus.DETECTED, SignalStatus.fromRaw("DETECTED"))
        assertEquals(SignalStatus.VALIDATED, SignalStatus.fromRaw("VALIDATED"))
        assertEquals(SignalStatus.QUEUED, SignalStatus.fromRaw("PENDING"))
        assertEquals(SignalStatus.EXECUTING, SignalStatus.fromRaw("CLAIMED"))
        assertEquals(SignalStatus.EXECUTED, SignalStatus.fromRaw("EXECUTED"))
        assertEquals(SignalStatus.EXECUTED, SignalStatus.fromRaw("RECONCILED_FILLED"))
        assertEquals(SignalStatus.REJECTED, SignalStatus.fromRaw("RECONCILED_NOT_FILLED"))
        assertEquals(SignalStatus.EXPIRED, SignalStatus.fromRaw("EXPIRED"))
        assertEquals(SignalStatus.CANCELLED, SignalStatus.fromRaw("CANCELLED"))
        assertEquals(SignalStatus.UNKNOWN, SignalStatus.fromRaw("UNRECOGNIZED_STATE"))
    }

    @Test
    fun `Room MIGRATION_2_3 preserves v2 signals and creates alerts table`() {
        val helperFactory = FrameworkSQLiteOpenHelperFactory()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS journal_entries (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, timestampMs INTEGER NOT NULL, category TEXT NOT NULL, severity TEXT NOT NULL, title TEXT NOT NULL, details TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS execution_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, timestampMs INTEGER NOT NULL, symbol TEXT NOT NULL, direction TEXT NOT NULL, volume REAL NOT NULL, entryPrice REAL, stopLoss REAL, takeProfit REAL, executed INTEGER NOT NULL, retcode INTEGER NOT NULL, ticket INTEGER, message TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS signal_history (signalId TEXT NOT NULL PRIMARY KEY, symbol TEXT NOT NULL, timeframe TEXT NOT NULL, direction TEXT NOT NULL, confidence REAL NOT NULL, entryPrice REAL NOT NULL, stopLoss REAL, takeProfit REAL, riskRewardRatio REAL, regime TEXT NOT NULL, sourceBroker TEXT NOT NULL, winningAgent TEXT NOT NULL, rationale TEXT NOT NULL, candleEpochSec INTEGER NOT NULL, createdAtMs INTEGER NOT NULL, expiresEpochSec INTEGER, executionStatus TEXT NOT NULL, strategy TEXT NOT NULL)")
                    db.execSQL("INSERT INTO signal_history VALUES ('legacy_sig_1', 'XAUUSD', 'M1', 'BUY', 0.8, 2650.0, 2645.0, 2659.0, 1.8, 'STRONG_BULLISH', 'Deriv.com Limited', 'A01', 'Legacy signal', 1764140000, 1764140000000, 1764140180, 'SCAN_ONLY', 'EMA_V1')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        helperFactory.create(config).writableDatabase.close()

        val migratedDb = Room.databaseBuilder(context, AegisDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AegisDatabase.MIGRATION_2_3, AegisDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()

        runBlocking {
            val loadedSignal = migratedDb.signalHistoryDao().getById("legacy_sig_1")?.toDomain()
            assertNotNull(loadedSignal)
            assertEquals("XAUUSD", loadedSignal!!.symbol)
            assertEquals(SignalStatus.DETECTED, loadedSignal.status)
            assertNull(loadedSignal.ema9)

            val alert = AlertEntity(
                alertId = "alt_mig_1",
                dedupKey = "mt5_disconnected:1",
                category = "CRITICAL",
                severity = "CRITICAL",
                source = "mt5_connector",
                symbol = "XAUUSD",
                signalId = null,
                ticket = null,
                message = "MT5 disconnected",
                createdEpochSec = 1764140000L,
                createdUtc = "2026-11-26T07:46:40Z",
                acknowledged = false,
                acknowledgedEpochSec = null,
                acknowledgedUtc = null,
                acknowledgedBy = null
            )
            migratedDb.alertDao().upsertAuthoritative(listOf(alert))
            assertEquals(1, migratedDb.alertDao().observeAllAlerts().first().size)
        }
        migratedDb.close()
    }

    @Test
    fun `alerts survive restart, deduplicate reconnects, and stay persisted after acknowledgement`() {
        val db1 = Room.databaseBuilder(context, AegisDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AegisDatabase.MIGRATION_2_3, AegisDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()

        val alert = AegisAlert(
            id = "alt_persist_1",
            dedupKey = "daily_dd_breach:2026-11-26",
            category = AlertCategory.CRITICAL,
            severity = AlertSeverity.CRITICAL,
            source = "risk_governor",
            symbol = "XAUUSD",
            message = "Daily drawdown limit breached",
            createdEpochSec = 1764140000L,
            createdUtc = "2026-11-26T07:46:40Z"
        )

        runBlocking {
            val firstInsert = db1.alertDao().upsertAuthoritative(listOf(alert.toEntity()))
            assertEquals(1, firstInsert.size)

            // Simulated reconnect delivering the exact same dedupKey under a new alert id
            val dupInsert = db1.alertDao().upsertAuthoritative(
                listOf(alert.copy(id = "alt_reconnect_dup").toEntity())
            )
            assertEquals(0, dupInsert.size)
            assertEquals(1, db1.alertDao().observeAllAlerts().first().size)

            db1.alertDao().markAcknowledged(
                alertId = "alt_persist_1",
                epochSec = 1764140100L,
                utc = "2026-11-26T07:48:20Z",
                by = "android_operator"
            )
            assertEquals(0, db1.alertDao().observeUnreadCount().first())
        }
        db1.close()

        // Reopen database to verify persistence survives restart without deleting acknowledged row
        val db2 = Room.databaseBuilder(context, AegisDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AegisDatabase.MIGRATION_2_3, AegisDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            val rows = db2.alertDao().observeAllAlerts().first()
            assertEquals(1, rows.size)
            assertTrue(rows[0].acknowledged)
            assertEquals("android_operator", rows[0].acknowledgedBy)
        }
        db2.close()
    }

    @Test
    fun `bridge client fetches signal history, signal detail, alerts, and acknowledges alert`() {
        val client = AegisBridgeClient(
            OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .build()
        )
        client.configure(baseUrl, validToken)

        runBlocking {
            val sigPage = client.fetchSignalsHistory().getOrThrow()
            assertEquals(1, sigPage.items.size)
            assertEquals(SignalStatus.VALIDATED, sigPage.items[0].status)
            assertEquals(2651.9, sigPage.items[0].ema9!!, 0.01)
            assertTrue(sigPage.items[0].validationPassed == true)

            val detail = client.fetchSignalDetail("XAUUSD:M1:BUY:1764140040").getOrThrow()
            assertEquals(SignalStatus.REJECTED, detail.status)
            assertEquals("Spread 95.0 > 85.0", detail.rejectionReason)
            assertFalse(detail.validationPassed == true)

            val alertsBefore = client.fetchAlerts().getOrThrow()
            assertEquals(1, alertsBefore.unreadCount)
            assertFalse(alertsBefore.items[0].acknowledged)

            val acked = client.acknowledgeAlert("alt_1").getOrThrow()
            assertTrue(acked.acknowledged)
            assertEquals("android_operator", acked.acknowledgedBy)

            val alertsAfter = client.fetchAlerts().getOrThrow()
            assertEquals(0, alertsAfter.unreadCount)
            assertTrue(alertsAfter.items[0].acknowledged)
        }
    }

    @Test
    fun `ViewModel filters signals and alerts accurately across all criteria`() {
        val nowSec = 1_764_144_000L
        val sig1 = ScannedSignal(
            id = "s1",
            symbol = "XAUUSD",
            timeframe = "M1",
            direction = SignalDirection.BUY,
            confidence = 0.85,
            entryPrice = 2650.0,
            stopLoss = 2645.0,
            takeProfit = 2659.0,
            regime = MarketRegime.STRONG_BULLISH,
            sourceBroker = "Deriv.com Limited",
            winningAgent = "A01",
            rationale = "Trend",
            candleEpochSec = nowSec,
            createdAtMs = nowSec * 1000L,
            executionStatus = "VALIDATED",
            status = SignalStatus.VALIDATED
        )
        val sig2 = sig1.copy(
            id = "s2",
            symbol = "EURUSD",
            timeframe = "M5",
            direction = SignalDirection.SELL,
            executionStatus = "EXPIRED",
            status = SignalStatus.EXPIRED
        )

        val filteredSignals = AegisViewModel.filterSignals(
            listOf(sig1, sig2),
            SignalsFilterState(
                symbol = "EURUSD",
                direction = SignalDirection.SELL,
                timeframe = "M5",
                status = SignalStatus.EXPIRED
            )
        )
        assertEquals(listOf("s2"), filteredSignals.map { it.id })

        val a1 = AegisAlert(
            id = "a1",
            dedupKey = "k1",
            category = AlertCategory.CRITICAL,
            severity = AlertSeverity.CRITICAL,
            source = "mt5_connector",
            symbol = "XAUUSD",
            message = "Disconnect",
            createdEpochSec = nowSec - 600L,
            createdUtc = "2026-11-26T08:43:20Z",
            acknowledged = false
        )
        val a2 = a1.copy(
            id = "a2",
            dedupKey = "k2",
            category = AlertCategory.TRADE,
            severity = AlertSeverity.INFO,
            symbol = "EURUSD",
            createdEpochSec = nowSec - (10L * 86_400L),
            createdUtc = "2026-11-16T08:53:20Z",
            acknowledged = true
        )

        val filteredAlerts = AegisViewModel.filterAlerts(
            listOf(a1, a2),
            AlertsFilterState(
                category = AlertCategory.CRITICAL,
                severity = AlertSeverity.CRITICAL,
                symbol = "XAUUSD",
                dateFilter = AlertDateFilter.LAST_24H,
                unacknowledgedOnly = true
            ),
            nowEpochSec = nowSec
        )
        assertEquals(listOf("a1"), filteredAlerts.map { it.id })
    }

    @Test
    fun `Room MIGRATION_3_4 preserves v3 signals, isolates active lock generation, and archives switched instruments across restarts`() {
        val v3DbFile = File(context.cacheDir, "test_aegis_v3_${System.nanoTime()}.db")
        try {
            val helperFactory = FrameworkSQLiteOpenHelperFactory()
            val config = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(v3DbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS journal_entries (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, timestampMs INTEGER NOT NULL, category TEXT NOT NULL, severity TEXT NOT NULL, title TEXT NOT NULL, details TEXT NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS execution_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, timestampMs INTEGER NOT NULL, symbol TEXT NOT NULL, direction TEXT NOT NULL, volume REAL NOT NULL, entryPrice REAL, stopLoss REAL, takeProfit REAL, executed INTEGER NOT NULL, retcode INTEGER NOT NULL, ticket INTEGER, message TEXT NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS signal_history (signalId TEXT NOT NULL PRIMARY KEY, symbol TEXT NOT NULL, timeframe TEXT NOT NULL, direction TEXT NOT NULL, confidence REAL NOT NULL, entryPrice REAL NOT NULL, stopLoss REAL, takeProfit REAL, riskRewardRatio REAL, regime TEXT NOT NULL, sourceBroker TEXT NOT NULL, winningAgent TEXT NOT NULL, rationale TEXT NOT NULL, candleEpochSec INTEGER NOT NULL, createdAtMs INTEGER NOT NULL, expiresEpochSec INTEGER, executionStatus TEXT NOT NULL, strategy TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'DETECTED', ema9 REAL, ema21 REAL, ema50 REAL, rsi14 REAL, atr14 REAL, spreadPoints REAL, quoteAgeSec INTEGER, validationPassed INTEGER, validationReasonsJson TEXT, rejectionReason TEXT, updatedAtMs INTEGER NOT NULL DEFAULT 0, executionTicket INTEGER, executionIntentId TEXT, executionError TEXT)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS alerts (alertId TEXT NOT NULL PRIMARY KEY, dedupKey TEXT NOT NULL, category TEXT NOT NULL, severity TEXT NOT NULL, source TEXT NOT NULL, symbol TEXT, signalId TEXT, ticket INTEGER, message TEXT NOT NULL, createdEpochSec INTEGER NOT NULL, createdUtc TEXT NOT NULL, acknowledged INTEGER NOT NULL, acknowledgedEpochSec INTEGER, acknowledgedUtc TEXT, acknowledgedBy TEXT)")
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_alerts_dedupKey ON alerts(dedupKey)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_alerts_createdEpochSec ON alerts(createdEpochSec)")
                        db.execSQL("INSERT INTO signal_history VALUES ('v3_xau_sig', 'XAUUSD', 'M1', 'BUY', 0.85, 2652.0, 2647.0, 2660.0, 1.6, 'STRONG_BULLISH', 'Deriv.com Limited', 'A01', 'v3 trend', 1764140000, 1764140000000, 1764140180, 'VALIDATED', 'EMA_V1', 'VALIDATED', 2651.0, 2650.0, 2648.0, 62.0, 3.0, 20.0, 1, 1, '[]', NULL, 1764140000000, NULL, NULL, NULL)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
            helperFactory.create(config).writableDatabase.close()

            val migrated = Room.databaseBuilder(context, AegisDatabase::class.java, v3DbFile.absolutePath)
                .addMigrations(AegisDatabase.MIGRATION_2_3, AegisDatabase.MIGRATION_3_4)
                .allowMainThreadQueries()
                .build()

            runBlocking {
                val activeBefore = migrated.signalHistoryDao().observeActiveSignalsForLock("XAUUSD", 1).first()
                assertEquals(1, activeBefore.size)
                assertEquals(1, activeBefore[0].instrumentLockGeneration)
                assertFalse(activeBefore[0].archived)

                migrated.signalHistoryDao().invalidateAndArchiveSignalsBeforeSwitch(
                    newSymbol = "EURUSD",
                    newGeneration = 2,
                    reason = "Switched to EURUSD"
                )

                val activeAfterXau = migrated.signalHistoryDao().observeActiveSignalsForLock("XAUUSD", 1).first()
                assertTrue(activeAfterXau.isEmpty())

                val activeAfterEur = migrated.signalHistoryDao().observeActiveSignalsForLock("EURUSD", 2).first()
                assertTrue(activeAfterEur.isEmpty())

                val archived = migrated.signalHistoryDao().observeArchivedSignals().first()
                assertEquals(1, archived.size)
                assertEquals("v3_xau_sig", archived[0].signalId)
                assertTrue(archived[0].archived)
                assertEquals("CANCELLED", archived[0].status)
                assertEquals("Switched to EURUSD", archived[0].invalidatedReason)
            }
            migrated.close()
        } finally {
            v3DbFile.delete()
        }
    }

    @Test
    fun `AlertNotificationManager blocks trade and signal notifications for unselected instruments`() {
        val app = context.applicationContext as Application
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        nm.cancelAll()

        val manager = AlertNotificationManager(context)
        val blockedBtcTrade = AegisAlert(
            id = "alt_btc_1",
            dedupKey = "sig_btc_1",
            category = AlertCategory.TRADE,
            severity = AlertSeverity.INFO,
            source = "signal_scanner",
            symbol = "BTCUSD",
            signalId = "sig_btc_1",
            message = "BTCUSD BUY signal",
            createdEpochSec = 1764140000L,
            createdUtc = "2026-11-26T07:46:40Z"
        )
        val blockedEurCriticalSignal = blockedBtcTrade.copy(
            id = "alt_eur_crit",
            dedupKey = "sig_eur_crit",
            category = AlertCategory.CRITICAL,
            severity = AlertSeverity.CRITICAL,
            symbol = "EURUSD",
            signalId = "sig_eur_crit",
            message = "EURUSD signal critical"
        )
        val allowedXauTrade = blockedBtcTrade.copy(
            id = "alt_xau_1",
            dedupKey = "sig_xau_1",
            symbol = "XAUUSD",
            signalId = "sig_xau_1",
            message = "XAUUSD BUY signal"
        )

        manager.notifyIfEligible(blockedBtcTrade, activeInstrument = "XAUUSD")
        manager.notifyIfEligible(blockedEurCriticalSignal, activeInstrument = "XAUUSD")
        assertEquals(0, shadowNm.allNotifications.size)

        manager.notifyIfEligible(allowedXauTrade, activeInstrument = "XAUUSD")
        assertEquals(1, shadowNm.allNotifications.size)
    }

    private fun checkAuth(ex: HttpExchange): Boolean {
        val header = ex.requestHeaders.getFirst("Authorization")
        if (header != "Bearer $validToken") {
            sendJson(ex, 401, """{"detail":"Unauthorized"}""")
            return false
        }
        return true
    }

    private fun sendJson(ex: HttpExchange, status: Int, json: String) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
