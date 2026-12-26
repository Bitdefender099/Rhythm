package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParametricEqProcessorFlatParityTest {
    @Test
    fun enablingFlatEqIsBitIdenticalToBypassIncludingPeaks() {
        val input = doubleArrayOf(
            0.0, 0.0, 0.25, -0.25, 0.98, -0.98, 0.999, -0.999,
            1.0, -1.0, 1.08, -1.08, 0.125, -0.125, 0.0, 0.0
        )
        val bypass = input.copyOf()
        val processed = input.copyOf()
        val engine = ParametricEqProcessor().apply {
            configure(48_000, 2)
            updateSettings(PeqSettings.flatParametric())
            setEnabled(true)
        }

        engine.process(processed, processed.size)

        assertArrayEquals("flat EQ must be exact bypass, including over-range peaks", bypass, processed, 0.0)
        assertTrue(engine.isBypassed())
    }
}
