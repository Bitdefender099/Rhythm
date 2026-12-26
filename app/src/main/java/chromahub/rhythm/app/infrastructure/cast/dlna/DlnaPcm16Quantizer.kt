/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import kotlin.math.roundToInt

/**
 * Symmetric float-to-PCM16 quantization for the live DLNA encoder.
 *
 * Negative full scale maps to -32768, positive full scale saturates at 32767,
 * and intermediate values are rounded instead of truncated toward zero.
 */
internal object DlnaPcm16Quantizer {
    fun quantize(value: Float): Short {
        if (!value.isFinite()) return 0
        return (value.coerceIn(-1f, 1f) * 32768f)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }
}
