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
