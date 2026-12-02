package com.example

import com.example.domain.model.AccountTelemetry
import com.example.domain.model.ClosedTrade
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.ExecutionMode
import com.example.domain.model.MarketQuote
import com.example.domain.model.OhlcCandle
import com.example.domain.model.RiskConfig
import com.example.domain.model.SignalDirection
import com.example.domain.quant.AgentEngine
import com.example.domain.quant.Indicators
import com.example.util.PriceFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AegisQuantUnitTest {

    private fun buildTrendCandles(count: Int, bullish: Boolean): List<OhlcCandle> {
        val baseEpoch = 1795690000L
        val list = ArrayList<OhlcCandle>(count)
        var price = 2650.0
        for (i in 0 until count) {
            val delta = if (bullish) 0.45 else -0.45
            val open = price
            val close = price + delta
            val high = maxOf(open, close) + 0.25
            val low = minOf(open, close) - 0.25
            list.add(OhlcCandle(baseEpoch + i * 60L, open, high, low, close))
            price = close
        }
        return list
    }

    @Test
    fun `trailing 7 day buckets always end on today's real calendar date and sum real trades`() {
        val nowMs = System.currentTimeMillis()
        val todaySec = nowMs / 1000L
        val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))

        val trades = listOf(
            ClosedTrade("t1", "c1", "frxXAUUSD", "sell", 10.0, 25.5, 15.5, todaySec - 600, todaySec - 120, ""),
            ClosedTrade("t2", "c2", "frxXAUUSD", "sell", 10.0, 5.0, -5.0, todaySec - 300, todaySec - 60, "")
        )

        val buckets = AgentEngine.buildTrailing7DayBuckets(trades, nowMs)
        assertEquals(7, buckets.size)
        val todayBucket = buckets.last()
        assertTrue(todayBucket.isToday)
        assertEquals(todayKey, todayBucket.dayKey)
        assertEquals(2, todayBucket.tradeCount)
        assertEquals(10.5, todayBucket.netPnl, 0.001)
    }

    @Test
    fun `disconnected state produces OFFLINE agents and NO_TRADE coordinator`() {
        val quote = MarketQuote()
        val analytics = AgentEngine.computeAnalytics(emptyList())
        val proposals = AgentEngine.evaluateAgents(quote, analytics, isConnected = false)
        assertEquals(6, proposals.size)
        assertTrue(proposals.all { it.statusBadge == "OFFLINE" })
        val decision = AgentEngine.arbitrate(proposals, quote, isConnected = false)
        assertEquals(SignalDirection.NO_TRADE, decision.action)
    }

    @Test
    fun `risk governor blocks non-virtual live accounts and daily drawdown breaches`() {
        val liveAccount = AccountTelemetry(
            connectionStatus = ConnectionStatus.CONNECTED,
            loginId = "CR12345",
            isVirtual = false,
            balance = 1000.0,
            equity = 1000.0,
            dailyPnl = -25.0 // -2.5% exceeds 2.0% daily DD limit
        )
        val quote = MarketQuote(bid = 2660.0, ask = 2660.3, spreadPoints = 30.0, quoteAgeSec = 1L)
        val analytics = AgentEngine.computeAnalytics(emptyList())
        val risk = AgentEngine.evaluateRiskGovernor(
            account = liveAccount,
            quote = quote,
            positions = emptyList(),
            analytics = analytics,
            riskConfig = RiskConfig(),
            executionMode = ExecutionMode.LIVE_DISABLED,
            killSwitchActive = false,
            newEntriesStopped = false
        )
        assertTrue(risk.circuitBreakerTripped)
        assertTrue(risk.breachesCount >= 1)
        assertNotNull(risk.vetoReason)
    }

    @Test
    fun `indicators and walk forward backtest execute chronologically without error`() {
        val candles = buildTrendCandles(100, bullish = true)
        val atr = Indicators.latestAtr(candles, 14)
        val rsi = Indicators.latestRsi(candles, 14)
        assertNotNull(atr)
        assertNotNull(rsi)
        assertTrue(atr!! > 0.0)

        val report = AgentEngine.runChronologicalWalkForwardBacktest(
            candles = candles,
            timeframeLabel = "M1",
            riskConfig = RiskConfig(),
            initialEquity = 10_000.0
        )
        assertEquals(100, report.candleCount)
        assertTrue(report.equityCurve.isNotEmpty())
        assertFalse(report.startDateLabel == "--")
    }

    @Test
    fun `price formatters and account floating pnl fallback handle FX, gold, and equity delta properly`() {
        assertEquals(5, PriceFormatters.priceDecimalsFor("EURUSD"))
        assertEquals(5, PriceFormatters.priceDecimalsFor("frxGBPUSD"))
        assertEquals(3, PriceFormatters.priceDecimalsFor("USDJPY"))
        assertEquals(2, PriceFormatters.priceDecimalsFor("XAUUSD"))
        assertEquals(2, PriceFormatters.priceDecimalsFor("BTCUSD"))

        assertEquals("1.08542", PriceFormatters.formatPrice(1.08542, "EURUSD"))
        assertEquals("2651.20", PriceFormatters.formatPrice(2651.2, "XAUUSD"))
        assertEquals("1.08542", PriceFormatters.formatGroupedPrice(1.08542, "EURUSD"))

        val derivedAccount = AccountTelemetry(
            balance = 10_000.0,
            equity = 10_142.50,
            floatingPnl = 0.0
        )
        assertEquals(142.50, derivedAccount.effectiveFloatingPnl(), 0.001)
        assertEquals(1.425, derivedAccount.effectiveFloatingPnlPct(), 0.001)

        val explicitAccount = AccountTelemetry(
            balance = 10_000.0,
            equity = 10_142.50,
            floatingPnl = -25.75
        )
        assertEquals(-25.75, explicitAccount.effectiveFloatingPnl(), 0.001)
    }

    @Test
    fun `eurusd agents, arbitration, and walk forward backtest preserve positive FX precision`() {
        val baseEpoch = 1795690000L
        val fxCandles = ArrayList<OhlcCandle>(100)
        var price = 1.08200
        for (i in 0 until 100) {
            val delta = 0.00018
            val open = price
            val close = price + delta
            val high = maxOf(open, close) + 0.00008
            val low = minOf(open, close) - 0.00008
            fxCandles.add(OhlcCandle(baseEpoch + i * 60L, open, high, low, close))
            price = close
        }

        val fxQuote = MarketQuote(
            symbol = "EURUSD",
            displayName = "EUR/USD",
            pipSize = 0.0001,
            bid = price,
            ask = price + 0.00012,
            spreadPoints = 12.0,
            atr14 = Indicators.latestAtr(fxCandles, 14),
            rsi14 = Indicators.latestRsi(fxCandles, 14),
            ema9 = Indicators.latestEma(fxCandles, 9),
            ema21 = Indicators.latestEma(fxCandles, 21),
            ema50 = Indicators.latestEma(fxCandles, 50),
            quoteAgeSec = 1L,
            m1Candles = fxCandles
        )

        val analytics = AgentEngine.computeAnalytics(emptyList())
        val proposals = AgentEngine.evaluateAgents(fxQuote, analytics, isConnected = true)
        assertEquals(6, proposals.size)

        val standbyProposal = proposals.first { it.agentId.code == "A01" }.copy(direction = SignalDirection.HOLD)
        val standbyDecision = AgentEngine.arbitrate(
            listOf(standbyProposal),
            fxQuote.copy(regime = com.example.domain.model.MarketRegime.RANGE),
            isConnected = true
        )
        assertTrue(standbyDecision.rationale.contains("EURUSD"))
        val mom = proposals.first { it.agentId.code == "A01" }
        assertTrue(mom.rationale.contains("0.00018"))
        assertTrue(mom.metric1Value.substringAfter(".").length == 5)
        if (mom.initialStopProposal != null) assertTrue(mom.initialStopProposal > 0.0)
        if (mom.targetProposal != null) assertTrue(mom.targetProposal > 0.0)
        val liq = proposals.first { it.agentId.code == "A02" }
        assertTrue(liq.metric1Value.startsWith("1.") && liq.metric1Value.substringAfter(".").length == 5)

        val report = AgentEngine.runChronologicalWalkForwardBacktest(
            candles = fxCandles,
            timeframeLabel = "M1",
            riskConfig = RiskConfig(),
            initialEquity = 10_000.0
        )
        assertEquals(100, report.candleCount)
        assertTrue(report.equityCurve.isNotEmpty())
        assertTrue(report.equityCurve.all { it.isFinite() && it > 0.0 })
    }
}
