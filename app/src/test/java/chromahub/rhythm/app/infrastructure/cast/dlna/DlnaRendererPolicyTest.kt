/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaRendererPolicyTest {
    @Test
    fun samsungAllSharePrefersAdvertisedRawLpcm() {
        val sink = listOf(
            "http-get:*:audio/wav:DLNA.ORG_FLAGS=9d700000000000000000000000000000",
            "http-get:*:audio/L16:DLNA.ORG_PN=LPCM;DLNA.ORG_FLAGS=ED100000000000000000000000000000"
        )
        val decision = DlnaRendererPolicy.decide("Samsung Electronics / UA46D6400", "Samsung TV", sink)
        assertEquals(DlnaRendererPolicy.Family.SAMSUNG_LEGACY, decision.family)
        assertTrue(decision.rawPcm)
        assertTrue(requireNotNull(decision.protocolInfo).contains("audio/L16"))
        assertEquals(44_100, decision.preferredRate)
    }

    @Test
    fun sonyBdvPrefersAdvertisedWavOverL16() {
        val sink = listOf(
            "http-get:*:audio/L16:DLNA.ORG_PN=LPCM",
            "http-get:*:audio/wav:DLNA.ORG_FLAGS=9d700000000000000000000000000000"
        )
        val decision = DlnaRendererPolicy.decide("Sony Corporation / BDV", "BDV HOME THEATRE", sink)
        assertEquals(DlnaRendererPolicy.Family.SONY_BDV, decision.family)
        assertTrue(!decision.rawPcm)
        assertTrue(requireNotNull(decision.protocolInfo).contains("audio/wav"))
    }

    @Test
    fun candidatesPreserveVendorPreferenceAndOnlyIncludeImplementedPcm() {
        val sink = listOf(
            "http-get:*:audio/L16:DLNA.ORG_PN=LPCM",
            "http-get:*:audio/wav:DLNA.ORG_FLAGS=9d700000000000000000000000000000",
            "http-get:*:audio/mpeg:*"
        )
        val samsung = DlnaRendererPolicy.candidates("Samsung UA46D6400", "AllShare", sink)
        assertTrue(samsung.first().contains("audio/L16"))
        assertTrue(samsung.none { it.contains("audio/mpeg") })
        val sony = DlnaRendererPolicy.candidates("Sony BDV", "Home Theatre", sink)
        assertTrue(sony.first().contains("audio/wav"))
    }

    @Test
    fun himediaPrefersWavAndNeverInventsAnUnadvertisedEncoder() {
        val sink = listOf(
            "http-get:*:audio/mpeg:*",
            "http-get:*:audio/wav:DLNA.ORG_FLAGS=01700000000000000000000000000000"
        )
        val decision = DlnaRendererPolicy.decide("Hisilicon MediaRenderer", "Living Room HiMedia", sink)
        assertEquals(DlnaRendererPolicy.Family.HIMEDIA, decision.family)
        assertTrue(!decision.rawPcm)
        assertTrue(requireNotNull(decision.protocolInfo).contains("audio/wav"))
        val unsupported = DlnaRendererPolicy.decide("Hisilicon", "HiMedia", listOf("http-get:*:audio/mpeg:*"))
        assertEquals(null, unsupported.protocolInfo)
    }
    @Test
    fun rendererFingerprintSeparatesExactModelsAndDeviceIdentities() {
        val sink = listOf("http-get:*:audio/wav:*")
        val first = DlnaRendererPolicy.rendererFingerprint(
            "uuid:samsung-1", "Samsung Electronics / UA46D6400", "Samsung TV",
            "urn:schemas-upnp-org:device:MediaRenderer:1", sink
        )
        val otherModel = DlnaRendererPolicy.rendererFingerprint(
            "uuid:samsung-2", "Samsung Electronics / UA46D6940UM", "Samsung TV",
            "urn:schemas-upnp-org:device:MediaRenderer:1", sink
        )
        val sameModelOtherUnit = DlnaRendererPolicy.rendererFingerprint(
            "uuid:samsung-3", "Samsung Electronics / UA46D6400", "Samsung TV",
            "urn:schemas-upnp-org:device:MediaRenderer:1", sink
        )
        assertTrue(first != otherModel)
        assertTrue(first != sameModelOtherUnit)
    }

}
