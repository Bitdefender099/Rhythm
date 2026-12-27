/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier-License: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import chromahub.rhythm.app.infrastructure.audio.dsp.PeakLimiter

/**
 * Stereo mid-side widening followed by a stateful sample-peak limiter.
 * The widening stage remains linear; no soft clipping is applied.
 */
@OptIn(UnstableApi::class)
class RhythmSpatializationProcessor : RhythmAudioProcessor() {

    companion object {
        private const val TAG = "RhythmSpatialization"
    }

    @Volatile
    private var parentProcessor: RhythmSpatializationProcessor? = null

    @Volatile
    private var strength: Short = 0

    @Volatile
    private var enabled: Boolean = false

    private val limiter = PeakLimiter()

    fun setParent(parent: RhythmSpatializationProcessor?) {
        parentProcessor = parent
    }

    fun setEnabled(enable: Boolean) {
        Log.d(TAG, "Spatialization enabled: $enable")
        enabled = enable
        if (!enable) limiter.reset()
    }

    fun setStrength(strength: Short) {
        this.strength = strength.coerceIn(0, 1000)
        Log.d(TAG, "Spatialization strength set to: ${this.strength}")
    }

    fun getStrength(): Short = parentProcessor?.getStrength() ?: strength

    override fun isEnabled(): Boolean = parentProcessor?.isEnabled() ?: enabled

    override fun isBypassed(): Boolean =
        !isEnabled() || getStrength() == 0.toShort() || channelCount != 2

    fun isAvailable(): Boolean = channelCount == 2

    override fun flush() {
        super.flush()
        limiter.reset()
    }

    override fun processSamples(samples: ShortArray, sampleCount: Int) {
        if (isBypassed()) return
        val count = sampleCount.coerceIn(0, samples.size)
        val doubles = acquireDoubleArray(count)
        try {
            for (i in 0 until count) doubles[i] = samples[i] / 32768.0
            processDoubleSamples(doubles, count)
            for (i in 0 until count) {
                samples[i] = (doubles[i].coerceIn(-1.0, 1.0) * 32767.0)
                    .toInt().coerceIn(-32768, 32767).toShort()
            }
        } finally {
            releaseDoubleArray(doubles)
        }
    }

    override fun processDoubleSamples(samples: DoubleArray, sampleCount: Int) {
        if (isBypassed()) return

        val count = sampleCount.coerceIn(0, samples.size)
        val width = 1.0 + 0.8 * getStrength().toDouble() / 1000.0

        var i = 0
        while (i + 1 < count) {
            val left = samples[i].takeIf { it.isFinite() } ?: 0.0
            val right = samples[i + 1].takeIf { it.isFinite() } ?: 0.0
            val mid = (left + right) * 0.5
            val wideSide = ((left - right) * 0.5) * width
            samples[i] = mid + wideSide
            samples[i + 1] = mid - wideSide
            i += 2
        }

        limiter.process(samples, count, 2, sampleRate)
    }
}
