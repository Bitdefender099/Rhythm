/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.audio.peq

import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

/** Stable metadata identity used by the private, on-device preference learner. */
data class SmartEqTrackContext(
    val trackId: String,
    val title: String,
    val artist: String,
    val genre: String,
    val mood: String
) {
    fun scopes(): List<Pair<String, String>> = buildList {
        if (trackId.isNotBlank()) add("track" to trackId)
        if (artist.isNotBlank()) add("artist" to artist)
        if (genre.isNotBlank()) add("genre" to genre)
        if (mood.isNotBlank()) add("mood" to mood)
    }

    companion object {
        fun fromMediaItem(item: MediaItem): SmartEqTrackContext {
            val metadata = item.mediaMetadata
            val extras = metadata.extras
            fun extra(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
                extras?.getString(key)?.trim()?.takeIf(String::isNotEmpty)
            }.orEmpty()
            val genre = extra("genre", "GENRE", "android.media.metadata.GENRE", "chromahub.rhythm.app.extra.original_genre")
            val mood = extra("mood", "MOOD", "rhythm.mood")
                .ifBlank { inferMood(genre, metadata.title?.toString().orEmpty()) }
            return SmartEqTrackContext(
                trackId = item.mediaId.trim(),
                title = metadata.title?.toString().orEmpty(),
                artist = metadata.artist?.toString().orEmpty(),
                genre = genre,
                mood = mood
            )
        }

        private fun inferMood(genre: String, title: String): String {
            val value = "$genre $title".lowercase(Locale.ROOT)
            return when {
                listOf("ambient", "meditation", "sleep", "drone").any(value::contains) -> "calm"
                listOf("metal", "punk", "hardcore", "techno", "workout").any(value::contains) -> "energetic"
                listOf("jazz", "blues", "soul", "acoustic").any(value::contains) -> "warm"
                listOf("classical", "orchestral", "soundtrack").any(value::contains) -> "cinematic"
                else -> ""
            }
        }
    }
}

data class SmartEqLearnedProfile(
    val key: String,
    val scope: String,
    val name: String,
    val bandsDb: List<Float>,
    val likes: Int,
    val skips: Int,
    val tuningSessions: Int,
    val confidence: Float
) {
    fun toParametricSettings(): PeqSettings {
        val frequencies = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 12_000.0, 16_000.0, 20_000.0)
        val filters = frequencies.map { frequency ->
            val index = GraphicEq64.CENTER_FREQUENCIES_HZ.indices.minByOrNull {
                kotlin.math.abs(ln(GraphicEq64.CENTER_FREQUENCIES_HZ[it] / frequency))
            } ?: 0
            PeqFilter(
                type = PeqFilterType.PEAKING,
                frequencyHz = frequency.coerceIn(20.0, 20_000.0),
                gainDb = bandsDb.getOrElse(index) { 0f }.toDouble().coerceIn(-12.0, 12.0),
                q = 1.05
            )
        }
        return PeqSettings(filters = filters, sourceName = "My Smart Profile").sanitized()
    }
}

/**
 * Bounded SharedPreferences learner. It stores only local aggregate listening/tuning signals;
 * no audio, network identifiers, or personal data leaves the device.
 */
class SmartEqLearningStore(private val prefs: SharedPreferences) {
    private data class Entry(
        var starts: Int = 0,
        var likes: Int = 0,
        var skips: Int = 0,
        var tuningSessions: Int = 0,
        var bandsDb: List<Float> = emptyList(),
        var updatedAt: Long = 0L
    )

    private val lock = Any()
    private val gson = Gson()
    private val type = object : TypeToken<MutableMap<String, Entry>>() {}.type

    private fun read(): MutableMap<String, Entry> = runCatching {
        gson.fromJson<MutableMap<String, Entry>>(prefs.getString(KEY_ENTRIES, null), type)
    }.getOrNull() ?: linkedMapOf()

    private fun write(entries: MutableMap<String, Entry>) {
        while (entries.size > MAX_ENTRIES) {
            val oldest = entries.minByOrNull { it.value.updatedAt }?.key ?: break
            entries.remove(oldest)
        }
        prefs.edit().putString(KEY_ENTRIES, gson.toJson(entries)).apply()
    }

    private fun normalized(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").take(160)

    private fun keys(context: SmartEqTrackContext): List<String> =
        context.scopes().mapNotNull { (scope, value) ->
            normalized(value).takeIf(String::isNotBlank)?.let { "$scope:$it" }
        }

    fun recordTrackStarted(context: SmartEqTrackContext) = update(context) { it.starts++ }

    fun recordSignal(context: SmartEqTrackContext, liked: Boolean) = update(context) {
        if (liked) it.likes++ else it.skips++
    }

    fun recordTuning(context: SmartEqTrackContext, bands: List<Float>) {
        val clean = bands.take(GraphicEq64.BAND_COUNT).map { value ->
            value.takeIf { it.isFinite() }?.coerceIn(-15f, 15f) ?: 0f
        }
        if (clean.size != GraphicEq64.BAND_COUNT) return
        update(context) { entry ->
            val previous = entry.bandsDb
            entry.bandsDb = if (previous.size == GraphicEq64.BAND_COUNT) {
                previous.indices.map { i ->
                    ((previous[i] * entry.tuningSessions) + clean[i]) / (entry.tuningSessions + 1)
                }
            } else clean
            entry.tuningSessions++
        }
    }

    private inline fun update(context: SmartEqTrackContext, change: (Entry) -> Unit) {
        val targets = keys(context)
        if (targets.isEmpty()) return
        synchronized(lock) {
            val entries = read()
            val now = System.currentTimeMillis()
            targets.forEach { key ->
                val entry = entries.getOrPut(key) { Entry() }
                change(entry)
                entry.updatedAt = now
            }
            write(entries)
        }
    }

    fun resolve(context: SmartEqTrackContext): SmartEqLearnedProfile? = synchronized(lock) {
        val entries = read()
        val candidates = keys(context)
        val match = candidates.firstNotNullOfOrNull { key ->
            val entry = entries[key]
            if (entry != null && entry.tuningSessions > 0 && entry.bandsDb.size == GraphicEq64.BAND_COUNT) key to entry else null
        } ?: return@synchronized null
        val (key, entry) = match
        val scope = key.substringBefore(':')
        val confidence = (entry.tuningSessions / 5f).coerceIn(0.15f, 1f) *
            ((entry.likes + 1f) / (entry.likes + entry.skips + 2f)).coerceIn(0.25f, 1f)
        SmartEqLearnedProfile(
            key = key,
            scope = scope,
            name = "My Smart Profile",
            bandsDb = entry.bandsDb,
            likes = entry.likes,
            skips = entry.skips,
            tuningSessions = entry.tuningSessions,
            confidence = confidence
        )
    }

    fun hasLearning(context: SmartEqTrackContext): Boolean = resolve(context) != null

    companion object {
        private const val KEY_ENTRIES = "smart_eq_learning_entries_v1"
        private const val MAX_ENTRIES = 320
    }
}

/** Manual EQ snapshot restored when automatic matching leaves a learned profile. */
data class SmartEqRestoreSnapshot(
    val parametricJson: String,
    val graphicJson: String,
    val bandLevels: String,
    val preset: String,
    val autoEqProfile: String,
    val dspMode: String,
    val doublePrecisionEnabled: Boolean,
    val equalizerEnabled: Boolean
)
