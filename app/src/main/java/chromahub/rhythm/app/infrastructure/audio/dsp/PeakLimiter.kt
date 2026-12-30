package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Linked-channel, zero-latency sample-peak limiter.
 *
 * Attack is immediate and release is smoothed. One gain is applied to every available channel
 * in a frame, preserving stereo balance for complete frames while guaranteeing that no processed
 * output sample exceeds the configured sample-peak ceiling. A trailing partial frame is processed
 * rather than silently passed through. This processor does not estimate inter-sample true peaks.
 *
 * It adds no pipeline latency and does not discard a lookahead tail at EOS.
 */
class PeakLimiter {
    private var channels = 0
    private var sampleRate = 0
    private var envelope = 1.0

    val latencyFrames: Int
        get() = 0

    fun reset() {
        envelope = 1.0
    }

    fun process(
        samples: DoubleArray,
        sampleCount: Int,
        channelCount: Int,
        rate: Int,
        ceilingDb: Double = -0.1
    ): Double {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count == 0) return 0.0

        val channelTotal = channelCount.coerceAtLeast(1)
        val safeRate = rate.coerceAtLeast(8_000)
        if (channelTotal != channels || safeRate != sampleRate) {
            channels = channelTotal
            sampleRate = safeRate
            reset()
        }

        val safeCeilingDb = if (ceilingDb.isFinite()) ceilingDb.coerceIn(-24.0, 0.0) else -0.1
        val ceiling = 10.0.pow(safeCeilingDb / 20.0)
        val releaseCoefficient = 1.0 - exp(-1.0 / (0.15 * safeRate))
        var minimumEnvelope = 1.0
        var index = 0

        while (index < count) {
            // Media3 normally supplies complete PCM frames. Still process a partial final frame
            // defensively so malformed/truncated input cannot bypass the output ceiling.
            val frameSamples = min(channelTotal, count - index)
            var framePeak = 0.0
            for (channel in 0 until frameSamples) {
                val value = samples[index + channel]
                if (value.isFinite()) framePeak = max(framePeak, abs(value))
            }

            envelope = if (framePeak > ceiling) {
                // Never release while the current frame still exceeds the ceiling. In particular,
                // repeated over-ceiling frames must retain enough attenuation to cap every sample.
                min(envelope, ceiling / framePeak)
            } else {
                min(1.0, envelope + (1.0 - envelope) * releaseCoefficient)
            }

            for (channel in 0 until frameSamples) {
                val sampleIndex = index + channel
                val value = samples[sampleIndex]
                samples[sampleIndex] = if (value.isFinite()) value * envelope else 0.0
            }

            minimumEnvelope = min(minimumEnvelope, envelope)
            index += frameSamples
        }

        return -20.0 * kotlin.math.log10(minimumEnvelope.coerceAtLeast(1.0e-9))
    }
}
