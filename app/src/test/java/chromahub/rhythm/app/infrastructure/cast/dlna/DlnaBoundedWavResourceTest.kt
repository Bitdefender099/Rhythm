/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import androidx.media3.common.C
import androidx.media3.common.Format
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DlnaBoundedWavResourceTest {
    @Test fun writesExactRiffAndDataLengths() {
        val pcm = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val wav = requireNotNull(DlnaBoundedWavResource.create(pcm, 48_000))
        val header = ByteBuffer.wrap(wav.header()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(52L, wav.contentLength)
        header.position(4)
        assertEquals(44, header.int)
        header.position(40)
        assertEquals(8, header.int)
        assertArrayEquals(pcm, wav.read(44, 52))
    }

    @Test fun readsWholeEntityAndHeaderBoundaryRangesExactly() {
        val wav = requireNotNull(DlnaBoundedWavResource.create(ByteArray(8) { it.toByte() }, 44_100))
        val all = wav.read()
        assertEquals(52, all.size)
        assertArrayEquals(wav.header(), all.copyOfRange(0, 44))
        assertArrayEquals(ByteArray(8) { it.toByte() }, all.copyOfRange(44, 52))
        assertArrayEquals(all.copyOfRange(40, 49), wav.read(40, 49))
    }

    @Test fun parsesClosedOpenAndSuffixRanges() {
        val total = 100L
        assertEquals(DlnaBoundedWavResource.ByteRange(10, 19), DlnaBoundedWavResource.parseRange("bytes=10-19", total))
        assertEquals(DlnaBoundedWavResource.ByteRange(90, 99), DlnaBoundedWavResource.parseRange("bytes=90-", total))
        assertEquals(DlnaBoundedWavResource.ByteRange(90, 99), DlnaBoundedWavResource.parseRange("bytes=-10", total))
        assertEquals(DlnaBoundedWavResource.ByteRange(0, 99), DlnaBoundedWavResource.parseRange("bytes=-200", total))
    }

    @Test fun rejectsUnsatisfiableRangesAndUnsafePayloads() {
        assertNull(DlnaBoundedWavResource.parseRange("bytes=100-", 100))
        assertNull(DlnaBoundedWavResource.parseRange("bytes=20-10", 100))
        assertNull(DlnaBoundedWavResource.parseRange("bytes=abc-def", 100))
        assertNull(DlnaBoundedWavResource.create(ByteArray(5), 48_000))
        assertNull(DlnaBoundedWavResource.create(ByteArray(8), 48_000, maxPcmBytes = 4))
        assertNull(DlnaBoundedWavResource.create(ByteArray(8), 96_000))
    }

    private fun pcmFormat(rate: Int = 48_000) = Format.Builder()
        .setSampleRate(rate).setChannelCount(2).setPcmEncoding(C.ENCODING_PCM_16BIT).build()

    @Test fun emptyOrIncompleteCaptureKeepsLiveFallbackWithoutPublishing() {
        var published = 0
        var fallback = 0
        val capture = DlnaBoundedPcmCollector(
            publish = { _, _ -> published++; true },
            fallback = { fallback++ }
        )
        capture.begin()
        assertFalse(capture.complete())
        capture.begin()
        assertTrue(capture.append(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), pcmFormat()))
        capture.cancel()
        assertFalse(capture.complete())
        assertEquals(0, published)
        assertTrue(fallback >= 2)
    }

    @Test fun completedBoundedCapturePublishesOnlyCompletePcm() {
        var published: ByteArray? = null
        var publishedRate = 0
        var fallback = 0
        val capture = DlnaBoundedPcmCollector(
            maxBytes = 8,
            publish = { bytes, rate -> published = bytes; publishedRate = rate; true },
            fallback = { fallback++ }
        )
        capture.begin()
        assertTrue(capture.append(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), pcmFormat()))
        assertTrue(capture.append(ByteBuffer.wrap(byteArrayOf(5, 6, 7, 8)), pcmFormat()))
        assertTrue(capture.complete())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), published)
        assertEquals(48_000, publishedRate)
        assertEquals(1, fallback)
    }

    @Test fun overflowOrFormatChangeFallsBackWithoutPublishing() {
        var published = 0
        var fallback = 0
        val capture = DlnaBoundedPcmCollector(
            maxBytes = 4,
            publish = { _, _ -> published++; true },
            fallback = { fallback++ }
        )
        capture.begin()
        assertFalse(capture.append(ByteBuffer.wrap(ByteArray(8)), pcmFormat()))
        assertFalse(capture.complete())
        assertEquals(0, published)
        assertTrue(fallback >= 2)
    }
}
