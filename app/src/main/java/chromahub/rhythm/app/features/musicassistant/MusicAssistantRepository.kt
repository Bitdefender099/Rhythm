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
        // Read the raw preference value: getString() throws ClassCastException when
        // an older build or a partially migrated install stored a Map/Bundle-like value.
        val payload = runCatching { preferences.all[STATE_KEY] }.getOrNull()
            ?: return MusicAssistantState()
        return MusicAssistantStateCodec.decodeOrDefault(payload)
    }

    @Synchronized
    fun save(state: MusicAssistantState) {
        val serialized = runCatching { MusicAssistantStateCodec.encode(state) }.getOrNull() ?: return
        runCatching { preferences.edit { putString(STATE_KEY, serialized) } }
    }

    @Synchronized
    fun update(transform: (MusicAssistantState) -> MusicAssistantState): MusicAssistantState {
        val current = load()
        val next = runCatching { transform(current) }.getOrDefault(current)
        save(next)
        return next
    }
}
