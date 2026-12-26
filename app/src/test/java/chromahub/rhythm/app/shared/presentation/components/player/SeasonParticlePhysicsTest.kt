/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.components.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonParticlePhysicsTest {
    @Test fun snowAccumulationIsMonotonicWithinBoundsDuringHeavySnow() {
        var state = SeasonParticlePhysics.State()
        repeat(20_000) {
            val next = SeasonParticlePhysics.step(state, 1f / 60f,
                SeasonParticlePhysics.Bands(bass = 0.2f, mid = 0.6f, treble = 1f))
            assertTrue(next.snow >= state.snow)
            assertTrue(next.snow in 0f..1f)
            state = next
        }
        assertEquals(1f, state.snow, 0.0001f)
    }

    @Test fun puddleAndAudioEnvelopesStayBoundedForExtremeInputs() {
        var state = SeasonParticlePhysics.State()
        repeat(10_000) {
            state = SeasonParticlePhysics.step(state, 0.5f,
                SeasonParticlePhysics.Bands(bass = 9f, mid = -3f, treble = Float.NaN))
            assertTrue(state.puddle in 0f..1f)
            assertTrue(state.bass in 0f..1f)
            assertTrue(state.mid in 0f..1f)
            assertTrue(state.gust in 0f..1f)
        }
    }

    @Test fun frameDeltaIsCappedAndSilentStateRelaxesTowardQuiet() {
        val loud = SeasonParticlePhysics.step(SeasonParticlePhysics.State(),
            0.05f, SeasonParticlePhysics.Bands(1f, 1f, 1f))
        val capped = SeasonParticlePhysics.step(SeasonParticlePhysics.State(),
            5f, SeasonParticlePhysics.Bands(1f, 1f, 1f))
        assertEquals(loud, capped)
        val quiet = SeasonParticlePhysics.step(loud, 0.05f, SeasonParticlePhysics.Bands())
        assertTrue(quiet.bass < loud.bass)
        assertTrue(quiet.mid < loud.mid)
        assertTrue(quiet.treble < loud.treble)
    }
}
