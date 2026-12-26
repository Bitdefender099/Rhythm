/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class NaturalSortComparatorPersianTest {
    @Test fun arabicPersianYehAndKafSortAsEquivalentCharacters() {
        assertEquals(0, NaturalSortComparator.compare("علي كاظم", "علی کاظم"))
    }
    @Test fun zwnjDoesNotChangePersianSortKey() {
        assertEquals(0, NaturalSortComparator.compare("می\u200Cروم", "میروم"))
    }
}
