/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Immutable, memory-bounded finite WAV representation for post-DSP PCM.
 *
 * The caller must supply the finalized PCM bytes from the active processing chain. This class
 * never guesses duration or pads a live stream: RIFF/data sizes are derived from the exact payload.
 */
internal class DlnaBoundedWavResource private constructor(
    private val pcm: ByteArray,
    val sampleRate: Int
) {
    val contentLength: Long get() = HEADER_BYTES.toLong() + pcm.size

    fun header(): ByteArray = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt((contentLength - 8L).toInt())
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1.toShort())
        putShort(2.toShort())
        putInt(sampleRate)
        putInt(sampleRate * 4)
        putShort(4.toShort())
        putShort(16.toShort())
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(pcm.size)
    }.array()

    /** Returns exactly [start, endExclusive) from the complete WAV entity. */
    fun read(start: Long = 0L, endExclusive: Long = contentLength): ByteArray {
        require(start >= 0L && endExclusive >= start && endExclusive <= contentLength)
        val count = (endExclusive - start).toInt()
        if (count == 0) return ByteArray(0)
        val result = ByteArray(count)
        val header = header()
        var destination = 0
        var cursor = start
        if (cursor < HEADER_BYTES) {
            val fromHeader = minOf(count.toLong(), HEADER_BYTES - cursor).toInt()
            System.arraycopy(header, cursor.toInt(), result, destination, fromHeader)
            destination += fromHeader
            cursor += fromHeader
        }
        if (destination < count) {
            val pcmOffset = (cursor - HEADER_BYTES).toInt()
            System.arraycopy(pcm, pcmOffset, result, destination, count - destination)
        }
        return result
    }

    data class ByteRange(val start: Long, val endInclusive: Long) {
        val length: Long get() = endInclusive - start + 1L
        val endExclusive: Long get() = endInclusive + 1L
    }

    companion object {
        const val HEADER_BYTES = 44
        const val DEFAULT_MAX_PCM_BYTES = 32 * 1024 * 1024

        fun create(
            finalizedPcm16Stereo: ByteArray,
            sampleRate: Int,
            maxPcmBytes: Int = DEFAULT_MAX_PCM_BYTES
        ): DlnaBoundedWavResource? {
            if (sampleRate !in setOf(44_100, 48_000)) return null
            if (maxPcmBytes <= 0 || finalizedPcm16Stereo.size > maxPcmBytes) return null
            if (finalizedPcm16Stereo.size % 4 != 0) return null
            if (finalizedPcm16Stereo.size.toLong() + HEADER_BYTES - 8L > 0xFFFF_FFFFL) return null
            return DlnaBoundedWavResource(finalizedPcm16Stereo.copyOf(), sampleRate)
        }

        /** Parses a single RFC 7233 byte range; null means unsatisfiable or unsupported. */
        fun parseRange(value: String?, totalLength: Long): ByteRange? {
            if (value.isNullOrBlank() || totalLength <= 0L) return null
            val match = Regex("^bytes=(\\d*)-(\\d*)$", RegexOption.IGNORE_CASE).matchEntire(value.trim())
                ?: return null
            val first = match.groupValues[1]
            val last = match.groupValues[2]
            if (first.isEmpty() && last.isEmpty()) return null
            return if (first.isEmpty()) {
                val suffix = last.toLongOrNull()?.takeIf { it > 0L } ?: return null
                val length = minOf(suffix, totalLength)
                ByteRange(totalLength - length, totalLength - 1L)
            } else {
                val start = first.toLongOrNull() ?: return null
                if (start >= totalLength) return null
                val requestedEnd = if (last.isEmpty()) totalLength - 1L else last.toLongOrNull() ?: return null
                if (requestedEnd < start) return null
                ByteRange(start, minOf(requestedEnd, totalLength - 1L))
            }
        }
    }
}
