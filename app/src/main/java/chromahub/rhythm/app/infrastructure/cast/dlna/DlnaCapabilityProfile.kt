/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import org.json.JSONArray
import org.json.JSONObject

/**
 * Persisted renderer capabilities. DLNA protocolInfo describes transport/content
 * formats; it normally does not declare sample rates, bit depths or channel counts.
 * Those remain unknown unless a renderer advertises an explicit profile parameter.
 */
data class DlnaCapabilityProfile(
    val udn: String,
    val friendlyName: String,
    val model: String,
    val address: String,
    val sinkProtocolInfo: List<String>,
    val supportsPcmWav: Boolean?,
    val supportsMp3: Boolean?,
    val supportsAac: Boolean?,
    val metadataComplete: Boolean,
    val observedHttpMethods: Set<String> = emptySet(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    /** First PCM representation this app can actually emit and the renderer advertises. */
    val pcmProtocolInfo: String?
        get() = sinkProtocolInfo.firstOrNull { entry ->
            val fields = entry.split(':', limit = 4)
            val protocol = fields.getOrNull(0).orEmpty()
            val mimeField = fields.getOrNull(2).orEmpty()
            val mime = mimeField.substringBefore(';').lowercase()
            protocol.equals("http-get", ignoreCase = true) &&
                mime in setOf("audio/wav", "audio/x-wav", "audio/vnd.wave")
        } ?: sinkProtocolInfo.firstOrNull { entry ->
            val fields = entry.split(':', limit = 4)
            val protocol = fields.getOrNull(0).orEmpty()
            val mimeField = fields.getOrNull(2).orEmpty()
            val mime = mimeField.substringBefore(';').lowercase()
            val info = fields.getOrNull(3).orEmpty()
            val profileName = Regex("(?:^|;)\\s*DLNA\\.ORG_PN=([^;]+)", RegexOption.IGNORE_CASE)
                .find(info)?.groupValues?.getOrNull(1)
            // BubbleUPnP's DLNA LPCM compatibility default: 44.1 kHz, stereo
            // when the renderer advertises PN=LPCM without explicit MIME parameters.
            val rate = Regex("(?:^|;)\\s*rate=(\\d+)", RegexOption.IGNORE_CASE)
                .find(mimeField)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (profileName.equals("LPCM", ignoreCase = true)) 44_100 else null
            val channels = Regex("(?:^|;)\\s*channels=(\\d+)", RegexOption.IGNORE_CASE)
                .find(mimeField)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (profileName.equals("LPCM", ignoreCase = true)) 2 else null
            protocol.equals("http-get", ignoreCase = true) &&
                mime == "audio/l16" && (rate == 44_100 || rate == 48_000) && channels == 2
        }

    val pcmContentType: String
        get() = pcmProtocolInfo?.split(':', limit = 4)?.getOrNull(2) ?: "audio/wav"

    /** Resource metadata describes our live output, not the receiver capability record. */
    val pcmOutputProtocolInfo: String?
        get() {
            val selected = pcmProtocolInfo ?: return null
            val fields = selected.split(':', limit = 4)
            val network = fields.getOrNull(1).orEmpty().ifBlank { "*" }
            val advertisedMime = fields.getOrNull(2).orEmpty().ifBlank { pcmContentType }
            val sinkInfo = fields.getOrNull(3).orEmpty()
            val profileName = Regex("(?:^|;)\\s*DLNA\\.ORG_PN=([^;]+)", RegexOption.IGNORE_CASE)
                .find(sinkInfo)?.groupValues?.getOrNull(1)
            val rate = Regex("(?:^|;)\\s*rate=(\\d+)", RegexOption.IGNORE_CASE)
                .find(advertisedMime)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (profileName.equals("LPCM", ignoreCase = true)) 44_100 else null
            val channels = Regex("(?:^|;)\\s*channels=(\\d+)", RegexOption.IGNORE_CASE)
                .find(advertisedMime)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (profileName.equals("LPCM", ignoreCase = true)) 2 else null
            val mime = if (
                advertisedMime.substringBefore(';').equals("audio/l16", ignoreCase = true) &&
                profileName.equals("LPCM", ignoreCase = true) && rate != null && channels != null
            ) "audio/L16;rate=$rate;channels=$channels" else advertisedMime
            val outputInfo = listOfNotNull(
                profileName?.let { "DLNA.ORG_PN=$it" },
                "DLNA.ORG_OP=00",
                "DLNA.ORG_CI=1",
                "DLNA.ORG_FLAGS=01700000000000000000000000000000"
            ).joinToString(";")
            return "http-get:$network:$mime:$outputInfo"
        }
    val pcmWavProtocolInfo: String?
        get() = sinkProtocolInfo.firstOrNull { entry ->
            val fields = entry.split(':', limit = 4)
            fields.getOrNull(0).orEmpty().equals("http-get", ignoreCase = true) &&
                fields.getOrNull(2).orEmpty().substringBefore(';').lowercase() in
                setOf("audio/wav", "audio/x-wav", "audio/vnd.wave")
        }

    val pcmWavMimeType: String
        get() = pcmWavProtocolInfo?.split(':', limit = 4)?.getOrNull(2)?.substringBefore(';') ?: "audio/wav"
    val preferredImplementedFormat: String
        get() = when {
            pcmProtocolInfo != null -> "$pcmContentType (advertised by receiver)"
            sinkProtocolInfo.isEmpty() -> "audio/wav (conservative fallback; Sink unknown)"
            else -> "No advertised implemented PCM profile"
        }
    fun toJson(): JSONObject = JSONObject()
        .put("udn", udn)
        .put("friendlyName", friendlyName)
        .put("model", model)
        .put("address", address)
        .put("sinkProtocolInfo", JSONArray(sinkProtocolInfo))
        .put("supportsPcmWav", supportsPcmWav)
        .put("supportsMp3", supportsMp3)
        .put("supportsAac", supportsAac)
        .put("metadataComplete", metadataComplete)
        .put("observedHttpMethods", JSONArray(observedHttpMethods.toList()))
        .put("updatedAtMs", updatedAtMs)

    companion object {
        fun fromSink(
            udn: String,
            friendlyName: String,
            model: String,
            address: String,
            sink: String?
        ): DlnaCapabilityProfile {
            val entries = sink.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
            // This bridge emits a WAV container. audio/L16 is raw PCM, not WAV.
            val pcm = entries.any { entry ->
                val fields = entry.split(':', limit = 4)
                val protocol = fields.getOrNull(0).orEmpty()
                val mime = fields.getOrNull(2).orEmpty().substringBefore(';').lowercase()
                protocol.equals("http-get", ignoreCase = true) &&
                    mime in setOf("audio/wav", "audio/x-wav", "audio/vnd.wave")
            }
            val mp3 = entries.any { it.split(':', limit = 4).getOrNull(2).orEmpty().substringBefore(';').lowercase() in setOf("audio/mpeg", "audio/mp3") }
            val aac = entries.any { it.split(':', limit = 4).getOrNull(2).orEmpty().substringBefore(';').lowercase() in setOf("audio/aac", "audio/mp4", "audio/x-aac") }
            return DlnaCapabilityProfile(
                udn, friendlyName, model, address, entries,
                if (entries.isEmpty()) null else pcm,
                if (entries.isEmpty()) null else mp3,
                if (entries.isEmpty()) null else aac,
                metadataComplete = entries.isNotEmpty()
            )
        }

        fun fromJson(json: JSONObject): DlnaCapabilityProfile {
            val protocols = json.optJSONArray("sinkProtocolInfo") ?: JSONArray()
            val methods = json.optJSONArray("observedHttpMethods") ?: JSONArray()
            return DlnaCapabilityProfile(
                udn = json.optString("udn"),
                friendlyName = json.optString("friendlyName"),
                model = json.optString("model"),
                address = json.optString("address"),
                sinkProtocolInfo = (0 until protocols.length()).map { protocols.optString(it) },
                supportsPcmWav = json.nullableBoolean("supportsPcmWav"),
                supportsMp3 = json.nullableBoolean("supportsMp3"),
                supportsAac = json.nullableBoolean("supportsAac"),
                metadataComplete = json.optBoolean("metadataComplete"),
                observedHttpMethods = (0 until methods.length()).map { methods.optString(it) }.toSet(),
                updatedAtMs = json.optLong("updatedAtMs")
            )
        }

        private fun JSONObject.nullableBoolean(key: String): Boolean? =
            if (!has(key) || isNull(key)) null else optBoolean(key)
    }
}
