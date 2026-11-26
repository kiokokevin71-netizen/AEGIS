package com.example.data.ai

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
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GeminiAnalystRepository {

    companion object {
        private const val TAG = "GeminiAnalystRepo"
    }

    private val model by lazy {
        Firebase.ai.generativeModel("gemini-3.8-flash")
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

        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        val prompt = buildString {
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

        val accumulated = StringBuilder()
        try {
            withTimeout(60_000L) {
                model.generateContentStream(prompt).collect { chunk ->
                    val piece = chunk.text.orEmpty()
                    if (piece.isNotEmpty()) {
                        accumulated.append(piece)
                        emit(AiInsightState.Streaming(accumulated.toString()))
                    }
                }
            }
            if (accumulated.isNotBlank()) {
                emit(AiInsightState.Success(accumulated.toString(), System.currentTimeMillis()))
            } else {
                emit(AiInsightState.Error("Gemini returned an empty response."))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini analysis timed out", e)
            emit(AiInsightState.Error("Analysis timed out after 60 seconds. Please retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase AI analysis failed", e)
            emit(AiInsightState.Error(e.localizedMessage ?: "Failed generating Gemini analysis."))
        }
    }
}
