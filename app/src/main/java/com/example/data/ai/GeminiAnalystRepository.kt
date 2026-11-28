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
import com.example.security.probeAppCheckToken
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
        context?.let { runCatching { probeAppCheckToken(it, timeoutMs = 4_000L) }.getOrNull() }
    }
) {

    companion object {
        private const val TAG = "GeminiAnalystRepo"
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        const val REQUEST_TIMEOUT_MS = 60_000L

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
                lower.contains("app check") || lower.contains("appcheck") ||
                    lower.contains("attestation") || lower.contains("403") ||
                    lower.contains("permission_denied") || lower.contains("forbidden") -> {
                    val diagNote = appCheckDiag?.diagnosticMessage
                        ?: "Ensure Firebase AI Logic & App Check are provisioned and, for debug APKs, launch with a registered debug secret or register the local debug token in Firebase App Check."
                    "Firebase App Check attestation rejected (HTTP 403). $diagNote"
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
            appendLine("Balance: ${account.balance?.let { String.format(Locale.US, "%.2f %s", it, account.currency) } ?: "DISCONNECTED"} | Equity: ${account.equity?.let { String.format(Locale.US, "%.2f", it) } ?: "--"} | Daily P/L: ${account.dailyPnl?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}")
            appendLine("Instrument: ${quote.symbol} | Bid: ${quote.bid ?: "NO DATA"} | Ask: ${quote.ask ?: "NO DATA"} | Spread: ${quote.spreadPoints?.toInt() ?: "--"} pts | Regime: ${quote.regime.label}")
            appendLine("Indicators: ATR(14)=${quote.atr14?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}, RSI(14)=${quote.rsi14?.let { String.format(Locale.US, "%.1f", it) } ?: "--"}, EMA9=${quote.ema9?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}, EMA21=${quote.ema21?.let { String.format(Locale.US, "%.2f", it) } ?: "--"}")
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
        emit(AiInsightState.Loading)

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
        try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                textClient.streamText(prompt).collect { piece ->
                    if (piece.isNotEmpty()) {
                        accumulated.append(piece)
                        emit(AiInsightState.Streaming(accumulated.toString()))
                    }
                }
            }
            if (accumulated.isNotBlank()) {
                emit(AiInsightState.Success(accumulated.toString(), System.currentTimeMillis()))
            } else {
                Log.w(TAG, "Gemini returned empty text stream.")
                emit(AiInsightState.Error("Gemini returned an empty response. Please retry when telemetry is available."))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini analysis timed out", e)
            emit(AiInsightState.Error(classifyFailure(e)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Firebase AI analysis failed: ${buildCauseChain(e)}", e)
            val appCheckDiag = if (shouldProbeAppCheck(e)) {
                appCheckProbe()
            } else {
                null
            }
            emit(AiInsightState.Error(classifyFailure(e, appCheckDiag)))
        }
    }
}
