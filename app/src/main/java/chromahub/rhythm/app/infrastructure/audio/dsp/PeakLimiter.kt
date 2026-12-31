package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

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
    companion object {
        private const val OVERSAMPLE_TAPS = 64
        private const val OVERSAMPLE_FIRST_OFFSET = -31
        private const val OVERSAMPLE_HALF_WIDTH = 32

        // Three fractional phases plus the original samples form a 4x reconstruction grid.
        // A Blackman-windowed sinc keeps high-frequency passband error substantially below the
        // former four-point cubic estimate without relying on unstable polynomial extrapolation.
        private val OVERSAMPLE_WEIGHTS: Array<DoubleArray> = Array(3) { phaseIndex ->
            val phase = (phaseIndex + 1) * 0.25
            val weights = DoubleArray(OVERSAMPLE_TAPS)
            var sum = 0.0
            for (tap in weights.indices) {
                val offset = OVERSAMPLE_FIRST_OFFSET + tap
                val distance = phase - offset
                val normalizedDistance = distance / OVERSAMPLE_HALF_WIDTH
                val window = if (abs(normalizedDistance) >= 1.0) {
                    0.0
                } else {
                    0.42 + 0.5 * cos(PI * normalizedDistance) +
                        0.08 * cos(2.0 * PI * normalizedDistance)
                }
                val sinc = if (abs(distance) < 1.0e-12) {
                    1.0
                } else {
                    sin(PI * distance) / (PI * distance)
                }
                val weight = sinc * window
                weights[tap] = weight
                sum += weight
            }
            for (tap in weights.indices) weights[tap] /= sum
            weights
        }

        /**
         * Four-times windowed-sinc reconstruction estimate of inter-sample peak.
         *
         * Interpolation is evaluated only where the full FIR support is inside the supplied
         * buffer; edge samples still contribute their exact sample peaks. This avoids fabricating
         * peaks through endpoint extrapolation. Metering only: this is not a standards-certified
         * BS.1770 true-peak meter and is not used to control the zero-latency sample-peak limiter.
         */
        fun estimateInterpolatedPeak(samples: DoubleArray, sampleCount: Int, channelCount: Int): Double {
            val count = sampleCount.coerceIn(0, samples.size)
            if (count == 0) return 0.0
            val channels = channelCount.coerceAtLeast(1)
            var peak = 0.0

            for (index in 0 until count) {
                val value = samples[index].takeIf { it.isFinite() } ?: 0.0
                peak = max(peak, abs(value))

                val channel = index % channels
                val frame = index / channels
                val lastFrame = (count - 1 - channel) / channels
                if (frame < OVERSAMPLE_HALF_WIDTH - 1 ||
                    frame + OVERSAMPLE_HALF_WIDTH > lastFrame
                ) continue

                for (weights in OVERSAMPLE_WEIGHTS) {
                    var interpolated = 0.0
                    for (tap in weights.indices) {
                        val neighborFrame = frame + OVERSAMPLE_FIRST_OFFSET + tap
                        val neighborIndex = neighborFrame * channels + channel
                        val neighbor = samples[neighborIndex].takeIf { it.isFinite() } ?: 0.0
                        interpolated += neighbor * weights[tap]
                    }
                    if (interpolated.isFinite()) peak = max(peak, abs(interpolated))
                }
            }
            return peak
        }
    }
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
