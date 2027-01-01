/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.peq

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import java.util.concurrent.atomic.AtomicLong

/**
 * Opt-in, symmetric linear-phase FIR renderer for PEQ magnitude curves.
 *
 * Coefficients are designed off the audio thread. Processing is streaming and allocation-free.
 * The odd tap count gives an exact integer group delay of (tapCount - 1) / 2 samples.
 * IIR remains the low-latency production path; this class is a precision-mode building block.
 */
class LinearPhaseFirEqualizer(
    val sampleRate: Int,
    val tapCount: Int = DEFAULT_TAP_COUNT
) {
    companion object {
        const val DEFAULT_TAP_COUNT = 257
        private const val MIN_SAMPLE_RATE = 8_000
        private const val MAX_DESIGN_BINS = 16_384
    }

    init {
        require(sampleRate >= MIN_SAMPLE_RATE) { "sampleRate must be >= $MIN_SAMPLE_RATE" }
        require(tapCount in 33..2049 && tapCount % 2 == 1) {
            "tapCount must be odd and between 33 and 2049"
        }
    }

    /** Nominal group delay for the configured non-flat kernel. */
    val latencySamples: Int = (tapCount - 1) / 2
    val latencySeconds: Double = latencySamples.toDouble() / sampleRate

    /**
     * Lower-bound multiply count for the symmetric convolution at the requested channel count.
     * This is a workload estimate, not a device-specific CPU-time prediction; it excludes
     * additions, ring-buffer access, cache misses and framework overhead.
     */
    fun estimatedMultiplyOperationsPerSecond(channelCount: Int = 2): Long {
        require(channelCount in 1..2)
        val multipliesPerSample = (tapCount / 2 + 1).toLong()
        return multipliesPerSample * sampleRate.toLong() * channelCount.toLong()
    }

    /** Actual group delay of the currently installed kernel (zero for flat identity mode). */
    val activeLatencySamples: Int
        get() = if (coefficients.size == 1) 0 else latencySamples

    @Volatile
    private var coefficients = doubleArrayOf(1.0)

    // Prevent a slower, older off-thread design from replacing newer requested settings.
    private val updateGeneration = AtomicLong(0L)

    // Each channel owns an independent delay line; sharing this ring causes stereo crosstalk.
    private val history = Array(2) { DoubleArray(tapCount) }
    private val writeIndex = IntArray(2)
    // A tail is pending only after real input has entered this stream. This makes
    // drainTail() idempotent and prevents repeated EOS calls from emitting silence.
    private var tailPending = false
    // Channel-layout changes invalidate the meaning of the per-channel delay lines.
    private var lastChannelCount = 0

    /** Designs a Blackman-windowed, symmetric impulse response from the PEQ target magnitude. */
    fun update(settings: PeqSettings) {
        val generation = updateGeneration.incrementAndGet()
        val safe = settings.sanitized()
        if (safe.isFlat) {
            synchronized(this) {
                if (generation == updateGeneration.get()) {
                    coefficients = doubleArrayOf(1.0)
                    clearProcessingState()
                }
            }
            return
        }

        val fftBins = max(2048, tapCount * 8).coerceAtMost(MAX_DESIGN_BINS)
        val center = tapCount / 2
        val desired = DoubleArray(fftBins / 2 + 1) { bin ->
            val frequency = bin.toDouble() * sampleRate / fftBins
            val db = PeqMath.filtersDb(safe.filters, frequency, sampleRate.toDouble()) +
                if (safe.preampEnabled) safe.preampDb else 0.0
            10.0.pow(db.coerceIn(-36.0, 36.0) / 20.0)
        }

        val designed = DoubleArray(tapCount)
        for (n in 0 until tapCount) {
            val offset = n - center
            var value = desired[0]
            for (bin in 1 until fftBins / 2) {
                value += 2.0 * desired[bin] *
                    cos(2.0 * PI * bin * offset / fftBins)
            }
            value += desired[fftBins / 2] * cos(PI * offset)
            value /= fftBins.toDouble()

            val phase = 2.0 * PI * n / (tapCount - 1)
            val window = 0.42 - 0.5 * cos(phase) + 0.08 * cos(2.0 * phase)
            designed[n] = value * window
        }

        val dcTarget = desired[0]
        val dcActual = designed.sum()
        if (dcActual.isFinite() && abs(dcActual) > 1e-12) {
            val scale = dcTarget / dcActual
            for (i in designed.indices) designed[i] *= scale
        }
        // Publish only after the expensive design is complete. Keep the monitor hold
        // to the short state reset/publication window so coefficient generation never
        // stalls the real-time process() call.
        synchronized(this) {
            if (generation == updateGeneration.get()) {
                coefficients = designed
                clearProcessingState()
            }
        }
    }

    /** Processes interleaved PCM in-place. State is retained across arbitrary chunk boundaries. */
    @Synchronized
    fun process(samples: DoubleArray, sampleCount: Int, channelCount: Int = 2) {
        require(channelCount in 1..2)
        require(sampleCount in 0..samples.size && sampleCount % channelCount == 0)
        if (lastChannelCount != 0 && lastChannelCount != channelCount) {
            // Never reuse a stale right-channel history after mono processing (or vice versa).
            history.forEach { it.fill(0.0) }
            writeIndex.fill(0)
            tailPending = false
        }
        lastChannelCount = channelCount
        val taps = coefficients
        if (taps.size == 1 && taps[0] == 1.0) return
        val frames = sampleCount / channelCount
        if (frames > 0) tailPending = true
        for (frame in 0 until frames) {
            for (channel in 0 until channelCount) {
                val index = frame * channelCount + channel
                // A single non-finite source sample must not poison the FIR delay line
                // and contaminate every subsequent frame in that channel.
                val rawInput = samples[index]
                val input = if (rawInput.isFinite()) rawInput else 0.0
                val channelHistory = history[channel]
                var channelWrite = writeIndex[channel]
                channelHistory[channelWrite] = input
                // The designed kernel is symmetric. Pair mirrored samples so the
                // real-time convolution uses roughly half as many multiplications.
                var sum = 0.0
                val half = taps.size / 2
                for (tap in 0 until half) {
                    var left = channelWrite - tap
                    if (left < 0) left += channelHistory.size
                    var right = channelWrite - (taps.lastIndex - tap)
                    while (right < 0) right += channelHistory.size
                    sum += taps[tap] * (channelHistory[left] + channelHistory[right])
                }
                if (taps.size % 2 == 1) {
                    var centerRead = channelWrite - half
                    if (centerRead < 0) centerRead += channelHistory.size
                    sum += taps[half] * channelHistory[centerRead]
                }
                samples[index] = sum
                channelWrite++
                if (channelWrite == channelHistory.size) channelWrite = 0
                writeIndex[channel] = channelWrite
            }
        }
    }

    /**
     * Flushes the causal FIR tail after the final input block.
     *
     * The returned interleaved array contains exactly tapCount - 1 zero-input frames
     * when a non-flat stream has pending input, or an empty array otherwise.
     * Repeated calls after a successful drain are empty. Call only at end-of-stream;
     * processing more input afterwards starts a new pending tail.
     */
    @Synchronized
    fun drainTail(channelCount: Int = 2): DoubleArray {
        require(channelCount in 1..2)
        val taps = coefficients
        if (taps.size == 1 || !tailPending) return DoubleArray(0)
        val tail = DoubleArray((taps.size - 1) * channelCount)
        process(tail, tail.size, channelCount)
        // process() marks non-empty input as pending; these zeros were the flush,
        // so clear the flag after they have advanced the delay line through its tail.
        tailPending = false
        return tail
    }

    /**
     * Clears stream state and invalidates any coefficient design that started earlier
     * but has not yet been published. This prevents a stale background update from
     * taking effect after an explicit stream reset.
     */
    fun reset() {
        synchronized(this) {
            updateGeneration.incrementAndGet()
            clearProcessingState()
        }
    }

    private fun clearProcessingState() {
        history.forEach { it.fill(0.0) }
        writeIndex.fill(0)
        tailPending = false
        lastChannelCount = 0
    }

    fun coefficientsSnapshot(): DoubleArray = coefficients.copyOf()
}
