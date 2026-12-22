/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.shared.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

class SeasonVisualizationModeTest {

    @Test
    fun gregorianToJalaliConvertsPersianNewYearAndPreviousDay() {
        assertEquals(JalaliDate(1403, 1, 1), gregorianToJalali(gregorianCalendar(2024, Calendar.MARCH, 20)))
        assertEquals(JalaliDate(1402, 12, 29), gregorianToJalali(gregorianCalendar(2024, Calendar.MARCH, 19)))
    }

    @Test
    fun seasonMappingCoversMonthBoundariesAndRejectsInvalidMonths() {
        assertEquals(JalaliSeason.SPRING, jalaliSeason(1))
        assertEquals(JalaliSeason.SPRING, jalaliSeason(3))
        assertEquals(JalaliSeason.SUMMER, jalaliSeason(4))
        assertEquals(JalaliSeason.SUMMER, jalaliSeason(6))
        assertEquals(JalaliSeason.AUTUMN, jalaliSeason(7))
        assertEquals(JalaliSeason.AUTUMN, jalaliSeason(9))
        assertEquals(JalaliSeason.WINTER, jalaliSeason(10))
        assertEquals(JalaliSeason.WINTER, jalaliSeason(12))
        assertNull(jalaliSeason(0))
        assertNull(jalaliSeason(13))
    }

    @Test
    fun modesResolveAutomaticallyOrOverrideTheCalendarAndOffResolvesNothing() {
        val expectedAutoSeasons = listOf(
            JalaliSeason.SPRING, JalaliSeason.SPRING, JalaliSeason.SPRING,
            JalaliSeason.SUMMER, JalaliSeason.SUMMER, JalaliSeason.SUMMER,
            JalaliSeason.AUTUMN, JalaliSeason.AUTUMN, JalaliSeason.AUTUMN,
            JalaliSeason.WINTER, JalaliSeason.WINTER, JalaliSeason.WINTER
        )
        expectedAutoSeasons.forEachIndexed { index, expected ->
            assertEquals("AUTO Jalali month ${index + 1}", expected, resolvedSeason(SeasonVisualizationMode.AUTO, index + 1))
        }
        assertEquals(JalaliSeason.WINTER, resolvedSeason(SeasonVisualizationMode.WINTER, 1))
        assertNull(resolvedSeason(SeasonVisualizationMode.OFF, 1))
    }

    @Test
    fun offStopsAnimationAndPlaybackLifecycleGateIt() {
        assertFalse(shouldRunSeasonAnimation(SeasonVisualizationMode.OFF, true, true, true))
        assertFalse(shouldRunSeasonAnimation(SeasonVisualizationMode.AUTO, false, true, true))
        assertFalse(shouldRunSeasonAnimation(SeasonVisualizationMode.AUTO, true, false, true))
        assertFalse(shouldRunSeasonAnimation(SeasonVisualizationMode.AUTO, true, true, false))
        assertTrue(shouldRunSeasonAnimation(SeasonVisualizationMode.AUTO, true, true, true))
    }

    @Test
    fun modeNamesRoundTripThroughPreferenceStorageAndUnknownValuesDefaultOff() {
        SeasonVisualizationMode.entries.forEach { mode ->
            assertEquals(mode, SeasonVisualizationMode.fromName(mode.name))
        }
        assertEquals(SeasonVisualizationMode.OFF, SeasonVisualizationMode.fromName("not-a-mode"))
        assertEquals(SeasonVisualizationMode.OFF, SeasonVisualizationMode.fromName(null))
    }

    private fun gregorianCalendar(year: Int, month: Int, day: Int): Calendar =
        GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.forLanguageTag("fa-IR")).apply {
            clear()
            set(year, month, day, 12, 0, 0)
        }
}
