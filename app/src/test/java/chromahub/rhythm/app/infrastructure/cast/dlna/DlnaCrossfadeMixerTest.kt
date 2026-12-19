/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCrossfadeMixerTest {
    private fun frame(timestampUs: Long, samples: ShortArray, rate: Int = 48_000) =
        DlnaCrossfadeMixer.PcmFrame(timestampUs, rate, 1, samples)

    @Test fun singleDeckPassthroughRetainsSamplesAndAppliesGain() {
        val source = frame(1_000_000L, shortArrayOf(100, -200, 30))
        val result = DlnaCrossfadeMixer.mix(source, null, 0.5f, 0f)
        assertFalse(result.usedSecondary)
        assertEquals(source.timestampUs, result.timestampUs)
        assertArrayEquals(shortArrayOf(50, -100, 15), result.samples)
    }

    @Test fun alignedDecksAreMixedAtTimestampOverlapWithExplicitGains() {
        val a = frame(1_000_000L, shortArrayOf(10_000, 10_000, 10_000, 10_000))
        val b = frame(1_000_020L, shortArrayOf(20_000, 20_000, 20_000))
        val result = DlnaCrossfadeMixer.mix(a, b, 0.5f, 0.5f, toleranceUs = 1L)
        assertTrue(result.usedSecondary)
        assertEquals(1_000_020L, result.timestampUs)
        assertArrayEquals(shortArrayOf(15_000, 15_000, 15_000), result.samples)
    }

    @Test fun gainMixingAttenuatesCombinedPeakWithoutOverflow() {
        val a = frame(0L, shortArrayOf(30_000, -30_000))
        val b = frame(0L, shortArrayOf(30_000, -30_000))
        val result = DlnaCrossfadeMixer.mix(a, b, 1f, 1f)
        assertArrayEquals(shortArrayOf(Short.MAX_VALUE, (-Short.MAX_VALUE).toShort()), result.samples)
    }

    @Test fun unalignedDeckClockFallsBackToPrimaryOnly() {
        val a = frame(1_000_000L, shortArrayOf(100, 200))
        val b = frame(1_100_000L, shortArrayOf(900, 900))
        val result = DlnaCrossfadeMixer.mix(a, b, 1f, 1f, toleranceUs = 100L)
        assertFalse(result.usedSecondary)
        assertArrayEquals(a.samples, result.samples)
    }

    @Test fun mismatchedFormatsFallBackToPrimaryOnly() {
        val a = frame(0L, shortArrayOf(1, 2), rate = 48_000)
        val b = frame(0L, shortArrayOf(9, 9), rate = 44_100)
        val result = DlnaCrossfadeMixer.mix(a, b, 1f, 1f)
        assertFalse(result.usedSecondary)
        assertArrayEquals(a.samples, result.samples)
    }
}
