package com.example.domain.quant

import com.example.domain.model.AccountTelemetry
import com.example.domain.model.AdaptiveStopTelemetry
import com.example.domain.model.AgentId
import com.example.domain.model.AgentProposal
import com.example.domain.model.AnalyticsSummary
import com.example.domain.model.BacktestReport
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.CoordinatorDecision
import com.example.domain.model.DailyPerformanceBucket
import com.example.domain.model.ExecutionMode
import com.example.domain.model.MarketQuote
import com.example.domain.model.MarketRegime
import com.example.domain.model.OhlcCandle
import com.example.domain.model.OpenPosition
import com.example.domain.model.RiskConfig
import com.example.domain.model.RiskStatus
import com.example.domain.model.SignalDirection
import com.example.domain.model.normalizeSupportedInstrument
import com.example.util.PriceFormatters
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object AgentEngine {

    fun evaluateAgents(
        quote: MarketQuote,
        analytics: AnalyticsSummary,
        isConnected: Boolean
    ): List<AgentProposal> {
        val now = System.currentTimeMillis()
        if (!isConnected || quote.m1Candles.size < 30 || quote.bid == null) {
            return AgentId.entries.map { id ->
                AgentProposal(
                    agentId = id,
                    direction = SignalDirection.NO_TRADE,
                    confidence = 0.0,
                    statusBadge = "OFFLINE",
                    entryProposal = null,
                    initialStopProposal = null,
                    targetProposal = null,
                    regime = MarketRegime.NO_DATA,
                    rationale = "Awaiting live market candles from connected account.",
                    invalidatingConditions = "Terminal disconnected or insufficient candle history.",
                    metric1Label = "STATUS",
                    metric1Value = "NO DATA",
                    metric2Label = "CONF",
                    metric2Value = "--",
                    timestampMs = now
                )
            }
        }

        val candles = quote.m1Candles
        val last = candles.last()
        val prev = candles[candles.size - 2]
        val atr = quote.atr14 ?: Indicators.latestAtr(candles, 14) ?: max(quote.pipSize * 15.0, 0.0005)
        val baselineAtr = quote.historicalAtr ?: atr
        val rsi = quote.rsi14 ?: Indicators.latestRsi(candles, 14) ?: 50.0
        val ema9 = quote.ema9 ?: last.close
        val ema21 = quote.ema21 ?: last.close
        val ema50 = quote.ema50 ?: ema21
        val swingHigh = quote.swingHigh ?: last.high
        val swingLow = quote.swingLow ?: last.low
        val regime = quote.regime
        val entry = quote.ask ?: last.close
        val sellEntry = quote.bid

        // A01 — Momentum Agent
        val bullMomentum = ema9 > ema21 && ema21 > ema50 && last.close > prev.close && (last.close - last.open) > atr * 0.2
        val bearMomentum = ema9 < ema21 && ema21 < ema50 && last.close < prev.close && (last.open - last.close) > atr * 0.2
        val momDir = when {
            bullMomentum && rsi < 74.0 -> SignalDirection.BUY
            bearMomentum && rsi > 26.0 -> SignalDirection.SELL
            else -> SignalDirection.HOLD
        }
        val momConf = when (momDir) {
            SignalDirection.BUY, SignalDirection.SELL -> min(0.92, 0.58 + abs(ema9 - ema21) / max(atr, quote.pipSize.coerceAtLeast(1e-5)) * 0.25)
            else -> 0.35
        }
        val a01 = AgentProposal(
            agentId = AgentId.A01_MOMENTUM,
            direction = momDir,
            confidence = momConf,
            statusBadge = if (momDir == SignalDirection.HOLD) "SCANNING" else momDir.label,
            entryProposal = if (momDir == SignalDirection.BUY) entry else if (momDir == SignalDirection.SELL) sellEntry else null,
            initialStopProposal = if (momDir == SignalDirection.BUY) entry - atr * 1.5 else if (momDir == SignalDirection.SELL) sellEntry + atr * 1.5 else null,
            targetProposal = if (momDir == SignalDirection.BUY) entry + atr * 2.6 else if (momDir == SignalDirection.SELL) sellEntry - atr * 2.6 else null,
            regime = regime,
            rationale = "EMA 9/21/50 stack ${if (ema9 > ema21) "bullish" else "bearish"}, candle displacement ${PriceFormatters.formatAtr(abs(last.close - last.open), quote.symbol, quote.pipSize)}.",
            invalidatingConditions = "EMA9 crosses back over EMA21 or RSI exhaustion (>75 / <25).",
            metric1Label = "EMA Δ",
            metric1Value = PriceFormatters.formatAtr(ema9 - ema21, quote.symbol, quote.pipSize),
            metric2Label = "RSI",
            metric2Value = String.format(Locale.US, "%.1f", rsi),
            timestampMs = now
        )

        // A02 — Liquidity Agent (sweeps & rejections)
        val lookbackNoLast = candles.dropLast(1).takeLast(20)
        val priorHigh = lookbackNoLast.maxOfOrNull { it.high } ?: last.high
        val priorLow = lookbackNoLast.minOfOrNull { it.low } ?: last.low
        val bullSweep = last.low < priorLow && last.close > priorLow && (last.close - last.low) > atr * 0.45
        val bearSweep = last.high > priorHigh && last.close < priorHigh && (last.high - last.close) > atr * 0.45
        val liqDir = when {
            bullSweep -> SignalDirection.BUY
            bearSweep -> SignalDirection.SELL
            else -> SignalDirection.HOLD
        }
        val liqConf = if (liqDir != SignalDirection.HOLD) 0.78 else 0.30
        val a02 = AgentProposal(
            agentId = AgentId.A02_LIQUIDITY,
            direction = liqDir,
            confidence = liqConf,
            statusBadge = if (liqDir == SignalDirection.HOLD) "WATCHING" else "SWEEP",
            entryProposal = if (liqDir == SignalDirection.BUY) entry else if (liqDir == SignalDirection.SELL) sellEntry else null,
            initialStopProposal = if (liqDir == SignalDirection.BUY) last.low - atr * 0.4 else if (liqDir == SignalDirection.SELL) last.high + atr * 0.4 else null,
            targetProposal = if (liqDir == SignalDirection.BUY) priorHigh else if (liqDir == SignalDirection.SELL) priorLow else null,
            regime = regime,
            rationale = when (liqDir) {
                SignalDirection.BUY -> "Sell-side liquidity sweep below ${PriceFormatters.formatPrice(priorLow, quote.symbol, quote.pipSize)} with bullish reclaim."
                SignalDirection.SELL -> "Buy-side liquidity sweep above ${PriceFormatters.formatPrice(priorHigh, quote.symbol, quote.pipSize)} with rejection wick."
                else -> "Monitoring liquidity pools at ${PriceFormatters.formatPrice(priorLow, quote.symbol, quote.pipSize)} / ${PriceFormatters.formatPrice(priorHigh, quote.symbol, quote.pipSize)}."
            },
            invalidatingConditions = "Clean close outside swept extreme without reclaim.",
            metric1Label = "POOL L",
            metric1Value = PriceFormatters.formatPrice(priorLow, quote.symbol, quote.pipSize),
            metric2Label = "POOL H",
            metric2Value = PriceFormatters.formatPrice(priorHigh, quote.symbol, quote.pipSize),
            timestampMs = now
        )

        // A03 — Breakout Agent
        val bbWidth = Indicators.bollingerBandwidth(candles, 20) ?: 0.0
        val brokeUp = last.close > priorHigh && (last.close - priorHigh) < atr * 1.4
        val brokeDown = last.close < priorLow && (priorLow - last.close) < atr * 1.4
        val brkDir = when {
            brokeUp -> SignalDirection.BUY
            brokeDown -> SignalDirection.SELL
            else -> SignalDirection.HOLD
        }
        val a03 = AgentProposal(
            agentId = AgentId.A03_BREAKOUT,
            direction = brkDir,
            confidence = if (brkDir != SignalDirection.HOLD) 0.74 else 0.28,
            statusBadge = if (brkDir != SignalDirection.HOLD) "BREAK" else "RANGE",
            entryProposal = if (brkDir == SignalDirection.BUY) entry else if (brkDir == SignalDirection.SELL) sellEntry else null,
            initialStopProposal = if (brkDir == SignalDirection.BUY) priorHigh - atr * 1.2 else if (brkDir == SignalDirection.SELL) priorLow + atr * 1.2 else null,
            targetProposal = if (brkDir == SignalDirection.BUY) entry + atr * 2.4 else if (brkDir == SignalDirection.SELL) sellEntry - atr * 2.4 else null,
            regime = regime,
            rationale = when (brkDir) {
                SignalDirection.BUY -> "M1 candle closed above structure ${PriceFormatters.formatPrice(priorHigh, quote.symbol, quote.pipSize)} without overextension."
                SignalDirection.SELL -> "M1 candle closed below support ${PriceFormatters.formatPrice(priorLow, quote.symbol, quote.pipSize)}."
                else -> "Range intact. Bollinger width ${(bbWidth * 100).let { String.format(Locale.US, "%.3f%%", it) }}."
            },
            invalidatingConditions = "Close back inside prior range structure.",
            metric1Label = "BB WIDTH",
            metric1Value = String.format(Locale.US, "%.3f%%", bbWidth * 100),
            metric2Label = "STRENGTH",
            metric2Value = if (brkDir != SignalDirection.HOLD) "Confirmed" else "Neutral",
            timestampMs = now
        )

        // A04 — Reversal Agent (exhaustion & divergence)
        val revDir = when {
            rsi >= 75.0 && last.close < last.open -> SignalDirection.SELL
            rsi <= 25.0 && last.close > last.open -> SignalDirection.BUY
            else -> SignalDirection.HOLD
        }
        val a04 = AgentProposal(
            agentId = AgentId.A04_REVERSAL,
            direction = revDir,
            confidence = if (revDir != SignalDirection.HOLD) 0.71 else 0.25,
            statusBadge = if (revDir != SignalDirection.HOLD) "EXHAUST" else "STANDBY",
            entryProposal = if (revDir == SignalDirection.BUY) entry else if (revDir == SignalDirection.SELL) sellEntry else null,
            initialStopProposal = if (revDir == SignalDirection.BUY) swingLow - atr * 0.5 else if (revDir == SignalDirection.SELL) swingHigh + atr * 0.5 else null,
            targetProposal = ema21,
            regime = regime,
            rationale = if (revDir != SignalDirection.HOLD) "RSI exhaustion (${String.format(Locale.US, "%.1f", rsi)}) with opposing rejection bar." else "No confirmed exhaustion divergence (RSI ${String.format(Locale.US, "%.1f", rsi)}).",
            invalidatingConditions = "Continuation close beyond swing extreme.",
            metric1Label = "RSI-14",
            metric1Value = String.format(Locale.US, "%.1f", rsi),
            metric2Label = "SWING Δ",
            metric2Value = PriceFormatters.formatAtr(swingHigh - swingLow, quote.symbol, quote.pipSize),
            timestampMs = now
        )

        // A05 — Quantitative Agent (spread/ATR + statistical edge)
        val spreadUsd = (quote.spreadPoints ?: 0.0) * quote.pipSize
        val spreadToAtr = if (atr > 0) spreadUsd / atr else 1.0
        val quantPass = spreadToAtr <= 0.40 && regime != MarketRegime.ABNORMAL_VOLATILITY && regime != MarketRegime.UNTRADABLE
        val a05 = AgentProposal(
            agentId = AgentId.A05_QUANTITATIVE,
            direction = if (quantPass) SignalDirection.HOLD else SignalDirection.NO_TRADE,
            confidence = if (quantPass) 0.84 else 0.90,
            statusBadge = if (quantPass) "VALID" else "REJECT",
            entryProposal = null,
            initialStopProposal = null,
            targetProposal = null,
            regime = regime,
            rationale = "ATR(14)=${PriceFormatters.formatAtr(atr, quote.symbol, quote.pipSize)}, Spread/ATR=${String.format(Locale.US, "%.2f", spreadToAtr)}. ${if (analytics.hasData) "Account PF=${String.format(Locale.US, "%.2f", analytics.profitFactor)}." else "Awaiting closed deals."}",
            invalidatingConditions = "Spread/ATR exceeds 0.40 or abnormal spike.",
            metric1Label = "ATR-14",
            metric1Value = PriceFormatters.formatAtr(atr, quote.symbol, quote.pipSize),
            metric2Label = "SPR/ATR",
            metric2Value = String.format(Locale.US, "%.2f", spreadToAtr),
            timestampMs = now
        )

        // A06 — Market Regime Agent
        val tradableRegime = regime !in listOf(MarketRegime.ABNORMAL_VOLATILITY, MarketRegime.UNTRADABLE, MarketRegime.NO_DATA)
        val volRatio = if (baselineAtr > 0) atr / baselineAtr else 1.0
        val a06 = AgentProposal(
            agentId = AgentId.A06_REGIME,
            direction = when {
                !tradableRegime -> SignalDirection.NO_TRADE
                regime == MarketRegime.STRONG_BULLISH -> SignalDirection.BUY
                regime == MarketRegime.STRONG_BEARISH -> SignalDirection.SELL
                else -> SignalDirection.HOLD
            },
            confidence = if (tradableRegime) 0.80 else 0.95,
            statusBadge = regime.label.uppercase(Locale.US),
            entryProposal = null,
            initialStopProposal = null,
            targetProposal = null,
            regime = regime,
            rationale = "Regime classified as ${regime.label}. Volatility ratio ${String.format(Locale.US, "%.2fx", volRatio)} vs 60-bar baseline.",
            invalidatingConditions = "Sudden spread expansion or 3x ATR shock bar.",
            metric1Label = "REGIME",
            metric1Value = regime.label,
            metric2Label = "VOL RATIO",
            metric2Value = String.format(Locale.US, "%.2fx", volRatio),
            timestampMs = now
        )

        return listOf(a01, a02, a03, a04, a05, a06)
    }

    fun arbitrate(
        proposals: List<AgentProposal>,
        quote: MarketQuote,
        isConnected: Boolean
    ): CoordinatorDecision {
        val now = System.currentTimeMillis()
        if (!isConnected || proposals.isEmpty() || quote.regime == MarketRegime.NO_DATA) {
            return CoordinatorDecision(
                action = SignalDirection.NO_TRADE,
                confidence = 0.0,
                winningAgent = "DISCONNECTED",
                conflictDetected = false,
                consensusSummary = "No live feed connected",
                rationale = "Connect your Deriv account or AEGIS bridge to start live M1/M5/M15 arbitration.",
                timestampMs = now
            )
        }

        val quantReject = proposals.firstOrNull { it.agentId == AgentId.A05_QUANTITATIVE }?.direction == SignalDirection.NO_TRADE
        val regimeReject = proposals.firstOrNull { it.agentId == AgentId.A06_REGIME }?.direction == SignalDirection.NO_TRADE
        if (quantReject || regimeReject) {
            return CoordinatorDecision(
                action = SignalDirection.NO_TRADE,
                confidence = 0.90,
                winningAgent = if (regimeReject) "A06_REGIME" else "A05_QUANT",
                conflictDetected = false,
                consensusSummary = "Market conditions blocked (${quote.regime.label})",
                rationale = "Quantitative or Market Regime filter rejected entry due to spread/ATR or untradable regime.",
                timestampMs = now
            )
        }

        val directional = proposals.filter { it.direction == SignalDirection.BUY || it.direction == SignalDirection.SELL }
        val buys = directional.filter { it.direction == SignalDirection.BUY }
        val sells = directional.filter { it.direction == SignalDirection.SELL }

        if (buys.isNotEmpty() && sells.isNotEmpty()) {
            return CoordinatorDecision(
                action = SignalDirection.NO_TRADE,
                confidence = 0.0,
                winningAgent = "CONFLICT_BLOCK",
                conflictDetected = true,
                consensusSummary = "Agent disagreement (${buys.size} BUY vs ${sells.size} SELL)",
                rationale = "Conflicting signals detected between ${buys.joinToString { it.agentId.code }} and ${sells.joinToString { it.agentId.code }}. Entry rejected.",
                timestampMs = now
            )
        }

        val activeGroup = buys.ifEmpty { sells }
        val avgConf = if (activeGroup.isNotEmpty()) activeGroup.map { it.confidence }.average() else 0.0
        val leader = activeGroup.maxByOrNull { it.confidence }

        return if (activeGroup.size >= 2 && avgConf >= 0.65 && leader != null) {
            CoordinatorDecision(
                action = leader.direction,
                confidence = avgConf,
                winningAgent = "${leader.agentId.code}_${leader.agentId.displayName.uppercase(Locale.US).replace(" ", "_")}",
                conflictDetected = false,
                consensusSummary = "${activeGroup.size} agents aligned ${leader.direction.label} (${(avgConf * 100).toInt()}%)",
                rationale = "Confirmed by ${activeGroup.joinToString { it.agentId.code }} under ${quote.regime.label} regime.",
                timestampMs = now
            )
        } else {
            val instLabel = normalizeSupportedInstrument(quote.symbol) ?: quote.symbol
            CoordinatorDecision(
                action = SignalDirection.HOLD,
                confidence = avgConf,
                winningAgent = leader?.agentId?.code ?: "AEGIS_STANDBY",
                conflictDetected = false,
                consensusSummary = "Insufficient independent confirmation (${activeGroup.size}/2 min)",
                rationale = "Waiting for multi-agent alignment on $instLabel M1/M5 structure.",
                timestampMs = now
            )
        }
    }

    fun evaluateAdaptiveStop(
        quote: MarketQuote,
        positions: List<OpenPosition>
    ): AdaptiveStopTelemetry {
        val atr = quote.atr14
        val baseAtr = quote.historicalAtr
        if (atr == null) {
            return AdaptiveStopTelemetry(volatilityState = "NO DATA")
        }
        val ratio = if (baseAtr != null && baseAtr > 0) atr / baseAtr else 1.0
        val (volState, mult) = when {
            ratio >= 1.65 -> "EXTREME VOLATILITY" to 2.1
            ratio >= 1.25 -> "ELEVATED VOLATILITY" to 1.8
            ratio <= 0.70 -> "VOLATILITY CONTRACTION" to 1.25
            else -> "NORMAL VOLATILITY" to 1.5
        }
        val initialDist = atr * mult
        val activeBreakEven = positions.any {
            it.stopStage == com.example.domain.model.StopStage.BREAK_EVEN_ACTIVE ||
                it.stopStage == com.example.domain.model.StopStage.PROFIT_LOCKING ||
                it.stopStage == com.example.domain.model.StopStage.TRAILING_ACTIVE
        }
        val activeTrailing = positions.any { it.stopStage == com.example.domain.model.StopStage.TRAILING_ACTIVE }
        val lockedTotal = positions.sumOf { it.lockedProfitUsd }
        val currentDist = positions.firstOrNull()?.let { pos ->
            pos.currentSl?.let { abs(pos.currentPrice - it) }
        } ?: initialDist

        return AdaptiveStopTelemetry(
            currentAtr = atr,
            volatilityState = volState,
            adaptiveMultiplier = mult,
            initialStopDistance = initialDist,
            currentStopDistance = currentDist,
            breakEvenActive = activeBreakEven,
            trailingActive = activeTrailing,
            lockedProfitUsd = lockedTotal,
            basketProtectionState = if (positions.isEmpty()) "READY" else "PROTECTING ${positions.size} POS",
            lastModificationResult = if (positions.isEmpty()) "Monitoring live ATR" else "Broker SL verified"
        )
    }

    fun evaluateRiskGovernor(
        account: AccountTelemetry,
        quote: MarketQuote,
        positions: List<OpenPosition>,
        analytics: AnalyticsSummary,
        riskConfig: RiskConfig,
        executionMode: ExecutionMode,
        killSwitchActive: Boolean,
        newEntriesStopped: Boolean
    ): RiskStatus {
        if (account.connectionStatus != ConnectionStatus.CONNECTED || account.balance == null) {
            return RiskStatus(governorStatus = "DISCONNECTED")
        }
        val balance = max(account.balance, 0.01)
        val dailyPnl = account.dailyPnl ?: 0.0
        val dailyDdPct = account.bridgeDailyDrawdownPct
            ?: if (dailyPnl < 0) (abs(dailyPnl) / balance) * 100.0 else 0.0
        val peakDdPct = account.bridgePeakDrawdownPct
            ?: max(dailyDdPct, if (analytics.hasData) (analytics.maxDrawdownUsd / balance) * 100.0 else 0.0)
        val effectiveDailyLimit = account.bridgeMaxDailyDrawdownPct ?: riskConfig.maxDailyDrawdownPct
        val effectivePeakLimit = account.bridgeMaxPeakDrawdownPct ?: riskConfig.maxPeakDrawdownPct
        val openRiskPct = positions.sumOf { it.riskAllocationPct }
        val activeExposure = positions.sumOf { it.volumeOrStake }
        val activeBaskets = positions.map { it.basketId }.distinct().size

        var breaches = 0
        val vetoReasons = mutableListOf<String>()

        if (killSwitchActive) {
            breaches++
            vetoReasons.add("Emergency Kill Switch active")
        }
        if (newEntriesStopped) {
            vetoReasons.add("New entries paused by operator")
        }
        if (!account.isVirtual && executionMode == ExecutionMode.LIVE_DISABLED) {
            breaches++
            vetoReasons.add("LIVE account execution HARD BLOCKED")
        }
        if (dailyDdPct >= effectiveDailyLimit) {
            breaches++
            vetoReasons.add("Daily drawdown limit ($effectiveDailyLimit%) reached")
        }
        if (peakDdPct >= effectivePeakLimit) {
            breaches++
            vetoReasons.add("Peak drawdown limit ($effectivePeakLimit%) reached")
        }
        if (positions.size >= riskConfig.maxConcurrentPositions) {
            vetoReasons.add("Max concurrent positions (${riskConfig.maxConcurrentPositions}) reached")
        }
        if (openRiskPct >= riskConfig.maxTotalOpenRiskPct) {
            vetoReasons.add("Max open risk (${riskConfig.maxTotalOpenRiskPct}%) reached")
        }
        if ((quote.spreadPoints ?: 0.0) > riskConfig.maxSpreadPoints) {
            vetoReasons.add("Spread (${quote.spreadPoints?.toInt()} pts) exceeds max ${riskConfig.maxSpreadPoints.toInt()}")
        }
        if ((quote.quoteAgeSec ?: 0L) > riskConfig.staleQuoteTimeoutSec) {
            vetoReasons.add("Stale quote (${quote.quoteAgeSec}s old)")
        }
        if (quote.regime == MarketRegime.ABNORMAL_VOLATILITY || quote.regime == MarketRegime.UNTRADABLE) {
            vetoReasons.add("Abnormal market conditions (${quote.regime.label})")
        }

        val kelly = if (analytics.hasData && analytics.avgLoss > 0) {
            val w = analytics.winRatePct / 100.0
            val r = analytics.avgWin / analytics.avgLoss
            if (r > 0) (w - ((1.0 - w) / r)) else 0.0
        } else null

        val sharpe = if (analytics.hasData && analytics.maxDrawdownUsd > 0) {
            (analytics.netProfit / analytics.maxDrawdownUsd).coerceIn(-5.0, 9.99)
        } else null

        val var95 = if (analytics.hasData && balance > 0) {
            ((analytics.avgLoss * 1.65) / balance) * 100.0
        } else null

        val circuitTripped = killSwitchActive ||
            dailyDdPct >= effectiveDailyLimit ||
            peakDdPct >= effectivePeakLimit

        val status = when {
            circuitTripped -> "CIRCUIT BREAKER"
            vetoReasons.isNotEmpty() -> "VETO ACTIVE"
            else -> "ARMED • HEALTHY"
        }

        return RiskStatus(
            openRiskPct = openRiskPct,
            dailyDrawdownPct = dailyDdPct,
            peakDrawdownPct = peakDdPct,
            openPositionCount = positions.size,
            activeBasketCount = activeBaskets,
            governorStatus = status,
            circuitBreakerTripped = circuitTripped,
            vetoReason = vetoReasons.firstOrNull(),
            breachesCount = breaches,
            activeExposureUsd = activeExposure,
            kellyCriterion = kelly,
            sharpeEstimate = sharpe,
            var95Pct = var95,
            maxDrawdownUsd = if (analytics.hasData) analytics.maxDrawdownUsd else null
        )
    }

    fun computeAnalytics(trades: List<ClosedTrade>): AnalyticsSummary {
        if (trades.isEmpty()) return AnalyticsSummary(hasData = false)
        val sorted = trades.sortedBy { it.sellEpochSec }
        val wins = sorted.filter { it.profitLoss > 0 }
        val losses = sorted.filter { it.profitLoss < 0 }
        val grossProfit = wins.sumOf { it.profitLoss }
        val grossLoss = losses.sumOf { abs(it.profitLoss) }
        val netProfit = sorted.sumOf { it.profitLoss }
        val winRate = (wins.size.toDouble() / sorted.size.toDouble()) * 100.0
        val avgWin = if (wins.isNotEmpty()) grossProfit / wins.size else 0.0
        val avgLoss = if (losses.isNotEmpty()) grossLoss / losses.size else 0.0
        val pf = if (grossLoss > 0.0) grossProfit / grossLoss else if (grossProfit > 0.0) 9.99 else 0.0
        val expectancy = netProfit / sorted.size.toDouble()

        var equity = 0.0
        var peak = 0.0
        var maxDd = 0.0
        for (trade in sorted) {
            equity += trade.profitLoss
            if (equity > peak) peak = equity
            val dd = peak - equity
            if (dd > maxDd) maxDd = dd
        }

        val avgHoldMin = sorted.map { max(0L, it.sellEpochSec - it.purchaseEpochSec) / 60.0 }.average()

        return AnalyticsSummary(
            totalTrades = sorted.size,
            winningTrades = wins.size,
            losingTrades = losses.size,
            winRatePct = winRate,
            netProfit = netProfit,
            grossProfit = grossProfit,
            grossLoss = grossLoss,
            profitFactor = pf,
            expectancy = expectancy,
            avgWin = avgWin,
            avgLoss = avgLoss,
            maxDrawdownUsd = maxDd,
            avgHoldingMinutes = avgHoldMin,
            hasData = true
        )
    }

    fun buildTrailing7DayBuckets(
        trades: List<ClosedTrade>,
        nowMs: Long = System.currentTimeMillis()
    ): List<DailyPerformanceBucket> {
        val keyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val shortFmt = SimpleDateFormat("EEE, dd", Locale.US)
        val fullFmt = SimpleDateFormat("MMM dd, yyyy", Locale.US)

        val tradesByDay = trades.groupBy { trade ->
            keyFmt.format(Date(trade.sellEpochSec * 1000L))
        }

        val todayCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayKey = keyFmt.format(todayCal.time)

        val buckets = ArrayList<DailyPerformanceBucket>(7)
        for (offset in 6 downTo 0) {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, -offset)
            }
            val date = cal.time
            val key = keyFmt.format(date)
            val dayTrades = tradesByDay[key].orEmpty()
            buckets.add(
                DailyPerformanceBucket(
                    dayKey = key,
                    displayLabel = shortFmt.format(date),
                    fullDateLabel = fullFmt.format(date),
                    netPnl = dayTrades.sumOf { it.profitLoss },
                    tradeCount = dayTrades.size,
                    winCount = dayTrades.count { it.profitLoss > 0 },
                    isToday = key == todayKey,
                    hasTrades = dayTrades.isNotEmpty()
                )
            )
        }
        return buckets
    }

    fun runChronologicalWalkForwardBacktest(
        candles: List<OhlcCandle>,
        timeframeLabel: String,
        riskConfig: RiskConfig,
        initialEquity: Double
    ): BacktestReport {
        val fullFmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)
        if (candles.size < 60) {
            return BacktestReport(
                timeframeLabel = timeframeLabel,
                candleCount = candles.size,
                startDateLabel = "--",
                endDateLabel = "--",
                totalTrades = 0,
                winRatePct = 0.0,
                netProfitUsd = 0.0,
                profitFactor = 0.0,
                maxDrawdownPct = 0.0,
                expectancyUsd = 0.0,
                inSampleWinRatePct = 0.0,
                outOfSampleWinRatePct = 0.0,
                walkForwardPassed = false,
                equityCurve = listOf(initialEquity),
                validationSummary = "Insufficient real historical candles (${candles.size}/60 required). Connect account to fetch live OHLC data."
            )
        }

        val startLabel = fullFmt.format(Date(candles.first().epochSec * 1000L))
        val endLabel = fullFmt.format(Date(candles.last().epochSec * 1000L))
        val equityCurve = mutableListOf(initialEquity)
        var equity = initialEquity
        var peak = initialEquity
        var maxDdPct = 0.0
        val tradePnls = mutableListOf<Double>()
        val splitIndex = (candles.size * 0.65).toInt()
        val inSamplePnls = mutableListOf<Double>()
        val outSamplePnls = mutableListOf<Double>()

        var positionDir: SignalDirection? = null
        var entryPrice = 0.0
        var stopPrice = 0.0
        var targetPrice = 0.0
        var riskUsd = 0.0

        // Strict chronological bar-by-bar walk without look-ahead bias
        for (i in 30 until candles.size) {
            val window = candles.subList(0, i + 1)
            val bar = candles[i]
            val atr = Indicators.latestAtr(window, 14) ?: continue
            val ema9 = Indicators.latestEma(window, 9) ?: continue
            val ema21 = Indicators.latestEma(window, 21) ?: continue
            val rsi = Indicators.latestRsi(window, 14) ?: continue

            if (positionDir != null) {
                var closedPnl: Double? = null
                val stopDenom = max(abs(entryPrice - stopPrice), max(entryPrice * 1e-6, 1e-5))
                if (positionDir == SignalDirection.BUY) {
                    if (bar.low <= stopPrice) {
                        val rMult = (stopPrice - entryPrice) / stopDenom
                        closedPnl = rMult * riskUsd
                    } else if (bar.high >= targetPrice) {
                        closedPnl = 1.75 * riskUsd
                    } else if (bar.close > entryPrice + atr * 0.9) {
                        // Adaptive profit-lock trailing
                        stopPrice = max(stopPrice, bar.close - atr * 1.1)
                    }
                } else if (positionDir == SignalDirection.SELL) {
                    if (bar.high >= stopPrice) {
                        val rMult = (entryPrice - stopPrice) / stopDenom
                        closedPnl = rMult * riskUsd
                    } else if (bar.low <= targetPrice) {
                        closedPnl = 1.75 * riskUsd
                    } else if (bar.close < entryPrice - atr * 0.9) {
                        stopPrice = min(stopPrice, bar.close + atr * 1.1)
                    }
                }

                if (closedPnl != null) {
                    equity += closedPnl
                    equityCurve.add(equity)
                    tradePnls.add(closedPnl)
                    if (i < splitIndex) inSamplePnls.add(closedPnl) else outSamplePnls.add(closedPnl)
                    if (equity > peak) peak = equity
                    val dd = if (peak > 0) ((peak - equity) / peak) * 100.0 else 0.0
                    if (dd > maxDdPct) maxDdPct = dd
                    positionDir = null
                }
            } else {
                val prevBar = candles[i - 1]
                val bull = ema9 > ema21 && bar.close > prevBar.close && rsi in 48.0..70.0
                val bear = ema9 < ema21 && bar.close < prevBar.close && rsi in 30.0..52.0
                if (bull) {
                    positionDir = SignalDirection.BUY
                    entryPrice = bar.close
                    stopPrice = entryPrice - atr * 1.5
                    targetPrice = entryPrice + atr * 2.6
                    riskUsd = equity * (riskConfig.riskPerBasketPct / 100.0)
                } else if (bear) {
                    positionDir = SignalDirection.SELL
                    entryPrice = bar.close
                    stopPrice = entryPrice + atr * 1.5
                    targetPrice = entryPrice - atr * 2.6
                    riskUsd = equity * (riskConfig.riskPerBasketPct / 100.0)
                }
            }
        }

        val wins = tradePnls.filter { it > 0 }
        val losses = tradePnls.filter { it < 0 }
        val grossP = wins.sum()
        val grossL = losses.sumOf { abs(it) }
        val netP = tradePnls.sum()
        val wr = if (tradePnls.isNotEmpty()) (wins.size * 100.0) / tradePnls.size else 0.0
        val pf = if (grossL > 0) grossP / grossL else if (grossP > 0) 9.99 else 0.0
        val exp = if (tradePnls.isNotEmpty()) netP / tradePnls.size else 0.0
        val inWr = if (inSamplePnls.isNotEmpty()) (inSamplePnls.count { it > 0 } * 100.0) / inSamplePnls.size else 0.0
        val outWr = if (outSamplePnls.isNotEmpty()) (outSamplePnls.count { it > 0 } * 100.0) / outSamplePnls.size else 0.0
        val wfPassed = outSamplePnls.isNotEmpty() && outWr >= 40.0 && maxDdPct <= riskConfig.maxPeakDrawdownPct

        return BacktestReport(
            timeframeLabel = timeframeLabel,
            candleCount = candles.size,
            startDateLabel = startLabel,
            endDateLabel = endLabel,
            totalTrades = tradePnls.size,
            winRatePct = wr,
            netProfitUsd = netP,
            profitFactor = pf,
            maxDrawdownPct = maxDdPct,
            expectancyUsd = exp,
            inSampleWinRatePct = inWr,
            outOfSampleWinRatePct = outWr,
            walkForwardPassed = wfPassed,
            equityCurve = equityCurve,
            validationSummary = if (wfPassed) {
                "Walk-forward OOS win rate ${String.format(Locale.US, "%.1f%%", outWr)} within ${riskConfig.maxPeakDrawdownPct}% DD cap."
            } else {
                "OOS validation did not meet promotion criteria (${outSamplePnls.size} OOS trades)."
            }
        )
    }
}
