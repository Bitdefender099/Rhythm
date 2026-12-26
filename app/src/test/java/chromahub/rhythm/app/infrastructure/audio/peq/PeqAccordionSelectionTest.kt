package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.assertEquals
import org.junit.Test

class PeqAccordionSelectionTest {
    @Test fun selectingAnotherBandCollapsesThePreviousOne() {
        assertEquals("band-b", PeqAccordionSelection.toggle("band-a", "band-b"))
    }

    @Test fun tappingExpandedBandCollapsesIt() {
        assertEquals(null, PeqAccordionSelection.toggle("band-a", "band-a"))
    }

    @Test fun removedBandCannotRemainExpanded() {
        val filters = listOf(PeqFilter(id = "band-b"))
        assertEquals("band-b", PeqAccordionSelection.retainExisting("band-b", filters))
        assertEquals(null, PeqAccordionSelection.retainExisting("band-a", filters))
    }
}
