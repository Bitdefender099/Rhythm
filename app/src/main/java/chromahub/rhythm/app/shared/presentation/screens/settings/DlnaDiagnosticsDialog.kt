/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.screens.settings

import android.content.Context
import android.content.res.Configuration
import android.net.wifi.WifiManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaClient
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaDiagnosticLog
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaPcmStreamServer
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun DlnaDiagnosticsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val englishConfiguration = remember(configuration) { Configuration(configuration).apply { setLocale(Locale.ENGLISH) } }
    val englishContext = remember(context, englishConfiguration) { context.createConfigurationContext(englishConfiguration) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var devices by remember { mutableStateOf<List<DlnaRenderer>>(emptyList()) }
    var selectedUdn by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Search for DLNA devices to get started.") }
    var streaming by remember { mutableStateOf(DlnaPcmStreamServer.isActive) }
    val selected = devices.firstOrNull { it.udn == selectedUdn }

    fun scan() {
        scope.launch {
            busy = true
            status = "Searching for devices..."
            var lock: WifiManager.MulticastLock? = null
            try {
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                lock = wifi?.createMulticastLock("Rhythm-DLNA-discovery")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
                val found = DlnaClient.discover(context)
                devices = found
                selectedUdn = found.firstOrNull()?.udn
                status = if (found.isEmpty()) {
                    "No devices found. Make sure the phone and receiver are on the same Wi-Fi network."
                } else {
                    "${found.size} devices found. Select a destination device."
                }
            } catch (error: Exception) {
                status = "Discovery error: ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("UI discovery failed", error)
            } finally {
                runCatching { if (lock?.isHeld == true) lock?.release() }
                busy = false
            }
        }
    }

    fun startStream() {
        val renderer = selected ?: return
        scope.launch {
            busy = true
            try {
                val url = withContext(Dispatchers.IO) { DlnaPcmStreamServer.start(context) }
                DlnaClient.play(renderer, url, "Rhythm DSP Stream", "audio/wav")
                streaming = true
                status = "Playback command sent to ${renderer.friendlyName}. Continue playing music in Rhythm."
            } catch (error: Exception) {
                DlnaPcmStreamServer.stop()
                streaming = false
                status = "Could not start stream: ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("UI start stream failed", error)
            } finally {
                busy = false
            }
        }
    }

    fun stopStream() {
        val renderer = selected
        scope.launch {
            busy = true
            try {
                if (renderer != null) runCatching { DlnaClient.stop(renderer) }
                DlnaPcmStreamServer.stop()
                streaming = false
                status = "Stream stopped."
            } catch (error: Exception) {
                status = "Error while stopping: ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("UI stop stream failed", error)
            } finally {
                busy = false
            }
        }
    }

    CompositionLocalProvider(LocalConfiguration provides englishConfiguration, LocalContext provides englishContext, LocalLayoutDirection provides LayoutDirection.Ltr) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("DLNA Output") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(status)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::scan, enabled = !busy) { Text("Scan for devices") }
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(DlnaDiagnosticLog.snapshot())) },
                        enabled = DlnaDiagnosticLog.snapshot().isNotBlank()
                    ) { Text("Copy diagnostics") }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(devices, key = { it.udn }) { device ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedUdn == device.udn,
                                onClick = { selectedUdn = device.udn },
                                enabled = !busy
                            )
                            Column {
                                Text(device.friendlyName)
                                Text(device.location.host, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                                device.capabilityProfile?.let { profile ->
                                    Text(
                                        "Selected PCM: ${profile.preferredImplementedFormat}",
                                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
                Text("This is a live PCM stream from Rhythm's processed audio output (after EQ and DSP). Keep music playing in Rhythm to send audio. The output format is selected from the receiver's advertised capabilities.")
            }
        },
        confirmButton = {
            if (streaming) {
                Button(onClick = ::stopStream, enabled = !busy) { Text("Stop DLNA") }
            } else {
                Button(onClick = ::startStream, enabled = !busy && selected != null) { Text("Start DLNA") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
    }
}
