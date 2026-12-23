/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.features.musicassistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import chromahub.rhythm.app.features.local.presentation.viewmodel.MusicViewModel
import chromahub.rhythm.app.shared.presentation.viewmodel.rememberMusicViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicAssistantScreen(
    navController: NavController,
    viewModel: MusicViewModel = rememberMusicViewModel()
) {
    val context = LocalContext.current
    val repository = remember(context) { MusicAssistantRepository.getInstance(context) }
    val appSettings = remember(context) { viewModel.appSettings }
    val equalizerDspMode by appSettings.presetsPrefs.equalizerDspMode.collectAsState()
    val canPreviewOrApply = equalizerDspMode == "GRAPHIC_64"
    val currentSong by viewModel.currentSong.collectAsState()
    val isPlaying by viewModel.isPlaying.collectAsState()
    var state by remember(repository) { mutableStateOf(repository.load()) }
    var feedback by remember { mutableStateOf("") }
    var promptTrackId by remember { mutableStateOf<String?>(null) }
    var showApplyConfirmation by remember { mutableStateOf(false) }
    var showRollbackConfirmation by remember { mutableStateOf(false) }
    val trackId = currentSong?.id

    fun update(transform: (MusicAssistantState) -> MusicAssistantState) {
        state = repository.update(transform)
    }

    fun restoreSnapshot(snapshot: MusicAssistantSettingsSnapshot) {
        viewModel.applyEqualizerPreset(snapshot.preset, snapshot.bandGainsDb)
        appSettings.setEqualizerEnabled(snapshot.equalizerEnabled)
    }

    fun currentEqualizerSnapshot(): MusicAssistantSettingsSnapshot {
        val levels = appSettings.equalizerBandLevels.value
            .split(",")
            .mapNotNull(String::toFloatOrNull)
            .ifEmpty { List(10) { 0f } }
        return MusicAssistantSettingsSnapshot(
            bandGainsDb = levels,
            preset = appSettings.equalizerPreset.value,
            equalizerEnabled = appSettings.equalizerEnabled.value,
            equalizerDspMode = appSettings.presetsPrefs.equalizerDspMode.value
        )
    }

    LaunchedEffect(state.optedIn, state.draft.version) {
        if (state.optedIn && state.draft.version == 0 && state.profileHistory.isEmpty()) {
            val existing = appSettings.equalizerBandLevels.value
                .split(",")
                .mapNotNull(String::toFloatOrNull)
            if (existing.size == 10 && existing.any { it != 0f }) {
                update { it.copy(draft = it.draft.copy(bandGainsDb = existing)) }
            }
        }
    }

    LaunchedEffect(trackId, isPlaying, state.optedIn, state.playbackPromptsEnabled) {
        if (MusicAssistantEngine.canShowPrompt(state, trackId, isPlaying, System.currentTimeMillis())) {
            val shownTrack = trackId ?: return@LaunchedEffect
            update { MusicAssistantEngine.markPromptShown(it, shownTrack, System.currentTimeMillis()) }
            promptTrackId = shownTrack
        }
    }

    DisposableEffect(repository) {
        onDispose {
            repository.load().previewSnapshot?.let { snapshot ->
                restoreSnapshot(snapshot)
                repository.update { it.copy(previewSnapshot = null) }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Music Assistant") },
                navigationIcon = { TextButton(onClick = { navController.popBackStack() }) { Text("Back") } }
            )
        }
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Private, local listening assistant", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Learn from your choices and turn listening notes into editable profiles. Nothing is applied until you preview or confirm it.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Enable learning assistant", modifier = Modifier.weight(1f))
                        Switch(
                            checked = state.optedIn,
                            onCheckedChange = { enabled ->
                                val activePreview = state.previewSnapshot
                                if (!enabled && activePreview != null) {
                                    restoreSnapshot(activePreview)
                                }
                                update {
                                    it.copy(
                                        optedIn = enabled,
                                        playbackPromptsEnabled = if (enabled) it.playbackPromptsEnabled else false,
                                        previewSnapshot = null
                                    )
                                }
                                if (!enabled) promptTrackId = null
                            }
                        )
                    }
                    if (state.optedIn) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Rate-limited playback prompts", modifier = Modifier.weight(1f))
                            Switch(
                                checked = state.playbackPromptsEnabled,
                                onCheckedChange = { enabled ->
                                    update { it.copy(playbackPromptsEnabled = enabled) }
                                    if (!enabled) promptTrackId = null
                                }
                            )
                        }
                        Text(
                            "Prompts appear only here, while music is playing, and at most once every 30 minutes.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            if (!state.optedIn) {
                Text("Enable the assistant above to create drafts or save listening signals.")
            } else {
                currentSong?.let { song ->
                    fun recordTrackSignal(type: MusicAssistantSignalType) {
                        update {
                            MusicAssistantEngine.record(
                                it,
                                song.id,
                                type,
                                albumId = song.albumId,
                                trackTitle = song.title,
                                artist = song.artist
                            )
                        }
                    }
                    Text(
                        "Now playing: ${song.title} - ${song.artist}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    if (promptTrackId == song.id && isPlaying) {
                        Card {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Want to tune this track's balance?", style = MaterialTheme.typography.titleSmall)
                                Text("Your playback continues uninterrupted.")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        recordTrackSignal(MusicAssistantSignalType.LIKE)
                                        promptTrackId = null
                                    }) { Text("Like this sound") }
                                    TextButton(onClick = { promptTrackId = null }) { Text("Not now") }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                recordTrackSignal(MusicAssistantSignalType.LIKE)
                            }) { Text("Like") }
                            OutlinedButton(onClick = {
                                recordTrackSignal(MusicAssistantSignalType.DISLIKE)
                            }) { Text("Dislike") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                recordTrackSignal(MusicAssistantSignalType.SKIPPED)
                            }) { Text("Skipped") }
                            OutlinedButton(onClick = {
                                recordTrackSignal(MusicAssistantSignalType.COMPLETED)
                            }) { Text("Completed") }
                        }
                    }
                    MusicAssistantEngine.recommendedProfile(state, song.id, song.albumId, song.genre)?.let { recommended ->
                        Text("Your listening history suggests \"$recommended\" for this track, album, or mood.")
                    }
                }

                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Describe the sound you want", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Try sub-bass, a punchier non-boomy kick, vocal presence, separation, cymbal air, width, dynamics, or a genre/mood."
                        )
                        OutlinedTextField(
                            value = feedback,
                            onValueChange = { feedback = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Listening note") },
                            placeholder = { Text("Tighter kick, clearer vocals, a little more air") },
                            minLines = 2
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = feedback.isNotBlank(),
                                onClick = {
                                    update {
                                        MusicAssistantEngine.refine(
                                            it,
                                            feedback,
                                            trackId,
                                            currentSong?.albumId,
                                            currentSong?.title.orEmpty(),
                                            currentSong?.artist.orEmpty()
                                        )
                                    }
                                    feedback = ""
                                }
                            ) { Text("Refine draft") }
                            OutlinedButton(
                                enabled = state.profileHistory.isNotEmpty(),
                                onClick = {
                                    update {
                                        MusicAssistantEngine.refine(
                                            it,
                                            "undo last step",
                                            trackId,
                                            currentSong?.albumId,
                                            currentSong?.title.orEmpty(),
                                            currentSong?.artist.orEmpty()
                                        )
                                    }
                                }
                            ) { Text("Undo last step") }
                        }
                        Text(
                            "Draft v${state.draft.version} | ${state.draft.name} | ${state.draft.mood}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            "EQ: " + state.draft.bandGainsDb.mapIndexed { index, gain ->
                                "${MusicAssistantEngine.bandFrequenciesHz[index]} Hz ${gain.formatDb()}"
                            }.joinToString(" | ")
                        )
                        Text(
                            "DSP proposal: dynamics ${state.draft.dynamicsDb.formatDb()}, stereo width ${state.draft.stereoWidth.formatSigned()}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "EQ is previewed/applied through Rhythm's existing equalizer. Dynamics and width are saved as proposal metadata and are not silently changed.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        val activePreview = state.previewSnapshot
                        if (!canPreviewOrApply && activePreview == null) {
                            Text("Switch the equalizer to Graphic EQ in its settings to preview or apply this 10-band proposal.")
                        } else if (activePreview != null) {
                            Text("A/B preview active: the draft is being auditioned.")
                            Text("Before (${activePreview.preset}): ${activePreview.bandGainsDb.formatBands()}")
                            Text("After (${state.draft.name}): ${state.draft.bandGainsDb.formatBands()}")
                            OutlinedButton(onClick = {
                                restoreSnapshot(activePreview)
                                update { MusicAssistantEngine.bypassPreview(it) }
                            }) { Text("A/B bypass - restore before") }
                        } else {
                            OutlinedButton(onClick = {
                                val original = currentEqualizerSnapshot()
                                update { MusicAssistantEngine.beginPreview(it, original) }
                                appSettings.setEqualizerEnabled(true)
                                viewModel.applyEqualizerPreset("Music Assistant Preview", state.draft.bandGainsDb)
                            }) { Text("A/B preview - audition draft") }
                        }
                        Button(
                            enabled = canPreviewOrApply,
                            onClick = { showApplyConfirmation = true }
                        ) { Text("Apply draft...") }
                        if (state.rollbackSnapshot != null) {
                            TextButton(onClick = { showRollbackConfirmation = true }) {
                                Text("Rollback last accepted profile...")
                            }
                        }
                    }
                }

                val favoriteVibes = MusicAssistantEngine.favoriteVibes(state)
                val reviewCandidates = MusicAssistantEngine.reviewCandidates(state)
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Taste & library insights", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (favoriteVibes.isEmpty()) "Favorites by vibe will appear as you like tracks or accept profiles."
                            else "Favorites by vibe: " + favoriteVibes.entries.joinToString { "${it.key} (${it.value})" }
                        )
                        Text(
                            if (reviewCandidates.isEmpty()) "No review candidates yet."
                            else "Review candidates (not deleted): ${reviewCandidates.joinToString()}"
                        )
                        Text("Saved local signals: ${state.signals.size}")
                    }
                }

                if (state.previewSnapshot?.bandGainsDb?.size?.let { it != 10 } == true) {
                    Spacer(Modifier.height(4.dp))
                    Text("The saved A/B snapshot contains ${state.previewSnapshot?.bandGainsDb?.size} EQ bands.")
                }
            }
        }
    }

    if (showApplyConfirmation) {
        AlertDialog(
            onDismissRequest = { showApplyConfirmation = false },
            title = { Text("Apply this profile?") },
            text = { Text("This saves a rollback snapshot and applies the draft EQ to playback. Confirm to continue.") },
            confirmButton = {
                TextButton(onClick = {
                    val previous = state.previewSnapshot ?: currentEqualizerSnapshot()
                    appSettings.setEqualizerEnabled(true)
                    viewModel.applyEqualizerPreset("Music Assistant: ${state.draft.name}", state.draft.bandGainsDb)
                    update {
                        MusicAssistantEngine.record(
                            it.copy(rollbackSnapshot = previous, previewSnapshot = null),
                            trackId,
                            MusicAssistantSignalType.ACCEPTED,
                            albumId = currentSong?.albumId,
                            trackTitle = currentSong?.title.orEmpty(),
                            artist = currentSong?.artist.orEmpty()
                        )
                    }
                    showApplyConfirmation = false
                }) { Text("Confirm apply") }
            },
            dismissButton = {
                TextButton(onClick = { showApplyConfirmation = false }) { Text("Cancel") }
            }
        )
    }

    if (showRollbackConfirmation) {
        AlertDialog(
            onDismissRequest = { showRollbackConfirmation = false },
            title = { Text("Restore previous EQ?") },
            text = { Text("This restores the exact saved equalizer bands, preset, and enabled state.") },
            confirmButton = {
                TextButton(onClick = {
                    val snapshot = state.rollbackSnapshot
                    if (snapshot != null) {
                        restoreSnapshot(snapshot)
                        update {
                            MusicAssistantEngine.record(
                                it.copy(rollbackSnapshot = null, previewSnapshot = null),
                                trackId,
                                MusicAssistantSignalType.REVERTED,
                                albumId = currentSong?.albumId,
                                trackTitle = currentSong?.title.orEmpty(),
                                artist = currentSong?.artist.orEmpty()
                            )
                        }
                    }
                    showRollbackConfirmation = false
                }) { Text("Restore") }
            },
            dismissButton = {
                TextButton(onClick = { showRollbackConfirmation = false }) { Text("Cancel") }
            }
        )
    }
}

private fun Float.formatDb(): String = "${if (this >= 0f) "+" else ""}${(this * 10).roundToInt() / 10f} dB"

private fun Float.formatSigned(): String = "${if (this >= 0f) "+" else ""}${(this * 100).roundToInt()}%"

private fun List<Float>.formatBands(): String =
    take(MusicAssistantEngine.bandFrequenciesHz.size)
        .mapIndexed { index, value ->
            "${MusicAssistantEngine.bandFrequenciesHz[index]}:${(value * 10).roundToInt() / 10f}"
        }
        .joinToString(" | ")
