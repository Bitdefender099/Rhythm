/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.dsp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/**
 * Final linked-channel lookahead true-peak limiter shared by local playback and DLNA.
 * It remains immediately before the DLNA PCM tap. The processor retains a short input window,
 * emits delayed frames in order, and drains every retained frame from queueEndOfStream().
 */
@OptIn(UnstableApi::class)
@Suppress("OVERRIDE_DEPRECATION")
class RhythmFinalLimiterAudioProcessor(
    private val settingsOwner: RhythmParametricEqAudioProcessor?
) : AudioProcessor {
    private val limiter = LookaheadTruePeakLimiter()
    private val ditherState = TpdfDitherState()
    private var inputAudioFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputAudioFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false
    private var trailingBytes = ByteArray(0)
    private var byteOrder: ByteOrder = ByteOrder.nativeOrder()
    private var clippedInputSamples = 0L
    private var clippedOutputSamples = 0L
    private var smoothedCpuLoadPercent = 0.0

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!RhythmDoubleDspPipeline.isSupportedEncoding(inputAudioFormat.encoding)) {
            this.inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
            this.outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        this.inputAudioFormat = inputAudioFormat
        this.outputAudioFormat = inputAudioFormat
        byteOrder = ByteOrder.nativeOrder()
        limiter.reset()
        clippedInputSamples = 0L
        clippedOutputSamples = 0L
        smoothedCpuLoadPercent = 0.0
        trailingBytes = ByteArray(0)
        inputEnded = false
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return outputAudioFormat
    }

    override fun isActive(): Boolean =
        inputAudioFormat != AudioProcessor.AudioFormat.NOT_SET &&
            RhythmDoubleDspPipeline.isSupportedEncoding(inputAudioFormat.encoding)

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        byteOrder = inputBuffer.order()
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val encoding = inputAudioFormat.encoding
        if (settingsOwner?.isOutputLimiterEnabled() == false) {
            val raw = ByteArray(trailingBytes.size + inputBuffer.remaining())
            trailingBytes.copyInto(raw)
            inputBuffer.get(raw, trailingBytes.size, inputBuffer.remaining())
            trailingBytes = ByteArray(0)
            if (limiter.pendingFrameCount == 0) {
                limiter.reset()
                setRawOutput(raw)
            } else {
                val drained = limiter.process(
                    input = DoubleArray(0),
                    sampleCount = 0,
                    channelCount = channels,
                    rate = inputAudioFormat.sampleRate,
                    ceilingDb = settingsOwner?.outputLimiterCeilingDb() ?: -0.1,
                    enabled = false
                )
                publishTelemetry(drained)
                setOutput(drained.samples, encoding, raw)
            }
            return
        }
        val bytesPerFrame = RhythmDoubleDspPipeline.bytesPerSample(encoding) * channels
        val merged = ByteArray(trailingBytes.size + inputBuffer.remaining())
        trailingBytes.copyInto(merged)
        inputBuffer.get(merged, trailingBytes.size, inputBuffer.remaining())
        val completeBytes = merged.size - merged.size % bytesPerFrame
        trailingBytes = merged.copyOfRange(completeBytes, merged.size)
        if (completeBytes == 0) return

        val sampleCount = completeBytes / RhythmDoubleDspPipeline.bytesPerSample(encoding)
        val samples = DoubleArray(sampleCount)
        val pcm = ByteBuffer.wrap(merged, 0, completeBytes).order(byteOrder)
        val read = RhythmDoubleDspPipeline.readToDoubles(pcm, encoding, samples)
        val startedAtNanos = System.nanoTime()
        val result = limiter.process(
            input = samples,
            sampleCount = read,
            channelCount = channels,
            rate = inputAudioFormat.sampleRate,
            ceilingDb = settingsOwner?.outputLimiterCeilingDb() ?: -0.1,
            enabled = settingsOwner?.isOutputLimiterEnabled() != false
        )
        val elapsedNanos = (System.nanoTime() - startedAtNanos).coerceAtLeast(0L)
        publishTelemetry(result, samples, elapsedNanos)
        setOutput(result.samples, encoding)
    }

    override fun queueEndOfStream() {
        if (inputEnded) return
        inputEnded = true
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val encoding = inputAudioFormat.encoding
        val result = limiter.process(
            input = DoubleArray(0),
            sampleCount = 0,
            channelCount = channels,
            rate = inputAudioFormat.sampleRate,
            ceilingDb = settingsOwner?.outputLimiterCeilingDb() ?: -0.1,
            enabled = settingsOwner?.isOutputLimiterEnabled() != false,
            endOfStream = true
        )
        publishTelemetry(result)
        setOutput(result.samples, encoding, trailingBytes)
        trailingBytes = ByteArray(0)
    }

    override fun getOutput(): ByteBuffer {
        val output = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return output
    }

    override fun isEnded(): Boolean =
        inputEnded && outputBuffer === AudioProcessor.EMPTY_BUFFER

    override fun flush() {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
        trailingBytes = ByteArray(0)
        limiter.reset()
        clippedInputSamples = 0L
        clippedOutputSamples = 0L
        smoothedCpuLoadPercent = 0.0
    }

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        flush()
    }

    override fun reset() {
        flush()
        inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    }

    private fun setRawOutput(bytes: ByteArray) {
        if (bytes.isEmpty()) {
            outputBuffer = AudioProcessor.EMPTY_BUFFER
            return
        }
        val output = ByteBuffer.allocateDirect(bytes.size).order(byteOrder)
        output.put(bytes)
        output.flip()
        outputBuffer = output
    }

    private fun setOutput(samples: DoubleArray, encoding: Int, suffix: ByteArray = ByteArray(0)) {
        val bytesPerSample = RhythmDoubleDspPipeline.bytesPerSample(encoding)
        val sampleBytes = samples.size * bytesPerSample
        if (sampleBytes == 0 && suffix.isEmpty()) {
            outputBuffer = AudioProcessor.EMPTY_BUFFER
            return
        }
        val output = ByteBuffer.allocateDirect(sampleBytes + suffix.size).order(byteOrder)
        if (samples.isNotEmpty()) {
            RhythmDoubleDspPipeline.writeFromDoubles(
                samples = samples,
                sampleCount = samples.size,
                encoding = encoding,
                output = output,
                ditherRng = if (encoding == C.ENCODING_PCM_16BIT) ditherState else null
            )
        }
        if (suffix.isNotEmpty()) output.put(suffix)
        output.flip()
        outputBuffer = output
    }

    private fun publishTelemetry(
        result: LookaheadTruePeakLimiter.Result,
        inputSamples: DoubleArray = DoubleArray(0),
        elapsedNanos: Long = 0L
    ) {
        var inputEnergy = 0.0
        var outputEnergy = 0.0
        var inputCount = 0
        var outputCount = 0
        for (sample in inputSamples) {
            if (sample.isFinite()) {
                inputEnergy += sample * sample
                inputCount++
                if (kotlin.math.abs(sample) > 1.0) clippedInputSamples++
            }
        }
        for (sample in result.samples) {
            if (sample.isFinite()) {
                outputEnergy += sample * sample
                outputCount++
                if (kotlin.math.abs(sample) > 1.0) clippedOutputSamples++
            }
        }
        val inputRms = if (inputCount > 0) kotlin.math.sqrt(inputEnergy / inputCount) else 0.0
        val outputRms = if (outputCount > 0) kotlin.math.sqrt(outputEnergy / outputCount) else 0.0
        val frameCount = inputCount / inputAudioFormat.channelCount.coerceAtLeast(1)
        if (frameCount > 0 && inputAudioFormat.sampleRate > 0) {
            val audioDurationNanos = frameCount.toDouble() * 1_000_000_000.0 / inputAudioFormat.sampleRate
            val instantaneous = elapsedNanos.toDouble() / audioDurationNanos * 100.0
            smoothedCpuLoadPercent = if (smoothedCpuLoadPercent <= 0.0) instantaneous
                else smoothedCpuLoadPercent * 0.8 + instantaneous * 0.2
        }
        settingsOwner?.publishFinalLimiterTelemetry(
            gainReductionDb = result.gainReductionDb,
            outputPeakDbfs = peakDbfs(result.outputPeak),
            inputPeakDbfs = peakDbfs(result.inputPeak),
            interpolatedPeakDbfs = peakDbfs(result.estimatedOutputTruePeak),
            inputRmsDbfs = peakDbfs(inputRms),
            outputRmsDbfs = peakDbfs(outputRms),
            clippedInputSamples = clippedInputSamples,
            clippedOutputSamples = clippedOutputSamples,
            limiterLatencyFrames = limiter.latencyFrames,
            limiterCpuLoadPercent = smoothedCpuLoadPercent
        )
    }

    private fun peakDbfs(peak: Double): Double =
        (20.0 * log10(peak.coerceAtLeast(1.0e-6))).coerceIn(-120.0, 12.0)
}
