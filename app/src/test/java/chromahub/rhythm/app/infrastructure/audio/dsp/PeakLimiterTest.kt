package chromahub.rhythm.app.infrastructure.audio.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.pow
import org.junit.Assert.assertArrayEquals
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

    @androidx.media3.common.util.UnstableApi
    @Test
    fun finalOutputLimiterConstrainsFloatPcmOnTheActualProcessorPath() {
        val processor = RhythmFinalLimiterAudioProcessor(settingsOwner = null)
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))

        val input = ByteBuffer.allocateDirect(256 * 2 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
        repeat(256) { frame ->
            val sample = if (frame == 32) 1.5f else if (frame == 33) -1.5f else 0.2f
            input.putFloat(sample)
            input.putFloat(sample)
        }
        input.flip()

        processor.queueInput(input)
        val firstOutput = processor.output.order(ByteOrder.nativeOrder())
        val firstBytes = ByteArray(firstOutput.remaining()).also { firstOutput.get(it) }
        processor.queueEndOfStream()
        val tailOutput = processor.output.order(ByteOrder.nativeOrder())
        val tailBytes = ByteArray(tailOutput.remaining()).also { tailOutput.get(it) }
        val combined = ByteBuffer.allocate(firstBytes.size + tailBytes.size)
            .order(ByteOrder.nativeOrder())
        combined.put(firstBytes)
        combined.put(tailBytes)
        combined.flip()

        assertEquals(0, input.remaining())
        assertEquals(256 * 2 * Float.SIZE_BYTES, combined.remaining())
        val outputSamples = combined.asFloatBuffer()
        var peak = 0.0f
        var limitedTransient = 0.0f
        var sampleIndex = 0
        while (outputSamples.hasRemaining()) {
            val sample = outputSamples.get()
            peak = maxOf(peak, kotlin.math.abs(sample))
            if (sampleIndex == 64) limitedTransient = sample
            sampleIndex++
        }

        val ceiling = (10.0.pow(-0.1 / 20.0) * 0.98).toFloat()
        assertTrue("final float PCM peak $peak exceeded safe ceiling $ceiling", peak <= ceiling + 1.0e-5f)
        assertTrue(
            "true-peak lookahead must constrain the transient sample",
            kotlin.math.abs(limitedTransient) <= ceiling + 1.0e-5f &&
                kotlin.math.abs(limitedTransient) > ceiling * 0.8f
        )
    }

    // Final processor telemetry is sourced from the post-limiter output path.
    @androidx.media3.common.util.UnstableApi
    @Test
    fun finalLimiterPublishesInterpolatedPeakFromPostLimiterOutput() {
        val owner = RhythmParametricEqAudioProcessor()
        val processor = RhythmFinalLimiterAudioProcessor(settingsOwner = owner)
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))

        val input = ByteBuffer.allocateDirect(128 * 2 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
        repeat(128) { frame ->
            val sample = (0.9 * sin(2.0 * PI * 0.4 * frame + 0.1)).toFloat()
            input.putFloat(sample)
            input.putFloat(sample)
        }
        input.flip()
        processor.queueInput(input)
        processor.queueEndOfStream()

        val snapshot = RhythmParametricEqAudioProcessor.telemetrySnapshot()
        assertTrue(snapshot.interpolatedPeakEstimateDbfs.isFinite())
        assertTrue(snapshot.outputPeakDbfs.isFinite())
        assertTrue("true-peak telemetry must remain within the supported dBFS range",
            snapshot.interpolatedPeakEstimateDbfs in -120.0..12.0)
    }

    @Test
    fun consecutiveOverCeilingFramesNeverRiseAboveTheCeilingDuringRelease() {
        val ceiling = 10.0.pow(-0.1 / 20.0)
        val samples = doubleArrayOf(1.5, 1.5, -1.5, -1.5, 0.2, 0.2)

        PeakLimiter().process(
            samples = samples,
            sampleCount = samples.size,
            channelCount = 2,
            rate = 48_000,
            ceilingDb = -0.1
        )

        assertTrue(
            "consecutive transient exceeded ceiling: ${samples.take(4).maxOf { abs(it) }}",
            samples.take(4).all { abs(it) <= ceiling + 1.0e-12 }
        )
    }


    @Test
    fun interpolatedPeakEstimatorClampsCountAndIgnoresNonFiniteSamples() {
        val samples = doubleArrayOf(Double.NaN, Double.POSITIVE_INFINITY, 0.25, -0.25)
        val peak = PeakLimiter.estimateInterpolatedPeak(samples, Int.MAX_VALUE, 4)

        assertTrue("interpolated peak must be finite", peak.isFinite())
        assertEquals(0.25, peak, 1.0e-12)
        assertEquals(0.0, PeakLimiter.estimateInterpolatedPeak(samples, 0, 2), 0.0)
    }

    @Test
    fun interpolatedPeakEstimatorKeepsStereoChannelsIndependent() {
        // Each channel is constant over time but has a different value. Interpolation must
        // advance by the channel stride and must never use the adjacent channel as a neighbor.
        val samples = doubleArrayOf(0.0, 0.75, 0.0, 0.75, 0.0, 0.75)
        val peak = PeakLimiter.estimateInterpolatedPeak(samples, samples.size, 2)

        assertEquals(0.75, peak, 1.0e-12)
    }

    @Test
    fun windowedSincEstimatorDetectsHighFrequencyInterSamplePeaks() {
        val amplitude = 0.9
        val samples = DoubleArray(512) { frame ->
            amplitude * sin(2.0 * PI * 0.45 * frame + 0.23)
        }
        val samplePeak = samples.maxOf { abs(it) }
        val estimatedPeak = PeakLimiter.estimateInterpolatedPeak(samples, samples.size, 1)

        assertTrue(
            "4x reconstruction should detect the peak between high-frequency samples",
            estimatedPeak > samplePeak + 0.002
        )
        assertEquals("reconstructed peak should track the source sine amplitude", amplitude, estimatedPeak, 0.002)
    }

    @Test
    fun interpolatedPeakEstimatorTreatsZeroChannelCountAsMono() {
        val samples = doubleArrayOf(0.1, -0.2, 0.3, -0.4)
        val peak = PeakLimiter.estimateInterpolatedPeak(samples, samples.size, 0)

        assertTrue(peak.isFinite())
        assertTrue(peak >= 0.4)
    }

    @androidx.media3.common.util.UnstableApi
    @Test
    fun disabledFinalLimiterPreservesPcm16BytesExactly() {
        val owner = RhythmParametricEqAudioProcessor().apply {
            setOutputLimiterEnabled(false)
        }
        val processor = RhythmFinalLimiterAudioProcessor(settingsOwner = owner)
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        val expected = ByteArray(256 * 2 * Short.SIZE_BYTES) { index -> (index * 37).toByte() }
        val input = ByteBuffer.allocateDirect(expected.size)
            .order(ByteOrder.nativeOrder())
            .put(expected)
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        val actual = ByteArray(output.remaining()).also { output.get(it) }

        assertEquals(0, input.remaining())
        assertArrayEquals("disabled limiter must not requantize or dither PCM", expected, actual)
    }

}
