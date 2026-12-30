package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakLimiterTest {

    @Test
    fun pointNinetyEightAmplitudeSinePassesUnchanged() {
        val samples = DoubleArray(4_096) { index ->
            0.98 * sin(2.0 * PI * 1_000.0 * (index / 2) / 48_000.0)
        }
        val original = samples.copyOf()
        val limiter = PeakLimiter()
        val reductionDb = limiter.process(
            samples = samples,
            sampleCount = samples.size,
            channelCount = 2,
            rate = 48_000
        )

        assertEquals(0.0, reductionDb, 0.0)
        assertEquals(0, limiter.latencyFrames)
        for (i in samples.indices) assertEquals(original[i], samples[i], 0.0)
    }

    @Test
    fun transientPeakIsLimitedWithoutDroppingTail() {
        val ceiling = 10.0.pow(-0.1 / 20.0)
        val samples = DoubleArray(2_048)
        samples[512] = 1.8
        samples[513] = -1.8
        PeakLimiter().process(samples, samples.size, 2, 48_000, -0.1)
        assertTrue(samples.maxOf { abs(it) } <= ceiling + 1.0e-12)
        assertTrue(samples.minOf { it } >= -ceiling - 1.0e-12)
        assertEquals(ceiling, samples[512], 1.0e-12)
        assertEquals(-ceiling, samples[513], 1.0e-12)
    }

    @Test
    fun stereoChannelsShareOneGainEnvelope() {
        val samples = DoubleArray(4_096)
        samples[700] = 1.5
        samples[701] = 0.25
        PeakLimiter().process(samples, samples.size, 2, 48_000, -0.1)
        assertTrue(abs(samples[700]) <= 10.0.pow(-0.1 / 20.0) + 1.0e-12)
        assertTrue(abs(samples[701]) < 0.25)
    }

    @Test
    fun processingIsContinuousAcrossArbitraryBufferBoundaries() {
        val input = DoubleArray(12_000) { index ->
            1.35 * sin(2.0 * PI * 997.0 * (index / 2) / 48_000.0)
        }
        val whole = input.copyOf()
        val chunked = input.copyOf()
        PeakLimiter().process(whole, whole.size, 2, 48_000, -0.1)

        val limiter = PeakLimiter()
        var offset = 0
        val chunks = intArrayOf(2, 34, 510, 4_096, 18, 2_300, 5_040)
        for (size in chunks) {
            val count = size.coerceAtMost(chunked.size - offset)
            if (count <= 0) break
            val buffer = chunked.copyOfRange(offset, offset + count)
            limiter.process(buffer, buffer.size, 2, 48_000, -0.1)
            buffer.copyInto(chunked, offset)
            offset += count
        }
        assertEquals(chunked.size, offset)
        assertTrue(whole.indices.all { abs(whole[it] - chunked[it]) < 1.0e-12 })
    }

    @Test
    fun outputNeverExceedsConfiguredCeiling() {
        val samples = DoubleArray(8_192) { index ->
            1.25 * sin(2.0 * PI * 997.0 * (index / 2) / 48_000.0)
        }
        val ceiling = 10.0.pow(-0.1 / 20.0)
        val limiter = PeakLimiter()

        val reductionDb = limiter.process(
            samples = samples,
            sampleCount = samples.size,
            channelCount = 2,
            rate = 48_000,
            ceilingDb = -0.1
        )
        val measuredPeak = samples.maxOf { abs(it) }

        println(
            "Peak limiter ceiling: measured=${"%.8f".format(java.util.Locale.ROOT, measuredPeak)}, " +
                "ceiling=${"%.8f".format(java.util.Locale.ROOT, ceiling)}, " +
                "gainReduction=${"%.3f".format(java.util.Locale.ROOT, reductionDb)} dB"
        )
        assertTrue("measured peak $measuredPeak exceeded ceiling $ceiling", measuredPeak <= ceiling + 1.0e-12)
        assertTrue(reductionDb > 0.0)
    }


    @Test
    fun partialTrailingFrameIsLimitedInsteadOfBypassed() {
        val ceiling = 10.0.pow(-0.1 / 20.0)
        val samples = doubleArrayOf(0.25, -0.25, 1.8, 99.0)
        PeakLimiter().process(
            samples = samples,
            sampleCount = 3,
            channelCount = 2,
            rate = 48_000
        )

        assertTrue(abs(samples[2]) <= ceiling + 1.0e-12)
        assertEquals(99.0, samples[3], 0.0)
    }

    @Test
    fun nonFiniteCeilingFallsBackToSafeDefaultAndSampleCountIsClamped() {
        val ceiling = 10.0.pow(-0.1 / 20.0)
        val samples = doubleArrayOf(1.5, -1.5, 0.75)
        PeakLimiter().process(
            samples = samples,
            sampleCount = Int.MAX_VALUE,
            channelCount = 2,
            rate = 48_000,
            ceilingDb = Double.NaN
        )

        assertTrue(samples.take(2).all { abs(it) <= ceiling + 1.0e-12 })
        assertTrue("trailing partial-frame sample was not limited", abs(samples[2]) < 0.75)
        assertTrue(abs(samples[2]) <= ceiling + 1.0e-12)
    }
}
