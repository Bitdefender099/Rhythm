/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.content.Intent
import chromahub.rhythm.app.infrastructure.audio.dsp.RhythmAudioSinkCoordinator
import androidx.media3.common.C
import androidx.media3.common.Format
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

/**
 * Live, bounded PCM bridge from Media3's post-processor AudioSink to a DLNA HTTP WAV resource.
 * Audio is tapped after the complete Rhythm processor chain (including Sonic), not re-read from
 * the source file. The LAN server emits 16-bit stereo little-endian WAV at <=48 kHz.
 */
object DlnaPcmStreamServer {
    const val ACTION_OUTPUT_CHANGED = "chromahub.rhythm.app.action.DLNA_OUTPUT_CHANGED"
    private const val TAG = "Rhythm-DLNA-PCM"
    private const val PORT = 0
    private const val QUEUE_DEPTH = 64
    private val active = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val clientStreaming = AtomicBoolean(false)
    private val firstPcmChunkLogged = AtomicBoolean(false)
    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE_DEPTH)
    @Volatile private var appContext: Context? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var serverThread: Thread? = null
    @Volatile private var streamRate = 48_000
    @Volatile private var lastFormat = "unconfigured"
    @Volatile private var droppedChunks = 0L
    @Volatile private var lastUnsupportedEncoding = C.ENCODING_INVALID
    private var resamplePosition = 0.0

    val isActive: Boolean get() = active.get()
    val formatDescription: String get() = lastFormat

    fun start(context: Context): String {
        if (running.get()) return streamUrl(context)
        appContext = context.applicationContext
        val socket = ServerSocket(PORT, 1, InetAddress.getByName("0.0.0.0"))
        server = socket
        running.set(true)
        active.set(true)
        clientStreaming.set(false)
        RhythmAudioSinkCoordinator.setDlnaOutputEnabled(true)
        appContext?.sendBroadcast(Intent(ACTION_OUTPUT_CHANGED).setPackage(context.packageName))
        queue.clear()
        droppedChunks = 0L
        firstPcmChunkLogged.set(false)
        lastUnsupportedEncoding = C.ENCODING_INVALID
        serverThread = Thread({ serve(socket) }, "Rhythm-DLNA-HTTP").apply {
            isDaemon = true
            start()
        }
        DlnaDiagnosticLog.record("PCM stream server started on port ${socket.localPort}; format=16-bit stereo WAV; queue=$QUEUE_DEPTH")
        return streamUrl(context)
    }

    fun stop() {
        active.set(false)
        clientStreaming.set(false)
        RhythmAudioSinkCoordinator.setDlnaOutputEnabled(false)
        appContext?.let { context ->
            context.sendBroadcast(Intent(ACTION_OUTPUT_CHANGED).setPackage(context.packageName))
        }
        running.set(false)
        runCatching { server?.close() }
        server = null
        queue.clear()
        DlnaDiagnosticLog.record("PCM stream server stopped; droppedChunks=$droppedChunks")
    }

    fun onSinkConfigured(format: Format) {
        streamRate = 48_000
        lastFormat = "${format.sampleRate}Hz/${format.channelCount}ch/encoding=${format.pcmEncoding} -> ${streamRate}Hz/2ch/16bit WAV"
        resamplePosition = 0.0
        DlnaDiagnosticLog.record("Post-DSP PCM tap configured: $lastFormat")
    }

    /** Called only for bytes actually accepted by AudioSink; never blocks the audio render thread. */
    fun capture(buffer: ByteBuffer, format: Format) {
        if (!active.get() || !clientStreaming.get() || !buffer.hasRemaining()) return
        val channels = format.channelCount
        val encoding = format.pcmEncoding
        if (channels <= 0 || format.sampleRate <= 0 || encoding == C.ENCODING_INVALID) {
            DlnaDiagnosticLog.record("Unsupported sink PCM format; capture skipped: $lastFormat")
            return
        }
        val src = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> {
                if (lastUnsupportedEncoding != encoding) {
                    lastUnsupportedEncoding = encoding
                    DlnaDiagnosticLog.record("Unsupported PCM encoding=$encoding; stream not updated")
                }
                return
            }
        }
        val frameBytes = channels * bytesPerSample
        val frameCount = src.remaining() / frameBytes
        if (frameCount <= 0) return
        val ratio = format.sampleRate.toDouble() / streamRate.toDouble()
        val out = ByteBuffer.allocate(((frameCount / ratio + 2) * 4).toInt()).order(ByteOrder.LITTLE_ENDIAN)
        var position = resamplePosition
        while (position < frameCount) {
            val base = floor(position).toInt().coerceIn(0, frameCount - 1)
            val next = (base + 1).coerceAtMost(frameCount - 1)
            val fraction = (position - base).toFloat()
            val leftA = sample(src, base, 0, channels, bytesPerSample, encoding)
            val rightA = sample(src, base, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
            val leftB = sample(src, next, 0, channels, bytesPerSample, encoding)
            val rightB = sample(src, next, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
            val left = leftA + (leftB - leftA) * fraction
            val right = rightA + (rightB - rightA) * fraction
            out.putShort(toPcm16(left))
            out.putShort(toPcm16(right))
            position += ratio
        }
        resamplePosition = position - frameCount
        out.flip()
        if (out.hasRemaining()) {
            val bytes = ByteArray(out.remaining())
            out.get(bytes)
            if (firstPcmChunkLogged.compareAndSet(false, true)) {
                DlnaDiagnosticLog.record("First post-DSP PCM block captured: ${bytes.size} bytes; source=${format.sampleRate}Hz/${channels}ch/encoding=$encoding; output=48000Hz/2ch/16bit")
            }
            if (!queue.offer(bytes)) {
                queue.poll()
                droppedChunks++
                if (droppedChunks == 1L || droppedChunks % 100L == 0L) {
                    DlnaDiagnosticLog.record("PCM queue overrun; droppedChunks=$droppedChunks")
                }
                queue.offer(bytes)
            }
        }
    }

    private fun sample(
        buffer: ByteBuffer,
        frame: Int,
        channel: Int,
        channels: Int,
        bytesPerSample: Int,
        encoding: Int
    ): Float {
        val offset = buffer.position() + frame * channels * bytesPerSample + channel * bytesPerSample
        return when (encoding) {
            C.ENCODING_PCM_8BIT -> ((buffer.get(offset).toInt() and 0xff) - 128) / 128f
            C.ENCODING_PCM_16BIT -> buffer.getShort(offset) / 32768f
            C.ENCODING_PCM_24BIT -> {
                val b0 = buffer.get(offset).toInt() and 0xff
                val b1 = buffer.get(offset + 1).toInt() and 0xff
                val b2 = buffer.get(offset + 2).toInt()
                val value = (b2 shl 16) or (b1 shl 8) or b0
                (if (value and 0x800000 != 0) value or -0x1000000 else value) / 8_388_608f
            }
            C.ENCODING_PCM_32BIT -> buffer.getInt(offset) / 2_147_483_648f
            C.ENCODING_PCM_FLOAT -> buffer.getFloat(offset).coerceIn(-1f, 1f)
            else -> 0f
        }
    }

    private fun toPcm16(value: Float): Short =
        (value.coerceIn(-1f, 1f) * if (value < 0f) 32768f else 32767f).toInt().toShort()

    private fun streamUrl(context: Context): String {
        val address = runCatching {
            DatagramSocket().use { socket ->
                socket.connect(InetAddress.getByName("8.8.8.8"), 53)
                socket.localAddress.hostAddress
            }
        }.getOrNull() ?: context.getSystemService(android.net.wifi.WifiManager::class.java)
            ?.connectionInfo?.ipAddress?.let { ip ->
                listOf(0, 8, 16, 24).joinToString(".") { ((ip shr it) and 0xff).toString() }
            } ?: "127.0.0.1"
        return "http://$address:${server?.localPort ?: 0}/rhythm/live.wav"
    }

    private fun serve(socket: ServerSocket) {
        while (running.get()) {
            val client = try { socket.accept() } catch (_: Exception) { break }
            Thread({ handleClient(client) }, "Rhythm-DLNA-HTTP-client").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { connection ->
            try {
                connection.soTimeout = 15_000
                val input = BufferedInputStream(connection.getInputStream())
                val request = StringBuilder()
                while (request.length < 8192) {
                    val b = input.read()
                    if (b < 0) break
                    request.append(b.toChar())
                    if (request.endsWith("\r\n\r\n")) break
                }
                val requestLine = request.lineSequence().firstOrNull().orEmpty()
                val rawHeaders = request.toString().lineSequence().drop(1).joinToString(" | ")
                DlnaDiagnosticLog.record("PCM HTTP client connected: ${connection.inetAddress.hostAddress}; request=$requestLine; headers=$rawHeaders")
                val output = BufferedOutputStream(connection.getOutputStream())
                val rate = streamRate
                val headers = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nTransfer-Encoding: chunked\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n"
                if (requestLine.startsWith("HEAD ", ignoreCase = true)) {
                    output.write(headers.toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                if (!requestLine.startsWith("GET ", ignoreCase = true)) {
                    output.write("HTTP/1.1 405 Method Not Allowed\\r\\nConnection: close\\r\\n\\r\\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                queue.clear()
                clientStreaming.set(true)
                DlnaDiagnosticLog.record("PCM HTTP GET stream opened; client=${connection.inetAddress.hostAddress}")
                output.write(headers.toByteArray(Charsets.US_ASCII))
                output.write(chunk(wavHeader(rate)))
                output.flush()
                while (running.get() && active.get() && !connection.isClosed) {
                    val pcm = queue.poll(2, TimeUnit.SECONDS) ?: continue
                    output.write(chunk(pcm))
                    output.flush()
                }
                output.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                clientStreaming.set(false)
                DlnaDiagnosticLog.record("PCM HTTP stream client disconnected")
            } catch (error: Exception) {
                clientStreaming.set(false)
                DlnaDiagnosticLog.record("PCM HTTP streaming error", error)
            }
        }
    }

    private fun chunk(bytes: ByteArray): ByteArray {
        val prefix = "${bytes.size.toString(16)}\r\n".toByteArray(Charsets.US_ASCII)
        return prefix + bytes + byteArrayOf(13, 10)
    }

    private fun wavHeader(rate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(Int.MAX_VALUE - 8)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(2)
        header.putInt(rate)
        header.putInt(rate * 4)
        header.putShort(4)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(Int.MAX_VALUE - 44)
        return header.array()
    }
}
