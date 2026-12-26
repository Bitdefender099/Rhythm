/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DlnaOutputRepositoryTest {
    private fun renderer(udn: String, name: String) = DlnaRenderer(
        friendlyName = name,
        udn = udn,
        location = URL("http://192.168.1.9:1900/description.xml"),
        controlUrl = URL("http://192.168.1.9:52323/upnp/control/AVTransport"),
        serviceType = "urn:schemas-upnp-org:service:AVTransport:1"
    )

    @Test
    fun mergeRetainsCachedAndConnectedDevicesWhenRescanReturnsPartialList() {
        val cached = renderer("uuid:cached", "Previously discovered")
        val connected = renderer("uuid:active", "Sony BDV-E880")
        val fresh = renderer("uuid:fresh", "New renderer")

        val merged = mergeDlnaRenderers(
            cached = listOf(cached, connected),
            discovered = listOf(fresh),
            connected = connected
        )

        assertEquals(listOf("uuid:cached", "uuid:active", "uuid:fresh"), merged.map { it.udn })
        assertNotNull(merged.firstOrNull { it.udn == connected.udn })
    }

    @Test
    fun mergeReplacesCachedRecordWithFreshRecordForSameUdn() {
        val stale = renderer("uuid:sony", "Old name")
        val fresh = renderer("uuid:sony", "Sony BDV-E880")

        val merged = mergeDlnaRenderers(
            cached = listOf(stale),
            discovered = listOf(fresh),
            connected = null
        )

        assertEquals(1, merged.size)
        assertEquals("Sony BDV-E880", merged.single().friendlyName)
    }

    @Test
    fun connectedRecordWinsOverStaleDiscoveryRecord() {
        val discovered = renderer("uuid:sony", "Sony renderer")
        val connected = renderer("uuid:sony", "Sony BDV-E880")

        val merged = mergeDlnaRenderers(
            cached = emptyList(),
            discovered = listOf(discovered),
            connected = connected
        )

        assertEquals("Sony BDV-E880", merged.single().friendlyName)
    }
}
