/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Transparent tee placed at the very end of Media3's AudioProcessorChain.
 * It copies the final post-DSP/post-Sonic PCM into the DLNA bridge while
 * passing the exact same PCM bytes downstream to the normal AudioSink.
 */
class DlnaPcmTapAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var pcmFormat: Format? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        pcmFormat = Format.Builder()
            .setSampleRate(inputAudioFormat.sampleRate)
            .setChannelCount(inputAudioFormat.channelCount)
            .setPcmEncoding(inputAudioFormat.encoding)
            .build()
        pcmFormat?.let(DlnaPcmStreamServer::onSinkConfigured)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val format = pcmFormat
        if (DlnaPcmStreamServer.isActive && format != null && inputBuffer.hasRemaining()) {
            DlnaPcmStreamServer.capture(
                inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN),
                format
            )
        }

        val output = replaceOutputBuffer(inputBuffer.remaining())
        output.put(inputBuffer)
        output.flip()
    }

    override fun onFlush() = Unit

    override fun onReset() {
        pcmFormat = null
    }
}
