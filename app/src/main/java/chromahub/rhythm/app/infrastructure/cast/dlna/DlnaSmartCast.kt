package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread

data class CastTrack(
    val uri: Uri, val title: String, val artist: String, val album: String,
    val durationMs: Long, val mime: String, val artUri: Uri? = null
)

/**
 * Sends the ORIGINAL audio file to a renderer (finite length, byte ranges, metadata).
 * All public functions block: call them from a background thread.
 * play() returns false when the renderer cannot take the file; then use the live PCM path.
 */
object DlnaSmartCast {
    private const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val FLAGS = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

    private class Resource(val track: CastTrack, val mime: String, val size: Long, val features: String) {
        val token: String = UUID.randomUUID().toString().take(8)
        @Volatile var requested = false
    }

    @Volatile private var resource: Resource? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var controlUrl: String? = null
    @Volatile private var generation = 0
    private val clients = Executors.newCachedThreadPool()

    // ───── Format selection: only what the renderer itself advertises ─────

    private val aliases = mapOf(
        "audio/mpeg" to listOf("audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/mpeg3"),
        "audio/flac" to listOf("audio/flac", "audio/x-flac"),
        "audio/wav" to listOf("audio/wav", "audio/x-wav"),
        "audio/x-wav" to listOf("audio/wav", "audio/x-wav"),
        "audio/mp4" to listOf("audio/mp4", "audio/x-m4a", "audio/m4a"),
        "audio/aac" to listOf("audio/vnd.dlna.adts", "audio/aac", "audio/x-aac"),
        "audio/ogg" to listOf("audio/ogg", "audio/x-ogg", "application/ogg"),
        "audio/x-ms-wma" to listOf("audio/x-ms-wma", "audio/wma")
    )

    fun pickMime(fileMime: String, sinkProtocolInfo: String): String? {
        val accepted = sinkProtocolInfo.split(',').mapNotNull {
            it.split(':').getOrNull(2)?.substringBefore(';')?.trim()?.lowercase()
        }.toSet()
        val wanted = fileMime.substringBefore(';').lowercase()
        val match = (aliases[wanted] ?: listOf(wanted)).firstOrNull { it in accepted } ?: return null
        // Keep parameters such as rate/channels for raw L16
        return if (';' in fileMime) fileMime else match
    }

    // ───── Public control ─────

    fun play(
        context: Context, control: String, sinkProtocolInfo: String,
        track: CastTrack, log: (String) -> Unit
    ): Boolean {
        val app = context.applicationContext
        val mine = ++generation
        val mime = pickMime(track.mime, sinkProtocolInfo)
            ?: return false.also { log("Direct: ${track.mime} is not advertised") }
        val size = runCatching {
            app.contentResolver.openAssetFileDescriptor(track.uri, "r")!!.use {
                if (it.length >= 0) it.length else it.parcelFileDescriptor.statSize
            }
        }.getOrDefault(-1L)
        if (size <= 0) return false.also { log("Direct: file size unknown") }

        val features = when {
            mime == "audio/mpeg" -> "DLNA.ORG_PN=MP3;$FLAGS"
            mime.startsWith("audio/L16") -> "DLNA.ORG_PN=LPCM;$FLAGS"
            else -> FLAGS
        }
        val item = Resource(track, mime, size, features)
        resource = item
        controlUrl = control

        return runCatching {
            val port = startServer(app, log)
            val host = URI(control).host
            val ip = DatagramSocket().use {
                it.connect(InetAddress.getByName(host), 9)   // interface that reaches the renderer
                it.localAddress.hostAddress
            }
            val base = "http://$ip:$port/t/${item.token}"
            val url = "$base/audio.${extension(mime)}"
            val metadata = didl(item, url, if (track.artUri != null) "$base/art.jpg" else null)
            log("Direct DIDL: $metadata")

            // Some old TVs ignore the first Play, so send the whole sequence again
            for (attempt in 1..3) {
                if (mine != generation) return false
                runCatching { soap("Stop", "") }
                soap("SetAVTransportURI", "<CurrentURI>${escape(url)}</CurrentURI>" +
                    "<CurrentURIMetaData>${escape(metadata)}</CurrentURIMetaData>")
                runCatching { soap("Play", "<Speed>1</Speed>") }
                    .onFailure { log("Direct: Play refused: ${it.message}") }
                val start = System.currentTimeMillis()
                while (mine == generation) {
                    val waited = System.currentTimeMillis() - start
                    if (state() == "PLAYING" && item.requested) {
                        log("Direct: playing after attempt $attempt")
                        return true
                    }
                    if (waited > if (item.requested) 15_000 else 4_000) break
                    Thread.sleep(500)
                }
                log("Direct: attempt $attempt failed; fileRequested=${item.requested}")
            }
            false
        }.getOrElse { log("Direct failed: $it"); false }
    }

    fun pause() { runCatching { soap("Pause", "") } }
    fun resume() { runCatching { soap("Play", "<Speed>1</Speed>") } }

    fun seek(positionMs: Long) {
        runCatching { soap("Seek", "<Unit>REL_TIME</Unit><Target>${time(positionMs)}</Target>") }
    }

    /** PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING, NO_MEDIA_PRESENT or "" on error. */
    fun state(): String = runCatching {
        soap("GetTransportInfo", "").substringAfter("<CurrentTransportState>", "").substringBefore('<')
    }.getOrDefault("")

    fun stop() {
        generation++
        runCatching { soap("Stop", "") }
        resource = null
        controlUrl = null
        runCatching { server?.close() }
        server = null
    }

    // ───── SOAP over a plain socket (not affected by the cleartext HTTP policy) ─────

    private fun soap(action: String, args: String): String {
        val url = URI(checkNotNull(controlUrl))
        val port = if (url.port > 0) url.port else 80
        val body = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            "<u:$action xmlns:u=\"$AVT\"><InstanceID>0</InstanceID>$args</u:$action>" +
            "</s:Body></s:Envelope>").toByteArray()
        Socket().use { socket ->
            socket.connect(InetSocketAddress(url.host, port), 4_000)
            socket.soTimeout = 6_000
            val path = url.rawPath + (url.rawQuery?.let { "?$it" } ?: "")
            val head = "POST $path HTTP/1.1\r\nHost: ${url.host}:$port\r\n" +
                "Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPACTION: \"$AVT#$action\"\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply { write(head.toByteArray()); write(body); flush() }
            val reply = StringBuilder()
            val reader = socket.getInputStream().reader()
            val chunk = CharArray(2048)
            while (!reply.contains("Envelope>") && reply.length < 65_536) {
                val n = reader.read(chunk)
                if (n < 0) break
                reply.append(chunk, 0, n)
            }
            val status = reply.lineSequence().firstOrNull().orEmpty()
            val code = reply.toString().substringAfter("<errorCode>", "").substringBefore('<')
            check(status.contains(" 200")) { "$action: $status $code" }
            return reply.toString()
        }
    }

    // ───── HTTP file server: every request gets its own reader ─────

    private fun startServer(context: Context, log: (String) -> Unit): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val socket = ServerSocket(0, 16)
        server = socket
        thread(isDaemon = true, name = "dlna-direct") {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                clients.execute {
                    runCatching { client.use { serve(context, it, log) } }
                        .onFailure { log("Direct client closed: ${it.message}") }
                }
            }
        }
        return socket.localPort
    }

    private fun serve(context: Context, client: Socket, log: (String) -> Unit) {
        client.soTimeout = 30_000
        val input = BufferedInputStream(client.getInputStream())
        val request = StringBuilder()
        while (request.length < 8192 && !request.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0) return
            request.append(b.toChar())
        }
        val lines = request.split("\r\n")
        val parts = lines[0].split(' ')
        val method = parts[0]
        val path = parts.getOrElse(1) { "" }.substringBefore('?')
        val headers = lines.drop(1).filter { ':' in it }.associate {
            it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
        }
        log("Direct HTTP ${lines[0]} range=${headers["range"]} ua=${headers["user-agent"]}")
        val out = client.getOutputStream()
        val item = resource
        if (item == null || !path.startsWith("/t/${item.token}/")) return reply(out, "404 Not Found")
        if (method != "GET" && method != "HEAD") return reply(out, "405 Method Not Allowed")

        if (path.endsWith("/art.jpg")) {
            val art = runCatching {
                context.contentResolver.openInputStream(item.track.artUri!!)!!.use { it.readBytes() }
            }.getOrNull() ?: return reply(out, "404 Not Found")
            reply(out, "200 OK", "Content-Type: image/jpeg\r\n", art.size.toLong())
            if (method == "GET") out.write(art)
            return out.flush()
        }

        var first = 0L
        var last = item.size - 1
        val range = headers["range"]?.let { Regex("bytes=(\\d*)-(\\d*)").matchEntire(it) }
        if (range != null) {
            val (a, b) = range.destructured
            if (a.isEmpty()) {
                first = (item.size - (b.toLongOrNull() ?: 0L)).coerceAtLeast(0L)
            } else {
                first = a.toLong()
                if (b.isNotEmpty()) last = minOf(b.toLong(), last)
            }
        }
        if (first > last) return reply(out, "416 Range Not Satisfiable", "Content-Range: bytes */${item.size}\r\n")

        val extra = "Content-Type: ${item.mime}\r\nAccept-Ranges: bytes\r\n" +
            "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: ${item.features}\r\n" +
            if (range != null) "Content-Range: bytes $first-$last/${item.size}\r\n" else ""
        reply(out, if (range != null) "206 Partial Content" else "200 OK", extra, last - first + 1)
        if (method == "GET") {
            item.requested = true
            context.contentResolver.openAssetFileDescriptor(item.track.uri, "r")!!.use { afd ->
                FileInputStream(afd.fileDescriptor).channel.use { channel ->
                    channel.position(afd.startOffset + first)
                    val buffer = ByteBuffer.allocate(64 * 1024)
                    var left = last - first + 1
                    while (left > 0) {
                        buffer.clear()
                        buffer.limit(minOf(left, buffer.capacity().toLong()).toInt())
                        val n = channel.read(buffer)
                        if (n <= 0) break
                        out.write(buffer.array(), 0, n)
                        left -= n
                    }
                }
            }
        }
        out.flush()
    }

    private fun reply(out: OutputStream, status: String, extra: String = "", length: Long = 0) {
        out.write("HTTP/1.1 $status\r\n${extra}Content-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
        out.flush()
    }

    // ───── Metadata ─────

    private fun didl(item: Resource, url: String, art: String?): String {
        val t = item.track
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${escape(t.title)}</dc:title>" +
            "<dc:creator>${escape(t.artist)}</dc:creator><upnp:artist>${escape(t.artist)}</upnp:artist>" +
            "<upnp:album>${escape(t.album)}</upnp:album>" +
            (art?.let { "<upnp:albumArtURI>$it</upnp:albumArtURI>" } ?: "") +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<res protocolInfo=\"http-get:*:${item.mime}:${item.features}\" " +
            "size=\"${item.size}\" duration=\"${time(t.durationMs)}\">$url</res></item></DIDL-Lite>"
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d:%02d".format(java.util.Locale.US, s / 3600, s / 60 % 60, s % 60)
    }

    private fun extension(mime: String) = when {
        "L16" in mime -> "pcm"
        "mpeg" in mime || "mp3" in mime -> "mp3"
        "flac" in mime -> "flac"
        "wav" in mime -> "wav"
        "m4a" in mime || "mp4" in mime -> "m4a"
        "aac" in mime || "adts" in mime -> "aac"
        "ogg" in mime -> "ogg"
        else -> "wma"
    }
}
