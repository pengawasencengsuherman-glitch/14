package com.example.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class EntropyKalmanEngineTest {

    private val baseTimeMs = 1_760_000_000_000L
    private val barMs = 15L * 60_000L

    private fun buildQuote(mid: Double, spread: Double = 0.25, ts: Long): LiveQuote = LiveQuote(
        bid = mid - spread / 2.0,
        ask = mid + spread / 2.0,
        mid = mid,
        spreadPrice = spread,
        quoteTimestampMs = ts,
        receivedAtMs = ts,
        source = FeedSource.SWISSQUOTE_BBO
    )

    @Test
    fun smoothLowEntropyUptrend_triggersBuySignal() {
        val candles = ArrayList<Candle>(72)
        var price = 3000.0
        for (i in 0 until 72) {
            // Smooth persistent uptrend with realistic slow momentum waves (not a degenerate constant step)
            val drift = 0.8 + (i * 0.035) + 1.15 * sin(i * 0.22)
            val o = price
            val c = price + maxOf(drift, 0.25)
            candles.add(
                Candle(
                    timestampMs = baseTimeMs + i * barMs,
                    open = o,
                    high = maxOf(o, c) + 0.55,
                    low = minOf(o, c) - 0.35,
                    close = c,
                    volume = 1200.0
                )
            )
            price = c
        }
        val evalNow = baseTimeMs + 73 * barMs
        val signal = EntropyKalmanEngine.evaluate(
            nowMs = evalNow,
            quote = buildQuote(price, ts = evalNow),
            candlesM15 = candles
        )

        assertTrue("Expected low permutation entropy, got ${signal.permEntropy}", signal.permEntropy < 0.72)
        assertTrue("Expected persistent Hurst > 0.56, got ${signal.hurstExponent}", signal.hurstExponent > 0.56)
        assertTrue("Expected positive Kalman velocity, got ${signal.kalmanVelocityBps}", signal.kalmanVelocityBps > 0.0)
        assertEquals(ApexDirection.BUY, signal.direction)
        assertTrue("Expected actionable BUY signal, got ${signal.summary}", signal.isActionable)
        assertTrue("Expected netRr >= 1.20, got ${signal.netRr}", signal.netRr >= 1.20)
        assertTrue(signal.idempotencyKey.startsWith("ENT-B-"))
    }

    @Test
    fun brownianRandomSeries_staysNeutral() {
        val rng = Random(42)
        val candles = ArrayList<Candle>(72)
        var price = 3000.0
        for (i in 0 until 72) {
            val step = (rng.nextDouble() - 0.5) * 6.0
            val o = price
            val c = price + step
            candles.add(
                Candle(
                    timestampMs = baseTimeMs + i * barMs,
                    open = o,
                    high = maxOf(o, c) + rng.nextDouble() * 1.5,
                    low = minOf(o, c) - rng.nextDouble() * 1.5,
                    close = c,
                    volume = 1000.0
                )
            )
            price = c
        }
        val evalNow = baseTimeMs + 73 * barMs
        val signal = EntropyKalmanEngine.evaluate(
            nowMs = evalNow,
            quote = buildQuote(price, ts = evalNow),
            candlesM15 = candles
        )

        assertEquals("Random walk should stay NEUTRAL: ${signal.summary}", ApexDirection.NEUTRAL, signal.direction)
        assertFalse(signal.isActionable)
        assertTrue(signal.idempotencyKey.startsWith("ENT-N-"))
    }

    @Test
    fun antiPersistentMeanReversion_triggersOnExtremeInnovationZ() {
        val candles = ArrayList<Candle>(72)
        var price = 3000.0
        // High-frequency alternating oscillation produces anti-persistent Hurst < 0.44
        for (i in 0 until 71) {
            val target = 3000.0 + if (i % 2 == 0) 2.5 else -2.5
            val o = price
            val c = target
            candles.add(
                Candle(
                    timestampMs = baseTimeMs + i * barMs,
                    open = o,
                    high = maxOf(o, c) + 0.6,
                    low = minOf(o, c) - 0.6,
                    close = c,
                    volume = 1000.0
                )
            )
            price = c
        }
        // Final extreme upward shock pushes innovationZ sharply positive -> SELL reversion
        val shockClose = price + 16.0
        candles.add(
            Candle(
                timestampMs = baseTimeMs + 71 * barMs,
                open = price,
                high = shockClose + 0.8,
                low = price - 0.3,
                close = shockClose,
                volume = 2500.0
            )
        )
        val evalNow = baseTimeMs + 73 * barMs
        val signal = EntropyKalmanEngine.evaluate(
            nowMs = evalNow,
            quote = buildQuote(shockClose, ts = evalNow),
            candlesM15 = candles
        )

        assertTrue("Expected anti-persistent Hurst < 0.44, got ${signal.hurstExponent}", signal.hurstExponent < 0.44)
        assertTrue("Expected positive innovationZ >= 1.6, got ${signal.innovationZ}", signal.innovationZ >= 1.6)
        assertEquals("Expected SELL reversion, got ${signal.summary}", ApexDirection.SELL, signal.direction)
    }

    @Test
    fun insufficientCandlesOrFlatAtr_returnsNeutralSafely() {
        val shortCandles = (0 until 30).map { i ->
            Candle(baseTimeMs + i * barMs, 3000.0, 3002.0, 2998.0, 3000.5 + sin(i.toDouble()), 500.0)
        }
        val evalNow = baseTimeMs + 32 * barMs
        val shortResult = EntropyKalmanEngine.evaluate(evalNow, buildQuote(3000.5, ts = evalNow), shortCandles)
        assertEquals(ApexDirection.NEUTRAL, shortResult.direction)
        assertFalse(shortResult.isActionable)
        assertEquals("STANDBY", shortResult.regimeMode)

        val flatCandles = (0 until 60).map { i ->
            Candle(baseTimeMs + i * barMs, 3000.0, 3000.05, 2999.95, 3000.0, 100.0)
        }
        val flatEvalNow = baseTimeMs + 62 * barMs
        val flatResult = EntropyKalmanEngine.evaluate(flatEvalNow, buildQuote(3000.0, ts = flatEvalNow), flatCandles)
        assertEquals(ApexDirection.NEUTRAL, flatResult.direction)
        assertFalse(flatResult.isActionable)
    }
}
