/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.shared.data.repository

import android.content.Context
import androidx.core.content.edit
import chromahub.rhythm.app.shared.data.model.Song
import com.google.gson.reflect.TypeToken
import chromahub.rhythm.app.util.GsonUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DislikedTrack(
    val mediaId: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val path: String?,
    val queuedForDelete: Boolean,
    val queuedAt: Long?
)

enum class DeleteReminderPreference {
    OFF,
    EVERY_10_DAYS,
    MONTHLY;

    companion object {
        fun fromName(value: String?): DeleteReminderPreference =
            entries.firstOrNull { it.name == value } ?: MONTHLY
    }
}

/**
 * Persistent, unbounded dislike and pending-delete metadata.
 * Files remain at their original MediaStore URI/path until the user confirms deletion.
 */
class DislikeDeleteRepository private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val listType = object : TypeToken<List<DislikedTrack>>() {}.type

    private fun readTracks(): List<DislikedTrack> = runCatching {
        GsonUtils.gson.fromJson<List<DislikedTrack>>(prefs.getString(KEY_TRACKS, null), listType)
            ?: emptyList()
    }.getOrDefault(emptyList())

    private val _tracks = MutableStateFlow(readTracks())
    val tracks: StateFlow<List<DislikedTrack>> = _tracks.asStateFlow()

    private val _dislikedIds = MutableStateFlow(_tracks.value.mapTo(linkedSetOf()) { it.mediaId })
    val dislikedIds: StateFlow<Set<String>> = _dislikedIds.asStateFlow()

    private val _pendingDeleteQueue = MutableStateFlow(_tracks.value.filter { it.queuedForDelete })
    val pendingDeleteQueue: StateFlow<List<DislikedTrack>> = _pendingDeleteQueue.asStateFlow()

    private val _reminderPreference = MutableStateFlow(
        DeleteReminderPreference.fromName(prefs.getString(KEY_REMINDER, null))
    )
    val reminderPreference: StateFlow<DeleteReminderPreference> = _reminderPreference.asStateFlow()

    fun markDisliked(song: Song, queueForDelete: Boolean) = synchronized(lock) {
        val current = _tracks.value.filterNot { it.mediaId == song.id }.toMutableList()
        current.add(
            DislikedTrack(
                mediaId = song.id,
                uri = song.uri.toString(),
                title = song.title,
                artist = song.artist,
                album = song.album,
                durationMs = song.duration,
                path = song.path,
                queuedForDelete = queueForDelete,
                queuedAt = if (queueForDelete) System.currentTimeMillis() else null
            )
        )
        publish(current)
    }

    /** Removing an item from the delete queue does not restore it to normal playback. */
    fun removeFromDeleteQueue(mediaId: String) = synchronized(lock) {
        publish(_tracks.value.mapNotNull { track ->
            when {
                track.mediaId != mediaId -> track
                track.queuedForDelete -> track.copy(queuedForDelete = false, queuedAt = null)
                else -> track
            }
        })
    }

    fun restoreToLibrary(mediaId: String) = synchronized(lock) {
        publish(_tracks.value.filterNot { it.mediaId == mediaId })
    }

    fun markDeleted(mediaIds: Collection<String>) {
        if (mediaIds.isEmpty()) return
        synchronized(lock) {
            val deleted = mediaIds.toSet()
            publish(_tracks.value.filterNot { it.mediaId in deleted })
        }
    }

    fun shouldShowMonthlyReminder(now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val lastCheck = prefs.getLong(KEY_LAST_REMINDER_CHECK, 0L)
        val intervalMs = 30L * 24L * 60L * 60L * 1000L
        if (lastCheck > 0L && now - lastCheck < intervalMs) return@synchronized false
        prefs.edit { putLong(KEY_LAST_REMINDER_CHECK, now) }
        _pendingDeleteQueue.value.isNotEmpty()
    }

    fun setReminderPreference(preference: DeleteReminderPreference) {
        prefs.edit { putString(KEY_REMINDER, preference.name) }
        _reminderPreference.value = preference
    }

    private fun publish(updated: List<DislikedTrack>) {
        val unique = updated.distinctBy { it.mediaId }
        prefs.edit { putString(KEY_TRACKS, GsonUtils.gson.toJson(unique)) }
        _tracks.value = unique
        _dislikedIds.value = unique.mapTo(linkedSetOf()) { it.mediaId }
        _pendingDeleteQueue.value = unique.filter { it.queuedForDelete }
    }

    companion object {
        const val PREFS_NAME = "rhythm_dislike_delete"
        const val KEY_TRACKS = "disliked_tracks_json"
        const val KEY_REMINDER = "delete_reminder_preference"
        const val KEY_LAST_REMINDER_CHECK = "last_delete_reminder_check_at"

        @Volatile
        private var instance: DislikeDeleteRepository? = null

        fun getInstance(context: Context): DislikeDeleteRepository =
            instance ?: synchronized(this) {
                instance ?: DislikeDeleteRepository(context).also { instance = it }
            }
    }
}
