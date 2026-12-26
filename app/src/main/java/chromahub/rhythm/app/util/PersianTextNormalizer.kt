/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.util

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Unicode-safe display, matching, and identity helpers for local audio files. */
object PersianTextNormalizer {
    private const val ZWNJ = '\u200C'
    fun display(value: String?): String {
        if (value.isNullOrBlank()) return ""
        return Normalizer.normalize(value.replace('\u064A', '\u06CC')
            .replace('\u0649', '\u06CC').replace('\u0643', '\u06A9'), Normalizer.Form.NFC).trim()
    }
    /** Filesystem identity preserves glyph variants and ZWNJ; only NFC/case normalization is safe for paths. */
    fun pathIdentity(value: String?): String = Normalizer.normalize(value.orEmpty().trim().replace('\\', '/'), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    fun matchKey(value: String?): String = display(value).replace(ZWNJ.toString(), "")
        .replace('\u0640'.toString(), "")
        .replace(Regex("[\\u064B-\\u065F\\u0670]"), "").lowercase(Locale.ROOT)
    fun titleFromFilename(rawTitle: String?, displayName: String?): String {
        val candidate = display(rawTitle)
        val baseName = displayName?.substringAfterLast('/')?.substringAfterLast('\\').orEmpty()
        val filename = baseName.substringBeforeLast('.', baseName).let(::display)
        return if (isMissingOrCorrupt(candidate)) filename.ifBlank { "Unknown Title" } else candidate
    }
    fun isMissingOrCorrupt(value: String?): Boolean {
        val text = display(value)
        if (text.isBlank() || text.equals("Unknown Title", true) ||
            text.equals("Unknown Artist", true) || text.equals("Unknown Album", true) ||
            text.equals("<unknown>", true) || text.contains('\uFFFD')) return true
        val suspicious = text.count { it == '\u00C3' || it == '\u00D8' || it == '\u00D9' }
        return suspicious >= 2 && suspicious.toFloat() / text.length >= 0.12f
    }
    fun stablePathId(path: String): String {
        val identity = pathIdentity(path)
        val bytes = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(StandardCharsets.UTF_8))
        return "file_" + bytes.take(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
