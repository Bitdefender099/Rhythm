package chromahub.rhythm.app.infrastructure.audio.peq

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class GraphicEq64Test {
    @Test fun exact64LogCentersInclude20HzAnd20kHz() {
        val f = GraphicEq64.CENTER_FREQUENCIES_HZ
        assertEquals(64, f.size)
        assertEquals(20.0, f.first(), 1e-12)
        assertEquals(20_000.0, f.last(), 1e-8)
        for (i in 1 until f.size) assertTrue(f[i] > f[i - 1])
        val ratio = f[1] / f[0]
        for (i in 2 until f.size) assertEquals(ratio, f[i] / f[i - 1], 1e-10)
    }

    @Test fun zeroGainHasUnityResponse() {
        val settings = PeqFitter.from10BandDirect(List(10) { 0f })
        assertEquals(64, settings.filters.size)
        for (frequency in doubleArrayOf(20.0, 80.0, 1_000.0, 10_000.0, 20_000.0)) {
            assertEquals(0.0, PeqMath.responseDb(settings, frequency), 1e-9)
        }
        assertTrue(settings.isFlat)
    }

    @Test fun sampleRates44100And48000RemainFinite() {
        for (rate in intArrayOf(44_100, 48_000)) {
            val engine = ParametricEqProcessor()
            engine.configure(rate, 2)
            engine.setEnabled(true)
            engine.updateSettings(PeqFitter.from10BandDirect(List(10) { if (it == 0) 6f else -2f }))
            val pcm = DoubleArray(8192) { i -> 0.2 * sin(2.0 * Math.PI * 35.0 * i / rate) }
            engine.process(pcm, pcm.size)
            assertTrue("non-finite sample at $rate Hz", pcm.all { it.isFinite() })
        }
    }

    @Test fun legacyTenBandValuesMigrateLogarithmically() {
        val migrated = GraphicEq64.legacyTenBandTo64(listOf(6f,4f,2f,0f,-2f,-1f,0f,1f,3f,5f))
        assertEquals(64, migrated.size)
        assertEquals(6f, migrated.first(), 0.001f)
        assertEquals(5f, migrated.last(), 0.001f)
        assertTrue(migrated.all { it.isFinite() && it in -15f..15f })
        val parsed = PeqSettings.fromJson("[6,4,2,0,-2,-1,0,1,3,5]")
        assertEquals(64, parsed?.filters?.size)
    }
}
