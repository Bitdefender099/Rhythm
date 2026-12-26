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
    fun sanitizingRepairsDuplicateIdsWithoutDroppingBands() {
        val duplicate = PeqFilter(id = "same")
        val clean = PeqSettings(filters = listOf(duplicate, duplicate)).sanitized()

        assertEquals(2, clean.filters.size)
        assertEquals(2, clean.filters.map { it.id }.toSet().size)
        assertTrue(clean.filters.all { it.id.isNotBlank() })
    }
}
