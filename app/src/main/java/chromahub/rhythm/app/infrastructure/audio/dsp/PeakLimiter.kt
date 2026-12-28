package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.*

class PeakLimiter {
    private var ch = 0
    private var sr = 0
    private var len = 2
    private var audio = DoubleArray(0)
    private var need = DoubleArray(0)
    private var held = DoubleArray(0)
    private var pos = 0
    private var sum = 0.0
    private var env = 1.0
    val latencyFrames: Int get() = len - 1
    fun reset() {
        audio.fill(0.0); need.fill(1.0); held.fill(1.0)
        sum = held.size.toDouble(); pos = 0; env = 1.0
    }
    fun process(s: DoubleArray, n: Int, channels: Int, rate: Int,
                ceilingDb: Double = -0.1): Double {
        val c = channels.coerceAtLeast(1)
        if (c != ch || rate != sr) {
            ch = c; sr = rate; len = max(2, rate / 500)
            audio = DoubleArray(len * c)
            need = DoubleArray(len); held = DoubleArray(len)
            reset()
        }
        val ceiling = 10.0.pow(ceilingDb / 20.0)
        val release = 1.0 - exp(-1.0 / (0.15 * rate.coerceAtLeast(8000)))
        var lowest = 1.0
        var i = 0
        while (i + c <= n) {
            var peak = 0.0
            for (k in 0 until c) {
                val v = if (s[i + k].isFinite()) s[i + k] else 0.0
                audio[pos * c + k] = v
                peak = max(peak, abs(v))
            }
            need[pos] = if (peak > ceiling) ceiling / peak else 1.0
            var low = 1.0
            for (v in need) if (v < low) low = v
            sum += low - held[pos]
            held[pos] = low
            val average = sum / len
            env = if (average < env) average else env + (average - env) * release
            val read = (pos + 1) % len
            for (k in 0 until c)
                s[i + k] = (audio[read * c + k] * env).coerceIn(-ceiling, ceiling)
            lowest = min(lowest, env)
            pos = read
            i += c
        }
        return -20.0 * log10(lowest.coerceAtLeast(1e-9))
    }
}