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
            s = samples,
            n = samples.size,
            channels = 2,
            rate = 48_000
        )

        assertEquals(0.0, reductionDb, 0.0)
        val latencySamples = limiter.latencyFrames * 2
        for (i in samples.indices) {
            val expected = if (i < latencySamples) 0.0 else original[i - latencySamples]
            assertEquals(expected, samples[i], 0.0)
        }
    }

    @Test
    fun outputNeverExceedsConfiguredCeiling() {
        val samples = DoubleArray(8_192) { index ->
            1.25 * sin(2.0 * PI * 997.0 * (index / 2) / 48_000.0)
        }
        val ceiling = 10.0.pow(-0.1 / 20.0)
        val limiter = PeakLimiter()

        val reductionDb = limiter.process(
            s = samples,
            n = samples.size,
            channels = 2,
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

}
