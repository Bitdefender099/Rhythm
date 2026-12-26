package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartEqLearningTest {
    @Test
    fun learnedProfileBuildsBothFullGraphicCurveAndParametricBands() {
        val curve = List(GraphicEq64.BAND_COUNT) { index ->
            when {
                index < 12 -> 3.0f
                index in 28..39 -> 2.0f
                index > 52 -> -1.5f
                else -> 0f
            }
        }
        val profile = SmartEqLearnedProfile(
            key = "artist:example",
            scope = "artist",
            name = "My Smart Profile",
            bandsDb = curve,
            likes = 4,
            skips = 1,
            tuningSessions = 3,
            confidence = 0.8f
        )
        val peq = profile.toParametricSettings()

        assertEquals(GraphicEq64.BAND_COUNT, profile.bandsDb.size)
        assertEquals(12, peq.filters.size)
        assertEquals("My Smart Profile", peq.sourceName)
        assertTrue(peq.filters.all { it.q in 0.1..16.0 && it.gainDb in -12.0..12.0 })
        assertTrue(peq.filters.zipWithNext().all { (left, right) -> left.frequencyHz < right.frequencyHz })
    }
}
