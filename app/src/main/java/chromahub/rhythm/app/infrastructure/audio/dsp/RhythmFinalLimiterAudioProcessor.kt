/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.dsp

import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import chromahub.rhythm.app.infrastructure.audio.RhythmAudioProcessor
import chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Final output ceiling shared by local playback and DLNA. It runs after every effect and Sonic,
 * directly before the DLNA PCM tap. This processor is intentionally zero-latency.
 */
@OptIn(UnstableApi::class)
class RhythmFinalLimiterAudioProcessor(
    private val settingsOwner: RhythmParametricEqAudioProcessor?
) : RhythmAudioProcessor() {
    private val limiter = PeakLimiter()

    override fun isEnabled(): Boolean = true

    override fun isBypassed(): Boolean =
        settingsOwner?.isOutputLimiterEnabled() == false

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val output = super.configure(inputAudioFormat)
        limiter.reset()
        return output
    }

    override fun flush() {
        super.flush()
        limiter.reset()
    }

    override fun processDoubleSamples(samples: DoubleArray, sampleCount: Int) {
        val count = sampleCount.coerceIn(0, samples.size)
        var inputPeak = 0.0
        for (index in 0 until count) {
            val value = samples[index]
            if (value.isFinite()) inputPeak = maxOf(inputPeak, abs(value))
        }
        val reductionDb = limiter.process(
            samples = samples,
            sampleCount = sampleCount,
            channelCount = channelCount,
            rate = sampleRate,
            ceilingDb = settingsOwner?.outputLimiterCeilingDb() ?: -0.1
        )
        var peak = 0.0
        for (index in 0 until count) {
            val value = samples[index]
            if (value.isFinite()) peak = maxOf(peak, abs(value))
        }
        // Metering uses 4x windowed-sinc reconstruction; limiting remains sample-peak and zero-latency.
        val interpolatedPeak = PeakLimiter.estimateInterpolatedPeak(samples, count, channelCount)
        settingsOwner?.publishFinalLimiterTelemetry(
            gainReductionDb = reductionDb,
            outputPeakDbfs = (20.0 * log10(peak.coerceAtLeast(1.0e-6))).coerceIn(-120.0, 12.0),
            inputPeakDbfs = (20.0 * log10(inputPeak.coerceAtLeast(1.0e-6))).coerceIn(-120.0, 12.0),
            interpolatedPeakDbfs = (20.0 * log10(interpolatedPeak.coerceAtLeast(1.0e-6))).coerceIn(-120.0, 12.0)
        )
    }

    override fun processSamples(samples: ShortArray, sampleCount: Int) {
        val doubles = DoubleArray(sampleCount) { samples[it].toDouble() / 32768.0 }
        processDoubleSamples(doubles, sampleCount)
        for (index in 0 until sampleCount) {
            samples[index] = (doubles[index].coerceIn(-1.0, 1.0) * 32767.0)
                .roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}
