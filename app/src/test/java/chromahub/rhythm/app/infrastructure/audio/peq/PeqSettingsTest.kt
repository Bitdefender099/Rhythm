package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeqSettingsTest {
    @Test
    fun appendFilterAlwaysAddsOneUniqueBandUntilLimit() {
        var settings = PeqSettings(filters = listOf(PeqFilter()))
        val originalId = settings.filters.single().id

        repeat(PeqSettings.MAX_FILTERS - 1) { index ->
            val before = settings.filters.size
            settings = settings.appendFilter(
                PeqFilter(frequencyHz = 100.0 + index, id = "candidate-$index")
            )
            assertEquals(before + 1, settings.filters.size)
        }

        assertEquals(PeqSettings.MAX_FILTERS, settings.filters.size)
        assertEquals(PeqSettings.MAX_FILTERS, settings.filters.map { it.id }.toSet().size)
        assertNotEquals(originalId, settings.filters[1].id)

        val restored = PeqSettings.fromJson(PeqSettings.toJson(settings))
        assertEquals(PeqSettings.MAX_FILTERS, restored?.filters?.size)
        assertEquals(settings.filters.map { it.id }, restored?.filters?.map { it.id })

        val atLimit = settings.appendFilter(PeqFilter(frequencyHz = 2000.0))
        assertEquals(PeqSettings.MAX_FILTERS, atLimit.filters.size)
        assertEquals(settings.filters.map { it.id }, atLimit.filters.map { it.id })
    }

    @Test
    fun flatParametricDefaultsExposeSixtyFourEditableZeroGainBands() {
        val flat = PeqSettings.flatParametric()

        assertEquals(GraphicEq64.BAND_COUNT, flat.filters.size)
        assertEquals(GraphicEq64.CENTER_FREQUENCIES_HZ.toList(), flat.filters.map { it.frequencyHz })
        assertTrue(flat.filters.all { it.enabled && it.gainDb == 0.0 })
        assertTrue(flat.isFlat)
        assertEquals(64, flat.filters.map { it.id }.toSet().size)
    }

    @Test
    fun preampEnabledSurvivesJsonRoundTripAndChangesOutputLevel() {
        // Ten-band PEQ JSON takes the legacy migration path; migration must
        // retain the explicit preamp switch and its gain.
        val settings = PeqSettings(
            preampDb = -6.0,
            preampEnabled = true,
            sourceName = "Manual PEQ",
            filters = List(10) { index ->
                PeqFilter(
                    type = PeqFilterType.PEAKING,
                    frequencyHz = 31.0 * (index + 1),
                    gainDb = 0.0,
                    enabled = false
                )
            }
        )

        val restored = requireNotNull(PeqSettings.fromJson(PeqSettings.toJson(settings)))
        assertTrue(restored.preampEnabled)
        assertEquals(-6.0, restored.preampDb, 0.0)

        val processor = ParametricEqProcessor().apply {
            configure(sampleRate = 48_000, channelCount = 2)
            updateSettings(restored)
            setEnabled(true)
        }
        val samples = DoubleArray(2_000) { 0.5 }
        processor.process(samples, samples.size)

        val expected = 0.5 * Math.pow(10.0, -6.0 / 20.0)
        assertEquals(expected, samples.last(), 1.0e-6)
        assertNotEquals(0.5, samples.last(), 1.0e-6)
    }

    @Test
    fun sixtyFourGraphicBandsAtPlusSixDbMeasureSixDbAcrossSpectrum() {
        val settings = PeqSettings(
            filters = GraphicEq64.CENTER_FREQUENCIES_HZ.map { frequency ->
                PeqFilter(
                    type = PeqFilterType.PEAKING,
                    frequencyHz = frequency,
                    gainDb = 6.0,
                    q = GraphicEq64.BAND_Q,
                    enabled = true
                )
            }
        )

        val calibrated = GraphicEq64.calibrate(settings)
        val measured = listOf(100.0, 1_000.0, 10_000.0).associateWith { frequency ->
            PeqMath.responseDb(calibrated, frequency)
        }
        println(
            "64-band +6 dB measured response: " +
                measured.entries.joinToString { "${it.key.toInt()} Hz=${"%.3f".format(java.util.Locale.ROOT, it.value)} dB" }
        )

        measured.forEach { (frequency, value) ->
            assertEquals("response at ${frequency.toInt()} Hz", 6.0, value, 1.0)
        }
    }


    @Test
    fun graphicCalibrationTracksSixDbAt44100And96000Hz() {
        val settings = PeqSettings(
            filters = GraphicEq64.CENTER_FREQUENCIES_HZ.map { frequency ->
                PeqFilter(
                    type = PeqFilterType.PEAKING,
                    frequencyHz = frequency,
                    gainDb = 6.0,
                    q = GraphicEq64.BAND_Q,
                    enabled = true
                )
            }
        )
        for (rate in listOf(44_100.0, 96_000.0)) {
            val calibrated = GraphicEq64.calibrate(settings, rate)
            val measured = listOf(100.0, 1_000.0, 10_000.0).associateWith { frequency ->
                PeqMath.responseDb(calibrated, frequency, rate)
            }
            println(
                "64-band +6 dB at ${rate.toInt()} Hz: " +
                    measured.entries.joinToString { "${it.key.toInt()} Hz=${"%.3f".format(java.util.Locale.ROOT, it.value)} dB" }
            )
            measured.forEach { (frequency, value) ->
                assertEquals("${rate.toInt()} Hz response at ${frequency.toInt()} Hz", 6.0, value, 1.0)
            }
        }
    }

    @Test
    fun phaseAndGroupDelayResponsesAreFiniteAndRespectFlatCascade() {
        val flat = PeqSettings(filters = emptyList())
        for (rate in listOf(44_100.0, 48_000.0, 96_000.0, 192_000.0)) {
            for (frequency in listOf(30.0, 100.0, 1_000.0, 10_000.0, rate * 0.45)) {
                assertEquals(0.0, PeqMath.phaseResponseRadians(flat, frequency, rate), 1e-12)
                assertEquals(0.0, PeqMath.groupDelaySamples(flat, frequency, rate), 1e-9)
            }
        }

        val lowPass = PeqSettings(
            filters = listOf(
                PeqFilter(
                    type = PeqFilterType.LOW_PASS,
                    frequencyHz = 1_000.0,
                    q = 0.7071,
                    enabled = true
                )
            )
        )
        val phase = PeqMath.phaseResponseRadians(lowPass, 1_000.0, 48_000.0)
        val delay = PeqMath.groupDelaySamples(lowPass, 1_000.0, 48_000.0)
        assertTrue("Low-pass phase must be finite and non-zero", phase.isFinite() && kotlin.math.abs(phase) > 0.1)
        assertTrue("Low-pass group delay must be finite and positive", delay.isFinite() && delay > 0.0)

        val cascade = lowPass.copy(
            filters = lowPass.filters + PeqFilter(
                type = PeqFilterType.PEAKING,
                frequencyHz = 2_500.0,
                gainDb = 4.0,
                q = 1.0
            )
        )
        val expected = kotlin.math.atan2(
            kotlin.math.sin(
                PeqMath.filterPhaseRadians(cascade.filters[0], 1_000.0) +
                    PeqMath.filterPhaseRadians(cascade.filters[1], 1_000.0)
            ),
            kotlin.math.cos(
                PeqMath.filterPhaseRadians(cascade.filters[0], 1_000.0) +
                    PeqMath.filterPhaseRadians(cascade.filters[1], 1_000.0)
            )
        )
        assertEquals(expected, PeqMath.phaseResponseRadians(cascade, 1_000.0), 1e-12)
        assertTrue(PeqMath.phaseResponseDegrees(cascade, 1_000.0).isFinite())
        assertTrue(PeqMath.groupDelaySamples(cascade, 1_000.0).isFinite())
    }

    @Test
    fun sanitizingRepairsDuplicateIdsWithoutDroppingBands() {
        val duplicate = PeqFilter(id = "same")
        val clean = PeqSettings(filters = listOf(duplicate, duplicate)).sanitized()

        assertEquals(2, clean.filters.size)
        assertEquals(2, clean.filters.map { it.id }.toSet().size)
        assertTrue(clean.filters.all { it.id.isNotBlank() })
    }
}
