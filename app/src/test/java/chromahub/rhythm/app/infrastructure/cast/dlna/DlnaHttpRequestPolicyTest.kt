/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaHttpRequestPolicyTest {
    @Test fun liveResourcePathMatchesNegotiatedContainer() {
        assertEquals("/rhythm/live.wav", liveResourcePath(false))
        assertEquals("/rhythm/live.l16", liveResourcePath(true))
    }

    @Test fun routesUsingPathWithoutQueryOrFragment() {
        val request = requireNotNull(DlnaHttpRequestPolicy.parse("GET /rhythm/live.wav?range=no HTTP/1.1"))
        assertEquals("/rhythm/live.wav", request.path)
        assertEquals("/rhythm/live.wav?range=no", request.target)
    }

    @Test fun chunkedIsEnabledOnlyForHttp11() {
        assertTrue(DlnaHttpRequestPolicy.allowsChunked("HTTP/1.1"))
        assertFalse(DlnaHttpRequestPolicy.allowsChunked("HTTP/1.0"))
        assertFalse(DlnaHttpRequestPolicy.allowsChunked("HTTP/2.0"))
    }

    @Test fun chunkedDecisionIsPerRequestAndNeverUsedForHeadOrHttp10() {
        assertTrue(DlnaHttpRequestPolicy.shouldUseChunked("GET", "HTTP/1.1", DlnaAdaptiveLearning.CHUNKED))
        assertFalse(DlnaHttpRequestPolicy.shouldUseChunked("GET", "HTTP/1.0", DlnaAdaptiveLearning.CHUNKED))
        assertFalse(DlnaHttpRequestPolicy.shouldUseChunked("HEAD", "HTTP/1.1", DlnaAdaptiveLearning.CHUNKED))
        assertFalse(DlnaHttpRequestPolicy.shouldUseChunked("GET", "HTTP/1.1", DlnaAdaptiveLearning.CLOSE_DELIMITED))
    }

    @Test fun responseFramingMatchesNegotiatedTransferMethod() {
        val chunked = DlnaHttpRequestPolicy.responseFraming(
            "GET", "HTTP/1.1", DlnaAdaptiveLearning.CHUNKED, 1234L
        )
        assertTrue(chunked.chunked)
        assertEquals(null, chunked.contentLength)

        val fixedLength = DlnaHttpRequestPolicy.responseFraming(
            "GET", "HTTP/1.0", DlnaAdaptiveLearning.CHUNKED, 1234L
        )
        assertFalse(fixedLength.chunked)
        assertEquals(1234L, fixedLength.contentLength)
        assertFalse(fixedLength.closeDelimited)

        val closeDelimited = DlnaHttpRequestPolicy.responseFraming(
            "GET", "HTTP/1.1", DlnaAdaptiveLearning.CLOSE_DELIMITED, 1234L
        )
        assertFalse(closeDelimited.chunked)
        assertEquals(null, closeDelimited.contentLength)
        assertTrue(closeDelimited.closeDelimited)

        val head = DlnaHttpRequestPolicy.responseFraming(
            "HEAD", "HTTP/1.1", DlnaAdaptiveLearning.CHUNKED, 1234L
        )
        assertFalse(head.chunked)
        assertEquals(1234L, head.contentLength)
        assertFalse(head.closeDelimited)
    }

    @Test fun malformedOrUnsupportedRequestLineIsRejected() {
        assertEquals(null, DlnaHttpRequestPolicy.parse("GET /rhythm/live.wav"))
        assertEquals(null, DlnaHttpRequestPolicy.parse("GET /rhythm/live.wav HTTP/2.0"))
    }

    @Test fun probeAndPlaybackGetsHaveIndependentBuffers() {
        val sessions = DlnaStreamSessions<String, String>()
        assertTrue(sessions.putIfAbsent("probe", "probe-buffer"))
        assertTrue(sessions.putIfAbsent("play", "play-buffer"))
        assertEquals(2, sessions.size)
        assertTrue(sessions.remove("probe", "probe-buffer"))
        assertTrue(sessions.containsKey("play"))
        assertEquals(listOf("play-buffer"), sessions.values())
    }

    @Test fun reconnectCannotReplaceOrRemoveHealthySession() {
        val sessions = DlnaStreamSessions<String, String>()
        assertTrue(sessions.putIfAbsent("healthy", "healthy-buffer"))
        assertTrue(sessions.putIfAbsent("reconnect", "reconnect-buffer"))
        assertFalse(sessions.putIfAbsent("healthy", "replacement-buffer"))
        assertTrue(sessions.remove("reconnect", "reconnect-buffer"))
        assertEquals("healthy-buffer", sessions.values().single())
    }
}
