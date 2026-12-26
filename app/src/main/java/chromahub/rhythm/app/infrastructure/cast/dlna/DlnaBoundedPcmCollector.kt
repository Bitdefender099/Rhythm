/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.C
import androidx.media3.common.Format
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Collects one complete master-deck post-DSP PCM16 stereo track.
 * Overflow, format changes, empty input, and incomplete streams always retain live streaming.
 */
internal class DlnaBoundedPcmCollector(
    private val maxBytes: Int = DlnaBoundedWavResource.DEFAULT_MAX_PCM_BYTES,
    private val publish: (ByteArray, Int) -> Boolean,
    private val fallback: () -> Unit
) {
    private var collecting = false
    private var invalid = false
    private var sampleRate = 0
    private var byteCount = 0
    private val chunks = ArrayList<ByteArray>()

    @Synchronized fun begin() {
        chunks.clear()
        byteCount = 0
        sampleRate = 0
        invalid = maxBytes <= 0
        collecting = true
        fallback()
    }

    @Synchronized fun append(buffer: ByteBuffer, format: Format): Boolean {
        if (!collecting || invalid || !buffer.hasRemaining()) return false
        if (format.sampleRate !in setOf(44_100, 48_000) ||
            format.channelCount != 2 || format.pcmEncoding != C.ENCODING_PCM_16BIT ||
            (sampleRate != 0 && sampleRate != format.sampleRate)
        ) {
            invalidate()
            return false
        }
        val source = buffer.duplicate()
        val size = source.remaining()
        if (size % 4 != 0 || byteCount.toLong() + size > maxBytes.toLong()) {
            invalidate()
            return false
        }
        val bytes = ByteArray(size)
        source.get(bytes)
        if (sampleRate == 0) sampleRate = format.sampleRate
        chunks += bytes
        byteCount += size
        return true
    }

    @Synchronized fun complete(): Boolean {
        if (!collecting || invalid || byteCount == 0 || byteCount % 4 != 0) {
            collecting = false
            invalidate()
            fallback()
            return false
        }
        val pcm = ByteArrayOutputStream(byteCount).also { out ->
            chunks.forEach { out.write(it) }
        }.toByteArray()
        collecting = false
        chunks.clear()
        val published = publish(pcm, sampleRate)
        if (!published) fallback()
        return published
    }

    @Synchronized fun cancel() {
        collecting = false
        invalidate()
        fallback()
    }

    private fun invalidate() {
        invalid = true
        chunks.clear()
        byteCount = 0
        sampleRate = 0
    }
}

/** Playback lifecycle facade used by the master player's transition/end callbacks. */
internal object DlnaBoundedPcmCapture {
    private val collector = DlnaBoundedPcmCollector(
        publish = { pcm, rate -> DlnaPcmStreamServer.publishBoundedWav(pcm, rate) },
        fallback = { DlnaPcmStreamServer.clearBoundedWav() }
    )

    fun beginTrack() = collector.begin()
    fun appendPostDsp(buffer: ByteBuffer, format: Format): Boolean = collector.append(buffer, format)
    fun completeTrack(): Boolean = collector.complete()
    fun cancelTrack() = collector.cancel()
}
