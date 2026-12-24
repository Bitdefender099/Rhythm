/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Single source of truth for DLNA discovery and the active renderer.
 * Both Settings and the in-player output picker observe these same flows and
 * use the same connect/disconnect operations.
 */
object DlnaOutputRepository {
    private val discoveryMutex = Mutex()
    private val connectionMutex = Mutex()

    private val _devices = MutableStateFlow<List<DlnaRenderer>>(emptyList())
    val devices: StateFlow<List<DlnaRenderer>> = _devices

    private val _connectedRenderer = MutableStateFlow<DlnaRenderer?>(null)
    val connectedRenderer: StateFlow<DlnaRenderer?> = _connectedRenderer

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering

    suspend fun discover(context: Context): List<DlnaRenderer> = discoveryMutex.withLock {
        _isDiscovering.value = true
        var multicastLock: WifiManager.MulticastLock? = null
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("Rhythm-DLNA-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            val found = withTimeout(12_000L) {
                DlnaClient.discover(context.applicationContext, timeoutMs = 4_000)
            }
            val merged = mergeDlnaRenderers(_devices.value, found, _connectedRenderer.value)
            _devices.value = merged
            DlnaDiagnosticLog.record("Shared DLNA repository refreshed; visible renderers=${merged.size}")
            merged
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
            _isDiscovering.value = false
        }
    }

    suspend fun connect(
        context: Context,
        renderer: DlnaRenderer,
        title: String,
        artist: String = "",
        album: String = "",
        trackNumber: Int? = null
    ): String = connectionMutex.withLock {
        try {
            val mediaUrl = withContext(Dispatchers.IO) {
                DlnaPcmStreamServer.start(context.applicationContext)
            }
            DlnaClient.play(
                renderer = renderer,
                mediaUrl = mediaUrl,
                title = title,
                mimeType = "audio/wav",
                artist = artist,
                album = album,
                trackNumber = trackNumber
            )
            _devices.value = mergeDlnaRenderers(_devices.value, listOf(renderer), renderer)
            _connectedRenderer.value = renderer
            DlnaDiagnosticLog.record("Shared DLNA connection selected: ${renderer.friendlyName}")
            mediaUrl
        } catch (error: Throwable) {
            withContext(Dispatchers.IO) { DlnaPcmStreamServer.stop() }
            _connectedRenderer.value = null
            DlnaDiagnosticLog.record("Shared DLNA connection failed: ${renderer.friendlyName}", error)
            throw error
        }
    }

    suspend fun disconnect() = connectionMutex.withLock {
        val renderer = _connectedRenderer.value
        try {
            if (renderer != null) runCatching { DlnaClient.stop(renderer) }
            withContext(Dispatchers.IO) { DlnaPcmStreamServer.stop() }
        } finally {
            _connectedRenderer.value = null
            DlnaDiagnosticLog.record("Shared DLNA output disconnected")
        }
    }
}

/** Retain cached and active renderers while replacing duplicate UDNs with fresh records. */
internal fun mergeDlnaRenderers(
    cached: List<DlnaRenderer>,
    discovered: List<DlnaRenderer>,
    connected: DlnaRenderer?
): List<DlnaRenderer> {
    val byUdn = LinkedHashMap<String, DlnaRenderer>()
    cached.forEach { byUdn[it.udn] = it }
    discovered.forEach { byUdn[it.udn] = it }
    connected?.let { byUdn[it.udn] = it }
    return byUdn.values.toList()
}
