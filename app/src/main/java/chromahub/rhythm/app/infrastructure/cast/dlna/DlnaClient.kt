/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.mm2d.upnp.ControlPoint
import net.mm2d.upnp.ControlPointFactory
import net.mm2d.upnp.Device
import net.mm2d.upnp.Service
import java.net.URL
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A DLNA MediaRenderer discovered through the UPnP control point. */
data class DlnaRenderer(
    val friendlyName: String,
    val udn: String,
    val location: URL,
    val controlUrl: URL,
    val connectionManagerUrl: URL? = null,
    val serviceType: String,
    val capabilityProfile: DlnaCapabilityProfile? = null,
    val deviceType: String = ""
)

/**
 * UPnP discovery and AVTransport control backed by mmupnp.
 * ConnectionManager Sink protocolInfo is queried directly and cached by UDN.
 */
object DlnaClient {
    private const val AVT_SERVICE_ID = "urn:upnp-org:serviceId:AVTransport"
    private const val CM_SERVICE_ID = "urn:upnp-org:serviceId:ConnectionManager"
    private const val AVT_SERVICE_PREFIX = "urn:schemas-upnp-org:service:AVTransport:"
    private const val CM_SERVICE_PREFIX = "urn:schemas-upnp-org:service:ConnectionManager:"
    private const val RENDERER_DEVICE_PREFIX = "urn:schemas-upnp-org:device:MediaRenderer"
    private const val PREFS = "rhythm_dlna_capabilities"

    private val callbackHandler = Handler(Looper.getMainLooper())
    private val endpointByUdn = ConcurrentHashMap<String, Service>()
    private val profileByUdn = ConcurrentHashMap<String, DlnaCapabilityProfile>()
    private val sessionGeneration = AtomicLong(0L)
    @Volatile private var activeRendererUdn: String? = null

    private fun isCurrentSession(generation: Long, rendererUdn: String): Boolean =
        sessionGeneration.get() == generation && activeRendererUdn == rendererUdn

    @Volatile private var controlPoint: ControlPoint? = null

    private fun getControlPoint(): ControlPoint = synchronized(this) {
        controlPoint ?: ControlPointFactory.create(
            callbackHandler = { task -> callbackHandler.post(task) }
        ).also { point ->
            point.initialize()
            point.start()
            controlPoint = point
            DlnaDiagnosticLog.record("mmupnp ControlPoint initialized and started")
        }
    }

    /** Discover renderers and negotiate their advertised DLNA Sink protocol capabilities. */
    suspend fun discover(context: Context? = null, timeoutMs: Int = 5500): List<DlnaRenderer> =
        withContext(Dispatchers.IO) {
            context?.let {
                DlnaAdaptiveLearning.initialize(it)
                GoogleCastServiceDiscovery.start(it.applicationContext)
            }
            val discoveryStartedAt = SystemClock.elapsedRealtime()
            logNetworkSnapshot(context)
            DlnaDiagnosticLog.record("SSDP M_SEARCH submit target=ssdp:all timeout=${timeoutMs}ms transport=mmupnp-managed")
            Log.d("SadrDlna", "ssdp_msearch_send target=ssdp:all timeoutMs=$timeoutMs transport=mmupnp-managed")
            val point = getControlPoint()
            val rootsBeforeSearch = point.deviceListSize
            // Keep existing UPnP services alive while refreshing the device list. Clearing
            // this map during a live stream invalidates the selected renderer's AVTransport.
            try {
                point.search(null)
                Log.d("SadrDlna", "ssdp_msearch_submitted target=ssdp:all rootsBefore=$rootsBeforeSearch rootsImmediatelyAfter=${point.deviceListSize}")
                DlnaDiagnosticLog.record("SSDP M_SEARCH submitted by mmupnp; rootsBefore=$rootsBeforeSearch rootsImmediatelyAfter=${point.deviceListSize}; raw UDP response packets are not exposed by mmupnp")
            } catch (error: Throwable) {
                Log.w("SadrDlna", "ssdp_search_error type=${error.javaClass.simpleName} message=${error.message}", error)
                throw error
            }
            delay(timeoutMs.toLong())

            val allDevices = ArrayList<Device>()
            val visited = HashSet<String>()
            fun collect(device: Device) {
                if (!visited.add(device.udn)) return
                allDevices += device
                device.deviceList.forEach(::collect)
            }
            point.deviceList.forEach(::collect)

            val elapsedMs = SystemClock.elapsedRealtime() - discoveryStartedAt
            val rootsAfterSearch = point.deviceListSize
            val responseDelta = (rootsAfterSearch - rootsBeforeSearch).coerceAtLeast(0)
            Log.d("SadrDlna", "ssdp_responses rootsBefore=$rootsBeforeSearch rootsAfter=$rootsAfterSearch responseDelta=$responseDelta parsed=${allDevices.size} waitMs=$timeoutMs elapsedMs=$elapsedMs")
            DlnaDiagnosticLog.record("SSDP_RESPONSE rootsBefore=$rootsBeforeSearch rootsAfter=$rootsAfterSearch rootDelta=$responseDelta parsedDevices=${allDevices.size} waitMs=$timeoutMs elapsedMs=$elapsedMs")
            if (allDevices.isEmpty()) {
                val reason = if (rootsAfterSearch == 0) "no UPnP device descriptions received before mmupnp wait expired" else "mmupnp roots existed but no device description parsed"
                DlnaDiagnosticLog.record("DISCOVERY_TIMEOUT reason=$reason waitMs=$timeoutMs roots=$rootsAfterSearch elapsedMs=$elapsedMs")
                Log.w("SadrDlna", "discovery_timeout reason=$reason waitMs=$timeoutMs roots=$rootsAfterSearch elapsedMs=$elapsedMs")
            }
            val prefs = context?.applicationContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val renderers = allDevices.mapNotNull { device ->
                val advertisedServices = readAdvertisedServices(device)
                DlnaDiagnosticLog.record("DEVICE_XML parsed=success location=${device.location} udn=${device.udn} friendlyName=${device.friendlyName} deviceType=${device.deviceType} manufacturer=${device.manufacture.orEmpty()} model=${device.modelName}")
                val isRenderer = device.deviceType.startsWith(RENDERER_DEVICE_PREFIX, ignoreCase = true)
                val upnpHost = runCatching { URL(device.location).host }.getOrNull()
                val castAdvertisement = GoogleCastServiceDiscovery.advertisementFor(upnpHost)
                DlnaDiagnosticLog.record(
                    "UPnP advertisement: name=${device.friendlyName}; manufacturer=${device.manufacture.orEmpty()}; " +
                        "model=${device.modelName}; modelNumber=${device.modelNumber.orEmpty()}; UDN=${device.udn}; " +
                        "deviceType=${device.deviceType}; UPnP MediaRenderer=$isRenderer; " +
                        "UPnP services=${advertisedServices.ifEmpty { listOf("service list unavailable") }.joinToString(" | ")}; " +
                        "Google Cast=${castAdvertisement ?: "not yet observed by mDNS"}"
                )
                val service = findAvTransport(device)
                if (service == null || !hasRequiredActions(service)) {
                    Log.w("SadrDlna", "device_rejected name=${device.friendlyName} udn=${device.udn} rendererType=$isRenderer avTransport=${service != null} requiredActions=${service?.let(::hasRequiredActions) == true}")
                    DlnaDiagnosticLog.record(
                        "UPNP_REJECT name=${device.friendlyName}; type=${device.deviceType}; " +
                            "AVTransport=${service?.serviceType ?: "missing"}; " +
                            "SetAVTransportURI=${service?.findAction("SetAVTransportURI") != null}; Play=${service?.findAction("Play") != null}"
                    )
                    return@mapNotNull null
                }
                if (!isRenderer) {
                    DlnaDiagnosticLog.record(
                        "UPnP AVTransport device accepted despite non-standard device type: ${device.friendlyName}; type=${device.deviceType}"
                    )
                }
                val connectionManager = findConnectionManager(device)
                val base = URL(device.baseUrl)
                val location = URL(device.location)
                val managerUrl = connectionManager?.let { URL(base, it.controlUrl) }
                val model = listOfNotNull(
                    device.manufacture?.takeIf(String::isNotBlank),
                    device.modelName.takeIf(String::isNotBlank),
                    device.modelNumber?.takeIf(String::isNotBlank)
                ).joinToString(" / ")
                val liveSink = try {
                    withTimeoutOrNull(2_000) {
                        connectionManager?.let { manager -> queryProtocolInfo(manager) }
                    }.also { result ->
                        if (connectionManager != null && result == null) {
                            DlnaDiagnosticLog.record("GetProtocolInfo timed out for ${device.friendlyName}; using cached profile")
                        }
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    DlnaDiagnosticLog.record(
                        "mmupnp GetProtocolInfo unavailable for ${device.friendlyName}",
                        error
                    )
                    null
                }
                val cached = prefs?.getString(device.udn, null)?.let {
                    runCatching { DlnaCapabilityProfile.fromJson(org.json.JSONObject(it)) }.getOrNull()
                }
                val profile = if (liveSink != null) {
                    DlnaCapabilityProfile.fromSink(
                        device.udn, device.friendlyName, model, location.host, liveSink
                    ).also { learned ->
                        profileByUdn[device.udn] = learned
                        prefs?.edit()?.putString(device.udn, learned.toJson().toString())?.apply()
                    }
                } else {
                    // Re-parse persisted raw Sink entries with the current capability rules.
                    // This prevents older cached heuristics (e.g. treating raw audio/L16 as WAV)
                    // from authorizing a container the renderer never advertised.
                    cached?.let { previous ->
                        DlnaCapabilityProfile.fromSink(
                            device.udn, device.friendlyName, model, location.host,
                            previous.sinkProtocolInfo.joinToString(",")
                        ).copy(
                            observedHttpMethods = previous.observedHttpMethods,
                            updatedAtMs = previous.updatedAtMs
                        )
                    }?.also { learned ->
                        profileByUdn[device.udn] = learned
                        DlnaDiagnosticLog.record("Using revalidated cached DLNA profile: ${learned.friendlyName}; Sink entries=${learned.sinkProtocolInfo.size}; WAV=${learned.supportsPcmWav}")
                    }
                }
                Log.d("SadrDlna", "device_accepted name=${device.friendlyName} udn=${device.udn} deviceType=${device.deviceType} service=${service.serviceType}")
                val renderer = DlnaRenderer(
                    friendlyName = device.friendlyName.ifBlank { "DLNA renderer" },
                    udn = device.udn,
                    location = location,
                    controlUrl = URL(base, service.controlUrl),
                    connectionManagerUrl = managerUrl,
                    serviceType = service.serviceType,
                    capabilityProfile = profile,
                    deviceType = device.deviceType
                )
                endpointByUdn[renderer.udn] = service
                profile?.let {
                    DlnaDiagnosticLog.record(
                        "DLNA capabilities: name=${it.friendlyName}; model=${it.model}; host=${it.address}; " +
                            "Sink entries=${it.sinkProtocolInfo.size}; family=${it.rendererDecision.family}; selected PCM=${it.pcmProtocolInfo ?: "none"}; policy=${it.rendererDecision.rationale}; WAV=${it.supportsPcmWav}; MP3=${it.supportsMp3}; AAC=${it.supportsAac}; " +
                            "metadataComplete=${it.metadataComplete}; selected=${it.preferredImplementedFormat}"
                    )
                } ?: DlnaDiagnosticLog.record("DLNA capabilities unknown; conservative WAV/LPCM profile retained for ${renderer.friendlyName}")
                DlnaDiagnosticLog.record(
                    "DLNA renderer discovered: ${renderer.friendlyName}; service=${renderer.serviceType}; control=${renderer.controlUrl}"
                )
                renderer
            }.distinctBy { it.udn }

            Log.d("SadrDlna", "ssdp_complete parsed=${allDevices.size} validRenderers=${renderers.size} names=${renderers.joinToString(limit = 12) { it.friendlyName }}")
            DlnaDiagnosticLog.record("mmupnp discovery finished; valid renderers=${renderers.size}")
            renderers
        }

    /** Set the live WAV resource and ask the selected renderer to play it. */
    suspend fun play(
        renderer: DlnaRenderer,
        mediaUrl: String,
        title: String,
        mimeType: String = "audio/wav",
        artist: String = "",
        album: String = "",
        trackNumber: Int? = null,
        durationMs: Long? = null,
        allowAdaptiveFallback: Boolean = true,
        adaptiveRetryCount: Int = 0,
        sessionToken: Long? = null
    ): Unit = withContext(Dispatchers.IO) {
        val generation = sessionToken ?: sessionGeneration.incrementAndGet()
        if (sessionToken != null && !isCurrentSession(generation, renderer.udn)) return@withContext
        activeRendererUdn = renderer.udn
        require(mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://")) {
            "Media URL must be HTTP(S)"
        }
        val service = requireNotNull(endpointByUdn[renderer.udn]) {
            "Renderer is no longer available; search for devices again"
        }
        val profile = renderer.capabilityProfile ?: profileByUdn[renderer.udn]
        if (profile != null && profile.sinkProtocolInfo.isNotEmpty() && profile.pcmProtocolInfo == null) {
            val advertised = profile.sinkProtocolInfo.joinToString(" | ").take(6000)
            DlnaDiagnosticLog.record("DLNA negotiation rejected: renderer advertises no implemented PCM transport (WAV or supported L16); Sink=$advertised")
            error("This DLNA receiver does not advertise a supported PCM profile (WAV or supported L16).")
        }
        val modelKey = profile?.model?.takeIf(String::isNotBlank)
            ?: (renderer.friendlyName + " / " + renderer.serviceType)
        val rendererKey = DlnaRendererPolicy.rendererFingerprint(
            renderer.udn, modelKey, renderer.friendlyName,
            renderer.deviceType.ifBlank { renderer.serviceType }, profile?.sinkProtocolInfo.orEmpty()
        )
        val advertisedProtocols = profile?.let {
            DlnaRendererPolicy.candidates(it.model, it.friendlyName, it.sinkProtocolInfo)
        }.orEmpty()
        val adaptiveCandidates = advertisedProtocols.flatMap { protocol ->
            val mime = protocol.split(':', limit = 4).getOrNull(2).orEmpty().substringBefore(';').lowercase()
            val content = protocol.split(':', limit = 4).getOrNull(2).orEmpty()
            val info = protocol.split(':', limit = 4).getOrNull(3).orEmpty()
            val explicitRate = Regex("(?:^|;)\\s*rate=(\\d+)", RegexOption.IGNORE_CASE)
                .find(content)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val rates = if (mime == "audio/l16") {
                listOf(explicitRate ?: if (info.contains("DLNA.ORG_PN=LPCM", true)) 44_100 else 48_000)
            } else if (explicitRate != null) {
                if (explicitRate == 44_100 || explicitRate == 48_000) listOf(explicitRate) else emptyList()
            } else listOf(48_000, 44_100)
            rates.flatMap { rate ->
                listOf(DlnaAdaptiveLearning.CLOSE_DELIMITED, DlnaAdaptiveLearning.CHUNKED).map { method ->
                    DlnaAdaptiveLearning.Candidate(protocol, rate, method)
                }
            }
        }
        val candidate = DlnaAdaptiveLearning.chooseCandidate(rendererKey, adaptiveCandidates, modelKey)
            ?: DlnaAdaptiveLearning.Candidate(
                profile?.pcmProtocolInfo ?: "http-get:*:$mimeType:*", 48_000,
                DlnaAdaptiveLearning.CLOSE_DELIMITED
            )
        val selectedSinkProtocol = candidate.protocolInfo
        val selectedProtocolInfo = profile?.outputProtocolInfoFor(selectedSinkProtocol)
            ?: profile?.pcmOutputProtocolInfo ?: "http-get:*:$mimeType:*"
        val selectedMime = selectedSinkProtocol.split(':', limit = 4).getOrNull(2)
            ?: profile?.pcmContentType ?: mimeType
        DlnaPcmStreamServer.configureRenderer(
            selectedProtocolInfo, modelKey, candidate.sampleRate, candidate.transferMethod
        )
        val negotiatedUrl = mediaUrl.substringBeforeLast('/') +
            if (selectedMime.substringBefore(';').equals("audio/l16", ignoreCase = true)) "/live.l16" else "/live.wav"
        val artistMetadata = artist.takeIf(String::isNotBlank)?.let {
            "<dc:creator>${xmlEscape(it)}</dc:creator><upnp:artist role=\"Performer\">${xmlEscape(it)}</upnp:artist>"
        }.orEmpty()
        val albumMetadata = album.takeIf(String::isNotBlank)?.let {
            "<upnp:album>${xmlEscape(it)}</upnp:album>"
        }.orEmpty()
        val trackMetadata = trackNumber?.takeIf { it > 0 }?.let {
            "<upnp:originalTrackNumber>$it</upnp:originalTrackNumber>"
        }.orEmpty()
        val duration = durationMs?.takeIf { it > 0 }?.let { millis ->
            val seconds = millis / 1_000
            "%02d:%02d:%02d.%03d".format(
                java.util.Locale.ROOT, seconds / 3_600, (seconds % 3_600) / 60,
                seconds % 60, millis % 1_000
            )
        }
        val durationAttribute = duration?.let { " duration=\"$it\"" }.orEmpty()
        val metadata = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${xmlEscape(title)}</dc:title>$artistMetadata$albumMetadata$trackMetadata<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo="${xmlEscape(selectedProtocolInfo)}" size="${DlnaPcmStreamServer.liveLength}"$durationAttribute>${xmlEscape(negotiatedUrl)}</res></item></DIDL-Lite>"""
        DlnaDiagnosticLog.record("DLNA DIDL-Lite sent: $metadata")
        DlnaDiagnosticLog.record(
            "DLNA track metadata prepared: renderer=${renderer.friendlyName}; titlePresent=${title.isNotBlank()}; artistPresent=${artist.isNotBlank()}; albumPresent=${album.isNotBlank()}; trackNumberPresent=${trackNumber != null}; metadataBytes=${metadata.toByteArray(Charsets.UTF_8).size}"
        )
        DlnaDiagnosticLog.record(
            "DLNA negotiated SetAVTransportURI: renderer=${renderer.friendlyName}; model=$modelKey; deviceType=${renderer.deviceType}; service=${renderer.serviceType}; URI=$negotiatedUrl; MIME=$selectedMime; sampleRate=${candidate.sampleRate}; transfer=${candidate.transferMethod}; profileId=${candidate.id}; protocolInfo=$selectedProtocolInfo"
        )
        val commandStartedAtNs = System.nanoTime()
        try {
            requireNotNull(service.findAction("SetAVTransportURI")) {
                "Renderer does not implement SetAVTransportURI"
            }.invoke(
                mapOf(
                    "InstanceID" to "0",
                    "CurrentURI" to negotiatedUrl,
                    "CurrentURIMetaData" to metadata
                )
            )
            val adaptiveOutcome = DlnaAdaptiveLearning.beginPlayAttempt(rendererKey, modelKey, candidate)
            requireNotNull(service.findAction("Play")) {
                "Renderer does not implement Play"
            }.invoke(mapOf("InstanceID" to "0", "Speed" to "1"))
            DlnaDiagnosticLog.record("mmupnp AVTransport SetAVTransportURI + Play accepted by ${renderer.friendlyName}; commandAckMs=${(System.nanoTime() - commandStartedAtNs) / 1_000_000L}")
            if (allowAdaptiveFallback) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    val outcome = adaptiveOutcome.await()
                    if (!isCurrentSession(generation, renderer.udn)) return@launch
                    if (outcome in setOf("silent_failure", "stall", "disconnect", "failure")) {
                        if (DlnaPcmStreamServer.isClientStreaming) {
                            DlnaDiagnosticLog.record("Adaptive profile switch deferred: an HTTP GET session is still active")
                            return@launch
                        }
                        val retryLimit = minOf(3, (adaptiveCandidates.size - 1).coerceAtLeast(0))
                        val fallback = DlnaAdaptiveLearning.knownStableFallback(rendererKey, adaptiveCandidates, candidate)
                        if (adaptiveRetryCount < retryLimit) {
                            DlnaDiagnosticLog.record(
                                if (fallback != null) {
                                    "Automatic adaptive rollback: outcome=" + outcome + "; retrying known-stable " +
                                        fallback.format + "/" + fallback.sampleRate + "Hz/" + fallback.transferMethod
                                } else {
                                    "Automatic adaptive exploration: outcome=" + outcome + "; advancing to next untested advertised candidate (" +
                                        (adaptiveRetryCount + 1) + "/" + retryLimit + ")"
                                }
                            )
                            try {
                                play(
                                    renderer = renderer,
                                    mediaUrl = mediaUrl,
                                    title = title,
                                    mimeType = mimeType,
                                    artist = artist,
                                    album = album,
                                    trackNumber = trackNumber,
                                    durationMs = durationMs,
                                    allowAdaptiveFallback = true,
                                    adaptiveRetryCount = adaptiveRetryCount + 1,
                                    sessionToken = generation
                                )
                            } catch (fallbackError: Exception) {
                                DlnaDiagnosticLog.record("Automatic adaptive retry command failed", fallbackError)
                            }
                        } else {
                            DlnaDiagnosticLog.record(
                                "Adaptive retries exhausted: outcome=" + outcome + "; tried up to " + (adaptiveRetryCount + 1) + " advertised candidates"
                            )
                        }
                    }
                }
            }
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                if (!isCurrentSession(generation, renderer.udn)) return@launch
                val getTransportInfo = service.findAction("GetTransportInfo")
                if (getTransportInfo == null) {
                    DlnaDiagnosticLog.record("AVTransport GetTransportInfo unavailable; playback state remains unverified")
                } else {
                    repeat(6) {
                        delay(1_500)
                        if (!isCurrentSession(generation, renderer.udn)) return@launch
                        val state = runCatching {
                            getTransportInfo.invokeAsync(mapOf("InstanceID" to "0"))["CurrentTransportState"]
                        }.getOrNull()
                        if (!state.isNullOrBlank()) {
                            DlnaAdaptiveLearning.onTransportStateObserved(state)
                            DlnaDiagnosticLog.record("AVTransport initial poll state=$state for ${renderer.friendlyName}")
                        }
                    }

                    // Low-rate recovery for Sony BDV sound-mode stalls; only while a real GET is active.
                    var hasObservedPlaying = false
                    while (isCurrentSession(generation, renderer.udn) && DlnaPcmStreamServer.isClientStreaming) {
                        delay(5_000)
                        if (!isCurrentSession(generation, renderer.udn) || !DlnaPcmStreamServer.isClientStreaming) break
                        val state = runCatching {
                            getTransportInfo.invokeAsync(mapOf("InstanceID" to "0"))["CurrentTransportState"]
                        }.getOrNull()?.trim()?.uppercase() ?: continue
                        DlnaDiagnosticLog.record("AVTransport watchdog state=$state for ${renderer.friendlyName}")
                        if (!isCurrentSession(generation, renderer.udn)) break
                        if (state == "PLAYING") { hasObservedPlaying = true; continue }
                        if (!DlnaAdaptiveLearning.shouldRecoverTransportStall(state, hasObservedPlaying)) continue
                        DlnaDiagnosticLog.record("AVTransport watchdog recovery: Play-first; state=$state; renderer=${renderer.friendlyName}")
                        val playAction = service.findAction("Play")
                        if (playAction == null) { DlnaDiagnosticLog.record("AVTransport watchdog recovery skipped: Play action unavailable"); continue }
                        if (!isCurrentSession(generation, renderer.udn)) break
                        runCatching { playAction.invoke(mapOf("InstanceID" to "0", "Speed" to "1")) }
                            .onFailure { DlnaDiagnosticLog.record("AVTransport watchdog Play recovery failed", it) }
                        delay(3_500)
                        if (!isCurrentSession(generation, renderer.udn) || !DlnaPcmStreamServer.isClientStreaming) break
                        val afterPlay = runCatching {
                            getTransportInfo.invokeAsync(mapOf("InstanceID" to "0"))["CurrentTransportState"]
                        }.getOrNull()?.trim()?.uppercase()
                        if (afterPlay == "PLAYING") { DlnaDiagnosticLog.record("AVTransport watchdog recovered with Play only"); continue }
                        // Reapply the URI only after Play-first has had a 3.5s grace period.
                        delay(2_500)
                        if (!isCurrentSession(generation, renderer.udn) || !DlnaPcmStreamServer.isClientStreaming) break
                        DlnaDiagnosticLog.record("AVTransport watchdog fallback: Play did not recover; reapplying URI")
                        runCatching {
                            requireNotNull(service.findAction("SetAVTransportURI")) { "Renderer does not implement SetAVTransportURI" }
                                .invoke(mapOf("InstanceID" to "0", "CurrentURI" to negotiatedUrl, "CurrentURIMetaData" to metadata))
                            playAction.invoke(mapOf("InstanceID" to "0", "Speed" to "1"))
                        }.onSuccess { DlnaDiagnosticLog.record("AVTransport watchdog SetAVTransportURI + Play fallback accepted") }
                            .onFailure { DlnaDiagnosticLog.record("AVTransport watchdog URI/Play fallback failed", it) }
                    }
                }
            }
        } catch (error: Exception) {
            DlnaAdaptiveLearning.recordFailure(rendererKey, modelKey, candidate, "AVTransport command failed: ${error.message}")
            val retryLimit = minOf(3, (adaptiveCandidates.size - 1).coerceAtLeast(0))
            if (allowAdaptiveFallback &&
                !DlnaPcmStreamServer.isClientStreaming &&
                error !is kotlinx.coroutines.CancellationException &&
                adaptiveRetryCount < retryLimit
            ) {
                val fallback = DlnaAdaptiveLearning.knownStableFallback(rendererKey, adaptiveCandidates, candidate)
                DlnaDiagnosticLog.record(
                    if (fallback != null) {
                        "Automatic adaptive rollback after AVTransport command failure; retrying known-stable " +
                            fallback.format + "/" + fallback.sampleRate + "Hz/" + fallback.transferMethod
                    } else {
                        "Automatic adaptive exploration after AVTransport command failure; advancing to next untested advertised candidate (" +
                            (adaptiveRetryCount + 1) + "/" + retryLimit + ")"
                    }
                )
                try {
                    return@withContext play(
                        renderer = renderer,
                        mediaUrl = mediaUrl,
                        title = title,
                        mimeType = mimeType,
                        artist = artist,
                        album = album,
                        trackNumber = trackNumber,
                                    durationMs = durationMs,
                        allowAdaptiveFallback = true,
                        adaptiveRetryCount = adaptiveRetryCount + 1,
                        sessionToken = generation
                    )
                } catch (fallbackError: Exception) {
                    DlnaDiagnosticLog.record("Automatic adaptive retry command failed", fallbackError)
                    throw fallbackError
                }
            }
            throw error
        }
    }

    suspend fun stop(renderer: DlnaRenderer) = withContext(Dispatchers.IO) {
        if (activeRendererUdn == renderer.udn) {
            sessionGeneration.incrementAndGet()
            activeRendererUdn = null
        }
        val service = endpointByUdn[renderer.udn]
            ?: error("Renderer is no longer available; search for devices again")
        DlnaAdaptiveLearning.cancelPending("AVTransport Stop requested by user")
        requireNotNull(service.findAction("Stop")) {
            "Renderer does not implement Stop"
        }.invoke(mapOf("InstanceID" to "0"))
        DlnaDiagnosticLog.record("mmupnp AVTransport Stop accepted by ${renderer.friendlyName}")
    }


    /** Capture Wi-Fi and interface state relevant to SSDP multicast without logging MAC addresses. */
    private fun logNetworkSnapshot(context: Context?) {
        val wifi = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiEnabled = runCatching { wifi?.isWifiEnabled }.getOrNull()
        val wifiInfo = runCatching { wifi?.connectionInfo }.getOrNull()
        DlnaDiagnosticLog.record("WIFI_INTERFACE enabled=$wifiEnabled ssid=${wifiInfo?.ssid ?: "unknown"} supplicant=${wifiInfo?.supplicantState ?: "unknown"} linkSpeedMbps=${wifiInfo?.linkSpeed ?: -1} frequencyMhz=${wifiInfo?.frequency ?: -1}")
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp }.map { network ->
                val addresses = network.inetAddresses.toList().joinToString(",") { it.hostAddress.orEmpty() }
                "${network.name}(multicast=${runCatching { network.supportsMulticast() }.getOrDefault(false)},addresses=$addresses)"
            }
        }.onFailure { DlnaDiagnosticLog.record("WIFI_INTERFACE enumeration failed", it) }.getOrDefault(emptyList())
        DlnaDiagnosticLog.record("WIFI_INTERFACE activeInterfaces=${interfaces.size} details=${interfaces.joinToString(" | ").ifBlank { "none" }}")
        Log.d("SadrDlna", "wifi_state enabled=$wifiEnabled supplicant=${wifiInfo?.supplicantState} activeInterfaces=${interfaces.size} details=${interfaces.joinToString(" | ")}")
    }

    /**
     * Read every advertised UPnP service without depending on mmupnp's concrete
     * collection type. Google Cast is a separate mDNS protocol.
     */
    private fun readAdvertisedServices(device: Device): List<String> = runCatching {
        val getter = device.javaClass.methods.firstOrNull {
            it.parameterCount == 0 && it.name in setOf("getServiceList", "getServices")
        } ?: return@runCatching emptyList()
        val value = getter.invoke(device)
        val services = when (value) {
            is Iterable<*> -> value.toList()
            is Array<*> -> value.toList()
            else -> emptyList()
        }
        services.mapNotNull { service ->
            service ?: return@mapNotNull null
            fun read(name: String): String? = runCatching {
                service.javaClass.methods.firstOrNull { it.parameterCount == 0 && it.name == name }
                    ?.invoke(service)?.toString()?.takeIf(String::isNotBlank)
            }.getOrNull()
            val type = read("getServiceType")
            val id = read("getServiceId")
            if (type == null && id == null) null else listOfNotNull(type, id).joinToString(" [").let {
                if (type != null && id != null) "$type [$id]" else it
            }
        }.distinct().sorted()
    }.onFailure { Log.w("SadrDlna", "service_list_read_error type=${it.javaClass.simpleName} message=${it.message}", it) }.getOrDefault(emptyList())

    private fun findAvTransport(device: Device): Service? =
        device.findServiceById(AVT_SERVICE_ID)
            ?: (1..5).firstNotNullOfOrNull { version ->
                device.findServiceByType("$AVT_SERVICE_PREFIX$version")
            }

    private fun findConnectionManager(device: Device): Service? =
        device.findServiceById(CM_SERVICE_ID)
            ?: (1..5).firstNotNullOfOrNull { version ->
                device.findServiceByType("$CM_SERVICE_PREFIX$version")
            }

    private fun hasRequiredActions(service: Service): Boolean =
        service.findAction("SetAVTransportURI") != null &&
            service.findAction("Play") != null

    /**
     * Query the renderer's actual Sink capabilities through mmupnp's parsed ConnectionManager
     * service/action model. This keeps SSDP, service discovery and SOAP invocation on one UPnP
     * stack instead of hand-building a second SOAP client beside the library.
     */
    private suspend fun queryProtocolInfo(service: Service): String? {
        val action = service.findAction("GetProtocolInfo") ?: return null
        val result = action.invokeAsync(emptyMap<String, String?>())
        val source = result["Source"].orEmpty()
        val sink = result["Sink"]
        DlnaDiagnosticLog.record(
            "mmupnp ConnectionManager GetProtocolInfo: sourceEntries=${source.split(',').count { it.isNotBlank() }}; " +
                "sinkEntries=${sink.orEmpty().split(',').count { it.isNotBlank() }}; rawSink=${sink.orEmpty().take(12000)}"
        )
        return sink
    }

    private fun xmlUnescape(value: String): String = value
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
