/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast

import android.content.Context
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaPcmStreamServer
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaDiagnosticLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the Cast session observer alive independently of the output bottom sheet.
 * This is important because audio streaming must keep working after the UI is dismissed.
 */
object CastOutputManager {
    private val initialized = AtomicBoolean(false)
    private val castOutputActive = AtomicBoolean(false)
    private val _session = MutableStateFlow<CastSession?>(null)
    val session: StateFlow<CastSession?> = _session

    fun initialize(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        try {
            val castContext = CastContext.getSharedInstance(context.applicationContext)
            val listener = object : SessionManagerListener<CastSession> {
                override fun onSessionStarting(session: CastSession) = Unit
                override fun onSessionStarted(session: CastSession, sessionId: String) {
                    _session.value = session
                    logCastDevice("Google Cast session started", session)
                }
                override fun onSessionStartFailed(session: CastSession, error: Int) {
                    _session.value = null
                    DlnaDiagnosticLog.record("Google Cast session start failed; errorCode=$error")
                }
                override fun onSessionEnding(session: CastSession) = Unit
                override fun onSessionEnded(session: CastSession, error: Int) {
                    _session.value = null
                    if (castOutputActive.compareAndSet(true, false)) {
                        DlnaPcmStreamServer.stop()
                    }
                }
                override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
                override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
                    _session.value = session
                    logCastDevice("Google Cast session resumed; wasSuspended=$wasSuspended", session)
                }
                override fun onSessionResumeFailed(session: CastSession, error: Int) {
                    _session.value = null
                    DlnaDiagnosticLog.record("Google Cast session resume failed; errorCode=$error")
                }
                override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
            }
            castContext.sessionManager.addSessionManagerListener(listener, CastSession::class.java)
            _session.value = castContext.sessionManager.currentCastSession
        } catch (error: Throwable) {
            initialized.set(false)
            throw error
        }
    }

    /** Log the receiver identity exposed by the Cast SDK; Cast discovery is mDNS, not UPnP. */
    private fun logCastDevice(event: String, session: CastSession) {
        val device = runCatching {
            session.javaClass.methods.firstOrNull { it.parameterCount == 0 && it.name == "getCastDevice" }
                ?.invoke(session)
        }.getOrNull()
        fun read(name: String): String? = runCatching {
            device?.javaClass?.methods?.firstOrNull { it.parameterCount == 0 && it.name == name }
                ?.invoke(device)?.toString()?.takeIf(String::isNotBlank)
        }.getOrNull()
        DlnaDiagnosticLog.record(
            "$event; device=${read("getFriendlyName") ?: "unknown"}; " +
                "deviceId=${read("getDeviceId") ?: "unknown"}; address=${read("getIpAddress") ?: "unknown"}"
        )
    }

    fun markOutputStarted() {
        castOutputActive.set(true)
    }

    fun markOutputStopped() {
        castOutputActive.set(false)
    }
}
