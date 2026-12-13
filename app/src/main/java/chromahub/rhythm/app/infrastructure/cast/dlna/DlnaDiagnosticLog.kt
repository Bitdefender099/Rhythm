/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Bounded, copyable diagnostics for the DLNA control and stream setup path.
 * The queue is safe to write from discovery, SOAP and HTTP worker threads.
 */
object DlnaDiagnosticLog {
    private const val TAG = "Rhythm-DLNA"
    private const val MAX_ENTRIES = 1200
    private val entries = ConcurrentLinkedDeque<String>()
    private val formatter = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun record(event: String, error: Throwable? = null) {
        val line = "${formatter.get().format(Date())}  ${if (error == null) "INFO" else "ERROR"}  $event" +
            (error?.let { "\n${Log.getStackTraceString(it)}" } ?: "")
        entries.addLast(line)
        while (entries.size > MAX_ENTRIES) entries.pollFirst()
        if (error == null) Log.i(TAG, event) else Log.e(TAG, event, error)
    }

    fun snapshot(): String = entries.joinToString(separator = "\n")

    fun clear() {
        entries.clear()
        record("Diagnostic log cleared")
    }
}
