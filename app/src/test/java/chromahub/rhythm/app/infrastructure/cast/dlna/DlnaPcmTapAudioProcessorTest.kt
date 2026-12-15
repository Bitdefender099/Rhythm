/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaPcmTapAudioProcessorTest {
    @Test
    fun passesPcmThroughUnchangedAndConsumesInputView() {
        val processor = DlnaPcmTapAudioProcessor()
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))

        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(1_234)
        input.putShort((-2_345).toShort())
        input.putShort(32_000)
        input.putShort((-32_000).toShort())
        input.flip()

        processor.queueInput(input)

        assertEquals(input.limit(), input.position())
        val output = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, output.remaining())
        assertEquals(1_234.toShort(), output.short)
        assertEquals((-2_345).toShort(), output.short)
        assertEquals(32_000.toShort(), output.short)
        assertEquals((-32_000).toShort(), output.short)
    }

    @Test
    fun reportsEndOfStreamOnlyAfterForwardedOutputIsConsumed() {
        val processor = DlnaPcmTapAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))

        val input = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        input.putInt(0x12345678)
        input.flip()
        processor.queueInput(input)
        processor.queueEndOfStream()

        assertFalse(processor.isEnded())
        val output = processor.getOutput()
        output.position(output.limit())
        assertTrue(processor.isEnded())
    }

    @Test
    fun resetReturnsProcessorToInactiveState() {
        val processor = DlnaPcmTapAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertTrue(processor.isActive())

        processor.reset()

        assertFalse(processor.isActive())
        assertTrue(processor.isEnded())
    }
}
