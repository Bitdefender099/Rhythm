/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PersianTextNormalizerTest {
    @Test fun arabicAndPersianYehAndKafAreNormalized() {
        assertEquals("علی کاظم", PersianTextNormalizer.display("علي كاظم"))
        assertEquals(PersianTextNormalizer.matchKey("علي كاظم"), PersianTextNormalizer.matchKey("علی کاظم"))
    }
    @Test fun zwnjIsPreservedForDisplayButIgnoredInSearchKeys() {
        val joined = "می\u200Cروم"
        assertEquals(joined, PersianTextNormalizer.display(joined))
        assertEquals(PersianTextNormalizer.matchKey("میروم"), PersianTextNormalizer.matchKey(joined))
    }
    @Test fun missingOrCorruptTagsFallBackToUnicodeFilename() {
        assertEquals("آهنگ فارسی", PersianTextNormalizer.titleFromFilename(null, "آهنگ فارسی.mp3"))
        assertEquals("آهنگ فارسی", PersianTextNormalizer.titleFromFilename("�ØÙ", "آهنگ فارسی.mp3"))
        assertEquals("عنوان معتبر", PersianTextNormalizer.titleFromFilename("عنوان معتبر", "other.mp3"))
    }
    @Test fun pathIdentityDoesNotCollapseDistinctZwnjNames() {
        assertNotEquals(PersianTextNormalizer.stablePathId("/music/میروم.mp3"),
            PersianTextNormalizer.stablePathId("/music/می\u200Cروم.mp3"))
        assertNotEquals(PersianTextNormalizer.stablePathId("/music/علي كاظم.mp3"),
            PersianTextNormalizer.stablePathId("/music/علی کاظم.mp3"))
    }
}
