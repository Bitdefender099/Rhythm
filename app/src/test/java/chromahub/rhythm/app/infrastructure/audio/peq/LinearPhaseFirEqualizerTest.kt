package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LinearPhaseFirEqualizerTest {
    @Test
    fun flatSettingsAreBitTransparentAndHaveNoArtificialDelay() {
        val fir = LinearPhaseFirEqualizer(48_000)
        fir.update(PeqSettings.flatParametric())
        val input = doubleArrayOf(0.1, -0.2, 0.3, -0.4, 1.2, -1.2)
        val expected = input.copyOf()
        fir.process(input, input.size)
        assertTrue(input.contentEquals(expected))
        // latencySamples describes the configured non-flat FIR kernel; flat mode
        // installs a one-tap identity kernel and therefore has no processing delay.
        assertTrue(fir.coefficientsSnapshot().contentEquals(doubleArrayOf(1.0)))
        assertEquals(0, fir.coefficientsSnapshot().size - 1)
    }

    @Test
    fun designedImpulseIsSymmetricAndReportsIntegerLinearPhaseDelay() {
        val fir = LinearPhaseFirEqualizer(48_000, 257)
        fir.update(PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 2_000.0, gainDb = 6.0, q = 1.0)
        )))
        val h = fir.coefficientsSnapshot()
        assertEquals(257, h.size)
        for (i in h.indices) assertEquals(h[i], h[h.lastIndex - i], 1e-10)
        assertEquals(128, fir.latencySamples)
        assertEquals(128.0 / 48_000.0, fir.latencySeconds, 1e-12)
    }

    @Test
    fun streamingOutputIsIndependentOfChunkBoundaries() {
        val settings = PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_000.0, gainDb = 4.0, q = 0.8)
        ))
        val whole = LinearPhaseFirEqualizer(48_000)
        val chunked = LinearPhaseFirEqualizer(48_000)
        whole.update(settings)
        chunked.update(settings)
        val input = DoubleArray(4_096) { i -> 0.2 * sin(2.0 * PI * 997.0 * (i / 2) / 48_000.0) }
        val expected = input.copyOf()
        whole.process(expected, expected.size)
        val actual = input.copyOf()
        val chunks = intArrayOf(2, 126, 510, 8, 1_024, 2_426)
        var offset = 0
        for (size in chunks) {
            val part = actual.copyOfRange(offset, offset + size)
            chunked.process(part, part.size)
            part.copyInto(actual, offset)
            offset += size
        }
        assertEquals(actual.size, offset)
        assertTrue(expected.indices.all { kotlin.math.abs(expected[it] - actual[it]) < 1e-12 })
    }

    @Test
    fun leftChannelImpulseDoesNotLeakIntoRightChannel() {
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        fir.update(PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_500.0, gainDb = 5.0, q = 0.9)
        )))
        val interleaved = DoubleArray(1_024)
        interleaved[0] = 1.0
        fir.process(interleaved, interleaved.size, channelCount = 2)
        assertTrue((1 until interleaved.size step 2).all { interleaved[it] == 0.0 })
        assertTrue((0 until interleaved.size step 2).any { interleaved[it] != 0.0 })
    }

    @Test
    fun resetClearsHistoryAndOutputIsFinite() {
        val fir = LinearPhaseFirEqualizer(44_100)
        fir.update(PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 80.0, gainDb = 9.0, q = 1.2)
        )))
        val impulse = DoubleArray(1_024)
        impulse[0] = 1.0
        fir.process(impulse, impulse.size)
        fir.reset()
        val silence = DoubleArray(1_024)
        fir.process(silence, silence.size)
        assertTrue(silence.all { it == 0.0 && it.isFinite() })
    }
}
