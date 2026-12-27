/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

enum class DlnaConnectionState {
    DISCONNECTED,
    CONNECTING,
    WAITING_FOR_RENDERER_GET,
    STREAMING,
    FAILED
}

/**
 * Single source of truth for DLNA discovery and the active renderer.
 * Both Settings and the in-player output picker observe these same flows and
 * use the same connect/disconnect operations.
 */
object DlnaOutputRepository {
    private val discoveryMutex = Mutex()
    private val connectionMutex = Mutex()
    private val streamMonitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var streamMonitorJob: Job? = null

    private val _connectionState = MutableStateFlow(DlnaConnectionState.DISCONNECTED)
    val connectionState: StateFlow<DlnaConnectionState> = _connectionState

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
        trackNumber: Int? = null,
        durationMs: Long? = null
    ): String = connectionMutex.withLock {
        streamMonitorJob?.cancel()
        _connectedRenderer.value = null
        _connectionState.value = DlnaConnectionState.CONNECTING
        try {
            DlnaFileCast.stop()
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
                trackNumber = trackNumber,
                durationMs = durationMs
            )
            _devices.value = mergeDlnaRenderers(_devices.value, listOf(renderer), renderer)
            _connectedRenderer.value = renderer
            _connectionState.value = DlnaConnectionState.WAITING_FOR_RENDERER_GET
            streamMonitorJob = streamMonitorScope.launch {
                val waitStartedAt = SystemClock.elapsedRealtime()
                var retryCount = 0
                var connected = false
                while (
                    isActive &&
                    _connectedRenderer.value?.udn == renderer.udn &&
                    SystemClock.elapsedRealtime() - waitStartedAt < 30_000L
                ) {
                    if (DlnaPcmStreamServer.isClientStreaming) {
                        connected = true
                        break
                    }
                    val elapsed = SystemClock.elapsedRealtime() - waitStartedAt
                    if (retryCount < 2 && elapsed >= (retryCount + 1) * 5_000L) {
                        retryCount++
                        DlnaDiagnosticLog.record(
                            "DLNA renderer has not opened HTTP GET after ${elapsed}ms; retrying AVTransport Play ($retryCount/2): ${renderer.friendlyName}"
                        )
                        runCatching {
                            DlnaClient.play(
                                renderer = renderer,
                                mediaUrl = mediaUrl,
                                title = title,
                                mimeType = "audio/wav",
                                artist = artist,
                                album = album,
                                trackNumber = trackNumber,
                                durationMs = durationMs
                            )
                        }.onFailure {
                            DlnaDiagnosticLog.record("DLNA AVTransport Play retry $retryCount failed", it)
                        }
                    }
                    delay(250)
                }
                if (!isActive || _connectedRenderer.value?.udn != renderer.udn) return@launch
                if (!connected) {
                    _connectedRenderer.value = null
                    _connectionState.value = DlnaConnectionState.FAILED
                    withContext(Dispatchers.IO) {
                        runCatching { DlnaClient.stop(renderer) }
                        DlnaPcmStreamServer.stop()
                    }
                    DlnaDiagnosticLog.record("DLNA connection timed out: AVTransport accepted but no renderer HTTP GET arrived within 20 seconds")
                    return@launch
                }
                _connectionState.value = DlnaConnectionState.STREAMING
                while (isActive && _connectedRenderer.value?.udn == renderer.udn) {
                    if (!DlnaPcmStreamServer.isClientStreaming) {
                        _connectedRenderer.value = null
                        _connectionState.value = DlnaConnectionState.FAILED
                        withContext(Dispatchers.IO) {
                            runCatching { DlnaClient.stop(renderer) }
                            DlnaPcmStreamServer.stop()
                        }
                        DlnaDiagnosticLog.record("DLNA stream ended after HTTP GET was established")
                        return@launch
                    }
                    delay(500)
                }
            }
            DlnaDiagnosticLog.record("Shared DLNA AVTransport accepted; waiting for renderer HTTP GET: ${renderer.friendlyName}")
            mediaUrl
        } catch (error: Throwable) {
            withContext(Dispatchers.IO) { DlnaPcmStreamServer.stop() }
            _connectedRenderer.value = null
            _connectionState.value = DlnaConnectionState.DISCONNECTED
            streamMonitorJob?.cancel()
            streamMonitorJob = null
            DlnaDiagnosticLog.record("Shared DLNA connection failed: ${renderer.friendlyName}", error)
            throw error
        }
    }

    suspend fun disconnect() = connectionMutex.withLock {
        val renderer = _connectedRenderer.value
        try {
            DlnaFileCast.stop()
            if (renderer != null) runCatching { DlnaClient.stop(renderer) }
            withContext(Dispatchers.IO) { DlnaPcmStreamServer.stop() }
        } finally {
            streamMonitorJob?.cancel()
            streamMonitorJob = null
            _connectedRenderer.value = null
            _connectionState.value = DlnaConnectionState.DISCONNECTED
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
