/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import chromahub.rhythm.app.infrastructure.audio.AudioReactiveMeter

/**
 * Zero-copy tee at the end of Media3's processor chain, after Rhythm DSP and Sonic.
 * When DLNA is active it makes a bounded, non-blocking copy for the network worker;
 * normal local playback receives the original buffer unchanged.
 */
class DlnaPcmTapAudioProcessor(
    captureBoundedWav: Boolean = false
) : AudioProcessor {
    @Volatile private var captureBoundedWavForMaster = captureBoundedWav

    fun setCaptureBoundedWav(enabled: Boolean) {
        captureBoundedWavForMaster = enabled
    }
    private var inputFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var pcmFormat: Format? = null
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        pcmFormat = Format.Builder()
            .setSampleRate(inputAudioFormat.sampleRate)
            .setChannelCount(inputAudioFormat.channelCount)
            .setPcmEncoding(inputAudioFormat.encoding)
            .build()
        pcmFormat?.let(DlnaPcmStreamServer::onSinkConfigured)
        return inputAudioFormat
    }

    override fun isActive(): Boolean = inputFormat != AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val format = pcmFormat
        if (format != null && inputBuffer.hasRemaining()) {
            AudioReactiveMeter.publishPcm(inputBuffer, format.pcmEncoding)
        }
        if (DlnaPcmStreamServer.isActive && format != null && inputBuffer.hasRemaining()) {
            val postDsp = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            if (captureBoundedWavForMaster) DlnaBoundedPcmCapture.appendPostDsp(postDsp.duplicate(), format)
            DlnaPcmStreamServer.capturePostDsp(postDsp, format)
        }
        // Forward a zero-copy slice and consume the input view as required by Media3's
        // AudioProcessor contract. The downstream processor advances the shared storage view.
        val output = inputBuffer.slice().order(inputBuffer.order())
        inputBuffer.position(inputBuffer.limit())
        outputBuffer = output
    }

    override fun getOutput(): ByteBuffer {
        val output = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return output
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun isEnded(): Boolean = inputEnded && !outputBuffer.hasRemaining()

    override fun flush() {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
    }

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        flush()
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        pcmFormat = null
    }
}
