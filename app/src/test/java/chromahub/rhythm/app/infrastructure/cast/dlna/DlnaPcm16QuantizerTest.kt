/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import org.junit.Assert.assertEquals
import org.junit.Test

class DlnaPcm16QuantizerTest {
    @Test
    fun mapsBothFullScaleEndpointsWithoutOverflow() {
        assertEquals(Short.MIN_VALUE, DlnaPcm16Quantizer.quantize(-1f))
        assertEquals(Short.MAX_VALUE, DlnaPcm16Quantizer.quantize(1f))
    }

    @Test
    fun roundsRatherThanTruncatesSmallPositiveSamples() {
        assertEquals(1, DlnaPcm16Quantizer.quantize(1f / 32768f).toInt())
        assertEquals(-1, DlnaPcm16Quantizer.quantize(-1f / 32768f).toInt())
    }

    @Test
    fun clampsOutOfRangeAndSilencesNonFiniteSamples() {
        assertEquals(Short.MAX_VALUE, DlnaPcm16Quantizer.quantize(1.5f))
        assertEquals(Short.MIN_VALUE, DlnaPcm16Quantizer.quantize(-1.5f))
        assertEquals(0, DlnaPcm16Quantizer.quantize(Float.NaN).toInt())
        assertEquals(0, DlnaPcm16Quantizer.quantize(Float.POSITIVE_INFINITY).toInt())
    }
}
