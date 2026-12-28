/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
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
import kotlinx.coroutines.withTimeoutOrNull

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

    private val _settingsOutputRequest = MutableStateFlow(0L)
    val settingsOutputRequest: StateFlow<Long> = _settingsOutputRequest

    fun requestSettingsOutput() {
        _settingsOutputRequest.value += 1L
    }

    fun consumeSettingsOutputRequest(requestId: Long) {
        if (_settingsOutputRequest.value == requestId) _settingsOutputRequest.value = 0L
    }

    suspend fun discover(context: Context): List<DlnaRenderer> = discoveryMutex.withLock {
        val startedAt = SystemClock.elapsedRealtime()
        Log.d("SadrDlna", "scan_start timeoutMs=4000 cached=${_devices.value.size} discovering=${_isDiscovering.value}")
        _isDiscovering.value = true
        var multicastLock: WifiManager.MulticastLock? = null
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = runCatching {
                wifi?.createMulticastLock("Rhythm-DLNA-discovery")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.onFailure { Log.w("SadrDlna", "multicast_acquire_error type=${it.javaClass.simpleName} message=${it.message}", it) }
                .getOrNull()
            val lockHeld = multicastLock?.isHeld == true
            Log.d("SadrDlna", "multicast_lock available=${wifi != null} acquired=$lockHeld refCounted=false")
            DlnaDiagnosticLog.record("MULTICAST_LOCK available=${wifi != null} acquired=$lockHeld refCounted=false wifiEnabled=${runCatching { wifi?.isWifiEnabled }.getOrNull()}")
            if (!lockHeld) DlnaDiagnosticLog.record("MULTICAST_LOCK_WARNING acquisition unavailable; SSDP multicast may be filtered")
            val found = try {
                withTimeout(12_000L) {
                    DlnaClient.discover(context.applicationContext, timeoutMs = 4_000)
                }
            } catch (error: Throwable) {
                Log.w("SadrDlna", "scan_error elapsedMs=${SystemClock.elapsedRealtime() - startedAt} type=${error.javaClass.simpleName} message=${error.message}", error)
                throw error
            }
            Log.d("SadrDlna", "scan_devices_found count=${found.size} names=${found.joinToString(limit = 12) { it.friendlyName }}")
            if (found.isEmpty()) DlnaDiagnosticLog.record("DISCOVERY_RESULT zero compatible renderers; inspect WIFI_INTERFACE, MULTICAST_LOCK, SSDP_RESPONSE and DEVICE_XML events above")
            val previousCount = _devices.value.size
            val merged = mergeDlnaRenderers(_devices.value, found, _connectedRenderer.value)
            _devices.value = merged
            Log.d("SadrDlna", "state_emit found=${found.size} previous=$previousCount visible=${merged.size} connected=${_connectedRenderer.value?.friendlyName ?: "none"} elapsedMs=${SystemClock.elapsedRealtime() - startedAt}")
            DlnaDiagnosticLog.record("Shared DLNA repository refreshed; visible renderers=${merged.size}")
            merged
        } finally {
            val heldBeforeRelease = multicastLock?.isHeld == true
            runCatching { if (heldBeforeRelease) multicastLock?.release() }
                .onFailure { Log.w("SadrDlna", "multicast_release_error type=${it.javaClass.simpleName} message=${it.message}", it) }
            Log.d("SadrDlna", "multicast_release heldBefore=$heldBeforeRelease heldAfter=${multicastLock?.isHeld == true}")
            DlnaDiagnosticLog.record("MULTICAST_LOCK released heldBefore=$heldBeforeRelease heldAfter=${multicastLock?.isHeld == true}")
            _isDiscovering.value = false
            Log.d("SadrDlna", "scan_end discovering=false elapsedMs=${SystemClock.elapsedRealtime() - startedAt}")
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
        val connectStartedAtMs = SystemClock.elapsedRealtime()
        DlnaDiagnosticLog.record("DLNA connect attempt started: renderer=${renderer.friendlyName}; model=${renderer.capabilityProfile?.model}; UDN=${renderer.udn}")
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
                    DlnaDiagnosticLog.record("DLNA connection timed out: AVTransport accepted but no renderer HTTP GET arrived within 30 seconds; renderer=${renderer.friendlyName}; elapsedMs=${SystemClock.elapsedRealtime() - connectStartedAtMs}")
                    return@launch
                }
                _connectionState.value = DlnaConnectionState.STREAMING
                DlnaDiagnosticLog.record("DLNA first renderer HTTP GET received: renderer=${renderer.friendlyName}; startupMs=${SystemClock.elapsedRealtime() - connectStartedAtMs}")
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
