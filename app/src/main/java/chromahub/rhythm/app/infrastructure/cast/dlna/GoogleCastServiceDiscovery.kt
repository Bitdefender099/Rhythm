/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Passive mDNS inventory for Google Cast receivers, separate from UPnP SSDP. */
object GoogleCastServiceDiscovery {
    private const val CAST_SERVICE_TYPE = "_googlecast._tcp."
    private val started = AtomicBoolean(false)
    private val resolving = AtomicBoolean(false)
    private val pending = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val byAddress = ConcurrentHashMap<String, String>()
    private val stopHandler = Handler(Looper.getMainLooper())
    @Volatile private var manager: NsdManager? = null
    @Volatile private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            started.set(false)
            DlnaDiagnosticLog.record("Google Cast mDNS discovery unavailable: NsdManager missing")
            return
        }
        manager = nsd
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                DlnaDiagnosticLog.record("Google Cast mDNS discovery started: serviceType=$serviceType")
            }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType.contains("_googlecast._tcp", ignoreCase = true)) {
                    pending.offer(serviceInfo)
                    resolveNext()
                }
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                DlnaDiagnosticLog.record("Google Cast mDNS service lost: name=${serviceInfo.serviceName}; serviceType=${serviceInfo.serviceType}")
            }
            override fun onDiscoveryStopped(serviceType: String) {
                started.set(false)
                discoveryListener = null
                DlnaDiagnosticLog.record("Google Cast mDNS discovery stopped: serviceType=$serviceType")
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                started.set(false)
                discoveryListener = null
                DlnaDiagnosticLog.record("Google Cast mDNS discovery start failed: serviceType=$serviceType; errorCode=$errorCode")
                runCatching { nsd.stopServiceDiscovery(this) }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                DlnaDiagnosticLog.record("Google Cast mDNS discovery stop failed: serviceType=$serviceType; errorCode=$errorCode")
            }
        }
        discoveryListener = listener
        runCatching { nsd.discoverServices(CAST_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess {
                stopHandler.postDelayed({
                    discoveryListener?.let { active -> runCatching { nsd.stopServiceDiscovery(active) } }
                }, 30_000L)
            }
            .onFailure {
                started.set(false)
                discoveryListener = null
                DlnaDiagnosticLog.record("Google Cast mDNS discovery could not start", it)
            }
    }

    /** Returns the discovered Cast service name/port when its resolved host matches an IP. */
    fun advertisementFor(address: String?): String? = address?.let { byAddress[it.lowercase()] }

    private fun resolveNext() {
        val nsd = manager ?: return
        if (!resolving.compareAndSet(false, true)) return
        val pendingService = pending.poll()
        if (pendingService == null) {
            resolving.set(false)
            return
        }
        runCatching {
            nsd.resolveService(pendingService, object : NsdManager.ResolveListener {
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val address = serviceInfo.host?.hostAddress
                    val summary = "${serviceInfo.serviceName}:${serviceInfo.port}"
                    if (!address.isNullOrBlank()) {
                        byAddress[address.lowercase()] = summary
                    }
                    DlnaDiagnosticLog.record(
                        "Google Cast mDNS advertisement: name=${serviceInfo.serviceName}; " +
                            "serviceType=${serviceInfo.serviceType}; host=${address ?: "unknown"}; port=${serviceInfo.port}"
                    )
                    resolving.set(false)
                    resolveNext()
                }
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    DlnaDiagnosticLog.record("Google Cast mDNS resolve failed: name=${serviceInfo.serviceName}; errorCode=$errorCode")
                    resolving.set(false)
                    resolveNext()
                }
            })
        }.onFailure {
            DlnaDiagnosticLog.record("Google Cast mDNS resolve request failed: name=${pendingService.serviceName}", it)
            resolving.set(false)
            resolveNext()
        }
    }
}