/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.C
import androidx.media3.common.Format
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Stateful linear PCM resampler used by the DLNA worker.
 *
 * Keeps the previous source frame so fractional resampling positions remain continuous
 * across Media3 buffer boundaries. Output is always interleaved stereo PCM16 little-endian.
 */
internal class DlnaPcmResampler {
    private var position = 0.0
    private var previousLeft = 0f
    private var previousRight = 0f
    private var hasPreviousFrame = false

    fun reset() {
        position = 0.0
        previousLeft = 0f
        previousRight = 0f
        hasPreviousFrame = false
    }

    fun convert(buffer: ByteBuffer, format: Format, outputRate: Int): ByteArray? {
        val channels = format.channelCount
        val encoding = format.pcmEncoding
        if (channels <= 0 || format.sampleRate <= 0 || outputRate <= 0) return null
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> return null
        }
        val source = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = channels * bytesPerSample
        val frameCount = source.remaining() / frameBytes
        if (frameCount <= 0) return ByteArray(0)

        val ratio = format.sampleRate.toDouble() / outputRate.toDouble()
        val capacityFrames = (frameCount / ratio + 2.0).toInt().coerceAtLeast(2)
        val output = ByteBuffer.allocate(capacityFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = position
        while (
            cursor < frameCount - 1 ||
            (cursor <= frameCount - 1.0 && cursor >= frameCount - 1.0 && cursor.isFinite()) ||
            (cursor < 0.0 && hasPreviousFrame)
        ) {
            val leftA: Float
            val rightA: Float
            val leftB: Float
            val rightB: Float
            val fraction: Float
            if (cursor < 0.0 && hasPreviousFrame) {
                leftA = previousLeft
                rightA = previousRight
                leftB = sample(source, 0, 0, channels, bytesPerSample, encoding)
                rightB = sample(source, 0, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
                fraction = (cursor + 1.0).toFloat().coerceIn(0f, 1f)
            } else {
                val base = floor(cursor).toInt().coerceIn(0, frameCount - 2)
                val next = base + 1
                fraction = (cursor - base).toFloat()
                leftA = sample(source, base, 0, channels, bytesPerSample, encoding)
                rightA = sample(source, base, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
                leftB = sample(source, next, 0, channels, bytesPerSample, encoding)
                rightB = sample(source, next, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
            }
            output.putShort(DlnaPcm16Quantizer.quantize(leftA + (leftB - leftA) * fraction))
            output.putShort(DlnaPcm16Quantizer.quantize(rightA + (rightB - rightA) * fraction))
            cursor += ratio
        }
        position = cursor - frameCount
        previousLeft = sample(source, frameCount - 1, 0, channels, bytesPerSample, encoding)
        previousRight = sample(source, frameCount - 1, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
        hasPreviousFrame = true

        return ByteArray(output.position()).also { bytes ->
            output.flip()
            output.get(bytes)
        }
    }

    private fun sample(
        buffer: ByteBuffer,
        frame: Int,
        channel: Int,
        channels: Int,
        bytesPerSample: Int,
        encoding: Int
    ): Float {
        val offset = buffer.position() + frame * channels * bytesPerSample + channel * bytesPerSample
        return when (encoding) {
            C.ENCODING_PCM_8BIT -> ((buffer.get(offset).toInt() and 0xff) - 128) / 128f
            C.ENCODING_PCM_16BIT -> buffer.getShort(offset) / 32768f
            C.ENCODING_PCM_24BIT -> {
                val b0 = buffer.get(offset).toInt() and 0xff
                val b1 = buffer.get(offset + 1).toInt() and 0xff
                val b2 = buffer.get(offset + 2).toInt()
                val value = (b2 shl 16) or (b1 shl 8) or b0
                (if (value and 0x800000 != 0) value or -0x1000000 else value) / 8_388_608f
            }
            C.ENCODING_PCM_32BIT -> buffer.getInt(offset) / 2_147_483_648f
            C.ENCODING_PCM_FLOAT -> buffer.getFloat(offset).takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
            else -> 0f
        }
    }
}
