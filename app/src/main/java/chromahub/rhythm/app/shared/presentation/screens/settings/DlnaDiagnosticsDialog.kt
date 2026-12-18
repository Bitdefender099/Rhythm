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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
fun DlnaDiagnosticsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var devices by remember { mutableStateOf<List<DlnaRenderer>>(emptyList()) }
    var selectedUdn by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("برای شروع، دستگاه‌های DLNA را جست‌وجو کنید.") }
    var streaming by remember { mutableStateOf(DlnaPcmStreamServer.isActive) }
    val selected = devices.firstOrNull { it.udn == selectedUdn }

    fun scan() {
        scope.launch {
            busy = true
            status = "در حال جست‌وجوی دستگاه‌ها..."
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
                    "دستگاهی پیدا نشد؛ گوشی و گیرنده باید روی یک شبکه Wi‑Fi باشند."
                } else {
                    "${found.size} دستگاه پیدا شد. دستگاه مقصد را انتخاب کنید."
                }
            } catch (error: Exception) {
                status = "خطای جست‌وجو: ${error.message ?: error.javaClass.simpleName}"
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
                status = "فرمان پخش به ${renderer.friendlyName} ارسال شد. پخش موسیقی را در Rhythm ادامه دهید."
            } catch (error: Exception) {
                DlnaPcmStreamServer.stop()
                streaming = false
                status = "شروع استریم ناموفق بود: ${error.message ?: error.javaClass.simpleName}"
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
                status = "استریم متوقف شد."
            } catch (error: Exception) {
                status = "خطا هنگام توقف: ${error.message ?: error.javaClass.simpleName}"
                DlnaDiagnosticLog.record("UI stop stream failed", error)
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("خروجی DLNA") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(status)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::scan, enabled = !busy) { Text("جست‌وجوی دستگاه‌ها") }
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(DlnaDiagnosticLog.snapshot())) },
                        enabled = DlnaDiagnosticLog.snapshot().isNotBlank()
                    ) { Text("کپی گزارش") }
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
                                        "PCM انتخاب‌شده: ${profile.preferredImplementedFormat}",
                                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
                Text("استریم PCM زنده از خروجی پردازش‌شدهٔ Rhythm (پس از EQ و DSP) است؛ برای دریافت صدا، پخش موسیقی را در برنامه ادامه دهید. قالب خروجی بر اساس قابلیت اعلام‌شدهٔ گیرنده انتخاب می‌شود.")
            }
        },
        confirmButton = {
            if (streaming) {
                Button(onClick = ::stopStream, enabled = !busy) { Text("توقف DLNA") }
            } else {
                Button(onClick = ::startStream, enabled = !busy && selected != null) { Text("شروع DLNA") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("بستن") }
        }
    )
}
