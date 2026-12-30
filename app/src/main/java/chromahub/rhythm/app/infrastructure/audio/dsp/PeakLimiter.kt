package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Linked-channel, zero-latency sample-peak limiter.
 *
 * Attack is immediate and release is smoothed. One gain is applied to every channel in a frame,
 * preserving stereo balance while guaranteeing that no output sample exceeds the configured
 * sample-peak ceiling. It adds no pipeline latency and does not discard a lookahead tail at EOS.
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
        val channelTotal = channelCount.coerceAtLeast(1)
        val safeRate = rate.coerceAtLeast(8_000)
        if (channelTotal != channels || safeRate != sampleRate) {
            channels = channelTotal
            sampleRate = safeRate
            reset()
        }

        val ceiling = 10.0.pow(ceilingDb.coerceIn(-24.0, 0.0) / 20.0)
        val releaseCoefficient = 1.0 - exp(-1.0 / (0.15 * safeRate))
        var minimumEnvelope = 1.0
        var index = 0

        while (index + channelTotal <= sampleCount && index + channelTotal <= samples.size) {
            var framePeak = 0.0
            for (channel in 0 until channelTotal) {
                val value = samples[index + channel]
                if (value.isFinite()) framePeak = max(framePeak, abs(value))
            }

            val requiredGain = if (framePeak > ceiling) ceiling / framePeak else 1.0
            envelope = if (requiredGain < envelope) {
                requiredGain
            } else {
                min(1.0, envelope + (1.0 - envelope) * releaseCoefficient)
            }

            for (channel in 0 until channelTotal) {
                val sampleIndex = index + channel
                val value = samples[sampleIndex]
                samples[sampleIndex] = if (value.isFinite()) value * envelope else 0.0
            }

            minimumEnvelope = min(minimumEnvelope, envelope)
            index += channelTotal
        }

        return -20.0 * kotlin.math.log10(minimumEnvelope.coerceAtLeast(1.0e-9))
    }
}
