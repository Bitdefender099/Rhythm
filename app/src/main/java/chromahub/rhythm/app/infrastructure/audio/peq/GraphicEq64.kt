/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.peq

import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.sinh

/** Exact 64-band 20 Hz..20 kHz logarithmic grid and legacy migration helpers. */
object GraphicEq64 {
    const val BAND_COUNT = 64
    const val MIN_FREQUENCY_HZ = 20.0
    const val MAX_FREQUENCY_HZ = 20_000.0

    /** Constant ratio between adjacent band centers (the grid spans exactly three decades). */
    val CENTER_RATIO: Double = Math.pow(MAX_FREQUENCY_HZ / MIN_FREQUENCY_HZ, 1.0 / (BAND_COUNT - 1))
    val CENTER_FREQUENCIES_HZ = DoubleArray(BAND_COUNT) { i ->
        MIN_FREQUENCY_HZ * Math.pow(MAX_FREQUENCY_HZ / MIN_FREQUENCY_HZ, i.toDouble() / (BAND_COUNT - 1))
    }
    /** Full bandwidth in octaves, measured between geometric half-spacing edges. */
    val BANDWIDTH_OCTAVES: Double = kotlin.math.ln(CENTER_RATIO) / kotlin.math.ln(2.0)
    /** Geometric lower/upper edges; endpoints are extrapolated by half a band spacing. */
    val LOWER_EDGES_HZ = DoubleArray(BAND_COUNT) { i -> CENTER_FREQUENCIES_HZ[i] / sqrt(CENTER_RATIO) }
    val UPPER_EDGES_HZ = DoubleArray(BAND_COUNT) { i -> CENTER_FREQUENCIES_HZ[i] * sqrt(CENTER_RATIO) }
    /** Constant-Q approximation from the exact geometric band edges. */
    val BAND_Q: Double = 1.0 / (sqrt(CENTER_RATIO) - 1.0 / sqrt(CENTER_RATIO))

    /**
     * Digital RBJ Q for the grid's exact octave bandwidth. The w/sin(w)
     * correction preserves the intended bandwidth as the center approaches Nyquist.
     */
    fun digitalBandQ(centerHz: Double, sampleRate: Double): Double {
        if (!centerHz.isFinite() || !sampleRate.isFinite() || sampleRate < 8_000.0 ||
            centerHz <= 0.0 || centerHz >= sampleRate * 0.49
        ) return BAND_Q
        val w = 2.0 * Math.PI * centerHz / sampleRate
        val sinW = kotlin.math.sin(w)
        if (!sinW.isFinite() || kotlin.math.abs(sinW) < 1.0e-12) return BAND_Q
        val argument = (ln(2.0) / 2.0) * BANDWIDTH_OCTAVES * (w / sinW)
        val denominator = 2.0 * sinh(argument)
        return if (denominator.isFinite() && denominator > 1.0e-12) {
            (1.0 / denominator).coerceIn(0.05, 16.0)
        } else BAND_Q
    }

    /** A center is renderable only when it remains below the processor Nyquist guard. */
    fun isRenderableAt(sampleRate: Double, centerHz: Double): Boolean =
        sampleRate.isFinite() && sampleRate >= 8_000.0 && centerHz.isFinite() &&
            centerHz >= MIN_FREQUENCY_HZ && centerHz < sampleRate * 0.49

    /** Calibrate the 64-band filter bank so each requested band gain is preserved at its center. */
    fun calibrate(s: PeqSettings, rate: Double = 48_000.0): PeqSettings {
        if (s.filters.size != BAND_COUNT) return s
        val safeRate = rate.takeIf { it.isFinite() && it >= 8_000.0 } ?: 48_000.0
        val f = s.filters.map { x ->
            val renderable = isRenderableAt(safeRate, x.frequencyHz)
            x.copy(
                // A disabled out-of-band filter still needs a valid positive Q for
                // settings/UI/export consumers; never publish the negative sin(w)/w tail.
                q = if (renderable) digitalBandQ(x.frequencyHz, safeRate) else BAND_Q,
                gainDb = if (renderable && x.enabled) x.gainDb else 0.0,
                enabled = renderable && x.enabled
            )
        }
        val wanted = DoubleArray(BAND_COUNT) { i ->
            if (f[i].enabled) s.filters[i].gainDb else 0.0
        }
        val g = wanted.copyOf()
        repeat(40) {
            val now = f.mapIndexed { i, x -> x.copy(gainDb = g[i]) }
            val response = DoubleArray(BAND_COUNT) { i ->
                if (f[i].enabled) PeqMath.filtersDb(now, f[i].frequencyHz, safeRate) else 0.0
            }
            for (i in g.indices) {
                g[i] = if (f[i].enabled) {
                    (g[i] + 0.4 * (wanted[i] - response[i])).coerceIn(-24.0, 24.0)
                } else {
                    0.0
                }
            }
        }
        return s.copy(filters = f.mapIndexed { i, x ->
            x.copy(gainDb = g[i], enabled = x.enabled && kotlin.math.abs(g[i]) >= 0.05)
        })
    }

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
