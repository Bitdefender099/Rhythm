/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.dsp

import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Software Double-precision Catmull-Rom cubic resampler enforcing the user's maximum sample rate
 * ceiling (`sampleRateCapHz`, e.g., 48 kHz / 96 kHz / 192 kHz) to prevent choppy Android mixer
 * resampling or incompatible DAC rates. Returns `AudioFormat.NOT_SET` when the cap is disabled
 * (`<= 0`) or the stream is already within the ceiling.
 */
@OptIn(UnstableApi::class)
class SampleRateCapAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var maxSampleRateHz: Int = 0

    @Volatile
    private var parentProcessor: SampleRateCapAudioProcessor? = null

    private var table = emptyArray<DoubleArray>()
    private var buf = DoubleArray(0)
    private var held = 0
    private var pos = 0.0
    private var step = 1.0
    private var half = 32
    private var out = DoubleArray(0)
    private var channels = 2
    private val dither = TpdfDitherState()

    fun setParent(parent: SampleRateCapAudioProcessor?) {
        this.parentProcessor = parent
    }

    fun setMaxSampleRateHz(capHz: Int) {
        this.maxSampleRateHz = capHz.coerceAtLeast(0)
    }

    fun getMaxSampleRateHz(): Int = parentProcessor?.getMaxSampleRateHz() ?: maxSampleRateHz

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!RhythmDoubleDspPipeline.isSupportedEncoding(inputAudioFormat.encoding))
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        val cap = getMaxSampleRateHz()
        if (cap <= 0 || inputAudioFormat.sampleRate <= cap)
            return AudioProcessor.AudioFormat.NOT_SET
        channels = inputAudioFormat.channelCount
        step = inputAudioFormat.sampleRate.toDouble() / cap
        half = (32 * step).toInt().coerceIn(32, 128)
        val fc = 0.47 / step
        table = Array(513) { p ->
            val row = DoubleArray(2 * half) { k ->
                val x = k - (half - 1) - p / 512.0
                val u = (x + half) / (2.0 * half)
                val w = 0.35875 - 0.48829 * kotlin.math.cos(2 * Math.PI * u) +
                    0.14128 * kotlin.math.cos(4 * Math.PI * u) -
                    0.01168 * kotlin.math.cos(6 * Math.PI * u)
                val a = 2 * Math.PI * fc * x
                (if (kotlin.math.abs(a) < 1e-9) 1.0 else kotlin.math.sin(a) / a) * 2 * fc * w
            }
            val sum = row.sum()
            DoubleArray(row.size) { row[it] / sum }
        }
        return AudioProcessor.AudioFormat(cap, channels, inputAudioFormat.encoding)
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        buf = DoubleArray(8192 * channels)
        held = half - 1
        pos = (half - 1).toDouble()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (frames <= 0) return
        val incoming = DoubleArray(frames * channels)
        RhythmDoubleDspPipeline.readToDoubles(inputBuffer, inputAudioFormat.encoding, incoming)
        if (buf.size < (held + frames) * channels) buf = buf.copyOf((held + frames) * channels * 2)
        incoming.copyInto(buf, held * channels)
        held += frames
        val max = ((held / step).toInt() + 2) * channels
        if (out.size < max) out = DoubleArray(max)
        var n = 0
        while (pos.toInt() + half < held) {
            val i = pos.toInt()
            val phase = (pos - i) * 512
            val p = phase.toInt().coerceAtMost(511)
            val mix = phase - p
            val a = table[p]
            val b = table[p + 1]
            val start = i - (half - 1)
            for (c in 0 until channels) {
                var y = 0.0
                for (k in a.indices)
                    y += buf[(start + k) * channels + c] * (a[k] + (b[k] - a[k]) * mix)
                out[n++] = y.coerceIn(-1.0, 1.0)
            }
            pos += step
        }
        val drop = minOf(pos.toInt() - (half - 1), held)
        if (drop > 0) {
            buf.copyInto(buf, 0, drop * channels, held * channels)
            held -= drop
            pos -= drop
        }
        val result = replaceOutputBuffer(n / channels * outputAudioFormat.bytesPerFrame)
        RhythmDoubleDspPipeline.writeFromDoubles(
            out, n, inputAudioFormat.encoding, result,
            if (inputAudioFormat.encoding == androidx.media3.common.C.ENCODING_PCM_16BIT) dither else null
        )
        result.flip()
    }
}
