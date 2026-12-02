package com.example.data.ai

import android.content.Context
import android.util.Log
import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AgentProposal
import com.example.domain.model.AiInsightState
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketQuote
import com.example.domain.model.RiskStatus
import com.example.security.AppCheckDiagnostics
import com.example.security.fallbackToRecaptchaIfDebugActive
import com.example.security.inspectAppCheckConfig
import com.example.security.probeAppCheckToken
import com.example.util.PriceFormatters
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun interface GeminiTextStreamClient {
    fun streamText(prompt: String): Flow<String>
}

class FirebaseGeminiTextStreamClient(
    private val modelName: String = GeminiAnalystRepository.DEFAULT_MODEL
) : GeminiTextStreamClient {
    private fun createModel(targetModel: String): GenerativeModel {
        return Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = targetModel,
            generationConfig = generationConfig {
                temperature = 0.25f
                maxOutputTokens = 4096
            }
        )
    }

    private val primaryModel: GenerativeModel by lazy { createModel(modelName) }
    private val fallbackModel: GenerativeModel by lazy { createModel(GeminiAnalystRepository.FALLBACK_MODEL) }

    override fun streamText(prompt: String): Flow<String> = flow {
        suspend fun streamOrUnary(model: GenerativeModel): Boolean {
            var emitted = false
            model.generateContentStream(prompt).collect { chunk ->
                val text = chunk.text
                if (!text.isNullOrEmpty()) {
                    emitted = true
                    emit(text)
                }
            }
            if (!emitted) {
                val unaryText = model.generateContent(prompt).text
                if (!unaryText.isNullOrBlank()) {
                    emitted = true
                    emit(unaryText)
                }
            }
            return emitted
        }

        try {
            val gotPrimary = streamOrUnary(primaryModel)
            if (!gotPrimary && modelName != GeminiAnalystRepository.FALLBACK_MODEL) {
                Log.w("GeminiAnalystRepo", "Primary model $modelName yielded empty output; trying ${GeminiAnalystRepository.FALLBACK_MODEL}.")
                streamOrUnary(fallbackModel)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (primaryErr: Exception) {
            val chain = GeminiAnalystRepository.buildCauseChain(primaryErr).lowercase(Locale.US)
            val isModelUnavailable = chain.contains("404") ||
                (chain.contains("not found") && chain.contains("model")) ||
                chain.contains("not supported") ||
                chain.contains("unsupported model")
            if (isModelUnavailable && modelName != GeminiAnalystRepository.FALLBACK_MODEL) {
                Log.w("GeminiAnalystRepo", "Primary model $modelName unavailable, falling back to ${GeminiAnalystRepository.FALLBACK_MODEL}.", primaryErr)
                streamOrUnary(fallbackModel)
            } else {
                throw primaryErr
            }
        }
    }
}

class GeminiAnalystRepository(
    private val context: Context? = null,
    private val textClient: GeminiTextStreamClient = FirebaseGeminiTextStreamClient(),
    private val appCheckProbe: (suspend () -> AppCheckDiagnostics?) = {
        context?.let { runCatching { probeAppCheckToken(it, timeoutMs = 8_000L) }.getOrNull() }
    },
    private val debugToRecaptchaFallback: () -> Boolean = {
        context?.let { runCatching { fallbackToRecaptchaIfDebugActive(it) }.getOrDefault(false) } == true
    },
    private val maxRetryAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val backoffScheduleMs: List<Long> = DEFAULT_BACKOFF_MS,
    private val delayFn: suspend (Long) -> Unit = { ms -> kotlinx.coroutines.delay(ms) }
) {

    companion object {
        private const val TAG = "GeminiAnalystRepo"
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        const val REQUEST_TIMEOUT_MS = 60_000L
        const val DEFAULT_MAX_ATTEMPTS = 4
        val DEFAULT_BACKOFF_MS = listOf(2_000L, 4_000L, 8_000L)

        internal fun buildCauseChain(error: Throwable): String {
            return buildString {
                var cur: Throwable? = error
                var depth = 0
                while (cur != null && depth < 6) {
                    if (isNotEmpty()) append(" | ")
                    append(cur::class.java.simpleName)
                    cur.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
                    cur = cur.cause
                    depth++
                }
            }
        }

        internal fun shouldProbeAppCheck(error: Throwable): Boolean {
            val lower = buildCauseChain(error).lowercase(Locale.US)
            return lower.contains("app check") ||
                lower.contains("appcheck") ||
                lower.contains("attestation") ||
                lower.contains("403") ||
                lower.contains("permission_denied") ||
                lower.contains("forbidden")
        }

        internal fun isRetryableError(error: Throwable): Boolean {
            if (error is CancellationException && error !is TimeoutCancellationException) return false
            if (error is VirtualMachineError) return false

            val lower = buildCauseChain(error).lowercase(Locale.US)
            val isPermanent = lower.contains("has not been used in project") ||
                lower.contains("service_disabled") ||
                (lower.contains("api") && lower.contains("disabled")) ||
                lower.contains("app check") ||
                lower.contains("appcheck") ||
                lower.contains("attestation") ||
                lower.contains("403") ||
                lower.contains("permission_denied") ||
                lower.contains("forbidden") ||
                lower.contains("401") ||
                lower.contains("unauthenticated") ||
                lower.contains("api key") ||
                lower.contains("429") ||
                lower.contains("quota") ||
                lower.contains("resource_exhausted") ||
                lower.contains("rate limit") ||
                lower.contains("too many attempts") ||
                lower.contains("404") ||
                (lower.contains("not found") && lower.contains("model")) ||
                lower.contains("safety") ||
                lower.contains("blocked") ||
                lower.contains("finishreason")
            if (isPermanent) return false

            var cur: Throwable? = error
            var depth = 0
            while (cur != null && depth < 6) {
                if (cur is TimeoutCancellationException ||
                    cur is SocketTimeoutException ||
                    cur is UnknownHostException ||
                    cur is ConnectException ||
                    cur is java.io.IOException
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }

            return lower.contains("timeout") ||
                lower.contains("timed out") ||
                lower.contains("unable to resolve host") ||
                lower.contains("network is unreachable") ||
                lower.contains("connection reset") ||
                lower.contains("failed to connect") ||
                lower.contains("broken pipe") ||
                lower.contains("temporarily unavailable") ||
                lower.contains("http 500") ||
                lower.contains("http 502") ||
                lower.contains("http 503") ||
                lower.contains("http 504") ||
                lower.contains("503") ||
                lower.contains("502") ||
                lower.contains("504") ||
                lower.contains("unavailable") ||
                lower.contains("deadline_exceeded")
        }

        internal fun briefRetryReason(error: Throwable): String {
            val lower = buildCauseChain(error).lowercase(Locale.US)
            return when {
                error is TimeoutCancellationException || error is SocketTimeoutException || lower.contains("timed out") || lower.contains("timeout") ->
                    "Request timed out"
                error is UnknownHostException || lower.contains("unable to resolve host") ->
                    "DNS / host unreachable"
                error is ConnectException || lower.contains("network is unreachable") || lower.contains("failed to connect") ->
                    "Network connection interrupted"
                lower.contains("503") || lower.contains("502") || lower.contains("504") || lower.contains("500") || lower.contains("unavailable") ->
                    "Temporary Gemini service error"
                else -> "Intermittent network drop"
            }
        }

        internal fun classifyFailure(
            error: Throwable,
            appCheckDiag: AppCheckDiagnostics? = null
        ): String {
            val rawChain = buildCauseChain(error)
            val lower = rawChain.lowercase(Locale.US)

            return when {
                error is TimeoutCancellationException || error is SocketTimeoutException -> {
                    "Gemini request timed out after ${REQUEST_TIMEOUT_MS / 1000}s. Verify internet connectivity and retry."
                }
                error is UnknownHostException || error is ConnectException ||
                    lower.contains("unable to resolve host") || lower.contains("network is unreachable") -> {
                    "Network connectivity failure reaching Firebase AI Logic. Check internet access or VPN/firewall."
                }
                lower.contains("has not been used in project") || lower.contains("service_disabled") ||
                    (lower.contains("api") && lower.contains("disabled")) -> {
                    "Firebase AI Logic API is not enabled on this Firebase project yet. Accept Firebase AI Logic provisioning in AI Studio and rebuild."
                }
                lower.contains("too many attempts") -> {
                    val diagNote = appCheckDiag?.diagnosticMessage
                        ?: "App Check token exchange temporarily throttled."
                    "Firebase App Check rate limit active (Too many attempts). Wait ~60 seconds before retrying. $diagNote"
                }
                lower.contains("app check") || lower.contains("appcheck") ||
                    lower.contains("attestation") || lower.contains("403") ||
                    lower.contains("permission_denied") || lower.contains("forbidden") -> {
                    if (appCheckDiag?.tokenAcquired == true) {
                        "Firebase AI request rejected (HTTP 403) despite valid App Check token (${appCheckDiag.providerName}). $rawChain"
                    } else {
                        val diagNote = appCheckDiag?.diagnosticMessage
                            ?: "Ensure Firebase AI Logic & App Check are provisioned."
                        "Firebase App Check attestation rejected (HTTP 403). $diagNote"
                    }
                }
                lower.contains("429") || lower.contains("quota") || lower.contains("resource_exhausted") ||
                    lower.contains("rate limit") -> {
                    "Gemini API quota or rate limit exceeded (HTTP 429). Wait briefly before requesting another briefing."
                }
                lower.contains("404") || (lower.contains("not found") && lower.contains("model")) -> {
                    "Configured Gemini model ($DEFAULT_MODEL) was not found or is unavailable for this Firebase project."
                }
                lower.contains("401") || lower.contains("unauthenticated") || lower.contains("api key") -> {
                    "Firebase authentication / API configuration error (401). Verify google-services.json matches your applicationId."
                }
                lower.contains("safety") || lower.contains("blocked") || lower.contains("finishreason") -> {
                    "Gemini response was blocked by model safety/content filters. Retry with updated market telemetry."
                }
                else -> {
                    val clean = rawChain.ifBlank { error::class.java.simpleName }
                    "Gemini analysis failed: $clean"
                }
            }
        }
    }

    fun buildPrompt(
        account: AccountTelemetry,
        quote: MarketQuote,
        proposals: List<AgentProposal>,
        coordinator: CoordinatorDecision,
        riskStatus: RiskStatus,
        stopTelemetry: AdaptiveStopTelemetry,
        analytics: AnalyticsSummary,
        recentJournal: List<JournalEntry>
    ): String {
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        return buildString {
            appendLine("You are the AEGIS Quantitative Research & Risk Commentary Analyst.")
            appendLine("Strictly analyze ONLY the real telemetry below. Never fabricate prices, dates, or balances, and clearly state when any feed is DISCONNECTED or NO DATA.")
            appendLine("You are strictly advisory — you cannot execute orders or override the Risk Governor.")
            appendLine()
            appendLine("Current Timestamp: $nowStr")
            appendLine("Connection Status: ${account.connectionStatus} | Broker: ${account.brokerServer} | Account: ${account.loginId.ifBlank { "NONE" }} (${account.accountTypeLabel})")
            val liveFloating = if (account.connectionStatus == com.example.domain.model.ConnectionStatus.CONNECTED) {
                val fp = account.effectiveFloatingPnl()
                val sign = if (fp >= 0.0) "+" else "-"
                "$sign${String.format(Locale.US, "%.2f", kotlin.math.abs(fp))}"
            } else {
                "--"
            }
            appendLine("Balance: ${account.balance?.let { String.format(Locale.US, "%.2f %s", it, account.currency) } ?: "DISCONNECTED"} | Equity: ${account.equity?.let { String.format(Locale.US, "%.2f", it) } ?: "--"} | Floating P/L: $liveFloating")
            val bidStr = quote.bid?.let { PriceFormatters.formatPrice(it, quote.symbol, quote.pipSize) } ?: "NO DATA"
            val askStr = quote.ask?.let { PriceFormatters.formatPrice(it, quote.symbol, quote.pipSize) } ?: "NO DATA"
            appendLine("Instrument: ${quote.symbol} | Bid: $bidStr | Ask: $askStr | Spread: ${quote.spreadPoints?.toInt() ?: "--"} pts | Regime: ${quote.regime.label}")
            appendLine("Indicators: ATR(14)=${PriceFormatters.formatAtr(quote.atr14, quote.symbol, quote.pipSize)}, RSI(14)=${quote.rsi14?.let { String.format(Locale.US, "%.1f", it) } ?: "--"}, EMA9=${PriceFormatters.formatPrice(quote.ema9, quote.symbol, quote.pipSize)}, EMA21=${PriceFormatters.formatPrice(quote.ema21, quote.symbol, quote.pipSize)}")
            appendLine("Coordinator Decision: ${coordinator.action.label} (${(coordinator.confidence * 100).toInt()}%) — ${coordinator.consensusSummary}")
            appendLine("Risk Governor: ${riskStatus.governorStatus} | Open Risk: ${String.format(Locale.US, "%.2f%%", riskStatus.openRiskPct)} | Daily DD: ${String.format(Locale.US, "%.2f%%", riskStatus.dailyDrawdownPct)} | Veto: ${riskStatus.vetoReason ?: "None"}")
            appendLine("Adaptive Stop Engine: ${stopTelemetry.volatilityState} (${stopTelemetry.adaptiveMultiplier}x ATR) | Locked Profit: $${String.format(Locale.US, "%.2f", stopTelemetry.lockedProfitUsd)}")
            if (analytics.hasData) {
                appendLine("Account Trade Stats (${analytics.totalTrades} closed deals): Win Rate=${String.format(Locale.US, "%.1f%%", analytics.winRatePct)}, Profit Factor=${String.format(Locale.US, "%.2f", analytics.profitFactor)}, Net P/L=$${String.format(Locale.US, "%.2f", analytics.netProfit)}")
            } else {
                appendLine("Account Trade Stats: NO CLOSED DEALS IN WINDOW")
            }
            appendLine("Specialist Agents:")
            proposals.forEach { p ->
                appendLine("- ${p.agentId.code} ${p.agentId.displayName}: ${p.direction.label} (${(p.confidence * 100).toInt()}%) — ${p.rationale}")
            }
            if (recentJournal.isNotEmpty()) {
                appendLine("Latest Journal Events:")
                recentJournal.take(5).forEach { j ->
                    appendLine("- [${j.category}] ${j.title}: ${j.details}")
                }
            }
            appendLine()
            appendLine("Provide a concise, institutional 4-section briefing:")
            appendLine("1. Market & Regime Assessment")
            appendLine("2. Multi-Agent Alignment & Conflicts")
            appendLine("3. Risk & Adaptive Stop Posture")
            appendLine("4. Account Performance & Anomalies")
        }
    }

    fun streamMarketAndAccountAnalysis(
        account: AccountTelemetry,
        quote: MarketQuote,
        proposals: List<AgentProposal>,
        coordinator: CoordinatorDecision,
        riskStatus: RiskStatus,
        stopTelemetry: AdaptiveStopTelemetry,
        analytics: AnalyticsSummary,
        recentJournal: List<JournalEntry>
    ): Flow<AiInsightState> = flow {
        val totalAttempts = maxRetryAttempts.coerceAtLeast(1)
        val prompt = buildPrompt(
            account = account,
            quote = quote,
            proposals = proposals,
            coordinator = coordinator,
            riskStatus = riskStatus,
            stopTelemetry = stopTelemetry,
            analytics = analytics,
            recentJournal = recentJournal
        )

        val accumulated = StringBuilder()
        var attempt = 1
        var recoveredFromDebugAppCheck = false
        while (attempt <= totalAttempts) {
            emit(AiInsightState.Loading)
            accumulated.clear()

            val err: Throwable = try {
                withTimeout(REQUEST_TIMEOUT_MS) {
                    textClient.streamText(prompt).collect { piece ->
                        if (piece.isNotEmpty()) {
                            accumulated.append(piece)
                            emit(AiInsightState.Streaming(accumulated.toString(), attempt = attempt))
                        }
                    }
                }
                if (accumulated.isNotBlank()) {
                    emit(
                        AiInsightState.Success(
                            text = accumulated.toString(),
                            generatedAtMs = System.currentTimeMillis(),
                            attemptsMade = attempt
                        )
                    )
                } else {
                    Log.w(TAG, "Gemini returned empty text stream on attempt $attempt/$totalAttempts.")
                    emit(
                        AiInsightState.Error(
                            message = "Gemini returned an empty response. Please retry when telemetry is available.",
                            attemptsMade = attempt,
                            isRetryableError = false
                        )
                    )
                }
                return@flow
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "Gemini analysis timed out (attempt $attempt/$totalAttempts)", e)
                e
            } catch (e: CancellationException) {
                throw e
            } catch (e: VirtualMachineError) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Firebase AI analysis failed on attempt $attempt/$totalAttempts: ${buildCauseChain(e)}", e)
                e
            }

            val errLower = buildCauseChain(err).lowercase(Locale.US)
            if (!recoveredFromDebugAppCheck &&
                (shouldProbeAppCheck(err) || errLower.contains("too many attempts")) &&
                debugToRecaptchaFallback()
            ) {
                recoveredFromDebugAppCheck = true
                Log.w(TAG, "Recovered from DebugAppCheckProviderFactory by switching to RecaptchaAppCheckProviderFactory; retrying Gemini request.")
                continue
            }

            val retryable = isRetryableError(err)
            if (retryable && attempt < totalAttempts) {
                val delayMs = if (backoffScheduleMs.isNotEmpty()) {
                    backoffScheduleMs[(attempt - 1).coerceAtMost(backoffScheduleMs.lastIndex)]
                } else {
                    2_000L
                }.coerceAtLeast(1_000L)
                val totalSec = ((delayMs + 999L) / 1_000L).toInt().coerceAtLeast(1)
                val reason = briefRetryReason(err)
                val nextAttempt = attempt + 1

                var remainingMs = delayMs
                while (remainingMs > 0L) {
                    val remainingSec = ((remainingMs + 999L) / 1_000L).toInt().coerceAtLeast(1)
                    emit(
                        AiInsightState.Retrying(
                            attempt = nextAttempt,
                            maxAttempts = totalAttempts,
                            nextDelaySec = totalSec,
                            remainingSec = remainingSec,
                            reason = reason
                        )
                    )
                    val stepMs = minOf(1_000L, remainingMs)
                    delayFn(stepMs)
                    remainingMs -= stepMs
                }
                attempt++
            } else {
                val appCheckDiag = when {
                    errLower.contains("too many attempts") -> {
                        // Do not fire getAppCheckToken(false) again while rate-limited; inspect local config only.
                        context?.let { runCatching { inspectAppCheckConfig(it) }.getOrNull() }
                    }
                    shouldProbeAppCheck(err) -> appCheckProbe()
                    else -> null
                }
                val baseMsg = classifyFailure(err, appCheckDiag)
                val finalMsg = if (retryable && attempt > 1) {
                    "$baseMsg (Failed after $attempt attempts.)"
                } else {
                    baseMsg
                }
                emit(
                    AiInsightState.Error(
                        message = finalMsg,
                        attemptsMade = attempt,
                        isRetryableError = retryable
                    )
                )
                return@flow
            }
        }
    }
}
