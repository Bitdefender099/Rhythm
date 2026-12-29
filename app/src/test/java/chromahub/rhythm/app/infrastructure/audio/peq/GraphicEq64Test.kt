package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class GraphicEq64Test {
    @Test fun bandUpdateChangesOnlyTheSelectedBandAndPreservesDragPrecision() {
        val original = List(GraphicEq64.BAND_COUNT) { it.toFloat() }
        val updated = GraphicEq64.updateBandGain(original, 23, 4.237f)

        assertEquals(4.237f, updated[23], 0.000001f)
        assertEquals(original.size, updated.size)
        original.indices.filter { it != 23 }.forEach { index ->
            assertEquals(original[index], updated[index], 0f)
        }
        assertEquals(original[23], original.toList()[23], 0f)
    }

    @Test fun bandGainSanitizationClampsBoundsWithoutRounding() {
        assertEquals(1.237f, GraphicEq64.sanitizeGainDb(1.237f), 0.000001f)
        assertEquals(-15f, GraphicEq64.sanitizeGainDb(-20f), 0f)
        assertEquals(15f, GraphicEq64.sanitizeGainDb(20f), 0f)
        assertEquals(0f, GraphicEq64.sanitizeGainDb(Float.NaN), 0f)
    }

    @Test fun geometricBandEdgesAndQMatchThe64BandSpacing() {
        val ratio = GraphicEq64.CENTER_RATIO
        assertEquals(GraphicEq64.CENTER_FREQUENCIES_HZ[1] / GraphicEq64.CENTER_FREQUENCIES_HZ[0], ratio, 1e-12)
        assertEquals(GraphicEq64.CENTER_FREQUENCIES_HZ[0] / kotlin.math.sqrt(ratio), GraphicEq64.LOWER_EDGES_HZ[0], 1e-12)
        assertEquals(GraphicEq64.CENTER_FREQUENCIES_HZ.last() * kotlin.math.sqrt(ratio), GraphicEq64.UPPER_EDGES_HZ.last(), 1e-8)
        val expectedQ = 1.0 / (kotlin.math.sqrt(ratio) - 1.0 / kotlin.math.sqrt(ratio))
        assertEquals(expectedQ, GraphicEq64.BAND_Q, 1e-12)
        assertEquals(kotlin.math.ln(ratio) / kotlin.math.ln(2.0), GraphicEq64.BANDWIDTH_OCTAVES, 1e-12)
    }

    @Test fun exact64LogCentersInclude20HzAnd20kHz() {
        val f = GraphicEq64.CENTER_FREQUENCIES_HZ
        assertEquals(64, f.size)
        assertEquals(20.0, f.first(), 1e-12)
        assertEquals(20_000.0, f.last(), 1e-8)
        for (i in 1 until f.size) assertTrue(f[i] > f[i - 1])
        val ratio = f[1] / f[0]
        for (i in 2 until f.size) assertEquals(ratio, f[i] / f[i - 1], 1e-10)
    }

    @Test fun zeroGainHasUnityResponse() {
        val settings = PeqFitter.from10BandDirect(List(10) { 0f })
        assertEquals(64, settings.filters.size)
        for (frequency in doubleArrayOf(20.0, 80.0, 1_000.0, 10_000.0, 20_000.0)) {
            assertEquals(0.0, PeqMath.responseDb(settings, frequency), 1e-9)
        }
        assertTrue(settings.isFlat)
    }

    @Test fun oneBandNeighborBleedIsMeasuredAtAdjacentCenters() {
        val gains = MutableList(GraphicEq64.BAND_COUNT) { 0f }
        val selected = 31
        gains[selected] = 6f
        val lower = PeqMath.graphicEqResponseDb(gains, GraphicEq64.CENTER_FREQUENCIES_HZ[selected - 1])
        val center = PeqMath.graphicEqResponseDb(gains, GraphicEq64.CENTER_FREQUENCIES_HZ[selected])
        val upper = PeqMath.graphicEqResponseDb(gains, GraphicEq64.CENTER_FREQUENCIES_HZ[selected + 1])
        val spacingRatio = GraphicEq64.CENTER_FREQUENCIES_HZ[selected + 1] / GraphicEq64.CENTER_FREQUENCIES_HZ[selected]

        println("GraphicEQ64 Q=${GraphicEq64.BAND_Q}, adjacentSpacingRatio=$spacingRatio, " +
            "selectedCenterDb=$center, lowerNeighborDb=$lower, upperNeighborDb=$upper")
        assertEquals(6.0, center, 1e-6)
        assertTrue("lower neighbor response must be finite", lower.isFinite())
        assertTrue("upper neighbor response must be finite", upper.isFinite())
        assertTrue("neighbor skirt must be below selected center", lower < center && upper < center)
    }

    @Test fun bandsAboveNyquistGuardAreIdentityInsteadOfBeingFoldedDown() {
        for (rate in intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            val highCenter = 20_000.0
            val filter = PeqFilter(frequencyHz = highCenter, gainDb = 12.0, q = GraphicEq64.BAND_Q)
            val coefficients = PeqMath.coefficients(filter, rate.toDouble())
            if (highCenter >= rate * 0.49) {
                assertArrayEquals("unrenderable band must be identity at $rate Hz", doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0), coefficients, 0.0)
            } else {
                assertTrue("renderable band must have finite coefficients at $rate Hz", coefficients.all { it.isFinite() })
                assertTrue("renderable band must not be identity at $rate Hz", coefficients.any { it != doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)[0] })
            }
        }
    }

    @Test fun graphicCalibrationCompensatesSummedBandOverlapAtTheActiveRate() {
        for (rate in intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            val gains = List(GraphicEq64.BAND_COUNT) { i -> if (i == 31) 6.0 else 0.0 }
            val source = PeqSettings(filters = GraphicEq64.CENTER_FREQUENCIES_HZ.mapIndexed { i, f ->
                PeqFilter(frequencyHz = f, gainDb = gains[i], q = GraphicEq64.BAND_Q, enabled = i == 31)
            })
            val calibrated = GraphicEq64.calibrate(source, rate.toDouble())
            val center = GraphicEq64.CENTER_FREQUENCIES_HZ[31]
            if (center < rate * 0.49) {
                assertEquals("selected band center at $rate Hz", 6.0,
                    PeqMath.filtersDb(calibrated.filters, center, rate.toDouble()), 0.08)
            }
            assertTrue(calibrated.filters.all { it.q.isFinite() && it.q > 0.0 })
        }
    }

    @Test fun calibrationDoesNotRewriteCustomParametricEq() {
        val custom = PeqSettings(filters = listOf(PeqFilter(frequencyHz = 997.0, gainDb = 3.0, q = 1.2)))
        assertSame(custom, GraphicEq64.calibrate(custom, 96_000.0))
    }

    @Test fun sampleRates44100And48000RemainFinite() {
        for (rate in intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            val engine = ParametricEqProcessor()
            engine.configure(rate, 2)
            engine.setEnabled(true)
            engine.updateSettings(PeqFitter.from10BandDirect(List(10) { if (it == 0) 6f else -2f }))
            val pcm = DoubleArray(8192) { i -> 0.2 * sin(2.0 * Math.PI * 35.0 * i / rate) }
            engine.process(pcm, pcm.size)
            assertTrue("non-finite sample at $rate Hz", pcm.all { it.isFinite() })
        }
    }

    @Test fun dspModeIsStrictlyMutuallyExclusive() {
        assertEquals(setOf(EqualizerDspMode.GRAPHIC_64), EqualizerDspMode.activeStages(EqualizerDspMode.GRAPHIC_64, true))
        assertEquals(setOf(EqualizerDspMode.PARAMETRIC), EqualizerDspMode.activeStages(EqualizerDspMode.PARAMETRIC, true))
        assertTrue(EqualizerDspMode.activeStages(EqualizerDspMode.PARAMETRIC, false).isEmpty())

        val graphic = PeqFitter.from10BandDirect(List(10) { 1f })
        val parametric = PeqSettings(filters = listOf(PeqFilter(type = PeqFilterType.LOW_PASS)))
        assertTrue(EqualizerDspMode.accepts(EqualizerDspMode.GRAPHIC_64, graphic))
        assertFalse(EqualizerDspMode.accepts(EqualizerDspMode.GRAPHIC_64, parametric))
        assertTrue(EqualizerDspMode.accepts(EqualizerDspMode.PARAMETRIC, parametric))
        assertTrue(EqualizerDspMode.accepts(EqualizerDspMode.PARAMETRIC, PeqSettings(preampDb = -3.0)))
        assertFalse(EqualizerDspMode.accepts(EqualizerDspMode.PARAMETRIC, PeqSettings()))
    }

    @Test fun numericFieldsClampAndFilterTypePickerUsesKnownTypes() {
        assertEquals(20.0, PeqNumericInput.frequencyHz(-5.0), 0.0)
        assertEquals(20_000.0, PeqNumericInput.frequencyHz(50_000.0), 0.0)
        assertEquals(1_000.0, PeqNumericInput.frequencyHz(Double.NaN), 0.0)
        assertEquals(-15.0, PeqNumericInput.gainDb(-90.0), 0.0)
        assertEquals(15.0, PeqNumericInput.gainDb(90.0), 0.0)
        assertEquals(16.0, PeqNumericInput.q(90.0), 0.0)
        assertEquals(0.7071, PeqNumericInput.q(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(12.0, PeqNumericInput.preampDb(40.0), 0.0)
        assertEquals(-24.0, PeqNumericInput.preampDb(-40.0), 0.0)
        assertEquals(PeqFilterType.LOW_SHELF, PeqFilterType.fromCode("LSC"))
        assertTrue(PeqFilterType.entries.contains(PeqFilterType.HIGH_PASS))
    }

    @Test fun legacyTenBandValuesMigrateLogarithmically() {
        val migrated = GraphicEq64.legacyTenBandTo64(listOf(6f,4f,2f,0f,-2f,-1f,0f,1f,3f,5f))
        assertEquals(64, migrated.size)
        assertEquals(6f, migrated.first(), 0.001f)
        assertEquals(5f, migrated.last(), 0.001f)
        assertTrue(migrated.all { it.isFinite() && it in -15f..15f })
        val parsed = PeqSettings.fromJson("[6,4,2,0,-2,-1,0,1,3,5]")
        assertEquals(64, parsed?.filters?.size)
    }
}
