package chromahub.rhythm.app.infrastructure.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class DspAbComparatorTest {
    @Test
    fun compensationIsClampedAndConvertedFromDbToLinearGain() {
        assertEquals(-12.0f, DspAbComparator.clampCompensationDb(-20.0f), 0.0f)
        assertEquals(12.0f, DspAbComparator.clampCompensationDb(20.0f), 0.0f)
        assertEquals(0.0f, DspAbComparator.clampCompensationDb(Float.NaN), 0.0f)

        assertEquals(1.0, DspAbComparator.gainForDb(0.0), 1e-12)
        assertEquals(10.0.pow(-12.0 / 20.0), DspAbComparator.gainForDb(-12.0), 1e-12)
        assertEquals(10.0.pow(12.0 / 20.0), DspAbComparator.gainForDb(12.0), 1e-12)
        assertEquals(10.0.pow(12.0 / 20.0), DspAbComparator.gainForDb(30.0), 1e-12)
    }

    @Test
    fun gainRampReachesTargetAndResetReturnsToUnity() {
        val ramp = DspAbGainRamp(sampleRate = 1_000, rampDurationMs = 10)
        ramp.setTargetDb(6.0)

        val first = ramp.nextGain()
        assertTrue(first > 1.0)
        assertTrue(first < DspAbComparator.gainForDb(6.0))
        repeat(9) { ramp.nextGain() }
        assertEquals(DspAbComparator.gainForDb(6.0), ramp.nextGain(), 1e-12)

        ramp.reset(sampleRate = 2_000)
        assertEquals(1.0, ramp.nextGain(), 0.0)
        ramp.setTargetDb(-6.0)
        assertTrue(ramp.nextGain() < 1.0)
    }
}
