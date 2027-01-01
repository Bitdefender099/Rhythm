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
    @Test
    fun enabledLowPassAndHighPassFiltersRunWithoutGainParameters() {
        val cases = listOf(
            PeqFilterType.LOW_PASS to 8_000.0,
            PeqFilterType.HIGH_PASS to 50.0
        )
        for ((type, testFrequency) in cases) {
            val engine = ParametricEqProcessor().apply {
                configure(48_000, 2)
                updateSettings(PeqSettings(filters = listOf(
                    PeqFilter(type = type, frequencyHz = 1_000.0, gainDb = 0.0, q = 0.7071)
                )))
                setEnabled(true)
            }
            val input = DoubleArray(8_192) { index ->
                0.5 * kotlin.math.sin(2.0 * Math.PI * testFrequency * (index / 2) / 48_000.0)
            }
            val original = input.copyOf()
            engine.process(input, input.size)

            val start = 4_192
            val inputRms = kotlin.math.sqrt(original.drop(start).map { it * it }.average())
            val outputRms = kotlin.math.sqrt(input.drop(start).map { it * it }.average())
            assertTrue("$type filter was not applied; output RMS=$outputRms input RMS=$inputRms",
                outputRms < inputRms * 0.2)
        }
    }

    @Test
    fun resetStateRebuildsUnchangedFilterTargets() {
        val settings = PeqSettings(filters = listOf(
            PeqFilter(frequencyHz = 1_000.0, gainDb = 12.0, q = 1.0)
        ))
        val engine = ParametricEqProcessor().apply {
            configure(48_000, 2)
            updateSettings(settings)
            setEnabled(true)
        }
        val warmup = DoubleArray(8_192) { index ->
            0.1 * kotlin.math.sin(2.0 * Math.PI * 1_000.0 * (index / 2) / 48_000.0)
        }
        engine.process(warmup, warmup.size)

        engine.resetState()
        val input = DoubleArray(8_192) { index ->
            0.1 * kotlin.math.sin(2.0 * Math.PI * 1_000.0 * (index / 2) / 48_000.0)
        }
        val inputRms = kotlin.math.sqrt(input.map { it * it }.average())
        engine.process(input, input.size)
        val outputRms = kotlin.math.sqrt(input.map { it * it }.average())

        assertTrue("unchanged PEQ targets were not rebuilt after reset", outputRms > inputRms * 2.0)
    }


    @Test
    fun comparatorStatePublishedByChildIsVisibleAtRootAndSibling() {
        val root = RhythmParametricEqAudioProcessor()
        val childA = RhythmParametricEqAudioProcessor().apply { setParent(root) }
        val childB = RhythmParametricEqAudioProcessor().apply { setParent(root) }

        val bypassed = chromahub.rhythm.app.infrastructure.audio.dsp.DspAbComparatorState(
            bypassed = true,
            compensationDb = -4.5f
        )
        childA.setDspAbComparatorState(bypassed)

        assertTrue(root.dspAbComparatorStateSnapshot() == bypassed)
        assertTrue(childB.dspAbComparatorStateSnapshot() == bypassed)

        val active = chromahub.rhythm.app.infrastructure.audio.dsp.DspAbComparatorState(
            bypassed = false,
            compensationDb = 3.0f
        )
        root.setDspAbComparatorState(active)
        assertTrue(childA.dspAbComparatorStateSnapshot() == active)
        assertTrue(childB.dspAbComparatorStateSnapshot() == active)
    }

}
