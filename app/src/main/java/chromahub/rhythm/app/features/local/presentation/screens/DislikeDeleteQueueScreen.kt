/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.features.local.presentation.screens

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chromahub.rhythm.app.R
import chromahub.rhythm.app.features.local.presentation.viewmodel.MusicViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DislikeDeleteQueueScreen(
    musicViewModel: MusicViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dislikedTracks by musicViewModel.dislikedTracks.collectAsState()
    val pendingTracks by musicViewModel.pendingDeleteQueue.collectAsState()
    val pendingResultIds = remember { mutableStateListOf<String>() }
    val selectedIds = remember { mutableStateListOf<String>() }
    val selectedTracks = pendingTracks.filter { it.mediaId in selectedIds }
    var feedback by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var inaccessibleResultCount by remember { mutableStateOf(0) }

    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            deleting = true
            val completedIds = pendingResultIds.toList()
            scope.launch(Dispatchers.IO) {
                val confirmedDeleted = mutableListOf<String>()
                var stillPresent = 0
                completedIds.forEach { mediaId ->
                    val track = pendingTracks.firstOrNull { it.mediaId == mediaId }
                    if (track == null) {
                        confirmedDeleted += mediaId
                    } else {
                        try {
                            val cursor = context.contentResolver.query(
                                Uri.parse(track.uri),
                                arrayOf(MediaStore.MediaColumns._ID),
                                null,
                                null,
                                null
                            )
                            if (cursor == null || cursor.use { it.moveToFirst() }) {
                                stillPresent++
                            } else {
                                confirmedDeleted += mediaId
                            }
                        } catch (_: Exception) {
                            stillPresent++
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    musicViewModel.markPendingDeleteCompleted(confirmedDeleted)
                    feedback = context.getString(R.string.disliked_queue_feedback_deleted, confirmedDeleted.size, stillPresent + inaccessibleResultCount)
                    pendingResultIds.clear()
                    inaccessibleResultCount = 0
                    deleting = false
                }
            }
        } else {
            deleting = false
            feedback = context.getString(R.string.disliked_queue_feedback_cancelled)
            pendingResultIds.clear()
        }
    }

    fun requestDeleteAll() {
        if (deleting || selectedTracks.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            feedback = context.getString(R.string.disliked_queue_feedback_android_11)
            return
        }
        deleting = true
        scope.launch(Dispatchers.IO) {
            val validUris = mutableListOf<Uri>()
            val validIds = mutableListOf<String>()
            val missingIds = mutableListOf<String>()
            var inaccessible = 0
            selectedTracks.forEach { track ->
                val uri = runCatching { Uri.parse(track.uri) }.getOrNull()
                if (uri == null || uri.scheme != "content") {
                    inaccessible++
                } else {
                    try {
                        val cursor = context.contentResolver.query(
                            uri,
                            arrayOf(MediaStore.MediaColumns._ID),
                            null,
                            null,
                            null
                        )
                        if (cursor == null) {
                            inaccessible++
                        } else if (cursor.use { it.moveToFirst() }) {
                            validUris += uri
                            validIds += track.mediaId
                        } else {
                            missingIds += track.mediaId
                        }
                    } catch (_: SecurityException) {
                        inaccessible++
                    } catch (_: Exception) {
                        inaccessible++
                    }
                }
            }
            if (missingIds.isNotEmpty()) {
                withContext(Dispatchers.Main) { musicViewModel.markPendingDeleteCompleted(missingIds) }
            }
            if (validUris.isEmpty()) {
                withContext(Dispatchers.Main) {
                    deleting = false
                    feedback = buildString {
                        append(context.getString(R.string.disliked_queue_feedback_none_deleted))
                        if (missingIds.isNotEmpty()) append(" " + context.getString(R.string.disliked_queue_feedback_missing_removed, missingIds.size))
                        if (inaccessible > 0) append(" " + context.getString(R.string.disliked_queue_feedback_inaccessible, inaccessible))
                    }
                }
                return@launch
            }

            val releaseSucceeded = validIds.all { mediaId ->
                musicViewModel.prepareForDeletion(mediaId)
            }
            if (!releaseSucceeded) {
                withContext(Dispatchers.Main) {
                    deleting = false
                    feedback = context.getString(R.string.disliked_queue_feedback_playback_active)
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                pendingResultIds.clear()
                pendingResultIds.addAll(validIds)
                inaccessibleResultCount = inaccessible
                try {
                    val request = MediaStore.createDeleteRequest(context.contentResolver, validUris)
                    deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
                } catch (error: Exception) {
                    deleting = false
                    pendingResultIds.clear()
                    inaccessibleResultCount = 0
                    feedback = context.getString(R.string.disliked_queue_feedback_delete_request_failed, error.message ?: context.getString(R.string.unknown_error))
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.disliked_queue_title)) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.disliked_queue_counts, pendingTracks.size, dislikedTracks.size),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                stringResource(R.string.disliked_queue_monthly_reminder),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(
                    onClick = {
                        if (selectedIds.size == pendingTracks.size) selectedIds.clear()
                        else {
                            selectedIds.clear()
                            selectedIds.addAll(pendingTracks.map { it.mediaId })
                        }
                    },
                    enabled = pendingTracks.isNotEmpty() && !deleting
                ) { Text(stringResource(if (selectedIds.size == pendingTracks.size) R.string.disliked_queue_deselect_all else R.string.disliked_queue_select_all)) }
                Button(
                    onClick = ::requestDeleteAll,
                    enabled = selectedTracks.isNotEmpty() && !deleting,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (deleting) stringResource(R.string.disliked_queue_preparing) else stringResource(R.string.disliked_queue_delete_selected, selectedTracks.size))
                }
            }
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.secondary) }
            HorizontalDivider()
            Text(stringResource(R.string.disliked_queue_pending_title), style = MaterialTheme.typography.titleMedium)
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (pendingTracks.isEmpty()) {
                    item { Text(stringResource(R.string.disliked_queue_no_pending), style = MaterialTheme.typography.bodyMedium) }
                } else {
                    items(pendingTracks, key = { it.mediaId }) { track ->
                        ListItem(
                            leadingContent = {
                                Checkbox(
                                    checked = track.mediaId in selectedIds,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            if (track.mediaId !in selectedIds) selectedIds.add(track.mediaId)
                                        } else {
                                            selectedIds.remove(track.mediaId)
                                        }
                                    }
                                )
                            },
                            headlineContent = { Text(track.title, maxLines = 1) },
                            supportingContent = { Text("${track.artist} • ${track.album}", maxLines = 1) },
                            trailingContent = {
                                Row {
                                    TextButton(onClick = {
                                        selectedIds.remove(track.mediaId)
                                        musicViewModel.removeFromPendingDeleteQueue(track.mediaId)
                                    }) { Text(stringResource(R.string.action_remove)) }
                                    TextButton(onClick = {
                                        selectedIds.remove(track.mediaId)
                                        musicViewModel.restoreDislikedSong(track.mediaId)
                                    }) { Text(stringResource(R.string.action_restore)) }
                                }
                            }
                        )
                    }
                }
                item { HorizontalDivider() }
                item { Text(stringResource(R.string.disliked_queue_disliked_only), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                val dislikedOnly = dislikedTracks.filterNot { it.queuedForDelete }
                if (dislikedOnly.isEmpty()) {
                    item { Text(stringResource(R.string.disliked_queue_no_disliked_only), style = MaterialTheme.typography.bodyMedium) }
                } else {
                    items(dislikedOnly, key = { it.mediaId }) { track ->
                        ListItem(
                            headlineContent = { Text(track.title, maxLines = 1) },
                            supportingContent = { Text("${track.artist} • ${track.album}", maxLines = 1) },
                            trailingContent = {
                                TextButton(onClick = { musicViewModel.restoreDislikedSong(track.mediaId) }) { Text(stringResource(R.string.action_restore)) }
                            }
                        )
                    }
                }
            }
        }
    }
}
