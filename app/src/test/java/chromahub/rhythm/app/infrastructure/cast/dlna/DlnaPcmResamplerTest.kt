/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.C
import androidx.media3.common.Format
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DlnaPcmResamplerTest {
    private fun format(rate: Int = 44_100, channels: Int = 2, encoding: Int = C.ENCODING_PCM_16BIT): Format =
        Format.Builder().setSampleRate(rate).setChannelCount(channels).setPcmEncoding(encoding).build()

    private fun shorts(vararg values: Short): ByteBuffer =
        ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putShort(it) }
            flip()
        }

    private fun outputShorts(bytes: ByteArray): List<Short> =
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { view ->
            List(view.remaining()) { view.get() }
        }

    @Test
    fun splitBuffersPreserveFractionalResamplingContinuity() {
        val samples = ShortArray(40) { index -> ((index * 811) - 15_000).toShort() }
        val wholeInput = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            samples.forEach { putShort(it) }
            flip()
        }
        val whole = DlnaPcmResampler().convert(wholeInput, format(channels = 1), 48_000)!!
        val split = DlnaPcmResampler()
        val first = split.convert(shorts(*samples.copyOfRange(0, 17)), format(channels = 1), 48_000)!!
        val second = split.convert(shorts(*samples.copyOfRange(17, samples.size)), format(channels = 1), 48_000)!!
        assertArrayEquals(whole, first + second)
    }

    @Test
    fun monoInputIsDuplicatedToStereo() {
        val result = DlnaPcmResampler().convert(
            shorts(Short.MIN_VALUE, 0, Short.MAX_VALUE),
            format(rate = 48_000, channels = 1),
            48_000
        )
        assertNotNull(result)
        assertEquals(listOf(Short.MIN_VALUE, Short.MIN_VALUE, 0, 0), outputShorts(result!!))
    }

    @Test
    fun supportsUnsignedEightBitAndSignedThirtyTwoBitPcm() {
        val pcm8 = ByteBuffer.allocate(3).apply {
            put(byteArrayOf(Byte.MIN_VALUE, 0, Byte.MAX_VALUE))
            flip()
        }
        val converted8 = DlnaPcmResampler().convert(
            pcm8, format(rate = 48_000, channels = 1, encoding = C.ENCODING_PCM_8BIT), 48_000
        )
        assertEquals(
            listOf(
                Short.MIN_VALUE, Short.MIN_VALUE,
                0, 0,
                DlnaPcm16Quantizer.quantize(127f / 128f),
                DlnaPcm16Quantizer.quantize(127f / 128f)
            ),
            outputShorts(converted8!!)
        )

        val pcm32 = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(Int.MIN_VALUE)
            putInt(0)
            putInt(Int.MAX_VALUE)
            flip()
        }
        val converted32 = DlnaPcmResampler().convert(
            pcm32, format(rate = 48_000, channels = 1, encoding = C.ENCODING_PCM_32BIT), 48_000
        )
        assertEquals(
            listOf(Short.MIN_VALUE, Short.MIN_VALUE, 0, 0, Short.MAX_VALUE, Short.MAX_VALUE),
            outputShorts(converted32!!)
        )
    }

    @Test
    fun downsamplesNinetySixKhzStereoToFortyEightKhzWithoutChannelSwap() {
        val input = shorts(
            1_000, -1_000,
            2_000, -2_000,
            3_000, -3_000,
            4_000, -4_000
        )
        val converted = DlnaPcmResampler().convert(
            input, format(rate = 96_000, channels = 2), 48_000
        )
        assertEquals(
            listOf(1_000, -1_000, 3_000, -3_000),
            outputShorts(converted!!).map { it.toInt() }
        )
    }

    @Test
    fun supportsPacked24BitAndFloatPcmAndSilencesNonFiniteFloatSamples() {
        val pcm24 = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(byteArrayOf(0x00, 0x00, 0x40, 0x00, 0x00, (-64).toByte()))
            put(byteArrayOf(0x00, 0x00, 0x20, 0x00, 0x00, (-32).toByte()))
            flip()
        }
        val converted24 = DlnaPcmResampler().convert(
            pcm24, format(rate = 48_000, encoding = C.ENCODING_PCM_24BIT), 48_000
        )
        assertNotNull(converted24)
        assertEquals(listOf(16_384, -16_384), outputShorts(converted24!!).map { it.toInt() })

        val floats = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(Float.NaN); putFloat(Float.POSITIVE_INFINITY)
            putFloat(0.5f); putFloat(-0.5f)
            putFloat(0.25f); putFloat(0.25f)
            flip()
        }
        val convertedFloat = DlnaPcmResampler().convert(
            floats, format(rate = 48_000, encoding = C.ENCODING_PCM_FLOAT), 48_000
        )
        assertEquals(listOf(0, 0, 16_384, -16_384), outputShorts(convertedFloat!!).map { it.toInt() })
    }

    @Test
    fun rejectsUnsupportedOrInvalidFormatsWithoutProducingPcm() {
        assertNull(DlnaPcmResampler().convert(shorts(1, 2), format(rate = 0), 48_000))
        assertNull(DlnaPcmResampler().convert(shorts(1, 2), format(encoding = C.ENCODING_INVALID), 48_000))
    }

    @Test
    fun resetDropsPreviousFrameAndFractionalPosition() {
        val resampler = DlnaPcmResampler()
        resampler.convert(shorts(100, 200, 300), format(rate = 44_100, channels = 1), 48_000)
        resampler.reset()
        val afterReset = resampler.convert(
            shorts(7_000, 8_000, 9_000), format(rate = 44_100, channels = 1), 48_000
        )
        val fresh = DlnaPcmResampler().convert(
            shorts(7_000, 8_000, 9_000), format(rate = 44_100, channels = 1), 48_000
        )
        assertArrayEquals(fresh!!, afterReset!!)
    }
}
