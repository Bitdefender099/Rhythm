/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets

/** Minimal UPnP AVTransport client for discovering and controlling DLNA renderers. */
data class DlnaRenderer(
    val friendlyName: String,
    val udn: String,
    val location: URL,
    val controlUrl: URL
)

object DlnaClient {
    private const val SSDP_ADDRESS = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"

    /** Sends an SSDP M-SEARCH and resolves discovered MediaRenderer AVTransport endpoints. */
    suspend fun discover(timeoutMs: Int = 3500): List<DlnaRenderer> = withContext(Dispatchers.IO) {\n        DlnaDiagnosticLog.record("SSDP discovery started; timeout=${timeoutMs}ms")
        val request = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        val locations = linkedSetOf<String>()
        DatagramSocket().use { socket ->
            socket.soTimeout = 350
            socket.send(DatagramPacket(request, request.size, InetAddress.getByName(SSDP_ADDRESS), SSDP_PORT))
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(8192)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val headers = String(packet.data, packet.offset, packet.length, StandardCharsets.ISO_8859_1)
                    headers.lineSequence().firstOrNull { it.startsWith("LOCATION:", true) }
                        ?.substringAfter(':')?.trim()?.let(locations::add)
                } catch (_: java.net.SocketTimeoutException) {
                    // Keep listening until the overall discovery deadline.
                }
            }
        }
        locations.mapNotNull { location -> runCatching { readRenderer(URL(location)) }.getOrNull() }
            .distinctBy { it.udn }
    }

    /** Starts playback of an HTTP(S) media URL on a discovered renderer. */
    suspend fun play(renderer: DlnaRenderer, mediaUrl: String, title: String, mimeType: String = "audio/mpeg") =
        withContext(Dispatchers.IO) {
            DlnaDiagnosticLog.record("AVTransport play requested; renderer=${renderer.friendlyName}; URI=$mediaUrl; MIME=$mimeType; title=$title")\n            require(mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://")) { "Media URL must be HTTP(S)" }
            val metadata = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${xmlEscape(title)}</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo="http-get:*:$mimeType:*">${xmlEscape(mediaUrl)}</res></item></DIDL-Lite>"""
            DlnaDiagnosticLog.record("Sending SetAVTransportURI; protocolInfo=http-get:*:$mimeType:*")\n            soap(renderer, "SetAVTransportURI", "<InstanceID>0</InstanceID><CurrentURI>${xmlEscape(mediaUrl)}</CurrentURI><CurrentURIMetaData>${xmlEscape(metadata)}</CurrentURIMetaData>")
            soap(renderer, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")\n            DlnaDiagnosticLog.record("AVTransport Play accepted by ${renderer.friendlyName}")
        }

    suspend fun stop(renderer: DlnaRenderer) = withContext(Dispatchers.IO) {
        DlnaDiagnosticLog.record("AVTransport Stop requested: ${renderer.friendlyName}")\n        soap(renderer, "Stop", "<InstanceID>0</InstanceID>")
    }

    private fun readRenderer(location: URL): DlnaRenderer {
        DlnaDiagnosticLog.record("Fetching UPnP device description: $location")\n        val connection = location.openConnection() as HttpURLConnection
        connection.connectTimeout = 4000
        connection.readTimeout = 4000
        val xml = connection.inputStream.bufferedReader().use { it.readText() }
        connection.disconnect()
        var friendly = "DLNA renderer"
        var udn = location.toString()
        var control = ""
        val parser = Xml.newPullParser().apply { setInput(xml.reader()) }
        var current = ""
        var inTransport = false
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    current = parser.name
                    if (current == "service") inTransport = false
                }
                XmlPullParser.TEXT -> {
                    val value = parser.text.trim()
                    when (current) {
                        "friendlyName" -> if (value.isNotEmpty()) friendly = value
                        "UDN" -> if (value.isNotEmpty()) udn = value
                        "serviceType" -> inTransport = value.startsWith(AV_TRANSPORT)
                        "controlURL" -> if (inTransport && value.isNotEmpty()) control = value
                    }
                }
            }
            parser.next()
        }
        require(control.isNotBlank()) { "Device does not expose UPnP AVTransport" }
        return DlnaRenderer(friendly, udn, location, URL(location, control))
    }

    private fun soap(renderer: DlnaRenderer, action: String, body: String) {\n        DlnaDiagnosticLog.record("SOAP $action -> ${renderer.controlUrl}")
        val envelope = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$AV_TRANSPORT">$body</u:$action></s:Body></s:Envelope>"""
        val connection = renderer.controlUrl.openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        connection.setRequestProperty("SOAPACTION", "\"$AV_TRANSPORT#$action\"")
        connection.outputStream.use { it.write(envelope.toByteArray(StandardCharsets.UTF_8)) }
        val code = connection.responseCode\n        DlnaDiagnosticLog.record("SOAP $action HTTP status=$code")
        if (code !in 200..299) {
            val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            connection.disconnect()
            val failure = IllegalStateException("UPnP $action failed (HTTP $code): $error")\n            DlnaDiagnosticLog.record("SOAP $action failed; response=$error", failure)\n            throw failure
        }
        connection.inputStream?.close()
        connection.disconnect()
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
