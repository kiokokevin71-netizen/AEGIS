package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.ai.GeminiAnalystRepository
import com.example.data.ai.GeminiTextStreamClient
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AiInsightState
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.MarketQuote
import com.example.domain.model.RiskStatus
import com.example.domain.model.SignalDirection
import com.example.security.AppCheckDiagnostics
import com.example.security.clearStoredDebugSecret
import com.example.security.configureAppCheck
import com.example.security.inspectAppCheckConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AegisGeminiAndAppCheckTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("1:904605897164:android:aca21abe5151928ed0cd69")
                    .setApiKey("AIzaSyTestPlaceholderKeyForRobolectric000")
                    .setProjectId("gen-lang-client-0004359453")
                    .build()
            )
        }
        clearStoredDebugSecret(context, alsoClearAppCheckCache = true)
    }

    private fun sampleAccount() = AccountTelemetry(
        connectionStatus = ConnectionStatus.CONNECTED,
        brokerName = "Deriv.com Limited",
        brokerServer = "Deriv-Server-Demo",
        loginId = "40192831",
        accountTypeLabel = "MT5 DEMO",
        isVirtual = true,
        balance = 10_000.0,
        equity = 10_050.0,
        dailyPnl = 50.0
    )

    private fun sampleQuote() = MarketQuote(
        symbol = "XAUUSD",
        bid = 2701.10,
        ask = 2701.35,
        spreadPoints = 25.0,
        atr14 = 3.2,
        rsi14 = 58.4
    )

    private suspend fun collectInsight(repo: GeminiAnalystRepository): List<AiInsightState> {
        return repo.streamMarketAndAccountAnalysis(
            account = sampleAccount(),
            quote = sampleQuote(),
            proposals = emptyList(),
            coordinator = CoordinatorDecision(
                action = SignalDirection.BUY,
                confidence = 0.78,
                consensusSummary = "EMA alignment bullish"
            ),
            riskStatus = RiskStatus(),
            stopTelemetry = AdaptiveStopTelemetry(),
            analytics = AnalyticsSummary(),
            recentJournal = emptyList()
        ).toList()
    }

    @Test
    fun `streamMarketAndAccountAnalysis emits Loading Streaming and Success on real stream`() = runBlocking {
        val repo = GeminiAnalystRepository(
            context = context,
            textClient = GeminiTextStreamClient { prompt ->
                assertTrue(prompt.contains("XAUUSD"))
                assertTrue(prompt.contains("Deriv-Server-Demo"))
                flow {
                    emit("1. Market ")
                    emit("Assessment: Bullish")
                }
            }
        )

        val states = collectInsight(repo)
        assertTrue(states.first() is AiInsightState.Loading)
        assertTrue(states.any { it is AiInsightState.Streaming })
        val last = states.last()
        assertTrue(last is AiInsightState.Success)
        assertEquals("1. Market Assessment: Bullish", (last as AiInsightState.Success).text)
    }

    @Test
    fun `http 403 App Check rejection attaches diagnostic context instead of generic AI error`() = runBlocking {
        val diag = AppCheckDiagnostics(
            firebaseInitialized = true,
            isDebugBuild = true,
            providerConfigured = true,
            providerName = "DebugAppCheckProviderFactory",
            hasDebugSecretStored = false,
            hasRecaptchaSiteKey = true,
            tokenAcquired = false,
            diagnosticMessage = "DebugAppCheckProviderFactory active, but no registered debug secret in Intent extra or SharedPreferences."
        )
        val repo = GeminiAnalystRepository(
            context = context,
            textClient = GeminiTextStreamClient { _ ->
                flow { throw IllegalStateException("HTTP 403 PERMISSION_DENIED: Firebase App Check token is invalid.") }
            },
            appCheckProbe = { diag }
        )

        val states = collectInsight(repo)
        val err = states.last() as AiInsightState.Error
        assertTrue(err.message.contains("Firebase App Check attestation rejected (HTTP 403)"))
        assertTrue(err.message.contains("DebugAppCheckProviderFactory"))
    }

    @Test
    fun `quota 429 timeout network empty response and safety errors produce clear user diagnostics`() = runBlocking {
        val quotaRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw IllegalStateException("429 RESOURCE_EXHAUSTED: Quota exceeded") }
            }
        )
        val quotaErr = (collectInsight(quotaRepo).last() as AiInsightState.Error).message
        assertTrue(quotaErr.contains("quota or rate limit exceeded", ignoreCase = true))

        val timeoutRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw SocketTimeoutException("read timed out") }
            },
            delayFn = {}
        )
        val timeoutErr = (collectInsight(timeoutRepo).last() as AiInsightState.Error).message
        assertTrue(timeoutErr.contains("timed out", ignoreCase = true))

        val offlineRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw UnknownHostException("firebasevertexai.googleapis.com") }
            },
            delayFn = {}
        )
        val offlineErr = (collectInsight(offlineRepo).last() as AiInsightState.Error).message
        assertTrue(offlineErr.contains("Network connectivity failure", ignoreCase = true))

        val emptyRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { emit("") }
            }
        )
        val emptyErr = (collectInsight(emptyRepo).last() as AiInsightState.Error).message
        assertTrue(emptyErr.contains("empty response", ignoreCase = true))

        val safetyRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw IllegalStateException("Response stopped with finishReason: SAFETY") }
            }
        )
        val safetyErr = (collectInsight(safetyRepo).last() as AiInsightState.Error).message
        assertTrue(safetyErr.contains("safety", ignoreCase = true))
    }

    @Test
    fun `cancellation exception is rethrown and never converted into error state`() = runBlocking {
        val repo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw CancellationException("User superseded briefing") }
            }
        )
        var caughtCancellation = false
        try {
            collectInsight(repo)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
    }

    @Test
    fun `configureAppCheck uses Recaptcha without Intent secret and Debug provider with Intent secret`() {
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        context.getSharedPreferences("aegis_appcheck_meta", Context.MODE_PRIVATE)
            .edit().putBoolean("explicit_debug_secret_installed", true).commit()
        context.getSharedPreferences("com.google.firebase.appcheck.debug.store.$persistenceKey", Context.MODE_PRIVATE)
            .edit().putString("com.google.firebase.appcheck.debug.DEBUG_SECRET", "stale-unregistered-uuid").commit()

        // Without explicit FIREBASE_APPCHECK_DEBUG_TOKEN extra, real-device debug APKs must use reCAPTCHA
        configureAppCheck(context, null)
        val diagNoExtra = inspectAppCheckConfig(context)
        assertTrue(diagNoExtra.firebaseInitialized)
        assertTrue(diagNoExtra.hasRecaptchaSiteKey)
        assertEquals("RecaptchaAppCheckProviderFactory", diagNoExtra.providerName)
        assertFalse(diagNoExtra.hasDebugSecretStored)

        // When AI Studio harness supplies FIREBASE_APPCHECK_DEBUG_TOKEN in Intent, switch to Debug provider
        val secret = "test-debug-secret-1111-2222-3333"
        val intent = Intent().putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", secret)
        configureAppCheck(context, intent)

        val prefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE
        )
        assertEquals(secret, prefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null))

        val diagWithExtra = inspectAppCheckConfig(context)
        assertTrue(diagWithExtra.firebaseInitialized)
        assertTrue(diagWithExtra.hasRecaptchaSiteKey)
        if (BuildConfig.DEBUG) {
            assertTrue(diagWithExtra.hasDebugSecretStored)
            assertEquals("DebugAppCheckProviderFactory", diagWithExtra.providerName)
        } else {
            assertFalse(diagWithExtra.isDebugBuild)
        }
    }

    @Test
    fun `nested cause 403 invokes appCheckProbe and api disabled error surfaces clear guidance`() = runBlocking {
        val diag = AppCheckDiagnostics(
            firebaseInitialized = true,
            isDebugBuild = true,
            providerConfigured = true,
            providerName = "DebugAppCheckProviderFactory",
            hasDebugSecretStored = true,
            hasRecaptchaSiteKey = true,
            tokenAcquired = false,
            diagnosticMessage = "Token exchange failed."
        )
        var probeInvoked = false
        val nestedRepo = GeminiAnalystRepository(
            context = context,
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    throw IllegalStateException(
                        "Wrapper error",
                        RuntimeException("HTTP 403 PERMISSION_DENIED from backend")
                    )
                }
            },
            appCheckProbe = {
                probeInvoked = true
                diag
            }
        )
        val err = collectInsight(nestedRepo).last() as AiInsightState.Error
        assertTrue(probeInvoked)
        assertTrue(err.message.contains("HTTP 403"))
        assertTrue(err.message.contains("Token exchange failed."))

        val disabledRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw IllegalStateException("SERVICE_DISABLED: firebasevertexai.googleapis.com has not been used in project") }
            }
        )
        val disabledErr = (collectInsight(disabledRepo).last() as AiInsightState.Error).message
        assertTrue(disabledErr.contains("Firebase AI Logic API is not enabled", ignoreCase = true))
    }

    @Test
    fun `linkage or assertion error emits Error state instead of hanging in Loading`() = runBlocking {
        val repo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow { throw AssertionError("SDK init failed cleanly") }
            }
        )
        val states = collectInsight(repo)
        assertTrue(states.first() is AiInsightState.Loading)
        val err = states.last() as AiInsightState.Error
        assertTrue(err.message.contains("SDK init failed cleanly"))
    }

    @Test
    fun `intermittent network errors retry with exponential backoff countdown and recover cleanly`() = runBlocking {
        var callCount = 0
        val sleepStepsMs = mutableListOf<Long>()
        val repo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    callCount++
                    when (callCount) {
                        1 -> throw UnknownHostException("temporary dns drop")
                        2 -> throw SocketTimeoutException("gateway timeout")
                        else -> emit("Recovered market briefing.")
                    }
                }
            },
            maxRetryAttempts = 4,
            backoffScheduleMs = listOf(2_000L, 4_000L, 8_000L),
            delayFn = { step -> sleepStepsMs.add(step) }
        )

        val states = collectInsight(repo)
        assertEquals(3, callCount)
        // 2s (two 1s steps) before attempt 2, 4s (four 1s steps) before attempt 3 = 6_000ms total
        assertEquals(6, sleepStepsMs.size)
        assertEquals(6_000L, sleepStepsMs.sum())

        val retryingStates = states.filterIsInstance<AiInsightState.Retrying>()
        assertEquals(listOf(2, 1, 4, 3, 2, 1), retryingStates.map { it.remainingSec })
        assertEquals(2, retryingStates.first().attempt)
        assertEquals(3, retryingStates.last().attempt)
        assertTrue(retryingStates.first().reason.contains("DNS", ignoreCase = true))
        assertTrue(retryingStates.last().reason.contains("timed out", ignoreCase = true))

        val success = states.last() as AiInsightState.Success
        assertEquals("Recovered market briefing.", success.text)
        assertEquals(3, success.attemptsMade)
    }

    @Test
    fun `retryable errors exhaust exponential backoff and non-retryable 403 or 429 fail fast`() = runBlocking {
        var transientCalls = 0
        val recordedSteps = mutableListOf<Long>()
        val transientRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    transientCalls++
                    throw java.net.ConnectException("Connection reset by peer")
                }
            },
            maxRetryAttempts = 4,
            backoffScheduleMs = listOf(2_000L, 4_000L, 8_000L),
            delayFn = { ms -> recordedSteps.add(ms) }
        )
        val transientLast = collectInsight(transientRepo).last() as AiInsightState.Error
        assertEquals(4, transientCalls)
        assertEquals(4, transientLast.attemptsMade)
        assertTrue(transientLast.isRetryableError)
        // Exponential backoff total: 2s + 4s + 8s = 14s
        assertEquals(14_000L, recordedSteps.sum())
        assertTrue(transientLast.message.contains("Failed after 4 attempts"))

        var forbiddenCalls = 0
        val forbiddenRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    forbiddenCalls++
                    throw IllegalStateException("HTTP 403 PERMISSION_DENIED: App Check failed")
                }
            },
            appCheckProbe = { null },
            delayFn = {}
        )
        val forbiddenLast = collectInsight(forbiddenRepo).last() as AiInsightState.Error
        assertEquals(1, forbiddenCalls)
        assertEquals(1, forbiddenLast.attemptsMade)
        assertFalse(forbiddenLast.isRetryableError)

        var quotaCalls = 0
        val quotaRepo = GeminiAnalystRepository(
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    quotaCalls++
                    throw IllegalStateException("429 RESOURCE_EXHAUSTED: Too many requests")
                }
            },
            delayFn = {}
        )
        val quotaLast = collectInsight(quotaRepo).last() as AiInsightState.Error
        assertEquals(1, quotaCalls)
        assertFalse(quotaLast.isRetryableError)
    }

    @Test
    fun `app check Too many attempts error skips network token probe and surfaces cooldown guidance`() = runBlocking {
        configureAppCheck(context, null)
        var networkProbeCalled = false
        var calls = 0
        val repo = GeminiAnalystRepository(
            context = context,
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    calls++
                    throw IllegalStateException("HTTP 403 App Check token error: Too many attempts.")
                }
            },
            appCheckProbe = {
                networkProbeCalled = true
                null
            },
            delayFn = {}
        )

        val err = collectInsight(repo).last() as AiInsightState.Error
        assertEquals(1, calls)
        assertFalse(err.isRetryableError)
        assertFalse(networkProbeCalled)
        assertTrue(err.message.contains("Too many attempts"))
        assertTrue(err.message.contains("RecaptchaAppCheckProviderFactory"))
    }

    @Test
    fun `clearStoredDebugSecret deletes multiple debug store prefs files and keeps Recaptcha active on repeated configure`() {
        val dataDir = context.applicationInfo.dataDir
        val prefsDir = java.io.File(dataDir, "shared_prefs").apply { mkdirs() }
        val staleFile = java.io.File(prefsDir, "com.google.firebase.appcheck.debug.store.legacy-app-key.xml")
        context.getSharedPreferences("com.google.firebase.appcheck.debug.store.legacy-app-key", Context.MODE_PRIVATE)
            .edit().putString("com.google.firebase.appcheck.debug.DEBUG_SECRET", "stale-legacy-uuid").commit()
        assertTrue(staleFile.exists())

        configureAppCheck(context, null)
        configureAppCheck(context, null)

        val diag = inspectAppCheckConfig(context)
        assertEquals("RecaptchaAppCheckProviderFactory", diag.providerName)
        assertFalse(diag.hasDebugSecretStored)
        assertFalse(staleFile.exists())
    }

    @Test
    fun `same-install subsequent launch preserves harness debug token while foreign signature resets to Recaptcha`() {
        val secret = "harness-debug-token-9999"
        configureAppCheck(context, Intent().putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", secret))
        assertEquals("DebugAppCheckProviderFactory", inspectAppCheckConfig(context).providerName)

        // Second launch without extra on same install (e.g., tapping alert notification) keeps Debug provider
        configureAppCheck(context, Intent())
        val sameInstallDiag = inspectAppCheckConfig(context)
        assertEquals("DebugAppCheckProviderFactory", sameInstallDiag.providerName)
        assertTrue(sameInstallDiag.hasDebugSecretStored)

        // Restored/stale install signature forces wipe and switch to Recaptcha
        context.getSharedPreferences("aegis_appcheck_meta", Context.MODE_PRIVATE)
            .edit().putString("explicit_debug_install_signature", "999:999").commit()
        configureAppCheck(context, null)
        val foreignDiag = inspectAppCheckConfig(context)
        assertEquals("RecaptchaAppCheckProviderFactory", foreignDiag.providerName)
        assertFalse(foreignDiag.hasDebugSecretStored)
    }

    @Test
    fun `gemini repository recovers once when debug App Check falls back to Recaptcha`() = runBlocking {
        var calls = 0
        var fallbackCalls = 0
        val repo = GeminiAnalystRepository(
            context = context,
            textClient = GeminiTextStreamClient { _ ->
                flow {
                    calls++
                    if (calls == 1) {
                        throw IllegalStateException("HTTP 403 App Check token error: Too many attempts.")
                    } else {
                        emit("Recovered with reCAPTCHA App Check.")
                    }
                }
            },
            debugToRecaptchaFallback = {
                fallbackCalls++
                true
            },
            delayFn = {}
        )

        val states = collectInsight(repo)
        assertEquals(1, fallbackCalls)
        assertEquals(2, calls)
        val success = states.last() as AiInsightState.Success
        assertEquals("Recovered with reCAPTCHA App Check.", success.text)
    }
}
