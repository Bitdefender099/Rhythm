package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin
import kotlin.math.sinh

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

    @Test fun digitalBandQUsesTheExactRbJBandwidthTransform() {
        for (rate in doubleArrayOf(44_100.0, 48_000.0, 96_000.0, 192_000.0)) {
            for (index in intArrayOf(0, 31, 63)) {
                val center = GraphicEq64.CENTER_FREQUENCIES_HZ[index]
                if (!GraphicEq64.isRenderableAt(rate, center)) continue
                val w = 2.0 * Math.PI * center / rate
                val expected = 1.0 / (2.0 * sinh(
                    kotlin.math.ln(2.0) / 2.0 *
                        GraphicEq64.BANDWIDTH_OCTAVES * (w / sin(w))
                ))
                val actual = GraphicEq64.digitalBandQ(center, rate)
                assertEquals("digital Q at $rate Hz / $center Hz", expected, actual, 1.0e-12)
                assertTrue("digital Q must remain finite and positive", actual.isFinite() && actual > 0.0)
            }
        }
        assertEquals(
            GraphicEq64.BAND_Q,
            GraphicEq64.digitalBandQ(20.0, 192_000.0),
            1.0e-4
        )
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

    
    @Test fun rbjShelfSlopeKeepsCorrectLowAndHighFrequencyEndpoints() {
        for (rate in intArrayOf(44_100, 48_000, 96_000, 192_000)) {
            val low = PeqFilter(PeqFilterType.LOW_SHELF, 120.0, 6.0, 0.7)
            val high = PeqFilter(PeqFilterType.HIGH_SHELF, 8_000.0, 5.0, 0.7)
            assertEquals("low-shelf passband at $rate", 6.0,
                PeqMath.filterDb(low, 20.0, rate.toDouble()), 0.12)
            assertEquals("low-shelf stopband at $rate", 0.0,
                PeqMath.filterDb(low, minOf(18_000.0, rate * 0.4), rate.toDouble()), 0.12)
            assertEquals("high-shelf stopband at $rate", 0.0,
                PeqMath.filterDb(high, 100.0, rate.toDouble()), 0.12)
            assertEquals("high-shelf passband at $rate", 5.0,
                PeqMath.filterDb(high, rate * 0.4, rate.toDouble()), 0.15)
        }
    }

    @Test fun coefficientGenerationRemainsFiniteAndStableAtSampleRateEdges() {
        for (rate in intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            for (type in PeqFilterType.entries) {
                for (frequency in doubleArrayOf(20.0, 105.0, 1_000.0, rate * 0.45)) {
                    val filter = PeqFilter(type, frequency, 18.0, 0.1)
                    val c = PeqMath.coefficients(filter, rate.toDouble())
                    assertTrue("non-finite $type coefficients at $rate/$frequency", c.all { it.isFinite() })
                    assertTrue("unstable denominator at $rate/$frequency",
                        kotlin.math.abs(c[4]) < 1.0 &&
                            1.0 + c[3] + c[4] > 0.0 && 1.0 - c[3] + c[4] > 0.0)
                }
            }
        }
    }

    @Test fun rapidOppositeEqUpdatesRemainFiniteDuringCoefficientRamps() {
        for (rate in intArrayOf(44_100, 48_000, 96_000, 192_000)) {
            val engine = ParametricEqProcessor().apply { configure(rate, 2); setEnabled(true) }
            val positive = PeqSettings(filters = listOf(
                PeqFilter(frequencyHz = 1_000.0, gainDb = 18.0, q = 0.2)))
            val negative = PeqSettings(filters = listOf(
                PeqFilter(frequencyHz = 1_000.0, gainDb = -18.0, q = 8.0)))
            repeat(8) { cycle ->
                engine.updateSettings(if (cycle % 2 == 0) positive else negative)
                val pcm = DoubleArray(4096) { i ->
                    0.25 * sin(2.0 * Math.PI * 997.0 * (i / 2) / rate)
                }
                engine.process(pcm, pcm.size)
                assertTrue("transition produced non-finite PCM at $rate", pcm.all { it.isFinite() })
            }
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


    @Test fun graphicCalibrationUsesThePlaybackSampleRateAndKeepsUnrenderableBandsNeutral() {
        val source = PeqSettings(filters = GraphicEq64.CENTER_FREQUENCIES_HZ.mapIndexed { index, hz ->
            PeqFilter(
                frequencyHz = hz,
                gainDb = if (index == 63) 6.0 else 0.0,
                q = GraphicEq64.BAND_Q
            )
        })
        for (rate in doubleArrayOf(44_100.0, 48_000.0, 96_000.0)) {
            val calibrated = GraphicEq64.calibrate(source, rate)
            assertEquals(64, calibrated.filters.size)
            assertTrue("non-finite calibrated gain at $rate", calibrated.filters.all { it.gainDb.isFinite() })
            val highest = calibrated.filters.last()
            if (highest.frequencyHz >= rate * 0.49) {
                assertFalse("band above Nyquist guard must be disabled at $rate", highest.enabled)
            } else {
                val response = PeqMath.filtersDb(calibrated.filters, highest.frequencyHz, rate)
                assertEquals("calibrated center response at $rate", 6.0, response, 0.25)
            }
        }
    }

    @Test fun graphicCalibrationDisablesBandsOutsideTheNyquistGuard() {
        val source = PeqSettings(filters = GraphicEq64.CENTER_FREQUENCIES_HZ.map { hz ->
            PeqFilter(frequencyHz = hz, gainDb = 5.0, q = GraphicEq64.BAND_Q)
        })
        val calibrated = GraphicEq64.calibrate(source, 32_000.0)
        calibrated.filters.forEachIndexed { index, filter ->
            val renderable = GraphicEq64.isRenderableAt(32_000.0, filter.frequencyHz)
            assertEquals("renderability mismatch at band $index", renderable, filter.enabled)
            if (!renderable) assertEquals("unrenderable band gain at $index", 0.0, filter.gainDb, 0.0)
        }
        assertTrue(calibrated.filters.any { !it.enabled })
        assertTrue(calibrated.filters.filter { it.enabled }.all { it.gainDb.isFinite() })
        assertTrue("all published Q values must remain finite and positive",
            calibrated.filters.all { it.q.isFinite() && it.q > 0.0 })
    }

    @Test fun playbackCalibrationCacheUsesExactRateForAllSupportedRates() {
        val source = PeqSettings(filters = GraphicEq64.CENTER_FREQUENCIES_HZ.mapIndexed { index, hz ->
            PeqFilter(
                frequencyHz = hz,
                gainDb = if (index == GraphicEq64.BAND_COUNT - 1) 6.0 else 0.0,
                q = GraphicEq64.BAND_Q
            )
        })
        val processor = RhythmParametricEqAudioProcessor()
        processor.updateGraphicSettings(source)

        for (rate in intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            val highest = processor.currentGraphicSettings(rate).filters.last()
            if (GraphicEq64.isRenderableAt(rate.toDouble(), highest.frequencyHz)) {
                assertEquals(
                    "cached digital Q must match playback rate $rate",
                    GraphicEq64.digitalBandQ(highest.frequencyHz, rate.toDouble()),
                    highest.q,
                    1.0e-12
                )
                assertTrue("highest band must remain enabled at $rate", highest.enabled)
            } else {
                assertFalse("highest band must be disabled at $rate", highest.enabled)
                assertEquals(GraphicEq64.BAND_Q, highest.q, 1.0e-12)
            }
        }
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
