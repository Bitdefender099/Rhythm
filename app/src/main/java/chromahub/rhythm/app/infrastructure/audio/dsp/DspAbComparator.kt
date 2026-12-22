/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.pow

data class DspAbComparatorState(
    val bypassed: Boolean = false,
    val compensationDb: Float = 0.0f
) {
    val clampedCompensationDb: Float
        get() = DspAbComparator.clampCompensationDb(compensationDb)
}

object DspAbComparator {
    const val MIN_COMPENSATION_DB = -12.0f
    const val MAX_COMPENSATION_DB = 12.0f

    fun clampCompensationDb(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_COMPENSATION_DB, MAX_COMPENSATION_DB) else 0.0f

    fun gainForDb(value: Double): Double {
        val db = if (value.isFinite()) {
            value.coerceIn(MIN_COMPENSATION_DB.toDouble(), MAX_COMPENSATION_DB.toDouble())
        } else {
            0.0
        }
        return 10.0.pow(db / 20.0)
    }
}

/** Linear sample-by-sample gain ramp used by the shared A/B comparator output stage. */
class DspAbGainRamp(
    sampleRate: Int = 48_000,
    private val rampDurationMs: Int = 20
) {
    private var sampleRate = sampleRate.coerceAtLeast(1)
    private var currentGain = 1.0
    private var targetGain = 1.0
    private var step = 0.0
    private var samplesRemaining = 0

    init {
        require(rampDurationMs > 0)
    }

    fun setTargetDb(db: Double) {
        val newTarget = DspAbComparator.gainForDb(db)
        if (newTarget == targetGain) return
        targetGain = newTarget
        samplesRemaining = (sampleRate.toLong() * rampDurationMs / 1_000L)
            .coerceAtLeast(1L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        step = (targetGain - currentGain) / samplesRemaining
    }

    fun nextGain(): Double {
        if (samplesRemaining > 0) {
            currentGain += step
            samplesRemaining--
            if (samplesRemaining == 0) currentGain = targetGain
        }
        return currentGain
    }

    /** Reset to unity on format changes/flush; callers reapply their current target afterward. */
    fun reset(sampleRate: Int = this.sampleRate) {
        this.sampleRate = sampleRate.coerceAtLeast(1)
        currentGain = 1.0
        targetGain = 1.0
        step = 0.0
        samplesRemaining = 0
    }
}
