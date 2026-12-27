/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import chromahub.rhythm.app.infrastructure.audio.dsp.PeakLimiter
import chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter
import chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType
import chromahub.rhythm.app.infrastructure.audio.peq.PeqMath

/**
 * RBJ low-shelf bass enhancement with per-channel transposed direct-form-II state.
 * The final sample-peak limiter owns output ceiling control; no nonlinear soft clip is used.
 */
@OptIn(UnstableApi::class)
class RhythmBassBoostProcessor : RhythmAudioProcessor() {

    companion object {
        private const val TAG = "RhythmBassBoost"
    }

    @Volatile
    private var parentProcessor: RhythmBassBoostProcessor? = null

    @Volatile
    private var strength: Short = 0

    @Volatile
    private var enabled: Boolean = false

    private val limiter = PeakLimiter()
    private var z1 = DoubleArray(2)
    private var z2 = DoubleArray(2)

    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var coefficientStrength: Short = -1
    private var coefficientSampleRate = -1

    fun setParent(parent: RhythmBassBoostProcessor?) {
        parentProcessor = parent
    }

    fun setEnabled(enable: Boolean) {
        Log.d(TAG, "Bass boost enabled: $enable")
        enabled = enable
        if (!enable) resetDspState()
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val outputFormat = super.configure(inputAudioFormat)
        z1 = DoubleArray(inputAudioFormat.channelCount.coerceAtLeast(1))
        z2 = DoubleArray(inputAudioFormat.channelCount.coerceAtLeast(1))
        coefficientSampleRate = -1
        updateCoefficients(getStrength())
        limiter.reset()
        return outputFormat
    }

    override fun flush() {
        super.flush()
        onProcessorFlushed()
        Log.d(TAG, "flush() - shelf state and limiter reset")
    }

    fun onProcessorFlushed() {
        resetDspState()
    }

    private fun resetDspState() {
        z1.fill(0.0)
        z2.fill(0.0)
        limiter.reset()
    }

    fun setStrength(strength: Short) {
        this.strength = strength.coerceIn(0, 1000)
        Log.d(TAG, "Bass boost strength set to: ${this.strength}")
    }

    fun getStrength(): Short = parentProcessor?.getStrength() ?: strength

    override fun isEnabled(): Boolean = parentProcessor?.isEnabled() ?: enabled

    override fun isBypassed(): Boolean = !isEnabled() || getStrength() == 0.toShort()

    private fun updateCoefficients(currentStrength: Short) {
        val rate = sampleRate.coerceAtLeast(8_000)
        if (coefficientStrength == currentStrength && coefficientSampleRate == rate) return

        val filter = PeqFilter(
            type = PeqFilterType.LOW_SHELF,
            frequencyHz = 100.0,
            gainDb = 9.0 * currentStrength.toDouble() / 1000.0,
            q = 0.707
        )
        val coefficients = PeqMath.coefficients(filter, rate.toDouble())
        b0 = coefficients[0]
        b1 = coefficients[1]
        b2 = coefficients[2]
        a1 = coefficients[3]
        a2 = coefficients[4]
        coefficientStrength = currentStrength
        coefficientSampleRate = rate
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
        updateCoefficients(getStrength())
        val channels = channelCount.coerceAtLeast(1)
        if (z1.size != channels) {
            z1 = DoubleArray(channels)
            z2 = DoubleArray(channels)
        }

        var i = 0
        while (i + channels <= count) {
            for (channel in 0 until channels) {
                val index = i + channel
                val input = samples[index].takeIf { it.isFinite() } ?: 0.0
                // Transposed direct form II.
                val output = b0 * input + z1[channel]
                z1[channel] = b1 * input - a1 * output + z2[channel]
                z2[channel] = b2 * input - a2 * output
                samples[index] = output
            }
            i += channels
        }

        limiter.process(samples, count, channels, sampleRate)
    }
}
