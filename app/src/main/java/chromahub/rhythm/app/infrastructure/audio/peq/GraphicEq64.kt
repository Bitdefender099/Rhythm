/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.peq

import kotlin.math.ln
import kotlin.math.sqrt

/** Exact 64-band 20 Hz..20 kHz logarithmic grid and legacy migration helpers. */
object GraphicEq64 {
    const val BAND_COUNT = 64
    const val MIN_FREQUENCY_HZ = 20.0
    const val MAX_FREQUENCY_HZ = 20_000.0

    private val ratio = Math.pow(MAX_FREQUENCY_HZ / MIN_FREQUENCY_HZ, 1.0 / (BAND_COUNT - 1))
    val CENTER_FREQUENCIES_HZ = DoubleArray(BAND_COUNT) { i ->
        MIN_FREQUENCY_HZ * Math.pow(MAX_FREQUENCY_HZ / MIN_FREQUENCY_HZ, i.toDouble() / (BAND_COUNT - 1))
    }
    /** RBJ cookbook Q for one-sixth-octave band spacing. */
    val BAND_Q: Double = sqrt(ratio) / (ratio - 1.0)

    /** Preserve the live drag value; quantizing during a gesture causes visible snap-back. */
    fun sanitizeGainDb(value: Float): Float =
        value.takeIf { it.isFinite() }?.coerceIn(-15f, 15f) ?: 0f

    /** Return a new snapshot with only the requested graphic band changed. */
    fun updateBandGain(gains: List<Float>, index: Int, value: Float): List<Float> {
        if (index !in gains.indices) return gains
        return gains.toMutableList().also { it[index] = sanitizeGainDb(value) }
    }

    fun interpolateLog(values: DoubleArray, sourceFrequenciesHz: DoubleArray): DoubleArray {
        if (values.isEmpty()) return DoubleArray(BAND_COUNT)
        require(values.size == sourceFrequenciesHz.size) { "value/frequency count mismatch" }
        val valid = values.indices.filter {
            values[it].isFinite() && sourceFrequenciesHz[it].isFinite() && sourceFrequenciesHz[it] > 0.0
        }.sortedBy { sourceFrequenciesHz[it] }
        if (valid.isEmpty()) return DoubleArray(BAND_COUNT)
        if (valid.size == 1) return DoubleArray(BAND_COUNT) { values[valid[0]].coerceIn(-15.0, 15.0) }
        val x = DoubleArray(valid.size) { ln(sourceFrequenciesHz[valid[it]]) }
        val y = DoubleArray(valid.size) { values[valid[it]].coerceIn(-15.0, 15.0) }
        return DoubleArray(BAND_COUNT) { band ->
            val target = ln(CENTER_FREQUENCIES_HZ[band])
            when {
                target <= x.first() -> y.first()
                target >= x.last() -> y.last()
                else -> {
                    var hi = 1
                    while (hi < x.size && x[hi] < target) hi++
                    val lo = hi - 1
                    val t = (target - x[lo]) / (x[hi] - x[lo])
                    y[lo] + (y[hi] - y[lo]) * t
                }
            }
        }
    }

    fun legacyTenBandTo64(values: List<Float>): List<Float> {
        val centers = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0)
        val safe = DoubleArray(10) { values.getOrNull(it)?.toDouble()?.takeIf { v -> v.isFinite() } ?: 0.0 }
        return interpolateLog(safe, centers).map { it.toFloat() }
    }
}


/** Exactly one software EQ topology is selected at a time. */
enum class EqualizerDspMode(val storedValue: String) {
    GRAPHIC_64("GRAPHIC_64"),
    PARAMETRIC("PARAMETRIC");

    companion object {
        fun fromStored(value: String?): EqualizerDspMode =
            entries.firstOrNull { it.storedValue == value } ?: PARAMETRIC

        fun activeStages(mode: EqualizerDspMode, equalizerEnabled: Boolean): Set<EqualizerDspMode> =
            if (equalizerEnabled) setOf(mode) else emptySet()

        fun accepts(mode: EqualizerDspMode, settings: PeqSettings): Boolean = when (mode) {
            GRAPHIC_64 -> settings.filters.size == GraphicEq64.BAND_COUNT &&
                settings.filters.all { it.type == PeqFilterType.PEAKING }
            PARAMETRIC -> settings.filters.isNotEmpty() || kotlin.math.abs(settings.preampDb) >= 0.05
        }
    }
}

/** Shared numeric bounds for manual PEQ fields. */
object PeqNumericInput {
    fun frequencyHz(value: Double): Double = value.takeIf { it.isFinite() }?.coerceIn(20.0, 20_000.0) ?: 1_000.0
    fun gainDb(value: Double): Double = value.takeIf { it.isFinite() }?.coerceIn(-15.0, 15.0) ?: 0.0
    fun q(value: Double): Double = value.takeIf { it.isFinite() }?.coerceIn(0.1, 16.0) ?: 0.7071
    fun preampDb(value: Double): Double = value.takeIf { it.isFinite() }?.coerceIn(-24.0, 12.0) ?: 0.0
}
