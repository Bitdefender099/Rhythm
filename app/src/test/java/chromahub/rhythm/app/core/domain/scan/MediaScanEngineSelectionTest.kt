/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.core.domain.scan

import android.provider.MediaStore
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaScanEngineSelectionTest {
    @Test fun selectionIncludesAudioMimeAndNonMusicFilenameFallbacks() {
        val selection = MediaScanEngine.mediaScanSelection()
        assertTrue(selection.contains("audio/%"))
        assertTrue(selection.contains("is_music = 1"))
        assertTrue(selection.contains("_display_name LIKE '%.mp3'"))
        assertTrue(selection.contains("${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.flac'"))
    }

    @Test fun minimumDurationRemainsAnAdditionalConstraint() {
        val selection = MediaScanEngine.mediaScanSelection(30_000L)
        assertTrue(selection.contains("duration >= 30000"))
        assertTrue(selection.contains("${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.m4a'"))
    }
}
