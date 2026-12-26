/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.components.player

/** Deterministic, allocation-light state integration for seasonal environmental effects. */
internal object SeasonParticlePhysics {
    data class Bands(val bass: Float = 0f, val mid: Float = 0f, val treble: Float = 0f) {
        fun bounded() = Bands(safe(bass), safe(mid), safe(treble))
    }

    data class State(
        val snow: Float = 0f,
        val puddle: Float = 0f,
        val bass: Float = 0f,
        val mid: Float = 0f,
        val treble: Float = 0f,
        val gust: Float = 0f
    )

    fun step(previous: State, deltaSeconds: Float, input: Bands): State {
        val dt = deltaSeconds.coerceIn(0f, 0.05f)
        val bands = input.bounded()
        val snow = (previous.snow + dt * (0.006f + bands.treble * 0.022f) -
            dt * (0.0015f + bands.bass * 0.001f)).coerceIn(0f, 1f)
        val puddleTarget = (0.12f + bands.bass * 0.76f + bands.mid * 0.12f).coerceIn(0f, 1f)
        val puddle = approach(previous.puddle, puddleTarget, dt * 1.8f).coerceIn(0f, 1f)
        val gustTarget = (bands.bass * 0.72f + bands.mid * 0.28f).coerceIn(0f, 1f)
        val gust = approach(previous.gust, gustTarget, dt * 2.4f).coerceIn(0f, 1f)
        return State(
            snow = snow,
            puddle = puddle,
            bass = approach(previous.bass, bands.bass, dt * 7f).coerceIn(0f, 1f),
            mid = approach(previous.mid, bands.mid, dt * 6f).coerceIn(0f, 1f),
            treble = approach(previous.treble, bands.treble, dt * 8f).coerceIn(0f, 1f),
            gust = gust
        )
    }

    private fun safe(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private fun approach(current: Float, target: Float, amount: Float): Float =
        current + (target - current) * amount.coerceIn(0f, 1f)
}
