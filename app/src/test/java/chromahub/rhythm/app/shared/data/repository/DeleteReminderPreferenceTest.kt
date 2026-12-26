/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.shared.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class DeleteReminderPreferenceTest {

    @Test
    fun reminderPreferenceNamesRoundTripAndUnknownValuesDefaultToOff() {
        DeleteReminderPreference.entries.forEach { preference ->
            assertEquals(preference, DeleteReminderPreference.fromName(preference.name))
        }
        assertEquals(DeleteReminderPreference.OFF, DeleteReminderPreference.fromName(null))
        assertEquals(DeleteReminderPreference.OFF, DeleteReminderPreference.fromName("invalid"))
    }
}
