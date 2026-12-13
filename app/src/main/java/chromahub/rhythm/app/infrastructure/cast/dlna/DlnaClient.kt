/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.mm2d.upnp.ControlPoint
import net.mm2d.upnp.ControlPointFactory
import net.mm2d.upnp.Device
import net.mm2d.upnp.Service
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** A DLNA MediaRenderer discovered through the UPnP control point. */
data class DlnaRenderer(
    val friendlyName: String,
    val udn: String,
    val location: URL,
    val controlUrl: URL,
    val connectionManagerUrl: URL? = null,
    val serviceType: String
)

/**
 * UPnP discovery and AVTransport control backed by mmupnp.
 *
 * The control point performs SSDP ssdp:all discovery, parses root and embedded
 * device descriptions, and resolves service URLs from each device's URLBase.
 */
object DlnaClient {
    private const val AVT_SERVICE_ID = "urn:upnp-org:serviceId:AVTransport"
    private const val CM_SERVICE_ID = "urn:upnp-org:serviceId:ConnectionManager"
    private const val AVT_SERVICE_PREFIX = "urn:schemas-upnp-org:service:AVTransport:"
    private const val CM_SERVICE_PREFIX = "urn:schemas-upnp-org:service:ConnectionManager:"
    private const val RENDERER_DEVICE_PREFIX = "urn:schemas-upnp-org:device:MediaRenderer"

    private val callbackHandler = Handler(Looper.getMainLooper())
    private val endpointByUdn = ConcurrentHashMap<String, Service>()

    @Volatile
    private var controlPoint: ControlPoint? = null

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

    /** Discover all UPnP devices, then keep devices exposing a usable AVTransport service. */
    suspend fun discover(timeoutMs: Int = 5500): List<DlnaRenderer> = withContext(Dispatchers.IO) {
        DlnaDiagnosticLog.record("mmupnp SSDP discovery started; search=ssdp:all; timeout=${timeoutMs}ms")
        val point = getControlPoint()
        point.clearDeviceList()
        endpointByUdn.clear()
        point.search(null)
        delay(timeoutMs.toLong())

        val allDevices = ArrayList<Device>()
        val visited = HashSet<String>()
        fun collect(device: Device) {
            if (!visited.add(device.udn)) return
            allDevices += device
            device.deviceList.forEach(::collect)
        }
        point.deviceList.forEach(::collect)

        DlnaDiagnosticLog.record("mmupnp UPnP devices parsed=${allDevices.size}; roots=${point.deviceListSize}")
        val renderers = allDevices.mapNotNull { device ->
            val service = findAvTransport(device)
            val isRenderer = device.deviceType.startsWith(RENDERER_DEVICE_PREFIX, ignoreCase = true)
            if (service == null || !hasRequiredActions(service)) {
                DlnaDiagnosticLog.record(
                    "UPnP device ignored: name=${device.friendlyName}; type=${device.deviceType}; AVTransport=${service?.serviceType ?: "missing"}"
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
            val renderer = DlnaRenderer(
                friendlyName = device.friendlyName.ifBlank { "DLNA renderer" },
                udn = device.udn,
                location = URL(device.location),
                controlUrl = URL(base, service.controlUrl),
                connectionManagerUrl = connectionManager?.let { URL(base, it.controlUrl) },
                serviceType = service.serviceType
            )
            endpointByUdn[renderer.udn] = service
            DlnaDiagnosticLog.record(
                "DLNA renderer discovered: ${renderer.friendlyName}; type=${device.deviceType}; service=${service.serviceType}; control=${renderer.controlUrl}"
            )
            runCatching { queryProtocolInfo(connectionManager) }
                .onFailure { DlnaDiagnosticLog.record("GetProtocolInfo unavailable for ${renderer.friendlyName}", it) }
            renderer
        }.distinctBy { it.udn }

        DlnaDiagnosticLog.record("mmupnp discovery finished; valid renderers=${renderers.size}")
        renderers
    }

    /** Set the live WAV resource and ask the selected renderer to play it. */
    suspend fun play(
        renderer: DlnaRenderer,
        mediaUrl: String,
        title: String,
        mimeType: String = "audio/mpeg"
    ) = withContext(Dispatchers.IO) {
        require(mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://")) {
            "Media URL must be HTTP(S)"
        }
        val service = requireNotNull(endpointByUdn[renderer.udn]) {
            "Renderer is no longer available; search for devices again"
        }
        val metadata = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${xmlEscape(title)}</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo="http-get:*:$mimeType:*">${xmlEscape(mediaUrl)}</res></item></DIDL-Lite>"""
        DlnaDiagnosticLog.record(
            "mmupnp SetAVTransportURI: renderer=${renderer.friendlyName}; service=${renderer.serviceType}; URI=$mediaUrl; MIME=$mimeType"
        )
        requireNotNull(service.findAction("SetAVTransportURI")) {
            "Renderer does not implement SetAVTransportURI"
        }.invoke(
            mapOf(
                "InstanceID" to "0",
                "CurrentURI" to mediaUrl,
                "CurrentURIMetaData" to metadata
            )
        )
        requireNotNull(service.findAction("Play")) {
            "Renderer does not implement Play"
        }.invoke(mapOf("InstanceID" to "0", "Speed" to "1"))
        DlnaDiagnosticLog.record("mmupnp AVTransport Play accepted by ${renderer.friendlyName}")
    }

    suspend fun stop(renderer: DlnaRenderer) = withContext(Dispatchers.IO) {
        val service = endpointByUdn[renderer.udn]
            ?: error("Renderer is no longer available; search for devices again")
        requireNotNull(service.findAction("Stop")) {
            "Renderer does not implement Stop"
        }.invoke(mapOf("InstanceID" to "0"))
        DlnaDiagnosticLog.record("mmupnp AVTransport Stop accepted by ${renderer.friendlyName}")
    }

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

    private suspend fun queryProtocolInfo(service: Service?) {
        val action = service?.findAction("GetProtocolInfo") ?: return
        val result = action.invoke(emptyMap())
        val source = result["Source"].orEmpty()
        val sink = result["Sink"].orEmpty()
        DlnaDiagnosticLog.record("GetProtocolInfo: Source=$source; Sink=$sink")
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
