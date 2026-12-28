/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import chromahub.rhythm.app.R
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaDiagnosticLog
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaAdaptiveLearning
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaOutputRepository
import chromahub.rhythm.app.infrastructure.cast.dlna.DlnaConnectionState
import kotlinx.coroutines.launch

@Composable
fun DlnaDiagnosticsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val devices by DlnaOutputRepository.devices.collectAsState()
    val connectedRenderer by DlnaOutputRepository.connectedRenderer.collectAsState()
    val connectionState by DlnaOutputRepository.connectionState.collectAsState()
    val isDiscovering by DlnaOutputRepository.isDiscovering.collectAsState()
    var selectedUdn by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var diagnosticsSnapshot by remember { mutableStateOf(DlnaDiagnosticLog.snapshot()) }
    val initialStatus = stringResource(R.string.dlna_status_shared_devices)
    val searchingStatus = stringResource(R.string.dlna_status_searching)
    val noDevicesStatus = stringResource(R.string.dlna_status_no_devices)
    val streamStoppedStatus = stringResource(R.string.dlna_status_stream_stopped)
    val stoppingErrorFormat = stringResource(R.string.dlna_status_stop_error)
    val discoveryErrorFormat = stringResource(R.string.dlna_status_discovery_error)
    val startErrorFormat = stringResource(R.string.dlna_status_start_error)
    var status by remember { mutableStateOf(initialStatus) }

    LaunchedEffect(initialStatus) {
        status = initialStatus
    }
    val streaming = connectionState == DlnaConnectionState.CONNECTING ||
        connectionState == DlnaConnectionState.WAITING_FOR_RENDERER_GET ||
        connectionState == DlnaConnectionState.STREAMING
    val selected = connectedRenderer ?: devices.firstOrNull { it.udn == selectedUdn }

    LaunchedEffect(devices, connectedRenderer) {
        selectedUdn = connectedRenderer?.udn
            ?: selectedUdn?.takeIf { id -> devices.any { it.udn == id } }
            ?: devices.firstOrNull()?.udn
    }

    fun scan() {
        scope.launch {
            busy = true
            status = searchingStatus
            try {
                val found = DlnaOutputRepository.discover(context)
                diagnosticsSnapshot = DlnaDiagnosticLog.snapshot()
                if (found.isEmpty()) showDiagnostics = true
                status = if (found.isEmpty()) {
                    noDevicesStatus
                } else {
                    context.getString(R.string.dlna_status_devices_found_count, found.size)
                }
            } catch (error: Exception) {
                status = "$discoveryErrorFormat ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("Settings DLNA discovery failed", error)
            } finally {
                busy = false
            }
        }
    }

    fun startStream() {
        val renderer = selected ?: return
        scope.launch {
            busy = true
            try {
                DlnaOutputRepository.connect(context, renderer, "Rhythm DSP Stream")
                status = context.getString(R.string.dlna_status_playback_accepted, renderer.friendlyName)
            } catch (error: Exception) {
                status = "$startErrorFormat ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("Settings DLNA start stream failed", error)
            } finally {
                busy = false
            }
        }
    }

    fun stopStream() {
        scope.launch {
            busy = true
            try {
                DlnaOutputRepository.disconnect()
                status = streamStoppedStatus
            } catch (error: Exception) {
                status = "$stoppingErrorFormat ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("Settings DLNA stop stream failed", error)
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlna_output_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(status)
                when (connectionState) {
                    DlnaConnectionState.CONNECTING -> Text(stringResource(R.string.dlna_state_connecting))
                    DlnaConnectionState.WAITING_FOR_RENDERER_GET -> Text(stringResource(R.string.dlna_state_waiting_http))
                    DlnaConnectionState.STREAMING -> Text(stringResource(R.string.dlna_state_streaming))
                    DlnaConnectionState.FAILED -> Text(stringResource(R.string.dlna_state_failed))
                    DlnaConnectionState.DISCONNECTED -> Unit
                }
                if (devices.isEmpty() && isDiscovering) Text(stringResource(R.string.dlna_searching_devices))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::scan, enabled = !busy && !isDiscovering) { Text(stringResource(R.string.dlna_scan_devices)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            diagnosticsSnapshot = DlnaDiagnosticLog.snapshot()
                            showDiagnostics = !showDiagnostics
                        }) { Text(stringResource(R.string.dlna_view_diagnostics)) }
                        OutlinedButton(onClick = {
                            diagnosticsSnapshot = DlnaDiagnosticLog.snapshot()
                            clipboard.setText(AnnotatedString(diagnosticsSnapshot))
                        }, enabled = DlnaDiagnosticLog.snapshot().isNotBlank()) { Text(stringResource(R.string.dlna_copy_diagnostics)) }
                        OutlinedButton(
                            onClick = {
                                DlnaAdaptiveLearning.resetLearnedProfiles(context)
                                status = "Saved DLNA adaptive profiles were reset."
                            },
                            enabled = !busy && !streaming
                        ) { Text("Reset learned modes") }
                    }
                }
                if (showDiagnostics) {
                    SelectionContainer {
                        Text(
                            text = diagnosticsSnapshot.ifBlank { stringResource(R.string.dlna_diagnostics_empty) },
                            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                        )
                    }
                }
                if (devices.isNotEmpty()) {
                    Text(
                        stringResource(R.string.dlna_status_devices_found_count, devices.size),
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        devices.forEach { device ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selectedUdn == device.udn,
                                    onClick = { selectedUdn = device.udn },
                                    enabled = !busy
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(device.friendlyName)
                                    Text(
                                        device.location.host,
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                                    )
                                    device.capabilityProfile?.let { profile ->
                                        Text(
                                            stringResource(R.string.dlna_selected_pcm, profile.preferredImplementedFormat),
                                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Text(stringResource(R.string.dlna_processed_audio_description))
            }
        },
        confirmButton = {
            if (streaming) {
                Button(onClick = ::stopStream, enabled = !busy) { Text(stringResource(R.string.dlna_stop)) }
            } else {
                Button(onClick = ::startStream, enabled = !busy && selected != null) { Text(stringResource(R.string.dlna_start)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_close)) }
        }
    )
}