/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/**
 * Bounded circular OutputStream feeding a named POSIX FIFO.
 *
 * PCM conversion writes only to this in-memory ring. A dedicated copy worker transfers ring
 * contents to the FIFO FileOutputStream; the HTTP worker consumes the FIFO FileInputStream.
 * This keeps socket and FIFO back-pressure away from Media3's audio-render thread.
 */
internal class DlnaFifoBridge(
    cacheDirectory: File,
    private val onError: (String, Throwable?) -> Unit,
    capacityBytes: Int = DEFAULT_CAPACITY_BYTES,
    private val silenceTimeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS
) : Closeable {
    companion object {
        const val DEFAULT_CAPACITY_BYTES = 128 * 1024
        const val UAPP_CAPACITY_BYTES = 4 * 1024 * 1024
        const val DEFAULT_SILENCE_TIMEOUT_MS = 30L * 60L * 1000L
        private const val FIFO_MODE = 0x180 // 0600
        private const val COPY_BUFFER_SIZE = 16 * 1024
    }

    private val fifo = makePath(cacheDirectory)
    private val endpointsOpened = CountDownLatch(2)
    private val closed = AtomicBoolean(false)
    private val ring = CircularOutputBuffer(capacityBytes, silenceTimeoutMs)
    val configuredSilenceTimeoutMs: Long get() = silenceTimeoutMs
    val silenceTimedOut: Boolean get() = ring.silenceTimedOut
    private val writerThread: Thread
    @Volatile private var fifoOutput: FileOutputStream? = null
    @Volatile private var fifoInput: FileInputStream? = null

    init {
        require(capacityBytes >= 64 * 1024) { "DLNA FIFO buffer must be at least 64 KiB" }
        Os.mkfifo(fifo.absolutePath, FIFO_MODE)
        writerThread = Thread({ copyAudio() }, "Rhythm-DLNA-FIFO-copy").apply {
            isDaemon = true
            start()
        }
    }

    /** Opens the FIFO read endpoint and waits until the writer endpoint is also ready. */
    fun openReader(): InputStream {
        check(!closed.get()) { "DLNA FIFO bridge is closed" }
        val descriptor = Os.open(
            fifo.absolutePath,
            OsConstants.O_RDONLY or OsConstants.O_NONBLOCK,
            0
        )
        val input = FileInputStream(descriptor)
        fifoInput = input
        endpointsOpened.countDown()
        if (!endpointsOpened.await(3, TimeUnit.SECONDS)) {
            input.close()
            throw IOException("Timed out waiting for the DLNA FIFO writer endpoint")
        }
        return input
    }

    /** Mirrors AudioCastServlet's abort lifecycle and closes both FIFO endpoints. */
    fun abort(reason: String) {
        onError("DLNA FIFO abort: $reason", null)
        close()
    }

    private fun makePath(directory: File): File =
        File(directory, "rhythm-dlna-${UUID.randomUUID()}.fifo")

    /** Bounded OutputStream API used by the PCM worker, never by the audio-render callback. */
    fun writePcm(bytes: ByteArray) {
        if (bytes.isNotEmpty()) ring.offer(bytes)
    }

    private fun copyAudio() {
        var output: FileOutputStream? = null
        try {
            // openReader() creates the non-blocking read endpoint first, so this open completes.
            val descriptor = Os.open(fifo.absolutePath, OsConstants.O_WRONLY, 0)
            val fifoWriter = FileOutputStream(descriptor)
            output = fifoWriter
            fifoOutput = fifoWriter
            endpointsOpened.countDown()
            if (!endpointsOpened.await(3, TimeUnit.SECONDS)) {
                throw IOException("Timed out waiting for the DLNA FIFO reader endpoint")
            }
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            while (!closed.get()) {
                val count = ring.input.read(buffer, 0, buffer.size)
                if (count < 0) break
                if (count == 0) continue
                fifoWriter.write(buffer, 0, count)
                fifoWriter.flush()
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!closed.get()) onError("DLNA FIFO copyAudio failed", error)
        } finally {
            runCatching { output?.close() }
            fifoOutput = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ring.close()
        runCatching { fifoInput?.close() }
        runCatching { fifoOutput?.close() }
        writerThread.interrupt()
        runCatching { writerThread.join(500) }
        runCatching { fifo.delete() }
    }

    /**
     * A fixed-capacity circular buffer exposing InputStream/OutputStream views. Writers block
     * only on the dedicated PCM worker when full; readers wait when empty and terminate after
     * the configured no-audio interval, matching the silence-timeout behavior documented by
     * BubbleUPnP. close() wakes both sides immediately.
     */
    private class CircularOutputBuffer(
        capacity: Int,
        private val silenceTimeoutMs: Long
    ) : Closeable {
        private val data = ByteArray(capacity)
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private var readPosition = 0
        private var writePosition = 0
        private var size = 0
        private var isClosed = false
        private var lastWriteAtMs = System.currentTimeMillis()
        @Volatile var silenceTimedOut: Boolean = false
            private set

        /** Non-blocking live-audio write; discard oldest queued bytes when this client lags. */
        fun offer(source: ByteArray) {
            if (source.isEmpty()) return
            lock.lock()
            try {
                if (isClosed) throw IOException("DLNA circular buffer is closed")
                val retained = if (source.size > data.size) source.copyOfRange(source.size - data.size, source.size) else source
                val overflow = (size + retained.size - data.size).coerceAtLeast(0)
                if (overflow > 0) {
                    readPosition = (readPosition + overflow) % data.size
                    size -= overflow
                }
                var cursor = 0
                while (cursor < retained.size) {
                    val writable = minOf(retained.size - cursor, data.size - size, data.size - writePosition)
                    System.arraycopy(retained, cursor, data, writePosition, writable)
                    writePosition = (writePosition + writable) % data.size
                    size += writable
                    cursor += writable
                }
                lastWriteAtMs = System.currentTimeMillis()
                changed.signalAll()
            } finally {
                lock.unlock()
            }
        }

        val output: OutputStream = object : OutputStream() {
            override fun write(value: Int) {
                val one = byteArrayOf(value.toByte())
                write(one, 0, 1)
            }

            override fun write(source: ByteArray, offset: Int, length: Int) {
                if (offset < 0 || length < 0 || offset + length > source.size) {
                    throw IndexOutOfBoundsException()
                }
                var cursor = offset
                var remaining = length
                lock.lock()
                try {
                    while (remaining > 0) {
                        while (size == data.size && !isClosed) changed.await()
                        if (isClosed) throw IOException("DLNA circular buffer is closed")
                        val writable = minOf(remaining, data.size - size, data.size - writePosition)
                        System.arraycopy(source, cursor, data, writePosition, writable)
                        writePosition = (writePosition + writable) % data.size
                        size += writable
                        cursor += writable
                        remaining -= writable
                        lastWriteAtMs = System.currentTimeMillis()
                        changed.signalAll()
                    }
                } finally {
                    lock.unlock()
                }
            }

            override fun close() = this@CircularOutputBuffer.close()
        }

        val input: InputStream = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                val count = read(one, 0, 1)
                return if (count < 0) -1 else one[0].toInt() and 0xff
            }

            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || offset + length > target.size) {
                    throw IndexOutOfBoundsException()
                }
                if (length == 0) return 0
                lock.lock()
                try {
                    while (size == 0 && !isClosed) {
                        val silentFor = System.currentTimeMillis() - lastWriteAtMs
                        if (silentFor >= silenceTimeoutMs) {
                            silenceTimedOut = true
                            return -1
                        }
                        val waitFor = minOf(1000L, silenceTimeoutMs - silentFor)
                        changed.await(waitFor, TimeUnit.MILLISECONDS)
                    }
                    if (size == 0 && isClosed) return -1
                    val readable = minOf(length, size, data.size - readPosition)
                    System.arraycopy(data, readPosition, target, offset, readable)
                    readPosition = (readPosition + readable) % data.size
                    size -= readable
                    changed.signalAll()
                    return readable
                } finally {
                    lock.unlock()
                }
            }
        }

        override fun close() {
            lock.lock()
            try {
                if (isClosed) return
                isClosed = true
                changed.signalAll()
            } finally {
                lock.unlock()
            }
        }
    }
}
