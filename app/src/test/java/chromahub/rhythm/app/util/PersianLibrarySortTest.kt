/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class PersianLibrarySortTest {
    @Test fun lowercaseSortUnifiesArabicPersianGlyphsAndZwnj() {
        val values = listOf("میروم", "علی", "می\u200Cروم", "علي")
        val sorted = values.sortedByLowercase { it }
        assertEquals(4, sorted.size)
        assertEquals(PersianTextNormalizer.matchKey(sorted[0]), PersianTextNormalizer.matchKey(sorted[1]))
        assertEquals(PersianTextNormalizer.matchKey(sorted[2]), PersianTextNormalizer.matchKey(sorted[3]))
    }
}
