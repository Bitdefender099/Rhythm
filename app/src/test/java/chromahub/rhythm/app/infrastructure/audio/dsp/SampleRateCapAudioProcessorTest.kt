/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

@androidx.media3.common.util.UnstableApi
class SampleRateCapAudioProcessorTest {
    private fun processSine(frequencyHz: Double): Double {
        val inputRate = 96_000
        val outputRate = 48_000
        val frames = 8192
        val input = ByteBuffer.allocateDirect(frames * 2 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val sample = (0.5 * sin(2.0 * PI * frequencyHz * i / inputRate)).toFloat()
            input.putFloat(sample).putFloat(sample)
        }
        input.flip()

        val processor = SampleRateCapAudioProcessor().apply {
            setMaxSampleRateHz(outputRate)
            configure(AudioProcessor.AudioFormat(inputRate, 2, C.ENCODING_PCM_FLOAT))
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        val outputFrames = output.remaining() / (2 * Float.SIZE_BYTES)
        var sumSquares = 0.0
        var count = 0
        for (frame in 0 until outputFrames) {
            val left = output.getFloat().toDouble()
            output.getFloat()
            if (frame >= 256) {
                sumSquares += left * left
                count++
            }
        }
        processor.reset()
        return sqrt(sumSquares / count)
    }

    @Test
    fun downsamples96kTo48kWithFlatPassbandAndStrongUltrasonicRejection() {
        val passbandRms = processSine(1_000.0)
        val passbandDb = 20.0 * log10(passbandRms / (0.5 / sqrt(2.0)))
        assertTrue("1 kHz passband deviation was $passbandDb dB", kotlin.math.abs(passbandDb) <= 0.1)

        val stopbandRms = processSine(30_000.0)
        val stopbandDb = 20.0 * log10(stopbandRms / (0.5 / sqrt(2.0)))
        assertTrue("30 kHz stopband level was $stopbandDb dB", stopbandDb < -60.0)
    }
}
