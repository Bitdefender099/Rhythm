/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio

import androidx.media3.common.C
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlin.math.exp

/**
 * Non-blocking RMS meter fed from the post-DSP PCM tap. The UI consumes a
 * StateFlow; no Visualizer permission, AudioEffect session, or main-thread
 * polling is required. Unsupported/offloaded paths naturally decay to zero
 * in the Compose animation layer.
 */
object AudioReactiveMeter {
    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()
    @Volatile private var lastUpdateNanos: Long = 0L

    /** Read-only frame-clock accessor; stale/offloaded PCM naturally decays to silence. */
    fun freshAmplitude(nowNanos: Long = System.nanoTime()): Float {
        val updatedAt = lastUpdateNanos
        if (updatedAt <= 0L) return 0f
        val ageSeconds = ((nowNanos - updatedAt).coerceAtLeast(0L)) / 1_000_000_000.0
        return (_amplitude.value * exp(-ageSeconds / 0.32)).toFloat().coerceIn(0f, 1f)
    }

    fun publishPcm(source: ByteBuffer, encoding: Int) {
        val pcm = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val count = when (encoding) {
            C.ENCODING_PCM_FLOAT -> pcm.remaining() / 4
            C.ENCODING_PCM_16BIT -> pcm.remaining() / 2
            C.ENCODING_PCM_8BIT -> pcm.remaining()
            C.ENCODING_PCM_24BIT -> pcm.remaining() / 3
            C.ENCODING_PCM_32BIT -> pcm.remaining() / 4
            else -> 0
        }
        if (count <= 0) {
            _amplitude.value = 0f
            return
        }
        var energy = 0.0
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> repeat(count) {
                val sample = pcm.getFloat().toDouble().coerceIn(-1.0, 1.0)
                energy += sample * sample
            }
            C.ENCODING_PCM_16BIT -> repeat(count) {
                val sample = pcm.getShort().toDouble() / 32768.0
                energy += sample * sample
            }
            C.ENCODING_PCM_8BIT -> repeat(count) {
                val sample = ((pcm.get().toInt() and 0xff) - 128) / 128.0
                energy += sample * sample
            }
            C.ENCODING_PCM_24BIT -> repeat(count) {
                var sample = (pcm.get().toInt() and 0xff) or
                    ((pcm.get().toInt() and 0xff) shl 8) or
                    ((pcm.get().toInt() and 0xff) shl 16)
                if (sample and 0x800000 != 0) sample = sample or -0x1000000
                val normalized = sample / 8_388_608.0
                energy += normalized * normalized
            }
            C.ENCODING_PCM_32BIT -> repeat(count) {
                val normalized = pcm.getInt().toDouble() / 2_147_483_648.0
                energy += normalized * normalized
            }
        }
        val rms = sqrt(energy / count).toFloat()
        _amplitude.value = (rms * 3.2f).coerceIn(0f, 1f)
        lastUpdateNanos = System.nanoTime()
    }
}
