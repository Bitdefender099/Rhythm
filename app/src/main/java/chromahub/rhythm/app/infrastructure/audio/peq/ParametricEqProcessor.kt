/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.peq

import kotlin.math.abs
import kotlin.math.pow

/** 64-band RBJ peaking EQ with Double state and 10 ms coefficient/preamp ramps. */
class ParametricEqProcessor {
    private var sampleRate = 48_000
    private var channelCount = 2
    private var enabled = false
    private var settings = PeqSettings()
    private var lastInput: PeqSettings? = null
    private val count = PeqSettings.MAX_FILTERS

    private class Biquad {
        var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
        var t0 = 1.0; var t1 = 0.0; var t2 = 0.0; var ta1 = 0.0; var ta2 = 0.0
        var active = false; var targetActive = false
        var s0 = 1.0; var s1 = 0.0; var s2 = 0.0; var sa1 = 0.0; var sa2 = 0.0
    }

    private val filters = Array(count) { Biquad() }
    private var z1 = Array(count) { DoubleArray(channelCount) }
    private var z2 = Array(count) { DoubleArray(channelCount) }
    private var transitionFrames = 0
    private var transitionTotalFrames = 0
    private var transitionElapsedFrames = 0
    private var preamp = 1.0
    private var startPreamp = 1.0
    private var targetPreamp = 1.0
    @Volatile private var dirty = true

    fun configure(sampleRate: Int, channelCount: Int) {
        val rate = sampleRate.coerceAtLeast(8_000)
        val channels = channelCount.coerceIn(1, 8)
        if (this.sampleRate != rate || this.channelCount != channels) {
            this.sampleRate = rate; this.channelCount = channels
            z1 = Array(count) { DoubleArray(channels) }; z2 = Array(count) { DoubleArray(channels) }
            transitionFrames = 0; transitionTotalFrames = 0; transitionElapsedFrames = 0
            dirty = true
        }
    }

    fun setEnabled(enable: Boolean) {
        if (enabled != enable) { enabled = enable; if (!enable) resetState() else dirty = true }
    }
    fun isBypassed(): Boolean {
        if (dirty) refreshTargets()
        return !enabled || settings.isFlat
    }
    fun updateSettings(newSettings: PeqSettings) {
        if (newSettings === lastInput) return
        lastInput = newSettings
        val clean = newSettings.sanitized()
        if (clean != settings) { settings = clean; dirty = true }
    }
    fun currentSettings(): PeqSettings = settings

    fun resetState() {
        for (i in 0 until count) { z1[i].fill(0.0); z2[i].fill(0.0) }
        for (f in filters) {
            f.b0=1.0; f.b1=0.0; f.b2=0.0; f.a1=0.0; f.a2=0.0
            f.t0=1.0; f.t1=0.0; f.t2=0.0; f.ta1=0.0; f.ta2=0.0
            f.active=false; f.targetActive=false
        }
        transitionFrames=0; transitionTotalFrames=0; transitionElapsedFrames=0
        preamp=1.0; startPreamp=1.0; targetPreamp=1.0
        dirty = true
    }

    private fun refreshTargets() {
        for (i in 0 until count) {
            val f = filters[i]
            val model = settings.filters.getOrNull(i)
            val active = model != null && model.enabled && (!model.type.hasGain || abs(model.gainDb) >= 0.05)
            val c = if (active) PeqMath.coefficients(model!!, sampleRate.toDouble())
                    else doubleArrayOf(1.0,0.0,0.0,0.0,0.0)
            f.s0=f.b0; f.s1=f.b1; f.s2=f.b2; f.sa1=f.a1; f.sa2=f.a2
            f.t0=c[0]; f.t1=c[1]; f.t2=c[2]; f.ta1=c[3]; f.ta2=c[4]
            f.targetActive=active
        }
        startPreamp=preamp
        targetPreamp=if (settings.preampEnabled) 10.0.pow(settings.preampDb/20.0) else 1.0
        // Use a deterministic 10 ms smoothstep transition. Coefficients are
        // checked against the second-order Jury conditions on every intermediate frame.
        transitionTotalFrames=if (settings.isFlat) 0 else (sampleRate/100).coerceAtLeast(1)
        transitionFrames=transitionTotalFrames
        transitionElapsedFrames=0
        if (transitionFrames == 0) {
            for (f in filters) {
                f.b0=f.t0; f.b1=f.t1; f.b2=f.t2; f.a1=f.ta1; f.a2=f.ta2
                f.active=f.targetActive
            }
            preamp=targetPreamp
        }
        dirty=false
    }

    private fun advanceTransition() {
        if (transitionFrames<=0) return
        transitionElapsedFrames++
        val linear = (transitionElapsedFrames.toDouble() / transitionTotalFrames.coerceAtLeast(1))
            .coerceIn(0.0, 1.0)
        val t = linear * linear * (3.0 - 2.0 * linear)
        for (f in filters) {
            val a1 = f.sa1 + (f.ta1 - f.sa1) * t
            val a2 = f.sa2 + (f.ta2 - f.sa2) * t
            // Never install an unstable intermediate denominator. The transition
            // continues on the next frame and the validated target is installed at completion.
            if (isStableDenominator(a1, a2)) {
                f.b0=f.s0+(f.t0-f.s0)*t
                f.b1=f.s1+(f.t1-f.s1)*t
                f.b2=f.s2+(f.t2-f.s2)*t
                f.a1=a1; f.a2=a2
            }
            f.active=f.active || f.targetActive
        }
        preamp=startPreamp+(targetPreamp-startPreamp)*t
        transitionFrames--
        if (transitionFrames==0) {
            preamp=targetPreamp
            for (f in filters) {
                f.b0=f.t0; f.b1=f.t1; f.b2=f.t2; f.a1=f.ta1; f.a2=f.ta2
                f.active=f.targetActive
            }
        }
    }

    private fun isStableDenominator(a1: Double, a2: Double): Boolean =
        a1.isFinite() && a2.isFinite() && kotlin.math.abs(a2) < 1.0 &&
            1.0 + a1 + a2 > 1e-12 && 1.0 - a1 + a2 > 1e-12

    /** Processes interleaved normalized Double PCM in-place. */
    fun process(samples: DoubleArray, sampleCount: Int) {
        if (dirty) refreshTargets()
        if (!enabled || settings.isFlat) return
        var index=0
        while (index+channelCount<=sampleCount) {
            advanceTransition()
            for (ch in 0 until channelCount) {
                var x=samples[index+ch]*preamp
                for (band in 0 until count) {
                    val f=filters[band]
                    if (!f.active && !f.targetActive) continue
                    val y=f.b0*x+z1[band][ch]
                    val n1=f.b1*x-f.a1*y+z2[band][ch]
                    val n2=f.b2*x-f.a2*y
                    z1[band][ch]=if(abs(n1)<1e-24) 0.0 else n1
                    z2[band][ch]=if(abs(n2)<1e-24) 0.0 else n2
                    x=y
                }
                // Keep headroom in Double PCM. The shared output limiter owns
                // ceiling control; per-EQ tanh clipping caused double processing.
                samples[index+ch]=x
            }
            index+=channelCount
        }
    }
}
