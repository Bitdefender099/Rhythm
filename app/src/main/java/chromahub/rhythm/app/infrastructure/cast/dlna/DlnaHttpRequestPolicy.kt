/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

internal fun liveResourcePath(isL16: Boolean): String =
    if (isL16) "/rhythm/live.l16" else "/rhythm/live.wav"

internal object DlnaHttpRequestPolicy {
    data class RequestLine(val method: String, val target: String, val path: String, val version: String)
    data class ResponseFraming(val chunked: Boolean, val contentLength: Long?, val closeDelimited: Boolean)

    fun responseFraming(method: String, version: String, transferMethod: String, contentLength: Long): ResponseFraming {
        val chunked = shouldUseChunked(method, version, transferMethod)
        val closeDelimited = method.equals("GET", ignoreCase = true) &&
            !chunked && transferMethod == DlnaAdaptiveLearning.CLOSE_DELIMITED
        return ResponseFraming(
            chunked = chunked,
            contentLength = if (chunked || closeDelimited) null else contentLength,
            closeDelimited = closeDelimited
        )
    }

    fun parse(line: String): RequestLine? {
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size != 3 || fields.any(String::isBlank)) return null
        val version = fields[2].uppercase()
        if (version !in setOf("HTTP/1.0", "HTTP/1.1")) return null
        val target = fields[1]
        val path = target.substringBefore('?').substringBefore('#')
        if (path.isBlank()) return null
        return RequestLine(fields[0].uppercase(), target, path, version)
    }

    fun allowsChunked(version: String): Boolean = version.equals("HTTP/1.1", ignoreCase = true)

    fun shouldUseChunked(method: String, version: String, transferMethod: String): Boolean =
        method.equals("GET", ignoreCase = true) &&
            transferMethod == DlnaAdaptiveLearning.CHUNKED && allowsChunked(version)
}

internal class DlnaStreamSessions<K : Any, V : Any> {
    private val sessions = java.util.concurrent.ConcurrentHashMap<K, V>()
    fun putIfAbsent(key: K, value: V): Boolean = sessions.putIfAbsent(key, value) == null
    fun remove(key: K, value: V): Boolean = sessions.remove(key, value)
    fun containsKey(key: K): Boolean = sessions.containsKey(key)
    fun isNotEmpty(): Boolean = sessions.isNotEmpty()
    fun isEmpty(): Boolean = sessions.isEmpty()
    val size: Int get() = sessions.size
    fun values(): List<V> = sessions.values.toList()
    fun clear(onRemove: (K, V) -> Unit) {
        sessions.entries.toList().forEach { entry ->
            if (sessions.remove(entry.key, entry.value)) onRemove(entry.key, entry.value)
        }
    }
}
