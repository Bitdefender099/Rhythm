package chromahub.rhythm.app.infrastructure.cast.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCapabilityProfileTest {
    @Test
    fun selectsExactHttpWavProtocolAdvertisedByRenderer() {
        val profile = DlnaCapabilityProfile.fromSink(
            udn = "uuid:test",
            friendlyName = "Renderer",
            model = "Test Model",
            address = "192.0.2.10",
            sink = "http-get:*:audio/mpeg:*,http-get:*:audio/wav:DLNA.ORG_PN=LPCM;DLNA.ORG_OP=00"
        )

        assertTrue(profile.supportsPcmWav == true)
        assertEquals("http-get:*:audio/wav:DLNA.ORG_PN=LPCM;DLNA.ORG_OP=00", profile.pcmWavProtocolInfo)
        assertEquals("audio/wav", profile.pcmWavMimeType)
        val outputProtocolInfo = requireNotNull(profile.pcmOutputProtocolInfo)
        assertTrue(outputProtocolInfo.contains("DLNA.ORG_OP=01"))
        assertTrue(outputProtocolInfo.contains("DLNA.ORG_CI=1"))
        assertTrue(outputProtocolInfo.contains("DLNA.ORG_PN=LPCM"))
    }

    @Test
    fun doesNotConfuseRawL16PcmWithWavContainer() {
        val profile = DlnaCapabilityProfile.fromSink(
            udn = "uuid:test",
            friendlyName = "Renderer",
            model = "Test Model",
            address = "192.0.2.10",
            sink = "http-get:*:audio/L16;rate=48000;channels=2:*"
        )

        assertFalse(profile.supportsPcmWav == true)
        assertNull(profile.pcmWavProtocolInfo)
    }

    @Test
    fun selectsRawL16OnlyWhenItsRateAndChannelLayoutAreImplemented() {
        val profile = DlnaCapabilityProfile.fromSink(
            udn = "uuid:test",
            friendlyName = "Renderer",
            model = "Test Model",
            address = "192.0.2.10",
            sink = "http-get:*:audio/L16;rate=48000;channels=2:*"
        )

        assertEquals("http-get:*:audio/L16;rate=48000;channels=2:*", profile.pcmProtocolInfo)
        assertEquals("audio/L16;rate=48000;channels=2", profile.pcmContentType)
        assertFalse(profile.supportsPcmWav == true)
    }
    @Test
    fun acceptsDlnaLpcmProfileWithImplicitStereo44100Defaults() {
        val profile = DlnaCapabilityProfile.fromSink(
            udn = "uuid:samsung",
            friendlyName = "Samsung TV",
            model = "UA46D6400",
            address = "192.0.2.20",
            sink = "http-get:*:audio/L16:DLNA.ORG_PN=LPCM;DLNA.ORG_FLAGS=ED100000000000000000000000000000"
        )

        assertEquals(
            "http-get:*:audio/L16:DLNA.ORG_PN=LPCM;DLNA.ORG_FLAGS=ED100000000000000000000000000000",
            profile.pcmProtocolInfo
        )
        assertEquals("audio/L16", profile.pcmContentType)
        assertTrue(requireNotNull(profile.pcmOutputProtocolInfo).contains("DLNA.ORG_PN=LPCM"))
        assertTrue(requireNotNull(profile.pcmOutputProtocolInfo).contains("audio/L16;rate=44100;channels=2"))
        assertFalse(profile.supportsPcmWav == true)
    }

    @Test
    fun unknownSinkRemainsUnknownRatherThanClaimingSupport() {
        val profile = DlnaCapabilityProfile.fromSink(
            udn = "uuid:test",
            friendlyName = "Renderer",
            model = "Test Model",
            address = "192.0.2.10",
            sink = null
        )

        assertNull(profile.supportsPcmWav)
        assertNull(profile.pcmWavProtocolInfo)
    }
}