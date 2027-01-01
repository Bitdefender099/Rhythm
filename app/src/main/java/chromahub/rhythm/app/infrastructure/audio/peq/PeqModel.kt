/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.peq

import chromahub.rhythm.app.util.GsonUtils
import com.google.gson.reflect.TypeToken
import com.google.gson.JsonParser
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Filter shapes understood by Rhythm's Double-precision parametric EQ and EqualizerAPO files. */
enum class PeqFilterType(val code: String, val hasGain: Boolean) {
    PEAKING("PK", true),
    LOW_SHELF("LSC", true),
    HIGH_SHELF("HSC", true),
    LOW_PASS("LPQ", false),
    HIGH_PASS("HPQ", false);

    companion object {
        fun fromCode(code: String): PeqFilterType? = when (code.trim().uppercase(Locale.ROOT)) {
            "PK", "PEQ", "PEAK", "PEAKING" -> PEAKING
            "LSC", "LS", "LSQ", "LOWSHELF" -> LOW_SHELF
            "HSC", "HS", "HSQ", "HIGHSHELF" -> HIGH_SHELF
            "LP", "LPQ", "LOWPASS" -> LOW_PASS
            "HP", "HPQ", "HIGHPASS" -> HIGH_PASS
            else -> null
        }
    }
}

data class PeqFilter(
    val type: PeqFilterType = PeqFilterType.PEAKING,
    val frequencyHz: Double = 1000.0,
    val gainDb: Double = 0.0,
    val q: Double = 0.7071,
    val enabled: Boolean = true,
    /** Stable identity for Compose rows; generated independently of filter position/frequency. */
    val id: String = UUID.randomUUID().toString()
)

data class PeqSettings(
    val preampDb: Double = 0.0,
    val filters: List<PeqFilter> = emptyList(),
    val sourceName: String? = null,
    val fitRmsErrorDb: Double? = null,
    /** Preamp is deliberately opt-in; filter boosts never change it automatically. */
    val preampEnabled: Boolean = false
) {
    val isFlat: Boolean
        get() = (!preampEnabled || abs(preampDb) < 0.001) && filters.none {
            it.enabled && (!it.type.hasGain || abs(it.gainDb) >= 0.05)
        }

    fun sanitized(): PeqSettings = copy(
        preampDb = preampDb.takeIf { it.isFinite() }?.coerceIn(-24.0, 24.0) ?: 0.0,
        filters = filters
            .filter { it.frequencyHz.isFinite() && it.q.isFinite() && it.gainDb.isFinite() }
            .take(MAX_FILTERS)
            .let { source ->
                val usedIds = HashSet<String>(source.size)
                source.map { filter ->
                    var stableId = filter.id
                    if (stableId.isBlank() || !usedIds.add(stableId)) {
                        do {
                            stableId = UUID.randomUUID().toString()
                        } while (!usedIds.add(stableId))
                    }
                    filter.copy(
                        frequencyHz = filter.frequencyHz.coerceIn(10.0, 24_000.0),
                        gainDb = filter.gainDb.coerceIn(-24.0, 24.0),
                        q = filter.q.coerceIn(0.05, 16.0),
                        id = stableId
                    )
                }
            }
    )

    /** Returns a new settings snapshot with exactly one uniquely identified filter appended. */
    fun appendFilter(filter: PeqFilter): PeqSettings {
        val current = sanitized()
        if (current.filters.size >= MAX_FILTERS) return current
        val usedIds = current.filters.mapTo(HashSet()) { it.id }
        var newId = filter.id
        if (newId.isBlank() || newId in usedIds) {
            do {
                newId = UUID.randomUUID().toString()
            } while (newId in usedIds)
        }
        return current.copy(
            filters = current.filters + filter.copy(id = newId),
            sourceName = "Manual PEQ"
        ).sanitized()
    }

    companion object {
        const val MAX_FILTERS = 64

        /** A ready-to-edit, flat 64-point parametric curve spanning the audible spectrum. */
        fun flatParametric(): PeqSettings = PeqSettings(
            filters = GraphicEq64.CENTER_FREQUENCIES_HZ.map { frequency ->
                PeqFilter(
                    type = PeqFilterType.PEAKING,
                    frequencyHz = frequency,
                    gainDb = 0.0,
                    q = GraphicEq64.BAND_Q,
                    enabled = true
                )
            },
            sourceName = "64-band flat PEQ"
        )

        fun toJson(settings: PeqSettings): String = GsonUtils.gson.toJson(settings)

        fun fromJson(json: String?): PeqSettings? {
            if (json.isNullOrBlank() || json.trim() == "[]") return null
            return try {
                val trimmed = json.trim()
                if (trimmed.startsWith("[")) {
                    val array = JsonParser.parseString(trimmed).asJsonArray
                    if (array.isEmpty) return null
                    if (array.first().isJsonPrimitive && array.first().asJsonPrimitive.isNumber) {
                        val legacy = array.mapNotNull { runCatching { it.asDouble }.getOrNull() }
                        if (legacy.size == GraphicEq64.BAND_COUNT) {
                            PeqFitter.from10BandDirect(
                                legacy.map { it.toFloat() },
                                GraphicEq64.CENTER_FREQUENCIES_HZ.map { it.toInt() }
                            )
                        } else {
                            PeqFitter.from10BandResponseFit(
                                legacy.map { it.toFloat() },
                                sourceName = "Migrated legacy 10-band EQ"
                            )
                        }
                    } else {
                        val listType = object : TypeToken<List<PeqFilter>>() {}.type
                        val parsed: List<PeqFilter> = GsonUtils.gson.fromJson(trimmed, listType) ?: return null
                        if (parsed.isEmpty()) null else if (parsed.size == 10 && parsed.all { it.type == PeqFilterType.PEAKING }) {
                            PeqFitter.from10BandResponseFit(
                                parsed.map { it.gainDb.toFloat() },
                                parsed.map { it.frequencyHz.toInt() },
                                "Migrated legacy 10-band PEQ"
                            )
                        } else PeqSettings(preampDb = 0.0, preampEnabled = false, filters = parsed).sanitized()
                    }
                } else {
                    val parsed = GsonUtils.gson.fromJson(trimmed, PeqSettings::class.java)
                    if (parsed == null) null else if (parsed.filters.size == 10 && parsed.filters.all { it.type == PeqFilterType.PEAKING }) {
                        PeqFitter.from10BandResponseFit(
                            parsed.filters.map { it.gainDb.toFloat() },
                            parsed.filters.map { it.frequencyHz.toInt() },
                            parsed.sourceName ?: "Migrated legacy 10-band PEQ"
                        ).copy(
                            preampDb = parsed.preampDb,
                            preampEnabled = parsed.preampEnabled,
                            sourceName = parsed.sourceName ?: "Migrated legacy 10-band PEQ"
                        ).sanitized()
                    } else parsed.sanitized()
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** RBJ biquad coefficient and frequency-response math in 64-bit IEEE double precision. */
object PeqMath {
    const val DEFAULT_SAMPLE_RATE = 48_000.0

    /** 1/12-octave logarithmically spaced grid (20 Hz .. 20.48 kHz, 121 points). */
    val LOG_GRID: DoubleArray = DoubleArray(121) { 20.0 * 2.0.pow(it / 12.0) }

    /** Normalized [b0/a0, b1/a0, b2/a0, a1/a0, a2/a0] RBJ coefficients. */
    fun coefficients(filter: PeqFilter, sampleRate: Double = DEFAULT_SAMPLE_RATE): DoubleArray {
        val safeFs = sampleRate.coerceAtLeast(8_000.0)
        // Do not fold a center above the usable Nyquist guard down onto 0.49 Fs.
        // Such a band is genuinely unrenderable at this rate and must be identity.
        if (!GraphicEq64.isRenderableAt(safeFs, filter.frequencyHz)) {
            return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)
        }
        val f = filter.frequencyHz
        val w = 2.0 * PI * f / safeFs
        val cs = cos(w)
        val a = 10.0.pow(filter.gainDb.coerceIn(-30.0, 30.0) / 40.0)
        // RBJ shelf slope S (0 < S <= 1). PeqFilter.q stores S for shelves;
        // peaking and pass filters continue to interpret q as conventional Q.
        val shelfAlpha = sin(w) / 2.0 * sqrt(
            ((a + 1.0 / a) * (1.0 / filter.q.coerceIn(0.1, 1.0) - 1.0) + 2.0)
                .coerceAtLeast(0.0)
        )
        val alpha = if (filter.type == PeqFilterType.LOW_SHELF ||
            filter.type == PeqFilterType.HIGH_SHELF) shelfAlpha
        else sin(w) / (2.0 * max(filter.q, 0.05))
        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double
        when (filter.type) {
            PeqFilterType.LOW_SHELF -> {
                val k = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) - (a - 1.0) * cs + k)
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cs)
                b2 = a * ((a + 1.0) - (a - 1.0) * cs - k)
                a0 = (a + 1.0) + (a - 1.0) * cs + k
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cs)
                a2 = (a + 1.0) + (a - 1.0) * cs - k
            }
            PeqFilterType.HIGH_SHELF -> {
                val k = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) + (a - 1.0) * cs + k)
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cs)
                b2 = a * ((a + 1.0) + (a - 1.0) * cs - k)
                a0 = (a + 1.0) - (a - 1.0) * cs + k
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cs)
                a2 = (a + 1.0) - (a - 1.0) * cs - k
            }
            PeqFilterType.LOW_PASS -> {
                b0 = (1.0 - cs) / 2.0
                b1 = 1.0 - cs
                b2 = (1.0 - cs) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cs
                a2 = 1.0 - alpha
            }
            PeqFilterType.HIGH_PASS -> {
                b0 = (1.0 + cs) / 2.0
                b1 = -(1.0 + cs)
                b2 = (1.0 + cs) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cs
                a2 = 1.0 - alpha
            }
            PeqFilterType.PEAKING -> {
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cs
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cs
                a2 = 1.0 - alpha / a
            }
        }
        if (!a0.isFinite() || abs(a0) < 1e-18) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)
        val normalized = doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        if (normalized.any { !it.isFinite() } || !isStableDenominator(normalized[3], normalized[4])) {
            return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)
        }
        return normalized
    }

    /** Jury stability conditions for a normalized second-order denominator. */
    private fun isStableDenominator(a1: Double, a2: Double): Boolean =
        abs(a2) < 1.0 && 1.0 + a1 + a2 > 1e-12 && 1.0 - a1 + a2 > 1e-12

    fun filterDb(filter: PeqFilter, frequency: Double, sampleRate: Double = DEFAULT_SAMPLE_RATE): Double {
        if (!filter.enabled) return 0.0
        if (filter.type.hasGain && abs(filter.gainDb) < 0.05) return 0.0
        if (filter.frequencyHz >= sampleRate * 0.49) return 0.0
        val c = coefficients(filter, sampleRate)
        val w = 2.0 * PI * frequency.coerceIn(1.0, sampleRate * 0.49) / sampleRate
        val cos1 = cos(w)
        val sin1 = sin(w)
        val cos2 = cos(2.0 * w)
        val sin2 = sin(2.0 * w)
        val nr = c[0] + c[1] * cos1 + c[2] * cos2
        val ni = -c[1] * sin1 - c[2] * sin2
        val dr = 1.0 + c[3] * cos1 + c[4] * cos2
        val di = -c[3] * sin1 - c[4] * sin2
        val mag = sqrt((nr * nr + ni * ni) / max(dr * dr + di * di, 1e-24))
        return 20.0 * log10(max(mag, 1e-12))
    }

    fun filtersDb(filters: List<PeqFilter>, frequency: Double, sampleRate: Double = DEFAULT_SAMPLE_RATE): Double =
        filters.sumOf { filterDb(it, frequency, sampleRate) }

    /**
     * Principal phase response of one enabled biquad in radians.
     * Coefficients use the same z^-1 convention as the real-time processor.
     */
    fun filterPhaseRadians(
        filter: PeqFilter,
        frequency: Double,
        sampleRate: Double = DEFAULT_SAMPLE_RATE
    ): Double {
        if (!filter.enabled || (filter.type.hasGain && abs(filter.gainDb) < 0.05)) return 0.0
        val safeRate = sampleRate.coerceAtLeast(8_000.0)
        val c = coefficients(filter, safeRate)
        val w = 2.0 * PI * frequency.coerceIn(0.0, safeRate * 0.5) / safeRate
        val c1 = cos(w)
        val s1 = sin(w)
        val c2 = cos(2.0 * w)
        val s2 = sin(2.0 * w)
        val numeratorReal = c[0] + c[1] * c1 + c[2] * c2
        val numeratorImag = -c[1] * s1 - c[2] * s2
        val denominatorReal = 1.0 + c[3] * c1 + c[4] * c2
        val denominatorImag = -c[3] * s1 - c[4] * s2
        return wrapPhase(atan2(numeratorImag, numeratorReal) - atan2(denominatorImag, denominatorReal))
    }

    /** Wrapped cascade phase, including all enabled filters. Preamp contributes zero phase. */
    fun phaseResponseRadians(
        settings: PeqSettings,
        frequency: Double,
        sampleRate: Double = DEFAULT_SAMPLE_RATE
    ): Double = wrapPhase(settings.filters.sumOf { filterPhaseRadians(it, frequency, sampleRate) })

    fun phaseResponseDegrees(
        settings: PeqSettings,
        frequency: Double,
        sampleRate: Double = DEFAULT_SAMPLE_RATE
    ): Double = Math.toDegrees(phaseResponseRadians(settings, frequency, sampleRate))

    /**
     * Group delay in samples, derived from a wrapped central phase difference.
     * The adaptive frequency step is small relative to the query frequency while
     * remaining numerically resolvable at low frequencies.
     */
    fun groupDelaySamples(
        settings: PeqSettings,
        frequency: Double,
        sampleRate: Double = DEFAULT_SAMPLE_RATE
    ): Double {
        val safeRate = sampleRate.coerceAtLeast(8_000.0)
        val center = frequency.coerceIn(1.0, safeRate * 0.499)
        val delta = max(0.1, center * 0.001).coerceAtMost(center * 0.25)
        val lower = (center - delta).coerceAtLeast(0.1)
        val upper = (center + delta).coerceAtMost(safeRate * 0.499)
        if (upper <= lower) return 0.0
        val p1 = phaseResponseRadians(settings, lower, safeRate)
        val p2 = phaseResponseRadians(settings, upper, safeRate)
        val phaseDifference = atan2(sin(p2 - p1), cos(p2 - p1))
        return (-phaseDifference * safeRate / (2.0 * PI * (upper - lower)))
            .takeIf { it.isFinite() } ?: 0.0
    }

    private fun wrapPhase(value: Double): Double =
        atan2(sin(value), cos(value))

    /** Exact summed response of the 64-band graphic EQ, including its optional preamp. */
    fun graphicEqResponseDb(
        gainsDb: List<Float>,
        frequency: Double,
        preampDb: Double = 0.0,
        preampEnabled: Boolean = false
    ): Double {
        val bandCount = minOf(gainsDb.size, GraphicEq64.CENTER_FREQUENCIES_HZ.size)
        val preamp = if (preampEnabled) preampDb else 0.0
        return preamp + (0 until bandCount).sumOf { index ->
            val gain = gainsDb[index].toDouble()
            filterDb(PeqFilter(
                type = PeqFilterType.PEAKING,
                frequencyHz = GraphicEq64.CENTER_FREQUENCIES_HZ[index],
                gainDb = gain,
                q = GraphicEq64.BAND_Q,
                enabled = abs(gain) >= 0.05
            ), frequency)
        }
    }

    fun responseDb(settings: PeqSettings, frequency: Double, sampleRate: Double = DEFAULT_SAMPLE_RATE): Double =
        (if (settings.preampEnabled) settings.preampDb else 0.0) + filtersDb(settings.filters, frequency, sampleRate)

    /** AutoEQ negative preamp equal to the maximum positive boost, rounded down to 0.1 dB. */
    fun autoPreampDb(filters: List<PeqFilter>, grid: DoubleArray = LOG_GRID): Double {
        if (filters.isEmpty()) return 0.0
        val maxBoost = grid.maxOf { filtersDb(filters, it) }
        if (maxBoost <= 0.0) return 0.0
        return -(kotlin.math.ceil(maxBoost * 10.0) / 10.0)
    }

    fun bassShelfDb(gainDb: Double, frequency: Double): Double =
        filterDb(PeqFilter(PeqFilterType.LOW_SHELF, 105.0, gainDb, 0.7), frequency)

    fun tiltDb(dbPerOctave: Double, frequency: Double): Double =
        dbPerOctave * ln(frequency.coerceAtLeast(10.0) / 1000.0) / ln(2.0)

    fun roundTo(value: Double, step: Double): Double = floor(value / step + 0.5) * step
}

/** Parses and formats Equalizer APO / AutoEQ `ParametricEQ.txt` filter specifications. */
object ParametricEqText {
    private val PREAMP = Regex("""^\s*Preamp:\s*([-+]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val FILTER = Regex(
        """^\s*Filter\s*\d*\s*:\s*(ON|OFF)\s+([A-Z]+)\s+Fc\s+([-+]?\d+(?:\.\d+)?)\s*Hz""" +
            """(?:\s+Gain\s+([-+]?\d+(?:\.\d+)?)\s*dB)?(?:\s+Q\s+([-+]?\d+(?:\.\d+)?))?""",
        RegexOption.IGNORE_CASE
    )

    fun parse(text: String, sourceName: String? = null): PeqSettings? {
        var preamp: Double? = null
        val filters = mutableListOf<PeqFilter>()
        for (line in text.lineSequence()) {
            PREAMP.find(line)?.let { preamp = it.groupValues[1].toDoubleOrNull() }
            val match = FILTER.find(line) ?: continue
            val type = PeqFilterType.fromCode(match.groupValues[2]) ?: continue
            val fc = match.groupValues[3].toDoubleOrNull() ?: continue
            val gain = match.groupValues[4].toDoubleOrNull() ?: 0.0
            val q = match.groupValues[5].toDoubleOrNull() ?: 0.7071
            filters += PeqFilter(
                type = type,
                frequencyHz = fc,
                gainDb = gain,
                q = q,
                enabled = match.groupValues[1].equals("ON", ignoreCase = true)
            )
            if (filters.size >= PeqSettings.MAX_FILTERS) break
        }
        if (filters.isEmpty()) return null
        return PeqSettings(preampDb = preamp ?: 0.0, preampEnabled = preamp != null, filters = filters, sourceName = sourceName).sanitized()
    }

    fun format(settings: PeqSettings): String = buildString {
        appendLine(String.format(Locale.ROOT, "Preamp: %.1f dB", settings.preampDb))
        settings.filters.forEachIndexed { index, f ->
            append("Filter ${index + 1}: ${if (f.enabled) "ON" else "OFF"} ${f.type.code} ")
            append(String.format(Locale.ROOT, "Fc %.0f Hz", f.frequencyHz))
            if (f.type.hasGain) {
                append(String.format(Locale.ROOT, " Gain %.1f dB", f.gainDb))
            }
            appendLine(String.format(Locale.ROOT, " Q %.2f", f.q))
        }
    }
}
