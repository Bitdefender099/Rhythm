/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.features.musicassistant

import android.content.Context
import androidx.core.content.edit

class MusicAssistantRepository private constructor(context: Context) {
    companion object {
        private const val PREFERENCES_NAME = "rhythm_music_assistant"
        private const val STATE_KEY = "assistant_state_v1"

        @Volatile
        private var instance: MusicAssistantRepository? = null

        fun getInstance(context: Context): MusicAssistantRepository =
            instance ?: synchronized(this) {
                instance ?: MusicAssistantRepository(context.applicationContext).also { instance = it }
            }
    }

    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): MusicAssistantState {
        val serialized = preferences.getString(STATE_KEY, null) ?: return MusicAssistantState()
        return try {
            MusicAssistantStateCodec.decode(serialized)
        } catch (error: Exception) {
            throw IllegalStateException("Unable to read saved music assistant state", error)
        }
    }

    @Synchronized
    fun save(state: MusicAssistantState) {
        val serialized = try {
            MusicAssistantStateCodec.encode(state)
        } catch (error: Exception) {
            throw IllegalStateException("Unable to serialize music assistant state", error)
        }
        preferences.edit { putString(STATE_KEY, serialized) }
    }

    @Synchronized
    fun update(transform: (MusicAssistantState) -> MusicAssistantState): MusicAssistantState {
        val next = transform(load())
        save(next)
        return next
    }
}
