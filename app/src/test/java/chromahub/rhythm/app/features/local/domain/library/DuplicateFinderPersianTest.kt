/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.features.local.domain.library

import android.net.TestUri
import chromahub.rhythm.app.shared.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class DuplicateFinderPersianTest {
    @Test fun arabicPersianVariantsAndZwnjDoNotSplitDuplicateGroups() {
        fun song(id: String, title: String, artist: String) = Song(
            id = id, title = title, artist = artist, album = "آلبوم",
            duration = 180_000L, uri = TestUri("file", "/music/$id.mp3")
        )
        val duplicates = DuplicateFinder.findDuplicates(listOf(
            song("1", "علي كاظم", "خواننده"),
            song("2", "علی کاظم", "خواننده"),
            song("3", "می\u200Cروم", "خواننده"),
            song("4", "میروم", "خواننده")
        ))
        assertEquals(2, duplicates.size)
        assertEquals(setOf(2), duplicates.map { it.songs.size }.toSet())
    }
}
