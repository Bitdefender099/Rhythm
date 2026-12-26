/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Timestamp-keyed PCM16 frame alignment for an optional DLNA crossfade capture path.
 * Frames carry the presentation timestamp of their first interleaved PCM16 sample.
 */
internal object DlnaCrossfadeMixer {
    data class PcmFrame(
        val timestampUs: Long,
        val sampleRate: Int,
        val channelCount: Int,
        val samples: ShortArray
    ) {
        init {
            require(timestampUs >= 0L && sampleRate > 0 && channelCount > 0)
            require(samples.isNotEmpty() && samples.size % channelCount == 0)
        }
        val frameCount: Int get() = samples.size / channelCount
    }

    data class MixResult(
        val timestampUs: Long,
        val sampleRate: Int,
        val channelCount: Int,
        val samples: ShortArray,
        val usedSecondary: Boolean
    )

    /**
     * Aligns the common time interval. Missing, incompatible, or clock-misaligned secondary
     * input safely falls back to the primary deck. Gains are linear Player.volume amplitudes.
     * A shared per-sample attenuation preserves the deck ratio and prevents arithmetic clipping.
     */
    fun mix(
        primary: PcmFrame,
        secondary: PcmFrame?,
        primaryGain: Float,
        secondaryGain: Float,
        toleranceUs: Long = 1_000L
    ): MixResult {
        require(primaryGain.isFinite() && primaryGain in 0f..1f)
        require(secondaryGain.isFinite() && secondaryGain in 0f..1f)
        require(toleranceUs >= 0L)
        if (secondary == null) return single(primary, primaryGain)
        if (primary.sampleRate != secondary.sampleRate ||
            primary.channelCount != secondary.channelCount
        ) return single(primary, primaryGain)

        val rate = primary.sampleRate
        val primaryStart = sampleOffset(secondary.timestampUs - primary.timestampUs, rate)
        val secondaryStart = sampleOffset(primary.timestampUs - secondary.timestampUs, rate)
        val alignedStartUs = maxOf(primary.timestampUs, secondary.timestampUs)
        val primaryStartUs = primary.timestampUs + samplesToUs(primaryStart, rate)
        val secondaryStartUs = secondary.timestampUs + samplesToUs(secondaryStart, rate)
        if (abs(primaryStartUs - secondaryStartUs) > toleranceUs ||
            primaryStart >= primary.frameCount || secondaryStart >= secondary.frameCount
        ) return single(primary, primaryGain)

        val count = minOf(primary.frameCount - primaryStart, secondary.frameCount - secondaryStart)
        if (count <= 0) return single(primary, primaryGain)

        val channels = primary.channelCount
        val output = ShortArray(count * channels)
        for (i in output.indices) {
            val a = primary.samples[primaryStart * channels + i].toDouble() * primaryGain
            val b = secondary.samples[secondaryStart * channels + i].toDouble() * secondaryGain
            val sum = a + b
            val peak = maxOf(1.0, abs(sum) / Short.MAX_VALUE.toDouble())
            output[i] = (sum / peak).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return MixResult(alignedStartUs, rate, channels, output, usedSecondary = true)
    }

    private fun single(frame: PcmFrame, gain: Float): MixResult {
        val scaled = ShortArray(frame.samples.size) { index ->
            (frame.samples[index].toDouble() * gain).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return MixResult(frame.timestampUs, frame.sampleRate, frame.channelCount, scaled, usedSecondary = false)
    }

    private fun sampleOffset(deltaUs: Long, sampleRate: Int): Int =
        ((deltaUs.coerceAtLeast(0L).toDouble() * sampleRate) / 1_000_000.0).roundToInt()

    private fun samplesToUs(samples: Int, sampleRate: Int): Long =
        (samples.toLong() * 1_000_000L) / sampleRate
}
