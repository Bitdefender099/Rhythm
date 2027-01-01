package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LinearPhaseFirEqualizerTest {
    @Test
    fun reportsSymmetricFirMultiplyWorkloadWithoutClaimingCpuTime() {
        val fir = LinearPhaseFirEqualizer(48_000, 257)
        assertEquals(6_192_000L, fir.estimatedMultiplyOperationsPerSecond(channelCount = 1))
        assertEquals(12_384_000L, fir.estimatedMultiplyOperationsPerSecond(channelCount = 2))
    }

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
        assertEquals(0, fir.activeLatencySamples)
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
    fun nonFiniteInputCannotPoisonFirHistoryOrOutput() {
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        fir.update(PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_200.0, gainDb = 4.0, q = 0.9)
        )))
        val samples = doubleArrayOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.25,
            0.0, 0.0, 0.0, 0.0
        )
        fir.process(samples, samples.size, channelCount = 1)
        assertTrue(samples.all { it.isFinite() })
        val recovery = DoubleArray(512) { 0.0 }
        fir.process(recovery, recovery.size, channelCount = 1)
        assertTrue(recovery.all { it.isFinite() })
    }


    @Test
    fun channelLayoutChangeClearsStalePerChannelHistory() {
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        fir.update(PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_500.0, gainDb = 5.0, q = 0.9)
        )))
        val stereoImpulse = DoubleArray(2 * 8)
        stereoImpulse[1] = 1.0
        fir.process(stereoImpulse, stereoImpulse.size, channelCount = 2)

        // Switching to mono must clear both old channel histories.
        val mono = DoubleArray(8)
        fir.process(mono, mono.size, channelCount = 1)

        // Switching back to stereo must not resurrect the old right-channel impulse.
        val stereoSilence = DoubleArray(2 * 64)
        fir.process(stereoSilence, stereoSilence.size, channelCount = 2)
        assertTrue(stereoSilence.all { it == 0.0 })
    }

    @Test
    fun resetKeepsInstalledKernelAndClearsPendingTail() {
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        val settings = PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_800.0, gainDb = 6.0, q = 1.0)
        ))
        fir.update(settings)
        val installed = fir.coefficientsSnapshot()
        val input = DoubleArray(32)
        input[0] = 1.0
        fir.process(input, input.size, channelCount = 1)
        assertTrue(fir.drainTail(channelCount = 1).isNotEmpty())

        fir.process(input, input.size, channelCount = 1)
        fir.reset()

        assertTrue(installed.contentEquals(fir.coefficientsSnapshot()))
        assertEquals(0, fir.drainTail(channelCount = 1).size)
        val silence = DoubleArray(256)
        fir.process(silence, silence.size, channelCount = 1)
        assertTrue(silence.all { it == 0.0 })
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
    
    @Test
    fun designedMagnitudeTracksPeqTargetAcrossSupportedRates() {
        for (rate in intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            val settings = PeqSettings(filters = listOf(
                PeqFilter(frequencyHz = 2_000.0, gainDb = 6.0, q = 1.0)
            ))
            // Keep approximately constant time-window resolution as sample rate rises.
            // A fixed 257-tap kernel at 192 kHz is too short to resolve this low-Q
            // response accurately; this is a fidelity test, not a fixed-cost benchmark.
            val tapCount = ((257.0 * rate / 44_100.0).toInt() or 1).coerceAtMost(2049)
            val fir = LinearPhaseFirEqualizer(rate, tapCount)
            fir.update(settings)
            val h = fir.coefficientsSnapshot()
            for (frequency in doubleArrayOf(500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0)) {
                val actual = firMagnitudeDb(h, frequency, rate)
                val expected = PeqMath.responseDb(settings, frequency, rate.toDouble())
                assertTrue(
                    "FIR response mismatch at $rate Hz / $frequency Hz: $actual vs $expected",
                    kotlin.math.abs(actual - expected) < 1.0
                )
            }
        }
    }

    @Test
    fun symmetricConvolutionMatchesDirectReference() {
        val settings = PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_700.0, gainDb = -5.0, q = 1.1)
        ))
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        fir.update(settings)
        val h = fir.coefficientsSnapshot()
        val input = DoubleArray(1_000) { i -> kotlin.math.sin(i * 0.071) * 0.4 }
        val expected = DoubleArray(input.size)
        for (n in input.indices) {
            var sum = 0.0
            for (tap in h.indices) {
                if (n >= tap) sum += h[tap] * input[n - tap]
            }
            expected[n] = sum
        }
        val actual = input.copyOf()
        fir.process(actual, actual.size, channelCount = 1)
        assertTrue(expected.indices.all { kotlin.math.abs(expected[it] - actual[it]) < 1e-10 })
    }

    private fun firMagnitudeDb(coefficients: DoubleArray, frequency: Double, sampleRate: Int): Double {
        var real = 0.0
        var imaginary = 0.0
        for (index in coefficients.indices) {
            val phase = -2.0 * PI * frequency * index / sampleRate
            real += coefficients[index] * kotlin.math.cos(phase)
            imaginary += coefficients[index] * kotlin.math.sin(phase)
        }
        return 20.0 * kotlin.math.log10(kotlin.math.sqrt(real * real + imaginary * imaginary).coerceAtLeast(1e-12))
    }


    @Test
    fun nonFlatKernelReportsActiveLatencyAndDrainsCausalTail() {
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        fir.update(PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_800.0, gainDb = 6.0, q = 1.0)
        )))
        assertEquals(64, fir.activeLatencySamples)
        val impulse = DoubleArray(2 * 2)
        impulse[0] = 1.0
        fir.process(impulse, impulse.size, channelCount = 2)
        val tail = fir.drainTail(channelCount = 2)
        assertEquals((129 - 1) * 2, tail.size)
        assertTrue(tail.any { kotlin.math.abs(it) > 1e-12 })
        assertTrue(tail.all { it.isFinite() })
        assertEquals(0, fir.drainTail(channelCount = 2).size)
    }

    @Test
    fun flatKernelHasNoTailToDrain() {
        val fir = LinearPhaseFirEqualizer(48_000, 129)
        fir.update(PeqSettings.flatParametric())
        assertEquals(0, fir.activeLatencySamples)
        assertEquals(0, fir.drainTail(channelCount = 2).size)
    }

}
