package chromahub.rhythm.app.infrastructure.audio.dsp

import kotlin.math.*

class PeakLimiter {
    private var gain = 1.0

    fun reset() {
        gain = 1.0
    }

    fun process(
        s: DoubleArray,
        n: Int,
        channels: Int,
        rate: Int,
        ceilingDb: Double = -0.1
    ): Double {
        val ch = channels.coerceAtLeast(1)
        val ceiling = 10.0.pow(ceilingDb / 20.0)
        val release = 1.0 - exp(-1.0 / (0.15 * rate.coerceAtLeast(8000)))
        var lowest = 1.0
        var i = 0
        while (i + ch <= n.coerceIn(0, s.size)) {
            var peak = 0.0
            for (c in 0 until ch) {
                if (!s[i + c].isFinite()) s[i + c] = 0.0
                peak = max(peak, abs(s[i + c]))
            }
            val target = if (peak > ceiling) ceiling / peak else 1.0
            gain = if (target < gain) target
                else min(target, gain + (1.0 - gain) * release)
            for (c in 0 until ch) s[i + c] *= gain
            lowest = min(lowest, gain)
            i += ch
        }
        return -20.0 * log10(lowest.coerceAtLeast(1e-9))
    }
}
