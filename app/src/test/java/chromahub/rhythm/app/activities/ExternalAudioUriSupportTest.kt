package chromahub.rhythm.app.activities

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalAudioUriSupportTest {
    @Test
    fun providerDisplayNameAcceptsSupportedAudioExtension() {
        assertTrue(isSupportedExternalAudioName("recording.FLAC"))
        assertTrue(isSupportedExternalAudioName("track.m4a"))
    }

    @Test
    fun providerDisplayNameHandlesQueryAndRejectsUnknownExtension() {
        assertTrue(isSupportedExternalAudioName("song.wav?download=1"))
        assertFalse(isSupportedExternalAudioName("document.pdf"))
        assertFalse(isSupportedExternalAudioName(null))
        assertFalse(isSupportedExternalAudioName("provider-item"))
    }
}
