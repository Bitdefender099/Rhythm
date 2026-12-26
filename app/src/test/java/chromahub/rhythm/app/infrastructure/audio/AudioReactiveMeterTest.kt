package chromahub.rhythm.app.infrastructure.audio

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioReactiveMeterTest {
    @Test fun readsPostDspPcm16AmplitudeWithoutChangingInputBuffer() {
        val pcm = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putShort(8192)
        pcm.putShort((-8192).toShort())
        pcm.flip()
        val originalPosition = pcm.position()

        AudioReactiveMeter.publishPcm(pcm, C.ENCODING_PCM_16BIT)

        assertTrue(AudioReactiveMeter.amplitude.value > 0.7f)
        assertEquals(originalPosition, pcm.position())
    }

    @Test fun stalePcmSamplesDecayToSilence() {
        val pcm = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putShort(32767.toShort())
        pcm.flip()
        AudioReactiveMeter.publishPcm(pcm, C.ENCODING_PCM_16BIT)

        assertEquals(0f, AudioReactiveMeter.freshAmplitude(System.nanoTime() + 3_000_000_000L), 0.001f)
    }
}
