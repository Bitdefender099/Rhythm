/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.features.musicassistant

import com.google.gson.Gson
import kotlin.math.abs

data class MusicAssistantProfile(
    val name: String = "Draft",
    val version: Int = 0,
    val bandGainsDb: List<Float> = List(10) { 0f },
    val dynamicsDb: Float = 0f,
    val stereoWidth: Float = 0f,
    val mood: String = "balanced",
    val lastDeltaDb: List<Float> = List(10) { 0f },
    val lastDynamicsDeltaDb: Float = 0f,
    val lastWidthDelta: Float = 0f
)

data class MusicAssistantSettingsSnapshot(
    val bandGainsDb: List<Float>,
    val preset: String,
    val equalizerEnabled: Boolean,
    val equalizerDspMode: String = "GRAPHIC_64",
    val version: Int = 0,
    val capturedAtMs: Long = 0L,
    val graphicEq64Json: String = "[]",
    val autoEqProfileId: String? = null,
    val autoEqProfile: String = "",
    val doublePrecisionPeqEnabled: Boolean = true
)

enum class MusicAssistantSignalType {
    ACCEPTED,
    REVERTED,
    LIKE,
    DISLIKE,
    SKIPPED,
    COMPLETED,
    TWEAK
}

data class MusicAssistantSignal(
    val trackId: String,
    val albumId: String? = null,
    val trackTitle: String = "",
    val artist: String = "",
    val type: MusicAssistantSignalType,
    val profileName: String,
    val mood: String,
    val timestampMs: Long
)

data class MusicAssistantState(
    val optedIn: Boolean = false,
    val playbackPromptsEnabled: Boolean = false,
    val draft: MusicAssistantProfile = MusicAssistantProfile(),
    val profileHistory: List<MusicAssistantProfile> = emptyList(),
    val signals: List<MusicAssistantSignal> = emptyList(),
    val previewSnapshot: MusicAssistantSettingsSnapshot? = null,
    val rollbackSnapshot: MusicAssistantSettingsSnapshot? = null,
    val rollbackHistory: List<MusicAssistantSettingsSnapshot> = emptyList(),
    val rollbackVersionCounter: Int = 0,
    val lastPromptAtMs: Long = 0L,
    val lastPromptTrackId: String? = null
)

object MusicAssistantEngine {
    val bandFrequenciesHz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    private const val MIN_GAIN_DB = -12f
    private const val MAX_GAIN_DB = 12f

    fun propose(current: MusicAssistantProfile, feedback: String): MusicAssistantProfile {
        val text = feedback.trim().lowercase()
        if (text.isEmpty()) return current
        if (text.contains("undo last") || text == "undo" || text.contains("roll back")) return current

        val delta = MutableList(10) { 0f }
        var dynamicsDelta = 0f
        var widthDelta = 0f
        var mood = current.mood
        val isLess = text.contains("less") || text.contains("reduce") || text.contains("lower")
        val scale = when {
            text.contains("a bit") || text.contains("slightly") || text.contains("little") -> 0.7f
            text.contains("much") || text.contains("a lot") -> 1.7f
            else -> 1f
        }
        val sign = if (isLess) -1f else 1f
        var matched = false

        fun change(bands: List<Int>, amount: Float) {
            bands.forEach { delta[it] += amount * scale }
            matched = true
        }

        when {
            text.contains("sub bass") || text.contains("sub-bass") || text.contains("deep bass") ->
                change(listOf(0, 1), sign * 1.5f)
            text.contains("bass") || text.contains("low end") ->
                change(listOf(0, 1, 2), sign * 1.2f)
        }
        if (text.contains("kick") || text.contains("punch")) change(listOf(1, 2), sign * 1.1f)
        if (text.contains("boomy") || text.contains("muddy") || text.contains("tighter")) {
            delta[2] -= 1.2f * scale
            delta[3] -= 0.8f * scale
            if (text.contains("punch") || text.contains("kick")) delta[1] += 0.5f * scale
            matched = true
        }
        if (text.contains("vocal") || text.contains("voice") || text.contains("presence")) {
            change(listOf(5, 6), sign * 1.0f)
        }
        if (text.contains("separation") || text.contains("clearer instruments") || text.contains("instrument clarity")) {
            change(listOf(3, 4, 6, 7), sign * 0.65f)
        }
        if (text.contains("cymbal") || text.contains("air") || text.contains("brighter") || text.contains("treble")) {
            change(listOf(7, 8, 9), sign * 0.9f)
        }
        if (text.contains("imaging") || text.contains("wide") || text.contains("width") || text.contains("spacious")) {
            widthDelta = if (isLess || text.contains("narrow")) -0.12f else 0.12f
            matched = true
        }
        if (text.contains("louder") || text.contains("loudness")) {
            dynamicsDelta = if (text.contains("less") || text.contains("lower")) -0.5f else 0.5f
            matched = true
        }
        if (text.contains("dynamic") || text.contains("less compressed")) {
            dynamicsDelta = when {
                text.contains("less dynamic") || text.contains("less dynamics") || text.contains("more compressed") -> -0.7f
                else -> 0.7f
            }
            matched = true
        }

        val genre = listOf("jazz", "classical", "acoustic", "rock", "metal", "hip-hop", "hip hop", "electronic", "ambient", "pop")
            .firstOrNull { text.contains(it) }
        val vibe = listOf("calm", "energetic", "warm", "bright", "intimate", "cinematic")
            .firstOrNull { text.contains(it) }
        if (genre != null || vibe != null) {
            mood = listOfNotNull(genre, vibe).joinToString(" / ")
            when (genre) {
                "classical", "jazz", "acoustic" -> {
                    delta[3] += 0.35f
                    delta[4] += 0.35f
                    widthDelta += 0.06f
                }
                "rock", "metal", "hip-hop", "hip hop", "electronic" -> {
                    delta[1] += 0.55f
                    delta[6] += 0.35f
                }
                "ambient" -> widthDelta += 0.1f
                "pop" -> {
                    delta[5] += 0.35f
                    delta[8] += 0.25f
                }
            }
            when (vibe) {
                "warm" -> {
                    delta[1] += 0.3f
                    delta[8] -= 0.25f
                }
                "bright" -> delta[8] += 0.3f
                "calm" -> dynamicsDelta += 0.2f
                "energetic" -> delta[1] += 0.25f
                "intimate" -> delta[6] += 0.25f
                "cinematic" -> widthDelta += 0.08f
            }
            matched = true
        }

        if (!matched && (text == "more" || text == "less" ||
                text == "a bit more" || text == "a bit less" ||
                text == "slightly more" || text == "slightly less")
        ) {
            val previousDelta = current.lastDeltaDb
            val direction = if (text.contains("less")) -1f else 1f
            if (previousDelta.size == 10 && previousDelta.any { abs(it) > 0.01f }) {
                previousDelta.forEachIndexed { index, value -> delta[index] = value * direction * 0.65f }
                matched = true
            }
            if (abs(current.lastDynamicsDeltaDb) > 0.01f) {
                dynamicsDelta = current.lastDynamicsDeltaDb * direction * 0.65f
                matched = true
            }
            if (abs(current.lastWidthDelta) > 0.01f) {
                widthDelta = current.lastWidthDelta * direction * 0.65f
                matched = true
            }
        }
        if (!matched) return current

        val normalizedDelta = delta.map { it.coerceIn(-3f, 3f) }
        return current.copy(
            name = mood.replaceFirstChar { it.uppercase() },
            version = current.version + 1,
            bandGainsDb = current.bandGainsDb.normalizedBands().mapIndexed { index, value ->
                (value + normalizedDelta[index]).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            },
            dynamicsDb = (current.dynamicsDb + dynamicsDelta).coerceIn(-6f, 6f),
            stereoWidth = (current.stereoWidth + widthDelta).coerceIn(-1f, 1f),
            mood = mood,
            lastDeltaDb = normalizedDelta,
            lastDynamicsDeltaDb = dynamicsDelta,
            lastWidthDelta = widthDelta
        )
    }

    fun refine(
        state: MusicAssistantState,
        feedback: String,
        trackId: String?,
        albumId: String? = null,
        trackTitle: String = "",
        artist: String = ""
    ): MusicAssistantState {
        val text = feedback.trim()
        if (text.isEmpty()) return state
        if (text.equals("undo", ignoreCase = true) ||
            text.contains("undo last", ignoreCase = true) ||
            text.contains("roll back", ignoreCase = true)
        ) {
            val previous = state.profileHistory.lastOrNull() ?: return state
            val rolledBack = previous.copy(version = state.draft.version + 1)
            return state.copy(
                draft = rolledBack,
                profileHistory = state.profileHistory.dropLast(1),
                signals = addSignal(state.signals, trackId, albumId, trackTitle, artist, MusicAssistantSignalType.TWEAK, rolledBack)
            )
        }
        val proposed = propose(state.draft, text)
        if (proposed == state.draft) return state
        val next = proposed.copy(version = state.draft.version + 1)
        return state.copy(
            draft = next,
            profileHistory = (state.profileHistory + state.draft).takeLast(40),
            signals = addSignal(state.signals, trackId, albumId, trackTitle, artist, MusicAssistantSignalType.TWEAK, next)
        )
    }

    fun beginPreview(
        state: MusicAssistantState,
        snapshot: MusicAssistantSettingsSnapshot
    ): MusicAssistantState = state.copy(previewSnapshot = snapshot)

    fun bypassPreview(state: MusicAssistantState): MusicAssistantState =
        state.copy(previewSnapshot = null)

    fun acceptProfile(
        state: MusicAssistantState,
        previousSettings: MusicAssistantSettingsSnapshot,
        trackId: String?,
        albumId: String? = null,
        trackTitle: String = "",
        artist: String = ""
    ): MusicAssistantState {
        val version = state.rollbackVersionCounter + 1
        val snapshot = previousSettings.copy(
            version = version,
            capturedAtMs = System.currentTimeMillis()
        )
        return record(
            state.copy(
                rollbackSnapshot = snapshot,
                rollbackHistory = (state.rollbackHistory + snapshot).takeLast(20),
                rollbackVersionCounter = version,
                previewSnapshot = null
            ),
            trackId,
            MusicAssistantSignalType.ACCEPTED,
            albumId = albumId,
            trackTitle = trackTitle,
            artist = artist
        )
    }

    fun completeRollback(
        state: MusicAssistantState,
        trackId: String?,
        albumId: String? = null,
        trackTitle: String = "",
        artist: String = ""
    ): MusicAssistantState {
        if (state.rollbackSnapshot == null) return state
        val remaining = state.rollbackHistory.dropLast(1)
        return record(
            state.copy(
                rollbackHistory = remaining,
                rollbackSnapshot = remaining.lastOrNull(),
                previewSnapshot = null
            ),
            trackId,
            MusicAssistantSignalType.REVERTED,
            albumId = albumId,
            trackTitle = trackTitle,
            artist = artist
        )
    }

    fun record(
        state: MusicAssistantState,
        trackId: String?,
        type: MusicAssistantSignalType,
        profile: MusicAssistantProfile = state.draft,
        timestampMs: Long = System.currentTimeMillis(),
        albumId: String? = null,
        trackTitle: String = "",
        artist: String = ""
    ): MusicAssistantState = state.copy(
        signals = (state.signals + MusicAssistantSignal(
            trackId = trackId?.takeIf { it.isNotBlank() } ?: "unscoped",
            albumId = albumId?.takeIf { it.isNotBlank() },
            trackTitle = trackTitle,
            artist = artist,
            type = type,
            profileName = profile.name,
            mood = profile.mood,
            timestampMs = timestampMs
        )).takeLast(1000)
    )

    fun recommendedProfile(
        state: MusicAssistantState,
        trackId: String,
        albumId: String? = null,
        mood: String? = null
    ): String? {
        val trackSignals = state.signals.filter {
            it.trackId == trackId && it.type in setOf(
                MusicAssistantSignalType.LIKE,
                MusicAssistantSignalType.DISLIKE,
                MusicAssistantSignalType.ACCEPTED,
                MusicAssistantSignalType.SKIPPED,
                MusicAssistantSignalType.COMPLETED,
                MusicAssistantSignalType.REVERTED
            )
        }
        val albumSignals = if (trackSignals.isEmpty()) {
            albumId?.let { id ->
                state.signals.filter {
                    it.albumId == id && it.type in setOf(
                        MusicAssistantSignalType.LIKE,
                        MusicAssistantSignalType.DISLIKE,
                        MusicAssistantSignalType.ACCEPTED,
                        MusicAssistantSignalType.SKIPPED,
                        MusicAssistantSignalType.COMPLETED,
                        MusicAssistantSignalType.REVERTED
                    )
                }
            }.orEmpty()
        } else emptyList()
        val scopedSignals = trackSignals.ifEmpty { albumSignals }
        if (scopedSignals.isNotEmpty()) {
            if (preferenceScore(scopedSignals) <= 0) return null
            scopedSignals.lastOrNull { it.type == MusicAssistantSignalType.ACCEPTED }?.let { return it.profileName }
        }
        if (mood.isNullOrBlank()) return null
        return state.signals.asSequence()
            .filter { it.mood.contains(mood, ignoreCase = true) }
            .groupBy { it.trackId }
            .mapNotNull { (_, signals) ->
                val score = preferenceScore(signals)
                val accepted = signals.lastOrNull { it.type == MusicAssistantSignalType.ACCEPTED }
                if (score > 0 && accepted != null) accepted.profileName to score else null
            }
            .maxByOrNull { it.second }
            ?.first
    }

    fun favoriteVibes(state: MusicAssistantState): Map<String, Int> =
        state.signals.asSequence()
            .groupBy { it.trackId }
            .mapNotNull { (trackId, signals) ->
                if (trackId == "unscoped" || preferenceScore(signals) <= 0) {
                    null
                } else {
                    signals.lastOrNull {
                        it.type == MusicAssistantSignalType.LIKE ||
                            it.type == MusicAssistantSignalType.ACCEPTED ||
                            it.type == MusicAssistantSignalType.COMPLETED
                    }?.mood?.takeIf { it.isNotBlank() && it != "balanced" }
                }
            }
            .groupingBy { it }
            .eachCount()
            .toSortedMap()

    fun reviewCandidates(state: MusicAssistantState): List<String> =
        state.signals.asSequence()
            .filter {
                it.type == MusicAssistantSignalType.DISLIKE ||
                    it.type == MusicAssistantSignalType.SKIPPED ||
                    it.type == MusicAssistantSignalType.LIKE
            }
            .groupBy { it.trackId }
            .filter { (track, signals) ->
                track != "unscoped" &&
                    signals.count { it.type == MusicAssistantSignalType.DISLIKE || it.type == MusicAssistantSignalType.SKIPPED } >
                    signals.count { it.type == MusicAssistantSignalType.LIKE }
            }
            .map { (track, signals) ->
                val metadata = signals.lastOrNull { it.trackTitle.isNotBlank() }
                when {
                    metadata == null -> track
                    metadata.artist.isBlank() -> metadata.trackTitle
                    else -> "${metadata.trackTitle} - ${metadata.artist}"
                }
            }
            .sorted()

    fun canShowPrompt(
        state: MusicAssistantState,
        trackId: String?,
        isPlaying: Boolean,
        nowMs: Long,
        cooldownMs: Long = 30 * 60 * 1000L
    ): Boolean {
        if (!state.optedIn || !state.playbackPromptsEnabled || !isPlaying || trackId.isNullOrBlank()) return false
        if (state.lastPromptTrackId == trackId) return false
        return nowMs - state.lastPromptAtMs >= cooldownMs
    }

    fun markPromptShown(state: MusicAssistantState, trackId: String, nowMs: Long): MusicAssistantState =
        state.copy(lastPromptAtMs = nowMs, lastPromptTrackId = trackId)

    fun playbackTransitionSignal(
        positionMs: Long,
        durationMs: Long,
        wasPlaying: Boolean
    ): MusicAssistantSignalType? {
        if (positionMs <= 0L || durationMs <= 0L) return null
        if (positionMs.toDouble() / durationMs.toDouble() >= 0.9) {
            return MusicAssistantSignalType.COMPLETED
        }
        return if (wasPlaying) MusicAssistantSignalType.SKIPPED else null
    }

    private fun addSignal(
        signals: List<MusicAssistantSignal>,
        trackId: String?,
        albumId: String?,
        trackTitle: String,
        artist: String,
        type: MusicAssistantSignalType,
        profile: MusicAssistantProfile
    ): List<MusicAssistantSignal> = (signals + MusicAssistantSignal(
        trackId = trackId?.takeIf { it.isNotBlank() } ?: "unscoped",
        albumId = albumId?.takeIf { it.isNotBlank() },
        trackTitle = trackTitle,
        artist = artist,
        type = type,
        profileName = profile.name,
        mood = profile.mood,
        timestampMs = System.currentTimeMillis()
    )).takeLast(1000)

    private fun preferenceScore(signals: List<MusicAssistantSignal>): Int =
        signals.count {
            it.type == MusicAssistantSignalType.LIKE ||
                it.type == MusicAssistantSignalType.ACCEPTED ||
                it.type == MusicAssistantSignalType.COMPLETED
        } - signals.count {
            it.type == MusicAssistantSignalType.DISLIKE ||
                it.type == MusicAssistantSignalType.SKIPPED ||
                it.type == MusicAssistantSignalType.REVERTED
        }

    private fun List<Float>.normalizedBands(): List<Float> =
        if (size == 10) map { it.takeIf(Float::isFinite)?.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB) ?: 0f }
        else List(10) { 0f }
}

object MusicAssistantStateCodec {
    private val gson = Gson()

    fun encode(state: MusicAssistantState): String = gson.toJson(state)

    /**
     * Decodes persisted assistant state defensively. Older Android/Compose saved-state
     * paths can hand Gson-backed objects back as LinkedHashMap rather than model instances.
     * Treat malformed or partially-written payloads as an empty state instead of crashing
     * during screen composition on the main thread.
     */
    fun decode(serialized: String): MusicAssistantState =
        decodeOrDefault(serialized)

    fun decode(payload: Any?): MusicAssistantState =
        decodeOrDefault(payload)

    fun decodeOrDefault(payload: Any?): MusicAssistantState {
        if (payload == null) return MusicAssistantState()
        return runCatching {
            val json = when (payload) {
                is String -> payload
                is Map<*, *>, is List<*> -> gson.toJson(payload)
                else -> gson.toJson(payload)
            }
            require(json.isNotBlank())
            val decoded = gson.fromJson(json, MusicAssistantState::class.java)
                ?: return@runCatching MusicAssistantState()
            val history = decoded.rollbackHistory.orEmpty().filterNotNull()
            decoded.copy(
                draft = decoded.draft ?: MusicAssistantProfile(),
                profileHistory = decoded.profileHistory.orEmpty().filterNotNull(),
                signals = decoded.signals.orEmpty().filterNotNull().filter { signal ->
                    signal.trackId.isNotBlank() && signal.profileName.isNotBlank()
                },
                rollbackHistory = history.ifEmpty { listOfNotNull(decoded.rollbackSnapshot) },
                rollbackVersionCounter = maxOf(
                    decoded.rollbackVersionCounter,
                    history.maxOfOrNull { it.version } ?: decoded.rollbackSnapshot?.version ?: 0
                )
            )
        }.getOrElse { MusicAssistantState() }
    }
}
