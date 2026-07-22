package com.lavacrafter.notes.canvas.tools

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.graphics.Color
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb

internal fun colorBrightness(color: ComposeColor): Float {
    val hsv = FloatArray(3)
    Color.colorToHSV(color.toArgb(), hsv)
    return hsv[2].coerceIn(0f, 1f)
}

internal fun applyBrightness(color: ComposeColor, brightness: Float): ComposeColor {
    val hsv = FloatArray(3)
    Color.colorToHSV(color.toArgb(), hsv)
    hsv[2] = brightness.coerceIn(0f, 1f)
    return ComposeColor(Color.HSVToColor(hsv))
}

internal fun defaultPaletteColors(): List<ComposeColor> {
    return listOf(
        ComposeColor.Black,
        ComposeColor.Red,
        ComposeColor(0xFF1976D2),
        ComposeColor(0xFF2E7D32),
        ComposeColor(0xFFF9A825),
        ComposeColor(0xFF6A1B9A),
        ComposeColor(0xFF00897B),
        ComposeColor(0xFF5D4037),
        ComposeColor(0xFF424242),
        ComposeColor(0xFF546E7A)
    )
}
