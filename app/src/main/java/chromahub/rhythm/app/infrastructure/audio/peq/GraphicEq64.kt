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

    /** A center is renderable only when it remains below the processor Nyquist guard. */
    fun isRenderableAt(sampleRate: Double, centerHz: Double): Boolean =
        sampleRate.isFinite() && sampleRate >= 8_000.0 && centerHz.isFinite() &&
            centerHz >= MIN_FREQUENCY_HZ && centerHz < sampleRate * 0.49

    /**
     * Calibrate the digital 64-band bank at the active sample rate.
     *
     * The RBJ bandwidth correction is frequency dependent. Solve the complete
     * summed response at every band center rather than applying independent
     * gain corrections, because neighboring filters overlap.
     */
    fun calibrate(s: PeqSettings, rate: Double = 48_000.0): PeqSettings {
        if (!isGraphicGrid(s) || !rate.isFinite() || rate < 8_000.0) return s
        val base = s.filters.map { filter ->
            val renderable = isRenderableAt(rate, filter.frequencyHz)
            val w = 2.0 * Math.PI * filter.frequencyHz / rate
            val sinW = kotlin.math.sin(w)
            val correctedQ = if (renderable && kotlin.math.abs(sinW) > 1e-9) {
                1.0 / (2.0 * kotlin.math.sinh(
                    kotlin.math.ln(2.0) * BANDWIDTH_OCTAVES * 0.5 * w / sinW
                ))
            } else BAND_Q
            filter.copy(
                q = correctedQ.coerceIn(0.05, 16.0),
                gainDb = if (renderable && filter.enabled) filter.gainDb else 0.0,
                enabled = renderable
            )
        }
        val wanted = DoubleArray(BAND_COUNT) { i ->
            if (s.filters[i].enabled && isRenderableAt(rate, s.filters[i].frequencyHz)) {
                s.filters[i].gainDb.coerceIn(-15.0, 15.0)
            } else 0.0
        }
        val gains = DoubleArray(BAND_COUNT) { base[it].gainDb }
        val filters = base.toMutableList()
        val probeStep = 0.01
        // Gauss-Seidel coordinate correction: each update sees all preceding
        // corrections from this sweep, improving convergence for overlapping bands.
        repeat(32) {
            var maxError = 0.0
            for (i in 0 until BAND_COUNT) {
                if (!base[i].enabled) continue
                filters[i] = base[i].copy(gainDb = gains[i], enabled = true)
                val center = CENTER_FREQUENCIES_HZ[i]
                val current = PeqMath.filtersDb(filters, center, rate)
                val probe = filters.toMutableList()
                probe[i] = base[i].copy(gainDb = gains[i] + probeStep, enabled = true)
                val derivative = (PeqMath.filtersDb(probe, center, rate) - current) / probeStep
                if (!derivative.isFinite() || kotlin.math.abs(derivative) < 1e-5) continue
                val error = wanted[i] - current
                maxError = maxOf(maxError, kotlin.math.abs(error))
                gains[i] = (gains[i] + error / derivative).coerceIn(-24.0, 24.0)
                filters[i] = base[i].copy(gainDb = gains[i], enabled = kotlin.math.abs(gains[i]) >= 0.05)
            }
            if (maxError < 0.005) return@repeat
        }
        return s.copy(filters = base.mapIndexed { i, filter ->
            filter.copy(
                gainDb = gains[i],
                enabled = filter.enabled && kotlin.math.abs(gains[i]) >= 0.05
            )
        })
    }

    /** True only for the canonical 64-center peaking bank; custom PEQs are not altered. */
    fun isGraphicGrid(s: PeqSettings): Boolean =
        s.filters.size == BAND_COUNT && s.filters.indices.all { i ->
            val filter = s.filters[i]
            filter.type == PeqFilterType.PEAKING &&
                kotlin.math.abs(filter.frequencyHz - CENTER_FREQUENCIES_HZ[i]) <=
                CENTER_FREQUENCIES_HZ[i] * 1e-6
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
