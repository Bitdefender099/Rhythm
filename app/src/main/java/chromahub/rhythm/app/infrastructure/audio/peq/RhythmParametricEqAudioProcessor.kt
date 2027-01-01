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
        val eqBypassed = abBypassed || dspEngine.isBypassed()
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
            limiterEnabled = isOutputLimiterEnabled(),
            processorBypassed = eqBypassed && !isOutputLimiterEnabled(),
            isProcessing = processing
        )
    }

    private fun resetTelemetry() {
        telemetryBufferCounter = 0
        dspEngine.setEnabled(isEnabled())
        dspEngine.updateSettings(currentPlaybackSettings(sampleRate))
        latestTelemetry = currentSnapshot()
    }

    private fun peakDbfs(peak: Double): Double =
        (20.0 * kotlin.math.log10(peak.coerceAtLeast(1.0e-6))).coerceIn(-120.0, 12.0)

    @Volatile
    private var parentProcessor: RhythmParametricEqAudioProcessor? = null

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var dspAbComparatorState: DspAbComparatorState = DspAbComparatorState()

    private var audioThreadDspAbBypassed: Boolean? = null

    @Volatile
    private var activeSettings: PeqSettings = PeqSettings()

    @Volatile
    private var graphicSettingsActive: Boolean = false

    @Volatile
    private var graphicSourceSettings: PeqSettings = PeqSettings()

    /** Immutable per-rate calibrations are published atomically to the audio thread. */
    private data class GraphicCalibrationSnapshot(
        val bySampleRate: Map<Int, PeqSettings>
    )

    @Volatile
    private var graphicCalibration = GraphicCalibrationSnapshot(emptyMap())

    private val dspEngine = ParametricEqProcessor()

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

    /** Effective limiter state, inherited by the player-specific child processor. */
    fun isOutputLimiterEnabled(): Boolean =
        parentProcessor?.isOutputLimiterEnabled() ?: outputLimiterEnabled

    /** Effective output ceiling, inherited by the player-specific child processor. */
    fun outputLimiterCeilingDb(): Double =
        parentProcessor?.outputLimiterCeilingDb() ?: outputCeilingDb

    /** Publish measurements from the limiter that runs after the complete effects chain. */
    fun publishFinalLimiterTelemetry(
        gainReductionDb: Double,
        outputPeakDbfs: Double,
        inputPeakDbfs: Double,
        interpolatedPeakDbfs: Double = outputPeakDbfs,
        inputRmsDbfs: Double = -120.0,
        outputRmsDbfs: Double = -120.0,
        clippedInputSamples: Long = 0L,
        clippedOutputSamples: Long = 0L,
        limiterLatencyFrames: Int = 0,
        limiterCpuLoadPercent: Double = 0.0
    ) {
        val parent = parentProcessor
        if (parent != null) {
            parent.publishFinalLimiterTelemetry(
                gainReductionDb = gainReductionDb,
                outputPeakDbfs = outputPeakDbfs,
                inputPeakDbfs = inputPeakDbfs,
                interpolatedPeakDbfs = interpolatedPeakDbfs,
                inputRmsDbfs = inputRmsDbfs,
                outputRmsDbfs = outputRmsDbfs,
                clippedInputSamples = clippedInputSamples,
                clippedOutputSamples = clippedOutputSamples,
                limiterLatencyFrames = limiterLatencyFrames,
                limiterCpuLoadPercent = limiterCpuLoadPercent
            )
        } else {
            latestTelemetry = latestTelemetry.copy(
                limiterEnabled = outputLimiterEnabled,
                limiterGainReductionDb = gainReductionDb.coerceIn(0.0, 120.0),
                inputPeakDbfs = inputPeakDbfs.coerceIn(-120.0, 12.0),
                outputPeakDbfs = outputPeakDbfs.coerceIn(-120.0, 12.0),
                interpolatedPeakEstimateDbfs = interpolatedPeakDbfs.coerceIn(-120.0, 12.0),
                inputRmsDbfs = inputRmsDbfs.coerceIn(-120.0, 12.0),
                outputRmsDbfs = outputRmsDbfs.coerceIn(-120.0, 12.0),
                clippedInputSamples = clippedInputSamples.coerceAtLeast(0L),
                clippedOutputSamples = clippedOutputSamples.coerceAtLeast(0L),
                limiterLatencyFrames = limiterLatencyFrames.coerceAtLeast(0),
                limiterCpuLoadPercent = limiterCpuLoadPercent.coerceIn(0.0, 100_000.0),
                processorBypassed = latestTelemetry.eqBypassed && !outputLimiterEnabled,
                isProcessing = true
            )
        }
    }

    fun setParent(parent: RhythmParametricEqAudioProcessor?) {
        this.parentProcessor = parent
    }

    /**
     * Publish comparator state at the root processor. Player-specific child processors
     * inherit the same immutable state, so a UI/service update cannot become stranded
     * on one child while the final limiter reads telemetry from the parent.
     */
    fun setDspAbComparatorState(state: DspAbComparatorState) {
        val parent = parentProcessor
        if (parent != null) {
            parent.setDspAbComparatorState(state)
        } else {
            dspAbComparatorState = state
        }
    }

    fun dspAbComparatorStateSnapshot(): DspAbComparatorState =
        currentDspAbComparatorState()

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
        // This method may be called from the UI/service thread. The mutable DSP engine
        // is deliberately owned by the playback thread and is updated in isBypassed/process.
        this.enabled = enable
    }

    fun updateSettings(settings: PeqSettings) {
        graphicSettingsActive = false
        val clean = settings.sanitized()
        this.activeSettings = clean
    }

    fun currentSettings(): PeqSettings = parentProcessor?.currentSettings() ?: activeSettings

    /**
     * Publish one immutable Graphic EQ source snapshot and pre-calibrate it for the
     * common playback rates. No coefficient engine state is touched on the caller thread.
     */
    fun updateGraphicSettings(settings: PeqSettings) {
        val clean = settings.sanitized()
        require(clean.filters.size == GraphicEq64.BAND_COUNT &&
            clean.filters.all { it.type == PeqFilterType.PEAKING }) {
            "Graphic EQ requires exactly 64 peaking filters"
        }
        graphicSourceSettings = clean
        val supportedRates = intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        val calibratedByRate = supportedRates.associateWith { rate ->
            GraphicEq64.calibrate(clean, rate.toDouble())
        }
        // Publish the complete immutable map once; the audio thread never sees mixed generations.
        graphicCalibration = GraphicCalibrationSnapshot(calibratedByRate)
        activeSettings = clean
        graphicSettingsActive = true
    }

    /**
     * Returns the exact supported-rate calibration when available. Uncommon rates use
     * the nearest precomputed profile, avoiding expensive calibration on the audio thread.
     */
    fun currentGraphicSettings(rate: Int = sampleRate): PeqSettings {
        parentProcessor?.let { return it.currentGraphicSettings(rate) }
        val snapshot = graphicCalibration
        return snapshot.bySampleRate[rate]
            ?: snapshot.bySampleRate.minByOrNull { (cachedRate, _) ->
                kotlin.math.abs(cachedRate - rate)
            }?.value
            ?: graphicSourceSettings
    }

    private fun currentPlaybackSettings(rate: Int): PeqSettings =
        parentProcessor?.currentPlaybackSettings(rate) ?: if (graphicSettingsActive) {
            currentGraphicSettings(rate)
        } else {
            activeSettings
        }

    override fun isEnabled(): Boolean =
        !currentDspAbComparatorState().bypassed && (parentProcessor?.isEnabled() ?: enabled)

    override fun needs16BitDither(): Boolean = true

    override fun isBypassed(): Boolean {
        dspEngine.setEnabled(isEnabled())
        dspEngine.updateSettings(currentPlaybackSettings(sampleRate))
        val abBypassed = currentDspAbComparatorState().bypassed
        val eqBypassed = abBypassed || dspEngine.isBypassed()
        val bypassed = eqBypassed
        val pipelineBypassed = eqBypassed && !isOutputLimiterEnabled()
        val previous = telemetrySnapshot()
        if (previous.processorBypassed != pipelineBypassed ||
            previous.eqBypassed != eqBypassed ||
            previous.inputSampleRateHz != sampleRate ||
            previous.inputBitDepth != bitDepthLabel(encoding) ||
            previous.limiterEnabled != isOutputLimiterEnabled()
        ) {
            latestTelemetry = previous.copy(
                inputSampleRateHz = sampleRate,
                outputSampleRateHz = sampleRate,
                inputBitDepth = bitDepthLabel(encoding),
                outputBitDepth = bitDepthLabel(encoding),
                eqBypassed = eqBypassed,
                limiterEnabled = isOutputLimiterEnabled(),
                processorBypassed = eqBypassed && !isOutputLimiterEnabled(),
                isProcessing = if (pipelineBypassed) false else previous.isProcessing
            )
        }
        return bypassed
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val out = super.configure(inputAudioFormat)
        dspEngine.configure(out.sampleRate, out.channelCount)
        resetTelemetry()
        return out
    }

    override fun flush() {
        super.flush()
        dspEngine.resetState()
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
        dspEngine.updateSettings(currentPlaybackSettings(sampleRate))
        dspEngine.configure(sampleRate, channelCount)
        dspEngine.process(samples, count)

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
                interpolatedPeakDbfs = peakDbfs(
                PeakLimiter.estimateInterpolatedPeak(samples, count, channelCount)
            ),
                limiterGainReductionDb = telemetrySnapshot().limiterGainReductionDb,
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
    val inputRmsDbfs: Double = -120.0,
    val outputRmsDbfs: Double = -120.0,
    val clippedInputSamples: Long = 0L,
    val clippedOutputSamples: Long = 0L,
    val limiterLatencyFrames: Int = 0,
    /** CPU time used by the final limiter divided by audio duration; not whole-chain DSP CPU. */
    val limiterCpuLoadPercent: Double = 0.0,
    val eqBypassed: Boolean = true,
    val limiterEnabled: Boolean = false,
    val processorBypassed: Boolean = true,
    val isProcessing: Boolean = false
)
