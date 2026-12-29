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
    }

    private val filters = Array(count) { Biquad() }
    private var z1 = Array(count) { DoubleArray(channelCount) }
    private var z2 = Array(count) { DoubleArray(channelCount) }
    private var transitionFrames = 0
    private var preamp = 1.0
    private var targetPreamp = 1.0
    private var preampStep = 0.0
    @Volatile private var dirty = true

    fun configure(sampleRate: Int, channelCount: Int) {
        val rate = sampleRate.coerceAtLeast(8_000)
        val channels = channelCount.coerceIn(1, 8)
        if (this.sampleRate != rate || this.channelCount != channels) {
            this.sampleRate = rate; this.channelCount = channels
            z1 = Array(count) { DoubleArray(channels) }; z2 = Array(count) { DoubleArray(channels) }
            transitionFrames = 0; dirty = true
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
        transitionFrames=0; preamp=1.0; targetPreamp=1.0; preampStep=0.0
    }

    private fun refreshTargets() {
        // Calibrate only the canonical Graphic-64 bank, using the actual
        // configured playback rate. Arbitrary user PEQs retain their exact settings.
        val effectiveSettings = if (GraphicEq64.isGraphicGrid(settings)) {
            GraphicEq64.calibrate(settings, sampleRate.toDouble())
        } else settings
        for (i in 0 until count) {
            val f = filters[i]
            val model = effectiveSettings.filters.getOrNull(i)
            val active = model != null && model.enabled && abs(model.gainDb) >= 0.05
            val c = if (active) PeqMath.coefficients(model!!, sampleRate.toDouble())
                    else doubleArrayOf(1.0,0.0,0.0,0.0,0.0)
            f.t0=c[0]; f.t1=c[1]; f.t2=c[2]; f.ta1=c[3]; f.ta2=c[4]
            f.targetActive=active
        }
        targetPreamp=if (settings.preampEnabled) 10.0.pow(settings.preampDb/20.0) else 1.0
        // A truly flat configuration must remain a bit-transparent bypass. Do not
        // schedule a coefficient ramp that would run the limiter/clipper path.
        transitionFrames=if (settings.isFlat) 0 else (sampleRate/100).coerceAtLeast(1)
        preampStep=(targetPreamp-preamp)/transitionFrames.coerceAtLeast(1)
        dirty=false
    }

    private fun advanceTransition() {
        if (transitionFrames<=0) return
        val inv=1.0/transitionFrames
        for (f in filters) {
            f.b0+=(f.t0-f.b0)*inv; f.b1+=(f.t1-f.b1)*inv; f.b2+=(f.t2-f.b2)*inv
            f.a1+=(f.ta1-f.a1)*inv; f.a2+=(f.ta2-f.a2)*inv
            f.active=f.active || f.targetActive
        }
        preamp+=preampStep
        transitionFrames--
        if (transitionFrames==0) {
            preamp=targetPreamp
            for (f in filters) {
                f.b0=f.t0; f.b1=f.t1; f.b2=f.t2; f.a1=f.ta1; f.a2=f.ta2
                f.active=f.targetActive
            }
        }
    }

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
