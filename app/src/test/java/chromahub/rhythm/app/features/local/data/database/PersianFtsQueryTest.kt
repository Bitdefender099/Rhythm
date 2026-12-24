/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.features.local.data.database

import org.junit.Assert.assertTrue
import org.junit.Test

class PersianFtsQueryTest {
    @Test fun persianArabicVariantsAreNormalizedBeforeFtsTokenization() {
        val query = FtsQuerySanitizer.buildPrefixMatchQuery("علي كاظم")
        assertTrue(query.contains("علی*"))
        assertTrue(query.contains("کاظم*"))
    }
    @Test fun zwnjDoesNotEraseTheSearchablePersianTokens() {
        val query = FtsQuerySanitizer.buildPrefixMatchQuery("می\u200Cروم")
        assertTrue(query.isNotBlank())
        assertTrue(query.contains("می*"))
        assertTrue(query.contains("روم*"))
    }
}
