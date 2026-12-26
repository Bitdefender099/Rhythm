/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.components.common

import org.junit.Assert.assertEquals
import org.junit.Test

class PersianFastScrollLabelTest {
    @Test fun arabicPersianGlyphVariantsProduceSameFastScrollLetter() {
        assertEquals(extractFastScrollGlyph("علي كاظم"), extractFastScrollGlyph("علی کاظم"))
    }
    @Test fun leadingZwnjDoesNotHidePersianFastScrollLetter() {
        assertEquals("م", extractFastScrollGlyph("\u200Cمی‌روم"))
    }
}
