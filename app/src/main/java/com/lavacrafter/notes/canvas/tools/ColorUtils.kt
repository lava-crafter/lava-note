// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import android.graphics.Color
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import java.util.Locale

internal fun colorBrightness(color: ComposeColor): Float = color.toHsv()[2]

internal fun changeHueSaturation(
    currentColor: ComposeColor,
    hue: Float,
    saturation: Float,
): ComposeColor {
    val hsv = currentColor.toHsv()
    hsv[0] = hue.coerceIn(0f, 360f)
    hsv[1] = saturation.coerceIn(0f, 1f)
    return ComposeColor(Color.HSVToColor(hsv))
}

internal fun changeBrightness(currentColor: ComposeColor, brightness: Float): ComposeColor {
    val hsv = currentColor.toHsv()
    hsv[2] = brightness.coerceIn(0f, 1f)
    return ComposeColor(Color.HSVToColor(hsv))
}

internal fun formatRgbHex(color: ComposeColor): String =
    "#%06X".format(Locale.US, color.toArgb() and 0xFFFFFF)

internal fun parseRgbHex(text: String): ComposeColor? {
    val hex = text.trim().removePrefix("#")
    if (hex.length != 6 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return hex.toLongOrNull(16)?.let { ComposeColor((0xFF000000L or it).toInt()) }
}

private fun ComposeColor.toHsv(): FloatArray = FloatArray(3).also { hsv ->
    Color.colorToHSV(toArgb(), hsv)
}
