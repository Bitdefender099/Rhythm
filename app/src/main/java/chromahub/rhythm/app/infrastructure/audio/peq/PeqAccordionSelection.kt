/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.peq

/** Pure single-selection state for the compact 64-band PEQ accordion. */
object PeqAccordionSelection {
    fun toggle(currentId: String?, tappedId: String): String? =
        if (currentId == tappedId) null else tappedId

    fun retainExisting(currentId: String?, filters: List<PeqFilter>): String? =
        currentId?.takeIf { selected -> filters.any { it.id == selected } }
}
