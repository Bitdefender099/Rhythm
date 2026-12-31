package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookaheadTruePeakLimiterTest {
    private fun processInChunks(
        input: DoubleArray,
        channels: Int,
        rate: Int,
        chunkFrames: Int,
        enabled: Boolean = true,
        ceilingDb: Double = -1.0
    ): DoubleArray {
        val limiter = LookaheadTruePeakLimiter()
        val output = ArrayList<Double>()
        val totalFrames = input.size / channels
        var frameOffset = 0
        while (frameOffset < totalFrames) {
            val frames = minOf(chunkFrames, totalFrames - frameOffset)
            val start = frameOffset * channels
            val end = (frameOffset + frames) * channels
            val result = limiter.process(
                input = input.copyOfRange(start, end),
                sampleCount = end - start,
                channelCount = channels,
                rate = rate,
                ceilingDb = ceilingDb,
                enabled = enabled
            )
            result.samples.forEach(output::add)
            frameOffset += frames
        }
        val tail = limiter.process(
            input = DoubleArray(0),
            sampleCount = 0,
            channelCount = channels,
            rate = rate,
            ceilingDb = ceilingDb,
            enabled = enabled,
            endOfStream = true
        )
        tail.samples.forEach(output::add)
        return output.toDoubleArray()
    }

    @Test
    fun arbitraryInputChunksProduceIdenticalOutputAndDrainEveryFrame() {
        val input = DoubleArray(12_000) { index ->
            1.2 * sin(2.0 * PI * 997.0 * (index / 2) / 48_000.0)
        }
        val single = processInChunks(input, channels = 2, rate = 48_000, chunkFrames = 6_000)
        val fragmented = processInChunks(input, channels = 2, rate = 48_000, chunkFrames = 37)

        assertEquals(input.size, single.size)
        assertEquals(input.size, fragmented.size)
        for (index in input.indices) {
            assertEquals("chunk boundary changed sample $index", single[index], fragmented[index], 1.0e-12)
        }
    }

    @Test
    fun lookaheadAttenuatesBeforeAnUpcomingTransient() {
        val input = DoubleArray(2_048 * 2) { 0.5 }
        input[1_000 * 2] = 1.8
        input[1_000 * 2 + 1] = 1.8
        val output = processInChunks(input, channels = 2, rate = 48_000, chunkFrames = 2_048)

        assertEquals(input.size, output.size)
        assertTrue("lookahead did not attenuate before the transient", output[728 * 2] < 0.5)
        assertTrue(output.maxOf { abs(it) } <= 10.0.pow(-1.0 / 20.0) * 0.981)
    }

    @Test
    fun oversampledOutputPeakStaysBelowConfiguredCeilingWithSafetyMargin() {
        val input = DoubleArray(4_096) { frame ->
            1.05 * sin(2.0 * PI * 0.45 * frame + 0.23)
        }
        val output = processInChunks(input, channels = 1, rate = 48_000, chunkFrames = 113)
        val reconstructedPeak = PeakLimiter.estimateInterpolatedPeak(output, output.size, 1)
        val ceiling = 10.0.pow(-1.0 / 20.0)

        assertEquals(input.size, output.size)
        assertTrue(
            "reconstructed output peak $reconstructedPeak exceeded ceiling $ceiling",
            reconstructedPeak <= ceiling + 0.003
        )
    }

    @Test
    fun disabledLimiterIsBitTransparentAndDoesNotRetainFrames() {
        val input = DoubleArray(1_024) { index -> 1.1 * sin(index * 0.07) }
        val output = processInChunks(input, channels = 1, rate = 44_100, chunkFrames = 29, enabled = false)

        assertEquals(input.size, output.size)
        for (index in input.indices) assertEquals(input[index], output[index], 0.0)
    }

    @Test
    fun lookaheadAndFilterDelayScaleWithSampleRate() {
        val rates = intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        for (rate in rates) {
            val limiter = LookaheadTruePeakLimiter()
            limiter.process(
                input = DoubleArray(rate / 10),
                sampleCount = rate / 10,
                channelCount = 1,
                rate = rate,
                ceilingDb = -1.0,
                enabled = true
            )
            assertTrue(limiter.latencyFrames >= (rate * 0.005).toInt())
            assertTrue(limiter.latencyFrames <= (rate * 0.005).toInt() + 65)
        }
    }
}
