/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.content.Intent
import android.os.SystemClock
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.floor

/**
 * Live, bounded PCM bridge from Media3's post-processor AudioSink to a DLNA HTTP resource.
 * Audio is tapped after the complete Rhythm processor chain (including Sonic), not re-read from
 * the source file. The LAN server emits 16-bit stereo WAV or big-endian audio/L16 at <=48 kHz.
 */
object DlnaPcmStreamServer {
    const val ACTION_OUTPUT_CHANGED = "chromahub.rhythm.app.action.DLNA_OUTPUT_CHANGED"
    private const val TAG = "Rhythm-DLNA-PCM"
    private const val PORT = 0
    private const val QUEUE_DEPTH = 64
    private const val MAX_RAW_QUEUE_AGE_MS = 300L
    private const val QUEUE_WARNING_AGE_MS = 120L
    private const val QUEUE_WARNING_INTERVAL_MS = 5_000L
    private const val SLOW_SOCKET_WRITE_MS = 100L
    private val active = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val clientStreaming = AtomicBoolean(false)
    private val firstPcmChunkLogged = AtomicBoolean(false)
    private data class RawPcmChunk(val bytes: ByteArray, val format: Format, val enqueuedAtMs: Long)
    private val activeFifoBridges = DlnaStreamSessions<Socket, DlnaFifoBridge>()
    @Volatile private var fifoBufferCapacityBytes = DlnaFifoBridge.DEFAULT_CAPACITY_BYTES
    private val rawQueue = ArrayBlockingQueue<RawPcmChunk>(QUEUE_DEPTH)
    @Volatile private var appContext: Context? = null
    @Volatile private var boundedWavResource: DlnaBoundedWavResource? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var serverThread: Thread? = null
    @Volatile private var pcmWorkerThread: Thread? = null
    @Volatile private var responseContentType = "audio/wav"
    @Volatile private var outputIsL16 = false
    @Volatile private var responseContentFeatures: String? = null
    @Volatile private var streamRate = 48_000
    @Volatile private var negotiatedStreamRate: Int? = null
    @Volatile private var transferMethod = DlnaAdaptiveLearning.CLOSE_DELIMITED
    @Volatile private var lastFormat = "unconfigured"
    private val droppedChunks = AtomicLong(0L)
    private val slowWriteEvents = AtomicLong(0L)
    private val resamplerGeneration = AtomicLong(0L)
    @Volatile private var appliedResamplerGeneration = 0L
    @Volatile private var resamplerFormatKey: String? = null
    @Volatile private var lastQueueWarningAtMs = 0L
    @Volatile private var lastLoggedDroppedChunks = 0L
    @Volatile private var lastSlowWriteWarningAtMs = 0L
    @Volatile private var lastUnsupportedEncoding = C.ENCODING_INVALID
    @Volatile private var resamplePosition = 0.0
    @Volatile private var previousLeftSample = 0f
    @Volatile private var previousRightSample = 0f
    @Volatile private var hasPreviousFrame = false

    /** Publish only a fully materialized post-DSP PCM track; null keeps the live fallback. */
    @Synchronized
    fun publishBoundedWav(finalizedPcm16Stereo: ByteArray, sampleRate: Int): Boolean {
        val resource = DlnaBoundedWavResource.create(finalizedPcm16Stereo, sampleRate)
        boundedWavResource = resource
        DlnaDiagnosticLog.record(
            if (resource != null) "Finite post-DSP WAV published: bytes=${resource.contentLength}; rate=$sampleRate"
            else "Finite post-DSP WAV rejected by size/format guard; retaining live stream"
        )
        return resource != null
    }

    @Synchronized
    fun clearBoundedWav() { boundedWavResource = null }

    val hasBoundedWavResource: Boolean get() = boundedWavResource != null
    val isActive: Boolean get() = active.get()
    val isClientStreaming: Boolean get() = activeFifoBridges.isNotEmpty()
    val formatDescription: String get() = lastFormat

    fun liveDataBytes(rate: Int): Long = rate * 4L * 3600
    val liveLength: Long get() =
        (if (outputIsL16) 0L else 44L) + liveDataBytes(streamRate)

    /** Configure the HTTP representation from the exact protocol selected during Sink negotiation. */
    @Synchronized
    fun configureRenderer(protocolInfo: String, rendererModel: String = "", requestedRate: Int? = null, method: String = DlnaAdaptiveLearning.CLOSE_DELIMITED) {
        // Keep the negotiated representation immutable while GET sessions are active.
        if (activeFifoBridges.isNotEmpty()) {
            DlnaDiagnosticLog.record("Ignored adaptive profile change while HTTP GET session(s) are active")
            return
        }
        val fields = protocolInfo.split(':', limit = 4)
        val contentType = fields.getOrNull(2).orEmpty()
        val mime = contentType.substringBefore(';').lowercase()
        val info = fields.getOrNull(3).orEmpty()
        outputIsL16 = mime == "audio/l16"
        if (outputIsL16) {
            val profileName = Regex("(?:^|;)\\s*DLNA\\.ORG_PN=([^;]+)", RegexOption.IGNORE_CASE)
                .find(info)?.groupValues?.getOrNull(1)
            val advertisedRate = Regex("(?:^|;)\\s*rate=(\\d+)", RegexOption.IGNORE_CASE)
                .find(contentType)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val advertisedChannels = Regex("(?:^|;)\\s*channels=(\\d+)", RegexOption.IGNORE_CASE)
                .find(contentType)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val implicitLpcm = profileName.equals("LPCM", ignoreCase = true)
            val rate = advertisedRate ?: requestedRate ?: if (implicitLpcm) 44_100 else null
            val channels = advertisedChannels ?: if (implicitLpcm) 2 else null
            require(rate == 44_100 || rate == 48_000) {
                "Unsupported advertised audio/L16 sample rate: $contentType"
            }
            require(channels == 2) {
                "Unsupported advertised audio/L16 channel layout: $contentType"
            }
            negotiatedStreamRate = rate
            responseContentType = if (advertisedRate == null || advertisedChannels == null) {
                "audio/L16;rate=$rate;channels=$channels"
            } else contentType
        } else {
            negotiatedStreamRate = requestedRate ?: 48_000
            require(negotiatedStreamRate == 44_100 || negotiatedStreamRate == 48_000) { "Unsupported requested WAV sample rate: $negotiatedStreamRate" }
            responseContentType = contentType
        }
        streamRate = negotiatedStreamRate ?: 48_000
        transferMethod = method
        require(method == DlnaAdaptiveLearning.CLOSE_DELIMITED || method == DlnaAdaptiveLearning.CHUNKED) { "Unsupported DLNA HTTP transfer method: $method" }
        val uappRenderer = rendererModel.contains("USB Audio Player", ignoreCase = true) ||
            rendererModel.contains("UAPP", ignoreCase = true)
        fifoBufferCapacityBytes = if (uappRenderer) {
            DlnaFifoBridge.UAPP_CAPACITY_BYTES
        } else {
            DlnaFifoBridge.DEFAULT_CAPACITY_BYTES
        }
        if (uappRenderer) {
            DlnaDiagnosticLog.record(
                "BubbleUPnP compatibility policy: USB Audio Player PRO renderer detected; " +
                    fifoBufferCapacityBytes / 1024 + " KiB FIFO buffer selected. BubbleUPnP Auto " +
                    "prefers FLAC for this renderer, but this live post-DSP path currently emits PCM only."
            )
        }
        val parameters = info.split(';').filter { it.startsWith("DLNA.ORG_", ignoreCase = true) }
        // Match JettyUtils: wildcard AdditionalInfo gets the minimal OP/CI response, and the
        // header is still emitted only when the renderer explicitly asks for it.
        responseContentFeatures = when {
            info.trim() == "*" -> "DLNA.ORG_OP=00;DLNA.ORG_CI=1"
            parameters.isNotEmpty() -> {
                var normalized = parameters.joinToString(";")
                normalized = if (Regex("DLNA\\.ORG_OP=\\d{2}", RegexOption.IGNORE_CASE).containsMatchIn(normalized)) {
                    normalized.replace(Regex("DLNA\\.ORG_OP=\\d{2}", RegexOption.IGNORE_CASE), "DLNA.ORG_OP=00")
                } else normalized + ";DLNA.ORG_OP=00"
                normalized = if (Regex("DLNA\\.ORG_CI=\\d", RegexOption.IGNORE_CASE).containsMatchIn(normalized)) {
                    normalized.replace(Regex("DLNA\\.ORG_CI=\\d", RegexOption.IGNORE_CASE), "DLNA.ORG_CI=1")
                } else normalized + ";DLNA.ORG_CI=1"
                normalized
            }
            else -> null
        }
        DlnaDiagnosticLog.record("DLNA HTTP representation configured: Content-Type=$responseContentType; rawL16=$outputIsL16; rate=$streamRate; contentFeatures=${responseContentFeatures ?: "not advertised"}; protocolInfo=$protocolInfo")
    }

    @Synchronized
    fun start(context: Context): String {
        if (running.get()) return streamUrl(context)
        appContext = context.applicationContext
        DlnaAdaptiveLearning.initialize(context)
        val socket = ServerSocket(PORT, 16, InetAddress.getByName("0.0.0.0"))
        server = socket
        running.set(true)
        active.set(true)
        clientStreaming.set(false)
        responseContentType = "audio/wav"
        outputIsL16 = false
        streamRate = 48_000
        negotiatedStreamRate = null
        transferMethod = DlnaAdaptiveLearning.CLOSE_DELIMITED
        responseContentFeatures = null
        appContext?.sendBroadcast(Intent(ACTION_OUTPUT_CHANGED).setPackage(context.packageName))
        activeFifoBridges.clear { client, fifo ->
            runCatching { client.close() }
            fifo.abort("DLNA server lifecycle reset")
        }
        rawQueue.clear()
        droppedChunks.set(0L)
        resamplerGeneration.incrementAndGet()
        appliedResamplerGeneration = resamplerGeneration.get()
        resamplerFormatKey = null
        slowWriteEvents.set(0L)
        lastQueueWarningAtMs = 0L
        lastLoggedDroppedChunks = 0L
        lastSlowWriteWarningAtMs = 0L
        resamplePosition = 0.0
        hasPreviousFrame = false
        firstPcmChunkLogged.set(false)
        lastUnsupportedEncoding = C.ENCODING_INVALID
        pcmWorkerThread = Thread({ processRawPcmQueue() }, "Rhythm-DLNA-PCM-worker").apply {
            isDaemon = true
            start()
        }
        serverThread = Thread({ serve(socket) }, "Rhythm-DLNA-HTTP").apply {
            isDaemon = true
            start()
        }
        DlnaDiagnosticLog.record("PCM stream server started on port ${socket.localPort}; output=adaptive 16-bit stereo PCM; rawQueue=$QUEUE_DEPTH")
        return streamUrl(context)
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false)) return
        active.set(false)
        clientStreaming.set(false)
        activeFifoBridges.clear { client, fifo ->
            runCatching { client.close() }
            fifo.abort("DLNA server stopped")
        }
        pcmWorkerThread?.interrupt()
        pcmWorkerThread = null
        rawQueue.clear()
        RhythmAudioSinkCoordinator.setDlnaOutputEnabled(false)
        appContext?.let { context ->
            context.sendBroadcast(Intent(ACTION_OUTPUT_CHANGED).setPackage(context.packageName))
        }
        runCatching { server?.close() }
        server = null
        DlnaDiagnosticLog.record("PCM stream server stopped; droppedChunks=${droppedChunks.get()}")
    }

    fun onSinkConfigured(format: Format) {
        streamRate = negotiatedStreamRate ?: 48_000
        resamplerGeneration.incrementAndGet()
        lastFormat = "${format.sampleRate}Hz/${format.channelCount}ch/encoding=${format.pcmEncoding} -> ${streamRate}Hz/2ch/16bit network PCM"
        DlnaDiagnosticLog.record("Post-DSP PCM tap configured: $lastFormat")
    }

    /**
     * Copy final post-DSP PCM into a bounded handoff queue. This method runs on Media3's
     * audio-processing thread, so it performs no resampling, sample conversion, or socket I/O.
     */
    fun capturePostDsp(buffer: ByteBuffer, format: Format) {
        if (!active.get() || !clientStreaming.get() || !buffer.hasRemaining()) return
        val source = buffer.duplicate()
        val bytes = ByteArray(source.remaining())
        source.get(bytes)
        val now = SystemClock.elapsedRealtime()
        val chunk = RawPcmChunk(bytes, format, now)

        // This is a live stream, not a file transfer. Never let stale PCM accumulate into
        // multi-second latency when a renderer/socket consumes more slowly than playback.
        while (true) {
            val oldest = rawQueue.peek() ?: break
            if (now - oldest.enqueuedAtMs <= MAX_RAW_QUEUE_AGE_MS) break
            rawQueue.poll()
            resamplerGeneration.incrementAndGet()
            droppedChunks.incrementAndGet()
        }
        if (!rawQueue.offer(chunk)) {
            rawQueue.poll()
            resamplerGeneration.incrementAndGet()
            droppedChunks.incrementAndGet()
            if (!rawQueue.offer(chunk)) droppedChunks.incrementAndGet()
        }
    }

    private fun processRawPcmQueue() {
        while (running.get() && !Thread.currentThread().isInterrupted) {
            try {
                val chunk = rawQueue.poll(250, TimeUnit.MILLISECONDS) ?: continue
                val queueAgeMs = SystemClock.elapsedRealtime() - chunk.enqueuedAtMs
                val droppedNow = droppedChunks.get()
                val nowForDrops = SystemClock.elapsedRealtime()
                if (droppedNow != lastLoggedDroppedChunks &&
                    nowForDrops - lastQueueWarningAtMs >= QUEUE_WARNING_INTERVAL_MS) {
                    lastQueueWarningAtMs = nowForDrops
                    lastLoggedDroppedChunks = droppedNow
                    DlnaDiagnosticLog.record(
                        "DLNA live-latency guard dropped stale/full PCM chunks=$droppedNow; " +
                            "currentQueue=${rawQueue.size}/$QUEUE_DEPTH; newestChunkAgeMs=$queueAgeMs"
                    )
                }
                if (queueAgeMs >= QUEUE_WARNING_AGE_MS) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastQueueWarningAtMs >= QUEUE_WARNING_INTERVAL_MS) {
                        lastQueueWarningAtMs = now
                        DlnaDiagnosticLog.record(
                            "DLNA PCM conversion worker lag: oldestChunkAgeMs=$queueAgeMs; " +
                                "queue=${rawQueue.size}/$QUEUE_DEPTH; droppedChunks=${droppedChunks.get()}"
                        )
                    }
                }
                val formatKey = "${chunk.format.sampleRate}/${chunk.format.channelCount}/${chunk.format.pcmEncoding}/${streamRate}"
                val generation = resamplerGeneration.get()
                if (generation != appliedResamplerGeneration || formatKey != resamplerFormatKey) {
                    resamplePosition = 0.0
                    hasPreviousFrame = false
                    resamplerFormatKey = formatKey
                    appliedResamplerGeneration = generation
                    DlnaDiagnosticLog.record(
                        "DLNA resampler continuity reset: generation=$generation; format=$formatKey; " +
                            "droppedChunks=${droppedChunks.get()}"
                    )
                }
                convertAndQueue(ByteBuffer.wrap(chunk.bytes).order(ByteOrder.LITTLE_ENDIAN), chunk.format)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (error: Exception) {
                DlnaDiagnosticLog.record("Post-DSP PCM conversion error", error)
            }
        }
    }

    /** Runs on the dedicated PCM worker, never on Media3's audio render thread. */
    private fun convertAndQueue(buffer: ByteBuffer, format: Format) {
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
        // Keep one source frame of look-ahead across buffer boundaries. Clamping the last
        // interpolation point to the final frame of each chunk creates a discontinuity at
        // every Media3 buffer boundary whenever the resampling phase is fractional.
        while (position < frameCount - 1 || (position < 0.0 && hasPreviousFrame)) {
            val leftA: Float
            val rightA: Float
            val leftB: Float
            val rightB: Float
            val fraction: Float
            if (position < 0.0 && hasPreviousFrame) {
                leftA = previousLeftSample
                rightA = previousRightSample
                leftB = sample(src, 0, 0, channels, bytesPerSample, encoding)
                rightB = sample(src, 0, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
                fraction = (position + 1.0).toFloat().coerceIn(0f, 1f)
            } else {
                val base = floor(position).toInt().coerceIn(0, frameCount - 2)
                val next = base + 1
                fraction = (position - base).toFloat()
                leftA = sample(src, base, 0, channels, bytesPerSample, encoding)
                rightA = sample(src, base, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
                leftB = sample(src, next, 0, channels, bytesPerSample, encoding)
                rightB = sample(src, next, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
            }
            out.putShort(toPcm16(leftA + (leftB - leftA) * fraction))
            out.putShort(toPcm16(rightA + (rightB - rightA) * fraction))
            position += ratio
        }
        resamplePosition = position - frameCount
        previousLeftSample = sample(src, frameCount - 1, 0, channels, bytesPerSample, encoding)
        previousRightSample = sample(src, frameCount - 1, if (channels > 1) 1 else 0, channels, bytesPerSample, encoding)
        hasPreviousFrame = true
        out.flip()
        if (out.hasRemaining()) {
            val bytes = ByteArray(out.remaining())
            out.get(bytes)
            if (outputIsL16) {
                // DLNA audio/L16 is signed 16-bit big-endian PCM; the internal queue is little-endian.
                for (index in bytes.indices step 2) {
                    val low = bytes[index]
                    bytes[index] = bytes[index + 1]
                    bytes[index + 1] = low
                }
            }
            if (firstPcmChunkLogged.compareAndSet(false, true)) {
                DlnaDiagnosticLog.record("First post-DSP PCM block captured: ${bytes.size} bytes; source=${format.sampleRate}Hz/${channels}ch/encoding=$encoding; output=${streamRate}Hz/2ch/16bit")
            }
            if (activeFifoBridges.isNotEmpty()) {
                activeFifoBridges.values().forEach { fifo ->
                    runCatching { fifo.writePcm(bytes) }
                        .onFailure { DlnaDiagnosticLog.record("PCM ring-buffer/FIFO write failed", it) }
                }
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

    private fun toPcm16(value: Float): Short = DlnaPcm16Quantizer.quantize(value)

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
        return "http://$address:${server?.localPort ?: 0}${liveResourcePath(outputIsL16)}"
    }

    /** Write one HTTP entity fragment using the selected framing method. */
    private fun writeHttpBody(output: BufferedOutputStream, bytes: ByteArray, offset: Int = 0, length: Int = bytes.size, chunked: Boolean = transferMethod == DlnaAdaptiveLearning.CHUNKED) {
        if (length <= 0) return
        if (chunked) {
            output.write((length.toString(16) + "\r\n").toByteArray(Charsets.US_ASCII))
            output.write(bytes, offset, length)
            output.write("\r\n".toByteArray(Charsets.US_ASCII))
        } else {
            output.write(bytes, offset, length)
        }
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
            var ownsStream = false
            var streamCloseReason = "HTTP client disconnected before stream completion"
            var ownedPipe: DlnaFifoBridge? = null
            try {
                connection.soTimeout = 15_000
                val input = BufferedInputStream(connection.getInputStream())
                val request = StringBuilder()
                while (request.length < 8192) {
                    val value = input.read()
                    if (value < 0) break
                    request.append(value.toChar())
                    if (request.endsWith("\r\n\r\n")) break
                }
                val lines = request.toString().lineSequence().toList()
                val requestLine = lines.firstOrNull().orEmpty()
                val parsedRequest = DlnaHttpRequestPolicy.parse(requestLine)
                if (parsedRequest == null) {
                    val bad = BufferedOutputStream(connection.getOutputStream())
                    bad.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    bad.flush()
                    return
                }
                val method = parsedRequest.method
                val path = parsedRequest.path
                val responseVersion = parsedRequest.version
                val requestHeaders = lines.drop(1).mapNotNull { line ->
                    val split = line.indexOf(':')
                    if (split <= 0) null else line.substring(0, split).trim().lowercase() to line.substring(split + 1).trim()
                }.toMap()
                DlnaDiagnosticLog.record("PCM HTTP client connected: ${connection.inetAddress.hostAddress}; request=$requestLine; headers=${lines.drop(1).joinToString(" | ")}")
                val output = BufferedOutputStream(connection.getOutputStream())
                val expectedPath = liveResourcePath(outputIsL16)
                if (path != expectedPath) {
                    output.write("$responseVersion 404 Not Found\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                if (method != "GET" && method != "HEAD") {
                    output.write("$responseVersion 405 Method Not Allowed\r\nAllow: GET, HEAD\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                val bounded = if (!outputIsL16) boundedWavResource else null
                if (bounded != null) {
                    val requestedRange = requestHeaders["range"]
                    val parsedRange = requestedRange?.let {
                        DlnaBoundedWavResource.parseRange(it, bounded.contentLength)
                    }
                    val rangeInvalid = requestedRange != null && parsedRange == null
                    val start = parsedRange?.start ?: 0L
                    val endExclusive = parsedRange?.endExclusive ?: bounded.contentLength
                    val partial = parsedRange != null
                    val status = when {
                        rangeInvalid -> "416 Range Not Satisfiable"
                        partial -> "206 Partial Content"
                        else -> "200 OK"
                    }
                    val headers = buildString {
                        append("$responseVersion $status\r\n")
                        append("Content-Type: audio/wav\r\n")
                        append("Content-Length: ${if (rangeInvalid) 0 else endExclusive - start}\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        if (rangeInvalid) append("Content-Range: bytes */${bounded.contentLength}\r\n")
                        else if (partial) append("Content-Range: bytes $start-${endExclusive - 1}/${bounded.contentLength}\r\n")
                        append("transferMode.dlna.org: Streaming\r\n")
                        if (requestHeaders["getcontentfeatures.dlna.org"] == "1") {
                            responseContentFeatures?.let { append("contentFeatures.dlna.org: $it\r\n") }
                        }
                        append("Connection: close\r\n\r\n")
                    }
                    output.write(headers.toByteArray(Charsets.US_ASCII))
                    if (method == "GET" && !rangeInvalid) output.write(bounded.read(start, endExclusive))
                    output.flush()
                    DlnaDiagnosticLog.record(
                        "Finite WAV HTTP $method answered: status=$status; length=${if (rangeInvalid) 0 else endExclusive-start}; total=${bounded.contentLength}"
                    )
                    return
                }
                val rate = streamRate
                val headerSize = if (outputIsL16) 0L else 44L
                val total = headerSize + liveDataBytes(rate)
                val range = requestHeaders["range"]
                val match = range?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it.trim()) }
                val first = match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val requestedLast = match?.groupValues?.get(2)?.toLongOrNull()
                val last = minOf(requestedLast ?: (total - 1), total - 1)
                if (first > last) {
                    output.write("$responseVersion 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    output.flush()
                    return
                }
                val length = last - first + 1
                val features = responseContentFeatures?.replace(Regex("DLNA\\.ORG_OP=\\d{2}"), "DLNA.ORG_OP=01")
                val framing = DlnaHttpRequestPolicy.responseFraming(
                    method, responseVersion, transferMethod, length
                )
                val requestChunked = framing.chunked
                val response = buildString {
                    append("$responseVersion ${if (match != null) "206 Partial Content" else "200 OK"}\r\n")
                    append("Content-Type: $responseContentType\r\n")
                    when {
                        framing.chunked -> append("Transfer-Encoding: chunked\r\n")
                        framing.contentLength != null -> append("Content-Length: ${framing.contentLength}\r\n")
                        // No Content-Length or Transfer-Encoding: HTTP/1.x connection close delimits the live body.
                    }
                    append("Accept-Ranges: bytes\r\n")
                    if (match != null) append("Content-Range: bytes $first-$last/$total\r\n")
                    append("transferMode.dlna.org: Streaming\r\n")
                    if (requestHeaders["getcontentfeatures.dlna.org"] == "1") {
                        features?.let { append("contentFeatures.dlna.org: $it\r\n") }
                    }
                    append("Cache-Control: no-cache\r\nConnection: close\r\n\r\n")
                }
                if (method == "HEAD") {
                    output.write(response.toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                // Short probes and tail reads get silence, without opening a live session
                if ((requestedLast != null && length <= 1_048_576L) || total - first <= 1_048_576L) {
                    output.write(response.toByteArray(Charsets.US_ASCII))
                    var position = first
                    if (position < headerSize) {
                        val n = minOf(headerSize - position, length).toInt()
                        writeHttpBody(output, wavHeader(rate), position.toInt(), n, chunked = requestChunked)
                        position += n
                    }
                    val zeros = ByteArray(16 * 1024)
                    while (position <= last) {
                        val n = minOf(zeros.size.toLong(), last - position + 1).toInt()
                        writeHttpBody(output, zeros, 0, n, chunked = requestChunked)
                        position += n
                    }
                    if (requestChunked) output.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                // Every GET owns an independent FIFO. Probes and reconnects cannot steal
                // an existing stream, including during initial startup.
                val hadActiveSessions = activeFifoBridges.isNotEmpty()
                ownsStream = true
                if (!hadActiveSessions) rawQueue.clear()
                // The PCM worker exclusively owns interpolation state. Bump the generation
                // here and let that worker reset its phase/frame history before the next chunk;
                // touching those fields from this HTTP thread would race conversion.
                resamplerGeneration.incrementAndGet()
                val cacheDirectory = requireNotNull(appContext?.cacheDir) {
                    "Application cache directory unavailable for DLNA FIFO"
                }
                val fifo = DlnaFifoBridge(
                    cacheDirectory = cacheDirectory,
                    onError = { event, error -> DlnaDiagnosticLog.record(event, error) },
                    capacityBytes = fifoBufferCapacityBytes
                )
                ownedPipe = fifo
                val fifoInput = fifo.openReader()
                check(activeFifoBridges.putIfAbsent(connection, fifo)) { "HTTP client already registered" }
                DlnaAdaptiveLearning.onHttpGetOpened()
                clientStreaming.set(true)
                // Mute only after the renderer opens a real GET, not during discovery or HEAD.
                RhythmAudioSinkCoordinator.setDlnaOutputEnabled(true)
                DlnaDiagnosticLog.record(
                    "PCM HTTP GET stream opened; client=${connection.inetAddress.hostAddress}; status=${if (match != null) "206 Partial Content" else "200 OK"}; range=${range ?: "none"}; transfer=${when { requestChunked -> "chunked"; framing.closeDelimited -> "close-delimited"; else -> "content-length" }}; ua=${requestHeaders["user-agent"] ?: "unknown"}; Content-Type=$responseContentType; ringBuffer=${fifoBufferCapacityBytes}B; FIFO=ready"
                )
                output.write(response.toByteArray(Charsets.US_ASCII))
                var left = length
                if (first < headerSize) {
                    val n = minOf(headerSize - first, left).toInt()
                    writeHttpBody(output, wavHeader(rate), first.toInt(), n, chunked = requestChunked)
                    left -= n
                } else {
                    val pad = minOf((4 - (first - headerSize) % 4) % 4, left).toInt()
                    if (pad > 0) writeHttpBody(output, ByteArray(pad), chunked = requestChunked)
                    left -= pad
                }
                output.flush()
                var cushion = minOf(rate * 4L * 2, left)
                val silence = ByteArray(16 * 1024)
                while (cushion > 0) {
                    val n = minOf(cushion, silence.size.toLong()).toInt()
                    writeHttpBody(output, silence, 0, n, chunked = requestChunked)
                    cushion -= n
                    left -= n
                }
                output.flush()
                val copyBuffer = ByteArray(16 * 1024)
                while (running.get() && active.get() && !connection.isClosed && activeFifoBridges.containsKey(connection) && left > 0) {
                    val count = fifoInput.read(copyBuffer)
                    if (count < 0) {
                        streamCloseReason = if (fifo.silenceTimedOut) {
                            "silenceTimeoutMs=${fifo.configuredSilenceTimeoutMs} elapsed with no PCM writes"
                        } else {
                            "FIFO EOF after bridge close; likely remote socket close or stream replacement"
                        }
                        DlnaDiagnosticLog.record("PCM HTTP stream ended; reason=$streamCloseReason")
                        break
                    }
                    if (count == 0) {
                        Thread.sleep(5)
                        continue
                    }
                    val writeStartedAt = SystemClock.elapsedRealtime()
                    val send = minOf(count.toLong(), left).toInt()
                    writeHttpBody(output, copyBuffer, 0, send, chunked = requestChunked)
                    left -= send
                    output.flush()
                    val writeDurationMs = SystemClock.elapsedRealtime() - writeStartedAt
                    if (writeDurationMs >= SLOW_SOCKET_WRITE_MS) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastSlowWriteWarningAtMs >= QUEUE_WARNING_INTERVAL_MS) {
                            lastSlowWriteWarningAtMs = now
                            val events = slowWriteEvents.incrementAndGet()
                            DlnaDiagnosticLog.record(
                                "DLNA receiver/socket back-pressure: writeMs=$writeDurationMs; bytes=$count; " +
                                    "events=$events; rawQueue=${rawQueue.size}/$QUEUE_DEPTH; " +
                                    "droppedChunks=${droppedChunks.get()}; rendererReadRateMayBeBelowRealtime=true"
                            )
                        }
                    }
                    DlnaAdaptiveLearning.onPcmBytesDelivered(count)
                }
                if (requestChunked) {
                    output.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                }
                streamCloseReason = "HTTP stream ended normally"
                DlnaDiagnosticLog.record("PCM HTTP stream client disconnected")
            } catch (error: Exception) {
                streamCloseReason = if (connection.isClosed || error is java.net.SocketException) {
                    "remote socket close: " + (error.message ?: error.javaClass.simpleName)
                } else {
                    "HTTP stream exception: " + (error.message ?: error.javaClass.simpleName)
                }
                DlnaDiagnosticLog.record("PCM HTTP streaming ended; reason=$streamCloseReason", error)
            } finally {
                if (ownsStream) {
                    val removed = ownedPipe?.let { activeFifoBridges.remove(client, it) } == true
                    if (removed) ownedPipe?.abort(streamCloseReason)
                    if (activeFifoBridges.isEmpty()) {
                        clientStreaming.set(false)
                        RhythmAudioSinkCoordinator.setDlnaOutputEnabled(false)
                        DlnaAdaptiveLearning.onHttpStreamClosed(streamCloseReason)
                    } else {
                        DlnaDiagnosticLog.record("HTTP GET session ended; remainingSessions=" + activeFifoBridges.size + "; reason=" + streamCloseReason)
                    }
                }
            }
        }
    }

    private fun wavHeader(rate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt((liveDataBytes(rate) + 36).toInt())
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
        header.putInt(liveDataBytes(rate).toInt())
        return header.array()
    }
}
