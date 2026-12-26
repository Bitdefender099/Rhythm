/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.shared.data.model

import androidx.annotation.StringRes
import chromahub.rhythm.app.R
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

enum class SeasonVisualizationMode(@StringRes val labelResId: Int) {
    OFF(R.string.season_visualization_mode_off),
    AUTO(R.string.season_visualization_mode_auto),
    SPRING(R.string.season_visualization_mode_spring),
    SUMMER(R.string.season_visualization_mode_summer),
    AUTUMN(R.string.season_visualization_mode_autumn),
    WINTER(R.string.season_visualization_mode_winter);

    companion object {
        fun fromName(name: String?): SeasonVisualizationMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFF
    }
}

enum class JalaliSeason {
    SPRING,
    SUMMER,
    AUTUMN,
    WINTER
}

data class JalaliDate(val year: Int, val month: Int, val day: Int)

fun gregorianToJalali(calendar: Calendar): JalaliDate {
    val gregorian = GregorianCalendar(calendar.timeZone, Locale.ROOT).apply {
        timeInMillis = calendar.timeInMillis
    }
    val gy = gregorian.get(Calendar.YEAR)
    val gm = gregorian.get(Calendar.MONTH) + 1
    val gd = gregorian.get(Calendar.DAY_OF_MONTH)
    val daysInGregorianMonths = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
    val adjustedYear = if (gm > 2) gy + 1 else gy
    var days = 355666L +
        365L * gy +
        (adjustedYear + 3) / 4 -
        (adjustedYear + 99) / 100 +
        (adjustedYear + 399) / 400 +
        daysInGregorianMonths[gm - 1] +
        gd

    var jalaliYear = -1595 + 33 * (days / 12053).toInt()
    days %= 12053
    jalaliYear += 4 * (days / 1461).toInt()
    days %= 1461
    if (days > 365) {
        jalaliYear += ((days - 1) / 365).toInt()
        days = (days - 1) % 365
    }

    val jalaliMonth: Int
    val jalaliDay: Int
    if (days < 186) {
        jalaliMonth = (days / 31).toInt() + 1
        jalaliDay = (days % 31).toInt() + 1
    } else {
        jalaliMonth = ((days - 186) / 30).toInt() + 7
        jalaliDay = ((days - 186) % 30).toInt() + 1
    }
    return JalaliDate(jalaliYear, jalaliMonth, jalaliDay)
}

fun jalaliSeason(month: Int): JalaliSeason? = when (month) {
    in 1..3 -> JalaliSeason.SPRING
    in 4..6 -> JalaliSeason.SUMMER
    in 7..9 -> JalaliSeason.AUTUMN
    in 10..12 -> JalaliSeason.WINTER
    else -> null
}

fun resolvedSeason(mode: SeasonVisualizationMode, jalaliMonth: Int): JalaliSeason? =
    when (mode) {
        SeasonVisualizationMode.OFF -> null
        SeasonVisualizationMode.AUTO -> jalaliSeason(jalaliMonth)
        SeasonVisualizationMode.SPRING -> JalaliSeason.SPRING
        SeasonVisualizationMode.SUMMER -> JalaliSeason.SUMMER
        SeasonVisualizationMode.AUTUMN -> JalaliSeason.AUTUMN
        SeasonVisualizationMode.WINTER -> JalaliSeason.WINTER
    }

fun shouldRunSeasonAnimation(
    mode: SeasonVisualizationMode,
    lifecycleStarted: Boolean,
    isPlaying: Boolean,
    hasActiveTrack: Boolean
): Boolean = mode != SeasonVisualizationMode.OFF && lifecycleStarted && isPlaying && hasActiveTrack
