/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent evidence-based DLNA transport learner.
 * A SOAP Play response alone is not success: the renderer must open HTTP GET and receive PCM.
 */
internal object DlnaAdaptiveLearning {
    private const val PREFS = "rhythm_dlna_adaptive_learning"
    private const val KEY_PREFIX = "renderer."
    private const val NO_GET_TIMEOUT_MS = 20_000L
    private val handler = Handler(Looper.getMainLooper())
    private val generation = AtomicLong(0L)

    @Volatile private var appContext: Context? = null
    @Volatile private var pendingRenderer: String? = null
    @Volatile private var pendingProtocol: String? = null
    @Volatile private var getOpened = false
    @Volatile private var bytesDelivered = false

    fun initialize(context: Context) { appContext = context.applicationContext }

    @Synchronized
    fun chooseProtocol(rendererUdn: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return null
        val ranked = candidates.mapIndexed { index, protocol ->
            Triple(protocol, readStats(prefs, rendererUdn, protocol), index)
        }
        val proven = ranked.filter { it.second.attempts >= 2 && it.second.successes > it.second.failures }
        if (proven.isNotEmpty()) return proven.maxWithOrNull(
            compareBy<Triple<String, Stats, Int>> { it.second.score }
                .thenBy { it.second.successes }
                .thenBy { -it.third }
        )?.first
        val preferred = ranked.firstOrNull() ?: return null
        if (preferred.second.attempts >= 2 && preferred.second.successes <= preferred.second.failures) {
            // Explore the next advertised transport after repeated evidence against the default.
            return ranked.firstOrNull { it.second.attempts == 0 }?.first
                ?: ranked.maxWithOrNull(compareBy<Triple<String, Stats, Int>> { it.second.score }.thenBy { -it.third })?.first
        }
        return null
    }

    @Synchronized
    fun onPlayCommandAccepted(rendererUdn: String, protocol: String) {
        val token = generation.incrementAndGet()
        pendingRenderer = rendererUdn
        pendingProtocol = protocol
        getOpened = false
        bytesDelivered = false
        handler.postDelayed({
            synchronized(this) {
                if (generation.get() != token || bytesDelivered) return@synchronized
                val renderer = pendingRenderer ?: return@synchronized
                val selected = pendingProtocol ?: return@synchronized
                update(renderer, selected, false, if (getOpened) "HTTP GET opened but no PCM bytes were delivered within ${NO_GET_TIMEOUT_MS}ms" else "No HTTP GET received within ${NO_GET_TIMEOUT_MS}ms")
                DlnaDiagnosticLog.record("Adaptive DLNA learning: penalized transport; renderer=$renderer; reason=${if (getOpened) "no PCM bytes" else "no HTTP GET"}")
                pendingRenderer = null
                pendingProtocol = null
            }
        }, NO_GET_TIMEOUT_MS)
    }

    @Synchronized
    fun onHttpGetOpened() {
        if (pendingRenderer != null && pendingProtocol != null) {
            getOpened = true
            DlnaDiagnosticLog.record("Adaptive DLNA learning: HTTP GET opened; awaiting delivered PCM")
        }
    }

    @Synchronized
    fun onPcmBytesDelivered(byteCount: Int) {
        if (byteCount <= 0 || bytesDelivered) return
        val renderer = pendingRenderer ?: return
        val protocol = pendingProtocol ?: return
        bytesDelivered = true
        update(renderer, protocol, true, "HTTP GET opened and post-DSP PCM bytes delivered")
        DlnaDiagnosticLog.record("Adaptive DLNA learning: rewarded transport; renderer=$renderer; bytes=$byteCount; protocol=$protocol")
        pendingRenderer = null
        pendingProtocol = null
        generation.incrementAndGet()
    }

    @Synchronized
    fun recordFailure(rendererUdn: String, protocol: String, reason: String) {
        update(rendererUdn, protocol, false, reason)
        if (pendingRenderer == rendererUdn && pendingProtocol == protocol) {
            pendingRenderer = null
            pendingProtocol = null
            generation.incrementAndGet()
        }
        DlnaDiagnosticLog.record("Adaptive DLNA learning: penalized transport; renderer=$rendererUdn; reason=$reason")
    }

    private data class Stats(val attempts: Int, val successes: Int, val failures: Int) {
        val score: Int get() = successes * 3 - failures * 2
    }

    private fun readStats(prefs: android.content.SharedPreferences, renderer: String, protocol: String): Stats {
        val json = runCatching { JSONObject(prefs.getString(statsKey(renderer, protocol), "{}").orEmpty()) }
            .getOrDefault(JSONObject())
        return Stats(json.optInt("attempts"), json.optInt("successes"), json.optInt("failures"))
    }

    @Synchronized
    private fun update(renderer: String, protocol: String, success: Boolean, reason: String) {
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return
        val key = statsKey(renderer, protocol)
        val stats = readStats(prefs, renderer, protocol)
        val json = JSONObject()
            .put("attempts", stats.attempts + 1)
            .put("successes", stats.successes + if (success) 1 else 0)
            .put("failures", stats.failures + if (success) 0 else 1)
            .put("lastOutcome", if (success) "stream_started" else "failed")
            .put("lastReason", reason.take(240))
            .put("updatedAtMs", System.currentTimeMillis())
        prefs.edit().putString(key, json.toString()).apply()
    }

    private fun statsKey(renderer: String, protocol: String): String =
        KEY_PREFIX + renderer.hashCode().toUInt().toString(16) + "." +
            protocol.hashCode().toUInt().toString(16)
}
