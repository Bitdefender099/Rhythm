/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Linked-channel 4x oversampled true-peak lookahead limiter. Input is retained until the
 * oversampling FIR and lookahead window have future support. EOS drains every retained frame.
 * This is a practical 4x reconstruction detector, not a claim of standards certification.
 */
internal class LookaheadTruePeakLimiter(
    private val lookaheadSeconds: Double = 0.005,
    private val safetyMargin: Double = 0.98
) {
    data class Result(
        val samples: DoubleArray,
        val gainReductionDb: Double,
        val inputPeak: Double,
        val outputPeak: Double,
        val detectedTruePeak: Double,
        val estimatedOutputTruePeak: Double
    )

    companion object {
        private const val LEFT_TAPS = 31
        private const val RIGHT_TAPS = 32
        private const val TAP_COUNT = LEFT_TAPS + RIGHT_TAPS + 1
        private val PHASE_WEIGHTS: Array<DoubleArray> = Array(3) { phaseIndex ->
            val phase = (phaseIndex + 1) * 0.25
            val weights = DoubleArray(TAP_COUNT)
            var sum = 0.0
            for (tap in weights.indices) {
                val offset = tap - LEFT_TAPS
                val distance = phase - offset
                val normalized = distance / (LEFT_TAPS + 1.0)
                val window = if (abs(normalized) >= 1.0) 0.0 else {
                    0.42 + 0.5 * cos(PI * normalized) + 0.08 * cos(2.0 * PI * normalized)
                }
                val sinc = if (abs(distance) < 1.0e-12) 1.0
                    else sin(PI * distance) / (PI * distance)
                weights[tap] = sinc * window
                sum += weights[tap]
            }
            for (tap in weights.indices) weights[tap] /= sum
            weights
        }
    }

    private var channels = 0
    private var sampleRate = 0
    private var lookaheadFrames = 0
    private var pending = DoubleArray(0)
    private var pendingFrames = 0
    private var history = DoubleArray(0)
    private var envelope = 1.0
    private var hasHistory = false

    val latencyFrames: Int
        get() = lookaheadFrames + RIGHT_TAPS * 2

    val pendingFrameCount: Int
        get() = pendingFrames

    fun reset() {
        channels = 0
        sampleRate = 0
        lookaheadFrames = 0
        pending = DoubleArray(0)
        pendingFrames = 0
        history = DoubleArray(0)
        envelope = 1.0
        hasHistory = false
    }

    fun process(
        input: DoubleArray,
        sampleCount: Int,
        channelCount: Int,
        rate: Int,
        ceilingDb: Double,
        enabled: Boolean,
        endOfStream: Boolean = false
    ): Result {
        val channelTotal = channelCount.coerceAtLeast(1)
        val safeRate = rate.coerceAtLeast(8_000)
        if (channels != channelTotal || sampleRate != safeRate) {
            reset()
            channels = channelTotal
            sampleRate = safeRate
            lookaheadFrames = (safeRate * lookaheadSeconds).toInt().coerceAtLeast(1)
            history = DoubleArray(LEFT_TAPS * channelTotal)
        }

        val count = sampleCount.coerceIn(0, input.size)
        val inputFrames = count / channelTotal
        var inputPeak = 0.0
        for (i in 0 until inputFrames * channelTotal) {
            val value = input[i]
            if (value.isFinite()) inputPeak = max(inputPeak, abs(value))
        }
        append(input, inputFrames, channelTotal)

        if (!enabled) {
            val output = DoubleArray(pendingFrames * channelTotal)
            for (i in output.indices) {
                val value = pending[i]
                output[i] = if (value.isFinite()) value else 0.0
            }
            pendingFrames = 0
            history.fill(0.0)
            hasHistory = false
            envelope = 1.0
            return Result(output, 0.0, inputPeak, peakOf(output), 0.0, peakOf(output))
        }

        val safeDb = if (ceilingDb.isFinite()) ceilingDb.coerceIn(-24.0, 0.0) else -0.1
        val ceiling = 10.0.pow(safeDb / 20.0) * safetyMargin
        val peakFrameCount = if (endOfStream) pendingFrames
            else (pendingFrames - RIGHT_TAPS).coerceAtLeast(0)
        val framePeaks = DoubleArray(peakFrameCount)
        var detectedPeak = 0.0
        for (frame in 0 until peakFrameCount) {
            val peak = reconstructedFramePeak(frame, channelTotal, endOfStream)
            framePeaks[frame] = peak
            detectedPeak = max(detectedPeak, peak)
        }

        val readyFrames = if (endOfStream) pendingFrames
            else (pendingFrames - lookaheadFrames - RIGHT_TAPS * 2).coerceAtLeast(0)
        val windowPeaks = DoubleArray(readyFrames)
        val windowSize = lookaheadFrames + RIGHT_TAPS + 1
        if (endOfStream) {
            // Only the bounded lookahead tail remains at EOS, so truncated windows are cheap.
            for (frame in 0 until readyFrames) {
                var peak = 0.0
                val last = min(frame + windowSize - 1, peakFrameCount - 1)
                for (futureFrame in frame..last) peak = max(peak, framePeaks[futureFrame])
                windowPeaks[frame] = peak
            }
        } else if (readyFrames > 0) {
            // Monotonic deque computes all full lookahead-window maxima in O(n), avoiding an
            // O(lookahead * sampleRate) scan on high-rate playback.
            val deque = IntArray(peakFrameCount)
            var head = 0
            var tail = 0
            for (right in 0 until peakFrameCount) {
                while (tail > head && framePeaks[deque[tail - 1]] <= framePeaks[right]) tail--
                deque[tail++] = right
                val first = right - windowSize + 1
                while (head < tail && deque[head] < first) head++
                if (first in 0 until readyFrames) windowPeaks[first] = framePeaks[deque[head]]
            }
        }

        val output = DoubleArray(readyFrames * channelTotal)
        val releaseCoefficient = 1.0 - exp(-1.0 / (0.15 * safeRate))
        var minimumEnvelope = 1.0
        var outputPeak = 0.0
        var estimatedOutputTruePeak = 0.0

        for (frame in 0 until readyFrames) {
            val windowPeak = windowPeaks[frame]
            val requiredGain = if (windowPeak > ceiling) ceiling / windowPeak else 1.0
            envelope = if (requiredGain < envelope) {
                requiredGain
            } else {
                min(requiredGain, envelope + (1.0 - envelope) * releaseCoefficient)
            }

            estimatedOutputTruePeak = max(estimatedOutputTruePeak, windowPeak * envelope)
            val sourceOffset = frame * channelTotal
            for (channel in 0 until channelTotal) {
                val source = pending[sourceOffset + channel]
                val limited = if (source.isFinite()) source * envelope else 0.0
                output[sourceOffset + channel] = limited
                outputPeak = max(outputPeak, abs(limited))
            }
            minimumEnvelope = min(minimumEnvelope, envelope)
            rememberFrame(sourceOffset, channelTotal)
        }

        discardFrames(readyFrames, channelTotal)
        val reduction = -20.0 * kotlin.math.log10(minimumEnvelope.coerceAtLeast(1.0e-9))
        return Result(output, reduction, inputPeak, outputPeak, detectedPeak, estimatedOutputTruePeak)
    }

    private fun append(input: DoubleArray, frames: Int, channelTotal: Int) {
        if (frames <= 0) return
        if (!hasHistory) {
            for (frame in 0 until LEFT_TAPS) {
                for (channel in 0 until channelTotal) {
                    val first = input[channel]
                    history[frame * channelTotal + channel] = if (first.isFinite()) first else 0.0
                }
            }
            hasHistory = true
        }
        val required = (pendingFrames + frames) * channelTotal
        if (pending.size < required) {
            var capacity = max(channelTotal * 64, pending.size)
            while (capacity < required) capacity = (capacity * 2).coerceAtLeast(required)
            pending = pending.copyOf(capacity)
        }
        input.copyInto(
            destination = pending,
            destinationOffset = pendingFrames * channelTotal,
            startIndex = 0,
            endIndex = frames * channelTotal
        )
        pendingFrames += frames
    }

    private fun reconstructedFramePeak(frame: Int, channelTotal: Int, endOfStream: Boolean): Double {
        var peak = 0.0
        for (channel in 0 until channelTotal) {
            peak = max(peak, abs(sampleAt(frame, channel, channelTotal, endOfStream)))
            for (weights in PHASE_WEIGHTS) {
                var interpolated = 0.0
                for (tap in weights.indices) {
                    val offset = tap - LEFT_TAPS
                    interpolated += sampleAt(frame + offset, channel, channelTotal, endOfStream) * weights[tap]
                }
                if (interpolated.isFinite()) peak = max(peak, abs(interpolated))
            }
        }
        return peak
    }

    private fun sampleAt(frame: Int, channel: Int, channelTotal: Int, endOfStream: Boolean): Double {
        if (frame < 0) {
            val historyFrame = (LEFT_TAPS + frame).coerceIn(0, LEFT_TAPS - 1)
            val value = history[historyFrame * channelTotal + channel]
            return if (value.isFinite()) value else 0.0
        }
        val safeFrame = if (frame >= pendingFrames && endOfStream) pendingFrames - 1 else frame
        if (safeFrame !in 0 until pendingFrames) return 0.0
        val value = pending[safeFrame * channelTotal + channel]
        return if (value.isFinite()) value else 0.0
    }

    private fun rememberFrame(sourceOffset: Int, channelTotal: Int) {
        if (LEFT_TAPS > 1) {
            history.copyInto(history, destinationOffset = 0, startIndex = channelTotal, endIndex = history.size)
        }
        val target = (LEFT_TAPS - 1) * channelTotal
        for (channel in 0 until channelTotal) {
            val value = pending[sourceOffset + channel]
            history[target + channel] = if (value.isFinite()) value else 0.0
        }
    }

    private fun discardFrames(frames: Int, channelTotal: Int) {
        if (frames <= 0) return
        val remaining = pendingFrames - frames
        if (remaining > 0) {
            pending.copyInto(
                destination = pending,
                destinationOffset = 0,
                startIndex = frames * channelTotal,
                endIndex = pendingFrames * channelTotal
            )
        }
        pendingFrames = remaining
    }

    private fun peakOf(samples: DoubleArray): Double {
        var peak = 0.0
        for (sample in samples) if (sample.isFinite()) peak = max(peak, abs(sample))
        return peak
    }
}
