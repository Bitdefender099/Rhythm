/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import java.security.MessageDigest

/**
 * Receiver-aware transport negotiation. This is intentionally a small, deterministic policy
 * engine: it only selects formats the renderer actually advertises and Rhythm can emit.
 * It never treats MP3/AAC support as evidence that an encoder exists.
 */
internal object DlnaRendererPolicy {
    enum class Family { SONY_BDV, SAMSUNG_LEGACY, HIMEDIA, GENERIC }

    /** Stable per-device fingerprint; exact model number and full Sink capabilities are significant. */
    fun rendererFingerprint(
        udn: String,
        manufacturerAndModel: String,
        friendlyName: String,
        deviceType: String,
        sinkProtocolInfo: List<String>
    ): String {
        val identity = listOf(manufacturerAndModel, friendlyName, deviceType)
            .joinToString("|") { it.trim().lowercase().replace(Regex("\\s+"), " ") }
        val sink = sinkProtocolInfo.map { it.trim().lowercase() }.sorted().joinToString("|")
        val raw = udn + "|" + identity + "|" + sink
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    data class Decision(
        val family: Family,
        val protocolInfo: String?,
        val preferredRate: Int,
        val rawPcm: Boolean,
        val rationale: String
    )

    fun decide(
        manufacturerAndModel: String,
        friendlyName: String,
        sinkProtocolInfo: List<String>
    ): Decision {
        val fingerprint = "$manufacturerAndModel $friendlyName".lowercase()
        val family = when {
            "sony" in fingerprint || Regex("\\bb[dv]v\\b").containsMatchIn(fingerprint) -> Family.SONY_BDV
            "samsung" in fingerprint || Regex("\\bua\\d{2}").containsMatchIn(fingerprint) -> Family.SAMSUNG_LEGACY
            "himedia" in fingerprint || "hisilicon" in fingerprint || "xcruiser" in fingerprint -> Family.HIMEDIA
            else -> Family.GENERIC
        }

        val ordered = candidates(manufacturerAndModel, friendlyName, sinkProtocolInfo)
        val selected = ordered.firstOrNull()
        val raw = selected?.let { mime(it) == "audio/l16" } == true
        val rate = selected?.let(::l16Rate) ?: 48_000
        val rationale = when {
            selected == null -> "No implemented PCM representation is advertised"
            family == Family.SAMSUNG_LEGACY && raw -> "Samsung AllShare fingerprint: prefer advertised raw LPCM/L16"
            family == Family.SONY_BDV && !raw -> "Sony BDV fingerprint: prefer advertised WAV container"
            family == Family.HIMEDIA && !raw -> "HiMedia/HiSilicon fingerprint: prefer advertised WAV container"
            !raw -> "Generic renderer: prefer advertised WAV container"
            else -> "WAV unavailable; use explicitly advertised supported L16"
        }
        return Decision(family, selected, rate, raw, rationale)
    }

    /** Candidate transports in deterministic vendor-preferred order; only implemented PCM is returned. */
    fun candidates(
        manufacturerAndModel: String,
        friendlyName: String,
        sinkProtocolInfo: List<String>
    ): List<String> {
        val fingerprint = "$manufacturerAndModel $friendlyName".lowercase()
        val family = when {
            "sony" in fingerprint || Regex("\\bb[dv]v\\b").containsMatchIn(fingerprint) -> Family.SONY_BDV
            "samsung" in fingerprint || Regex("\\bua\\d{2}").containsMatchIn(fingerprint) -> Family.SAMSUNG_LEGACY
            "himedia" in fingerprint || "hisilicon" in fingerprint || "xcruiser" in fingerprint -> Family.HIMEDIA
            else -> Family.GENERIC
        }
        val wav = sinkProtocolInfo.filter { isHttpMime(it, WAV_MIMES) }
        val l16 = sinkProtocolInfo.filter { supportsImplementedL16(it) }
        return when (family) {
            Family.SAMSUNG_LEGACY -> l16 + wav
            Family.SONY_BDV, Family.HIMEDIA, Family.GENERIC -> wav + l16
        }.distinct()
    }

    private val WAV_MIMES = setOf("audio/wav", "audio/x-wav", "audio/vnd.wave")

    private fun fields(protocolInfo: String): List<String> = protocolInfo.split(':', limit = 4)
    private fun mime(protocolInfo: String): String =
        fields(protocolInfo).getOrNull(2).orEmpty().substringBefore(';').trim().lowercase()

    private fun isHttpMime(protocolInfo: String, allowed: Set<String>): Boolean {
        val parts = fields(protocolInfo)
        return parts.getOrNull(0).orEmpty().equals("http-get", true) &&
            mime(protocolInfo) in allowed
    }

    private fun l16Rate(protocolInfo: String): Int {
        val contentType = fields(protocolInfo).getOrNull(2).orEmpty()
        val info = fields(protocolInfo).getOrNull(3).orEmpty()
        val profile = Regex("(?:^|;)\\s*DLNA\\.ORG_PN=([^;]+)", RegexOption.IGNORE_CASE)
            .find(info)?.groupValues?.getOrNull(1)
        return Regex("(?:^|;)\\s*rate=(\\d+)", RegexOption.IGNORE_CASE)
            .find(contentType)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: if (profile.equals("LPCM", true)) 44_100 else 48_000
    }

    private fun supportsImplementedL16(protocolInfo: String): Boolean {
        if (!isHttpMime(protocolInfo, setOf("audio/l16"))) return false
        val contentType = fields(protocolInfo).getOrNull(2).orEmpty()
        val info = fields(protocolInfo).getOrNull(3).orEmpty()
        val profile = Regex("(?:^|;)\\s*DLNA\\.ORG_PN=([^;]+)", RegexOption.IGNORE_CASE)
            .find(info)?.groupValues?.getOrNull(1)
        val rate = Regex("(?:^|;)\\s*rate=(\\d+)", RegexOption.IGNORE_CASE)
            .find(contentType)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: if (profile.equals("LPCM", true)) 44_100 else null
        val channels = Regex("(?:^|;)\\s*channels=(\\d+)", RegexOption.IGNORE_CASE)
            .find(contentType)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: if (profile.equals("LPCM", true)) 2 else null
        return rate != null && rate in setOf(44_100, 48_000) && channels == 2
    }
}
