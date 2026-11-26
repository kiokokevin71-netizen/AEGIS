package com.example.domain.quant

import com.example.domain.model.MarketRegime
import com.example.domain.model.OhlcCandle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object Indicators {

    fun emaSeries(values: List<Double>, period: Int): List<Double> {
        if (values.isEmpty() || period <= 0) return emptyList()
        val k = 2.0 / (period + 1.0)
        val result = ArrayList<Double>(values.size)
        var current = values.first()
        result.add(current)
        for (i in 1 until values.size) {
            current = (values[i] - current) * k + current
            result.add(current)
        }
        return result
    }

    fun latestEma(candles: List<OhlcCandle>, period: Int): Double? {
        if (candles.size < period) return null
        return emaSeries(candles.map { it.close }, period).lastOrNull()
    }

    fun atrSeries(candles: List<OhlcCandle>, period: Int = 14): List<Double> {
        if (candles.size < 2 || period <= 0) return emptyList()
        val trs = ArrayList<Double>(candles.size)
        trs.add(candles[0].high - candles[0].low)
        for (i in 1 until candles.size) {
            val curr = candles[i]
            val prevClose = candles[i - 1].close
            val tr = max(
                curr.high - curr.low,
                max(abs(curr.high - prevClose), abs(curr.low - prevClose))
            )
            trs.add(tr)
        }
        val atrs = ArrayList<Double>(trs.size)
        var runningAtr = trs.take(min(period, trs.size)).average()
        for (i in trs.indices) {
            runningAtr = if (i < period) {
                trs.take(i + 1).average()
            } else {
                ((runningAtr * (period - 1)) + trs[i]) / period
            }
            atrs.add(runningAtr)
        }
        return atrs
    }

    fun latestAtr(candles: List<OhlcCandle>, period: Int = 14): Double? {
        if (candles.size < period + 1) return null
        return atrSeries(candles, period).lastOrNull()
    }

    fun historicalAtrBaseline(candles: List<OhlcCandle>, period: Int = 14, lookback: Int = 50): Double? {
        val series = atrSeries(candles, period)
        if (series.size < period + 5) return null
        val slice = series.takeLast(min(lookback, series.size))
        return slice.average()
    }

    fun latestRsi(candles: List<OhlcCandle>, period: Int = 14): Double? {
        if (candles.size <= period) return null
        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val change = candles[i].close - candles[i - 1].close
            if (change > 0) gainSum += change else lossSum += abs(change)
        }
        var avgGain = gainSum / period
        var avgLoss = lossSum / period

        for (i in (period + 1) until candles.size) {
            val change = candles[i].close - candles[i - 1].close
            val gain = if (change > 0) change else 0.0
            val loss = if (change < 0) abs(change) else 0.0
            avgGain = ((avgGain * (period - 1)) + gain) / period
            avgLoss = ((avgLoss * (period - 1)) + loss) / period
        }
        if (avgLoss == 0.0) return 100.0
        val rs = avgGain / avgLoss
        return 100.0 - (100.0 / (1.0 + rs))
    }

    fun swingHigh(candles: List<OhlcCandle>, lookback: Int = 20): Double? {
        if (candles.isEmpty()) return null
        return candles.takeLast(min(lookback, candles.size)).maxOf { it.high }
    }

    fun swingLow(candles: List<OhlcCandle>, lookback: Int = 20): Double? {
        if (candles.isEmpty()) return null
        return candles.takeLast(min(lookback, candles.size)).minOf { it.low }
    }

    fun bollingerBandwidth(candles: List<OhlcCandle>, period: Int = 20): Double? {
        if (candles.size < period) return null
        val closes = candles.takeLast(period).map { it.close }
        val mean = closes.average()
        if (mean == 0.0) return null
        val variance = closes.sumOf { (it - mean) * (it - mean) } / period
        val stdDev = sqrt(variance)
        return (4.0 * stdDev) / mean
    }

    fun detectMarketRegime(
        m1Candles: List<OhlcCandle>,
        m5Candles: List<OhlcCandle>,
        spreadPoints: Double?,
        exchangeOpen: Boolean
    ): MarketRegime {
        if (m1Candles.size < 30) return MarketRegime.NO_DATA
        if (!exchangeOpen) return MarketRegime.UNTRADABLE

        val currentAtr = latestAtr(m1Candles, 14) ?: return MarketRegime.NO_DATA
        val baselineAtr = historicalAtrBaseline(m1Candles, 14, 60) ?: currentAtr
        val lastCandle = m1Candles.last()
        val lastRange = lastCandle.high - lastCandle.low
        val volRatio = if (baselineAtr > 0) currentAtr / baselineAtr else 1.0

        if ((spreadPoints != null && spreadPoints > 120.0) || (currentAtr > 0 && lastRange > currentAtr * 3.2)) {
            return MarketRegime.ABNORMAL_VOLATILITY
        }

        val ema9 = latestEma(m1Candles, 9) ?: return MarketRegime.NO_DATA
        val ema21 = latestEma(m1Candles, 21) ?: return MarketRegime.NO_DATA
        val ema50 = latestEma(m1Candles, 50) ?: ema21

        val m5Ema9 = latestEma(m5Candles, 9)
        val m5Ema21 = latestEma(m5Candles, 21)
        val htfBullish = m5Ema9 != null && m5Ema21 != null && m5Ema9 > m5Ema21
        val htfBearish = m5Ema9 != null && m5Ema21 != null && m5Ema9 < m5Ema21

        return when {
            volRatio >= 1.45 -> MarketRegime.VOL_EXPANSION
            volRatio <= 0.65 -> MarketRegime.VOL_CONTRACTION
            ema9 > ema21 && ema21 > ema50 && (htfBullish || m5Candles.isEmpty()) -> MarketRegime.STRONG_BULLISH
            ema9 < ema21 && ema21 < ema50 && (htfBearish || m5Candles.isEmpty()) -> MarketRegime.STRONG_BEARISH
            abs(ema9 - ema21) > currentAtr * 0.25 -> MarketRegime.WEAK_TREND
            volRatio >= 1.2 -> MarketRegime.HIGH_VOL_RANGE
            else -> MarketRegime.RANGE
        }
    }
}
