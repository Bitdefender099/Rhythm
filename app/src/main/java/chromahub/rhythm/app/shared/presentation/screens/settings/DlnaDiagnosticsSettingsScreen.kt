/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.screens.settings

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaClient
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaDiagnosticLog
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaPcmStreamServer
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DlnaDiagnosticsSettingsScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var renderers by remember { mutableStateOf<List<DlnaRenderer>>(emptyList()) }
    var selected by remember { mutableStateOf<DlnaRenderer?>(null) }
    var logText by remember { mutableStateOf(DlnaDiagnosticLog.snapshot()) }
    var busy by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }

    fun refreshLog() { logText = DlnaDiagnosticLog.snapshot() }

    LaunchedEffect(Unit) {
        DlnaDiagnosticLog.record("DLNA diagnostics screen opened")
        refreshLog()
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("DLNA / UPnP", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Processed output: Rhythm DSP → post-DSP PCM tap → 16-bit stereo WAV (≤48 kHz) → local HTTP → UPnP AVTransport.",
            style = MaterialTheme.typography.bodyMedium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    DlnaDiagnosticLog.record("User started renderer discovery")
                    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val lock = wifi?.createMulticastLock("Rhythm-DLNA-SSDP")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                    try {
                        renderers = withContext(Dispatchers.IO) { DlnaClient.discover() }
                        DlnaDiagnosticLog.record("Discovery completed; renderers=${renderers.size}")
                    } catch (error: Throwable) {
                        DlnaDiagnosticLog.record("Renderer discovery failed", error)
                    } finally {
                        runCatching { lock?.let { if (it.isHeld) it.release() } }
                        busy = false
                        refreshLog()
                    }
                }
            }) { Text(if (busy) "Searching…" else "Discover devices") }
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(DlnaDiagnosticLog.snapshot()))
            }) { Text("Copy Log") }
        }

        if (renderers.isEmpty()) {
            Text("No renderers discovered yet.", style = MaterialTheme.typography.bodyMedium)
        }
        renderers.forEach { renderer ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(renderer.friendlyName, style = MaterialTheme.typography.titleMedium)
                    Text(renderer.controlUrl.toString(), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy && !playing, onClick = {
                            scope.launch {
                                busy = true
                                selected = renderer
                                try {
                                    DlnaDiagnosticLog.record("Selected renderer: ${renderer.friendlyName}")
                                    val uri = withContext(Dispatchers.IO) { DlnaPcmStreamServer.start(context) }
                                    DlnaDiagnosticLog.record("Starting processed PCM stream: $uri")
                                    DlnaClient.play(renderer, uri, "Rhythm DSP Live", "audio/wav")
                                    playing = true
                                } catch (error: Throwable) {
                                    DlnaDiagnosticLog.record("DLNA start/play failed", error)
                                    DlnaPcmStreamServer.stop()
                                } finally {
                                    busy = false
                                    refreshLog()
                                }
                            }
                        }) { Text("Stream DSP audio") }
                        OutlinedButton(enabled = playing && selected?.udn == renderer.udn, onClick = {
                            scope.launch {
                                runCatching { DlnaClient.stop(renderer) }
                                    .onFailure { DlnaDiagnosticLog.record("AVTransport stop failed", it) }
                                DlnaPcmStreamServer.stop()
                                playing = false
                                refreshLog()
                            }
                        }) { Text("Stop") }
                    }
                }
            }
        }

        Text("Connection log", style = MaterialTheme.typography.titleMedium)
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = logText.ifBlank { "No diagnostics recorded." },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 420.dp)
                    .verticalScroll(rememberScrollState()).padding(12.dp),
                style = MaterialTheme.typography.bodySmall
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { refreshLog() }) { Text("Refresh") }
            OutlinedButton(onClick = {
                DlnaDiagnosticLog.clear()
                refreshLog()
            }) { Text("Clear") }
            Button(onClick = {
                clipboard.setText(AnnotatedString(DlnaDiagnosticLog.snapshot()))
            }) { Text("Copy Log") }
        }
        OutlinedButton(onClick = onBackClick) { Text("Back") }
    }
}
