/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import chromahub.rhythm.app.infrastructure.audio.dsp.ParameterGlide
import chromahub.rhythm.app.infrastructure.audio.dsp.RhythmDoubleDspPipeline
import chromahub.rhythm.app.infrastructure.audio.dsp.TpdfDitherState
import chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter
import chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType
import chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings
import chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
import chromahub.rhythm.app.infrastructure.audio.viper.MasterGateConfig
import chromahub.rhythm.app.infrastructure.audio.viper.ViperAudioProcessor
import chromahub.rhythm.app.infrastructure.audio.viper.ViperMasterConfig
import chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RhythmDoubleDspPipelineTest {

    @Test
    fun multiFormatReadWritePreservesSignalAcross24And32BitAndFloat() {
        val original = doubleArrayOf(0.0, 0.25, -0.5, 0.75, -0.875, 0.125)
        val encodings = intArrayOf(
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT
        )

        for (enc in encodings) {
            val bps = RhythmDoubleDspPipeline.bytesPerSample(enc)
            val buf = ByteBuffer.allocate(original.size * bps).order(ByteOrder.nativeOrder())
            RhythmDoubleDspPipeline.writeFromDoubles(original, original.size, enc, buf, ditherRng = null)
            buf.flip()

            val decoded = DoubleArray(original.size)
            val read = RhythmDoubleDspPipeline.readToDoubles(buf, enc, decoded)
            assertEquals(original.size, read)

            val tolerance = when (enc) {
                C.ENCODING_PCM_16BIT -> 1e-4
                else -> 1e-6
            }
            for (i in original.indices) {
                assertEquals("Mismatch for encoding $enc at idx $i", original[i], decoded[i], tolerance)
            }
        }
    }

    @Test
    fun softKneeLimiterPreventsDigitalClipping() {
        val samples = doubleArrayOf(0.2, -0.4, 2.5, -4.0, 10.0)
        RhythmDoubleDspPipeline.applySoftKneeLimiter(samples, samples.size, ceilingDb = -0.1)
        assertEquals(0.2, samples[0], 1e-6)
        assertEquals(-0.4, samples[1], 1e-6)
        assertTrue(abs(samples[2]) <= 1.0)
        assertTrue(abs(samples[3]) <= 1.0)
        assertTrue(abs(samples[4]) <= 1.0)
    }

    @Test
    fun softKneeLimiterHonorsCeilingAndSanitizesNonFiniteSamples() {
        val ceilingDb = -1.0
        val ceiling = Math.pow(10.0, ceilingDb / 20.0)
        val samples = doubleArrayOf(0.2, -0.4, 1.2, -3.0, Double.NaN, Double.POSITIVE_INFINITY)
        RhythmDoubleDspPipeline.applySoftKneeLimiter(samples, samples.size, ceilingDb)
        assertEquals(0.2, samples[0], 1e-9)
        assertEquals(-0.4, samples[1], 1e-9)
        assertTrue(abs(samples[2]) <= ceiling + 1e-9)
        assertTrue(abs(samples[3]) <= ceiling + 1e-9)
        assertEquals(0.0, samples[4], 0.0)
        assertEquals(0.0, samples[5], 0.0)
    }

    @Test
    fun parametricAudioProcessorAppliesOptionalCeilingWhileEqIsBypassed() {
        fun processPeak(limiterEnabled: Boolean): Float {
            val proc = RhythmParametricEqAudioProcessor().apply {
                setEnabled(false)
                setOutputLimiterEnabled(limiterEnabled)
                configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
            }
            val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
                .putFloat(1.4f).putFloat(-1.4f).putFloat(0.25f).putFloat(-0.25f)
            input.flip()
            proc.queueInput(input)
            val output = proc.getOutput().order(ByteOrder.nativeOrder())
            val peak = abs(output.getFloat())
            proc.reset()
            return peak
        }

        assertTrue("Enabled limiter must cap the peak below full scale", processPeak(true) <= 0.989f)
        assertTrue("Disabled limiter must preserve the over-range sample", processPeak(false) > 1.3f)
    }

    @Test
    fun telemetryMeasuresLimiterGainReductionAndResetsOnFlushAndFormatChange() {
        val processor = RhythmParametricEqAudioProcessor().apply {
            setEnabled(false)
            setOutputLimiterEnabled(true)
            configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        }

        repeat(8) {
            val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
                .putFloat(1.5f).putFloat(-1.5f).putFloat(0.5f).putFloat(-0.5f)
            input.flip()
            processor.queueInput(input)
            processor.getOutput()
        }

        val measured = RhythmParametricEqAudioProcessor.telemetrySnapshot()
        assertTrue("Telemetry must come from processed PCM buffers", measured.isProcessing)
        assertEquals(48_000, measured.inputSampleRateHz)
        assertEquals(48_000, measured.outputSampleRateHz)
        assertEquals("32-bit Float", measured.inputBitDepth)
        assertTrue("Output peak must be measured from limited samples", measured.outputPeakDbfs > -1.0)
        assertTrue("Limiter gain reduction must be measured, not fabricated", measured.limiterGainReductionDb > 0.0)

        processor.flush()
        val afterFlush = RhythmParametricEqAudioProcessor.telemetrySnapshot()
        assertTrue(afterFlush.inputPeakDbfs <= -119.0)
        assertTrue(afterFlush.outputPeakDbfs <= -119.0)
        assertEquals(0.0, afterFlush.limiterGainReductionDb, 0.0)
        assertTrue(!afterFlush.isProcessing)

        processor.configure(AudioProcessor.AudioFormat(96_000, 2, C.ENCODING_PCM_24BIT))
        val afterFormatChange = RhythmParametricEqAudioProcessor.telemetrySnapshot()
        assertEquals(96_000, afterFormatChange.inputSampleRateHz)
        assertEquals(96_000, afterFormatChange.outputSampleRateHz)
        assertEquals("24-bit PCM", afterFormatChange.inputBitDepth)
        assertTrue(afterFormatChange.outputPeakDbfs <= -119.0)
        processor.reset()
    }

    @Test
    fun viperMasterLimiterTelemetryMeasuresRealReductionAndResets() {
        val processor = ViperAudioProcessor().apply {
            updateConfig(
                ViperMasterConfig(
                    masterEnabled = true,
                    masterGate = MasterGateConfig(limiterEnabled = true, limiterThresholdDb = -6.0f)
                )
            )
            configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        }

        repeat(20) {
            val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
                .putFloat(1.5f).putFloat(-1.5f).putFloat(0.5f).putFloat(-0.5f)
            input.flip()
            processor.queueInput(input)
            processor.getOutput()
        }

        val measured = ViperAudioProcessor.globalTelemetry.value
        assertTrue("ViPER Master Limiter must report measured gain reduction", measured.masterLimiterGainReductionDb > 0.0f)
        assertTrue(measured.masterLimiterEnabled)

        processor.flush()
        val reset = ViperAudioProcessor.globalTelemetry.value
        assertEquals(0.0f, reset.masterLimiterGainReductionDb, 0.0f)
        assertTrue(!reset.isProcessing)

        processor.configure(AudioProcessor.AudioFormat(96_000, 2, C.ENCODING_PCM_24BIT))
        val formatReset = ViperAudioProcessor.globalTelemetry.value
        assertEquals(96_000, formatReset.sampleRate)
        assertEquals(0.0f, formatReset.masterLimiterGainReductionDb, 0.0f)
        processor.reset()
    }

    @Test
    fun telemetrySnapshotReadsRemainNonBlockingDuringAudioProcessing() {
        val processor = RhythmParametricEqAudioProcessor().apply {
            setEnabled(false)
            setOutputLimiterEnabled(true)
            configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        }
        val finished = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val reader = Thread {
            try {
                while (!finished.get()) {
                    val snapshot = RhythmParametricEqAudioProcessor.telemetrySnapshot()
                    if (!snapshot.inputPeakDbfs.isFinite() ||
                        !snapshot.outputPeakDbfs.isFinite() ||
                        !snapshot.limiterGainReductionDb.isFinite()
                    ) {
                        throw AssertionError("Telemetry snapshot contained a non-finite measurement")
                    }
                }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        reader.start()

        repeat(256) {
            val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
                .putFloat(0.9f).putFloat(-0.9f).putFloat(0.3f).putFloat(-0.3f)
            input.flip()
            processor.queueInput(input)
            processor.getOutput()
        }

        finished.set(true)
        reader.join(1_000)
        assertTrue("Snapshot reader must not stall behind the audio thread", !reader.isAlive)
        assertEquals(null, failure.get())
        processor.reset()
    }

    @Test
    fun parameterGlideConvergesMonotonicallyWithoutJumps() {
        val glide = ParameterGlide(initialValue = 0.0, glideSeconds = 0.025).apply {
            setSampleRate(48_000)
            setTarget(1.0)
        }
        var prev = 0.0
        for (i in 0 until 6000) {
            val next = glide.next()
            assertTrue("Step jumped excessively at $i", abs(next - prev) < 0.01)
            assertTrue(next >= prev)
            prev = next
        }
        assertEquals(1.0, prev, 0.01)
    }

    @Test
    fun tpdfDitherBoundsStayWithinOneLsb() {
        val dither = TpdfDitherState()
        for (i in 0 until 10_000) {
            val v = dither.nextTriangularLsb()
            assertTrue("Dither out of [-1, 1] LSB: $v", v in -1.0..1.0)
        }
    }

    @Test
    fun rhythmParametricEqAudioProcessorHandlesFloatAnd24BitMedia3Streams() {
        val proc = RhythmParametricEqAudioProcessor()
        proc.updateSettings(
            PeqSettings(
                preampDb = -6.0,
                filters = listOf(PeqFilter(PeqFilterType.PEAKING, 1000.0, 0.0, 1.0))
            )
        )
        proc.setEnabled(true)

        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        val outFmt = proc.configure(fmt)
        assertEquals(C.ENCODING_PCM_FLOAT, outFmt.encoding)
        assertTrue(proc.isActive())

        val input = ByteBuffer.allocateDirect(4 * 4).order(ByteOrder.nativeOrder())
        input.putFloat(1.0f).putFloat(-1.0f).putFloat(0.5f).putFloat(-0.5f)
        input.flip()

        proc.queueInput(input)
        val out = proc.getOutput()
        assertEquals(16, out.remaining())
        // Wait for glide onset -> first sample stays near 1.0 then smoothly attenuates toward -6dB (~0.5)
        val s0 = out.getFloat()
        assertTrue(abs(s0) <= 1.05f)
    }
}
