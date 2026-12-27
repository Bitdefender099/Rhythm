/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.peq

import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import chromahub.rhythm.app.infrastructure.audio.RhythmAudioProcessor
import chromahub.rhythm.app.infrastructure.audio.dsp.DspAbComparatorState
import chromahub.rhythm.app.infrastructure.audio.dsp.PeakLimiter
import kotlin.math.roundToInt

/**
 * Media3 [AudioProcessor] executing Rhythm's 20-band 64-bit Double-precision [ParametricEqProcessor]
 * directly in the decoded PCM stream (supporting 8/16/24/32-bit integer & 32-bit float formats)
 * with neutral zero-copy bypass when flat or disabled.
 */
@OptIn(UnstableApi::class)
class RhythmParametricEqAudioProcessor : RhythmAudioProcessor() {

    companion object {
        @Volatile
        private var latestTelemetry = DspTelemetrySnapshot()

        /** Lock-free immutable snapshot; safe to read from the UI thread. */
        fun telemetrySnapshot(): DspTelemetrySnapshot = latestTelemetry
    }

    private var telemetryBufferCounter = 0

    private fun bitDepthLabel(value: Int): String = when (value) {
        C.ENCODING_PCM_8BIT -> "8-bit PCM"
        C.ENCODING_PCM_16BIT -> "16-bit PCM"
        C.ENCODING_PCM_24BIT -> "24-bit PCM"
        C.ENCODING_PCM_32BIT -> "32-bit PCM"
        C.ENCODING_PCM_FLOAT -> "32-bit Float"
        else -> "Unknown"
    }

    private fun currentSnapshot(
        inputPeakDbfs: Double = -120.0,
        outputPeakDbfs: Double = -120.0,
        interpolatedPeakDbfs: Double = -120.0,
        limiterGainReductionDb: Double = 0.0,
        processing: Boolean = false
    ): DspTelemetrySnapshot {
        val abBypassed = currentDspAbComparatorState().bypassed
        val eqBypassed = abBypassed || (dspEngine.isBypassed() && graphicEngine.isBypassed())
        return DspTelemetrySnapshot(
            inputSampleRateHz = sampleRate,
            outputSampleRateHz = sampleRate,
            inputBitDepth = bitDepthLabel(encoding),
            outputBitDepth = bitDepthLabel(encoding),
            processingMode = "Double-precision DSP",
            inputPeakDbfs = inputPeakDbfs,
            outputPeakDbfs = outputPeakDbfs,
            interpolatedPeakEstimateDbfs = interpolatedPeakDbfs,
            limiterGainReductionDb = limiterGainReductionDb,
            eqBypassed = eqBypassed,
            limiterEnabled = outputLimiterEnabled,
            processorBypassed = abBypassed || (eqBypassed && !outputLimiterEnabled),
            isProcessing = processing
        )
    }

    private fun resetTelemetry() {
        telemetryBufferCounter = 0
        dspEngine.setEnabled(isEnabled())
        dspEngine.updateSettings(currentSettings())
        graphicEngine.setEnabled(isEnabled())
        graphicEngine.updateSettings(currentGraphicSettings())
        latestTelemetry = currentSnapshot()
    }

    private fun peakDbfs(peak: Double): Double =
        (20.0 * kotlin.math.log10(peak.coerceAtLeast(1.0e-6))).coerceIn(-120.0, 12.0)

    /** Four-times cubic interpolation estimate; not a standards-grade oversampled true-peak meter. */
    private fun interpolatedPeak(samples: DoubleArray, sampleCount: Int): Double {
        val count = sampleCount.coerceIn(0, samples.size)
        val channels = channelCount.coerceAtLeast(1)
        var peak = 0.0
        for (i in 0 until count) {
            val current = samples[i].takeIf { it.isFinite() } ?: 0.0
            peak = maxOf(peak, kotlin.math.abs(current))
            val previous = if (i - channels >= 0) {
                samples[i - channels].takeIf { it.isFinite() } ?: 0.0
            } else current
            val next = if (i + channels < count) {
                samples[i + channels].takeIf { it.isFinite() } ?: 0.0
            } else current
            val nextNext = if (i + 2 * channels < count) {
                samples[i + 2 * channels].takeIf { it.isFinite() } ?: 0.0
            } else next
            for (step in 1..3) {
                val t = step * 0.25
                val t2 = t * t
                val t3 = t2 * t
                val interpolated = 0.5 * (
                    2.0 * current +
                        (-previous + next) * t +
                        (2.0 * previous - 5.0 * current + 4.0 * next - nextNext) * t2 +
                        (-previous + 3.0 * current - 3.0 * next + nextNext) * t3
                    )
                if (interpolated.isFinite()) peak = maxOf(peak, kotlin.math.abs(interpolated))
            }
        }
        return peak
    }


    @Volatile
    private var parentProcessor: RhythmParametricEqAudioProcessor? = null

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var dspAbComparatorState: DspAbComparatorState = DspAbComparatorState()

    private var audioThreadDspAbBypassed: Boolean? = null

    @Volatile
    private var activeSettings: PeqSettings = PeqSettings()

    private val limiter = PeakLimiter()
    private val dspEngine = ParametricEqProcessor()
    private val graphicEngine = ParametricEqProcessor()

    @Volatile
    private var activeGraphicSettings: PeqSettings = PeqSettings()

    @Volatile
    private var outputLimiterEnabled: Boolean = true

    @Volatile
    private var outputCeilingDb: Double = -0.1

    /** Enables/disables the final sample-peak ceiling independently of EQ enablement. */
    fun setOutputLimiterEnabled(enabled: Boolean) {
        outputLimiterEnabled = enabled
    }

    /** Sets the limiter ceiling in dBFS; accepted range is -24 dBFS to 0 dBFS. */
    fun setOutputCeilingDb(ceilingDb: Double) {
        outputCeilingDb = if (ceilingDb.isFinite()) ceilingDb.coerceIn(-24.0, 0.0) else -0.1
    }

    fun setParent(parent: RhythmParametricEqAudioProcessor?) {
        this.parentProcessor = parent
    }

    fun setDspAbComparatorState(state: DspAbComparatorState) {
        dspAbComparatorState = state
    }

    private fun resetForDspAbTransition() {
        val bypassed = currentDspAbComparatorState().bypassed
        val previous = audioThreadDspAbBypassed
        if (previous != null && previous != bypassed) dspEngine.resetState()
        audioThreadDspAbBypassed = bypassed
    }

    override fun onAudioBufferStart() {
        resetForDspAbTransition()
    }

    private fun currentDspAbComparatorState(): DspAbComparatorState =
        parentProcessor?.currentDspAbComparatorState() ?: dspAbComparatorState

    fun setEnabled(enable: Boolean) {
        this.enabled = enable
        dspEngine.setEnabled(enable)
        graphicEngine.setEnabled(enable)
        if (!enable) {
            dspEngine.resetState()
            graphicEngine.resetState()
        }
    }

    fun updateSettings(settings: PeqSettings) {
        val clean = settings.sanitized()
        this.activeSettings = clean
        dspEngine.updateSettings(clean)
    }

    fun currentSettings(): PeqSettings = parentProcessor?.currentSettings() ?: activeSettings

    fun updateGraphicSettings(settings: PeqSettings) {
        activeGraphicSettings = compensate(settings.sanitized())
        graphicEngine.updateSettings(activeGraphicSettings)
    }

    private fun compensate(s: PeqSettings): PeqSettings {
        if (s.filters.size != GraphicEq64.BAND_COUNT) return s
        val wanted = DoubleArray(s.filters.size) {
            if (s.filters[it].enabled) s.filters[it].gainDb else 0.0
        }
        val g = wanted.copyOf()
        repeat(24) {
            val f = s.filters.mapIndexed { i, x -> x.copy(gainDb = g[i], enabled = true) }
            val r = DoubleArray(g.size) { PeqMath.filtersDb(f, s.filters[it].frequencyHz) }
            for (i in g.indices) {
                g[i] = (g[i] + 0.5 * (wanted[i] - r[i])).coerceIn(-24.0, 24.0)
            }
        }
        return s.copy(filters = s.filters.mapIndexed { i, x ->
            x.copy(gainDb = g[i], enabled = kotlin.math.abs(g[i]) >= 0.05)
        })
    }

    fun currentGraphicSettings(): PeqSettings =
        parentProcessor?.currentGraphicSettings() ?: activeGraphicSettings

    override fun isEnabled(): Boolean =
        !currentDspAbComparatorState().bypassed && (parentProcessor?.isEnabled() ?: enabled)

    override fun needs16BitDither(): Boolean = true

    override fun isBypassed(): Boolean {
        dspEngine.setEnabled(isEnabled())
        dspEngine.updateSettings(currentSettings())
        graphicEngine.setEnabled(isEnabled())
        graphicEngine.updateSettings(currentGraphicSettings())
        val abBypassed = currentDspAbComparatorState().bypassed
        val eqBypassed = abBypassed || (dspEngine.isBypassed() && graphicEngine.isBypassed())
        val bypassed = abBypassed || (eqBypassed && !outputLimiterEnabled)
        val previous = telemetrySnapshot()
        if (previous.processorBypassed != bypassed ||
            previous.eqBypassed != eqBypassed ||
            previous.inputSampleRateHz != sampleRate ||
            previous.inputBitDepth != bitDepthLabel(encoding) ||
            previous.limiterEnabled != outputLimiterEnabled
        ) {
            latestTelemetry = previous.copy(
                inputSampleRateHz = sampleRate,
                outputSampleRateHz = sampleRate,
                inputBitDepth = bitDepthLabel(encoding),
                outputBitDepth = bitDepthLabel(encoding),
                eqBypassed = eqBypassed,
                limiterEnabled = outputLimiterEnabled,
                processorBypassed = bypassed,
                isProcessing = if (bypassed) false else previous.isProcessing
            )
        }
        return bypassed
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val out = super.configure(inputAudioFormat)
        dspEngine.configure(out.sampleRate, out.channelCount)
        graphicEngine.configure(out.sampleRate, out.channelCount)
        resetTelemetry()
        return out
    }

    override fun flush() {
        super.flush()
        dspEngine.resetState()
        graphicEngine.resetState()
        limiter.reset()
        resetTelemetry()
    }

    override fun processDoubleSamples(samples: DoubleArray, sampleCount: Int) {
        resetForDspAbTransition()
        val count = sampleCount.coerceIn(0, samples.size)
        telemetryBufferCounter++
        val publishTelemetry = telemetryBufferCounter >= 8
        var inputPeak = 0.0
        if (publishTelemetry) {
            for (i in 0 until count) {
                val value = samples[i]
                if (value.isFinite()) inputPeak = maxOf(inputPeak, kotlin.math.abs(value))
            }
        }

        dspEngine.setEnabled(isEnabled())
        dspEngine.updateSettings(currentSettings())
        dspEngine.configure(sampleRate, channelCount)
        graphicEngine.setEnabled(isEnabled())
        graphicEngine.updateSettings(currentGraphicSettings())
        graphicEngine.configure(sampleRate, channelCount)
        dspEngine.process(samples, count)
        graphicEngine.process(samples, count)

        val gainReductionDb = if (outputLimiterEnabled) {
            limiter.process(samples, count, channelCount, sampleRate, outputCeilingDb)
        } else 0.0

        if (publishTelemetry) {
            var outputPeak = 0.0
            for (i in 0 until count) {
                val value = samples[i]
                if (value.isFinite()) outputPeak = maxOf(outputPeak, kotlin.math.abs(value))
            }
            telemetryBufferCounter = 0
            latestTelemetry = currentSnapshot(
                inputPeakDbfs = peakDbfs(inputPeak),
                outputPeakDbfs = peakDbfs(outputPeak),
                interpolatedPeakDbfs = peakDbfs(interpolatedPeak(samples, count)),
                limiterGainReductionDb = gainReductionDb.coerceIn(0.0, 120.0),
                processing = true
            )
        }
    }

    override fun processSamples(samples: ShortArray, sampleCount: Int) {
        // Fallback bridge only if invoked directly outside Double pipeline
        val doubles = DoubleArray(sampleCount) { samples[it].toDouble() / 32768.0 }
        processDoubleSamples(doubles, sampleCount)
        for (i in 0 until sampleCount) {
            samples[i] = (doubles[i].coerceIn(-1.0, 1.0) * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}


/** Immutable, lock-free measurements taken from real decoded PCM buffers. */
data class DspTelemetrySnapshot(
    val inputSampleRateHz: Int = 0,
    val outputSampleRateHz: Int = 0,
    val inputBitDepth: String = "Unknown",
    val outputBitDepth: String = "Unknown",
    val processingMode: String = "Double-precision DSP",
    val inputPeakDbfs: Double = -120.0,
    val outputPeakDbfs: Double = -120.0,
    val interpolatedPeakEstimateDbfs: Double = -120.0,
    val limiterGainReductionDb: Double = 0.0,
    val eqBypassed: Boolean = true,
    val limiterEnabled: Boolean = false,
    val processorBypassed: Boolean = true,
    val isProcessing: Boolean = false
)
