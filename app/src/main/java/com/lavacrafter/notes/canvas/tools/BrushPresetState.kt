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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import com.lavacrafter.notes.data.BrushPresetSnapshot
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType

internal enum class BrushPresetId {
    PEN_1,
    PEN_2,
    PENCIL,
    HIGHLIGHTER_1,
    HIGHLIGHTER_2
}

internal fun BrushPresetId.label(): String {
    return when (this) {
        BrushPresetId.PEN_1 -> "钢笔1"
        BrushPresetId.PEN_2 -> "钢笔2"
        BrushPresetId.PENCIL -> "铅笔"
        BrushPresetId.HIGHLIGHTER_1 -> "荧光笔1"
        BrushPresetId.HIGHLIGHTER_2 -> "荧光笔2"
    }
}

internal fun BrushPresetId.subtitle(): String {
    return when (this) {
        BrushPresetId.PEN_1, BrushPresetId.PEN_2 -> "压感笔"
        BrushPresetId.PENCIL -> "透明度"
        BrushPresetId.HIGHLIGHTER_1, BrushPresetId.HIGHLIGHTER_2 -> "荧光"
    }
}

internal fun BrushPresetId.penMode(): PenMode {
    return when (this) {
        BrushPresetId.PEN_1 -> PenMode.FOUNTAIN_PEN
        BrushPresetId.PEN_2 -> PenMode.BALLPOINT_PEN
        BrushPresetId.PENCIL -> PenMode.PENCIL
        BrushPresetId.HIGHLIGHTER_1, BrushPresetId.HIGHLIGHTER_2 -> PenMode.FIXED
    }
}

internal fun BrushPresetId.supportsOpacity(): Boolean {
    return this == BrushPresetId.PENCIL ||
        this == BrushPresetId.HIGHLIGHTER_1 ||
        this == BrushPresetId.HIGHLIGHTER_2
}

internal fun BrushPresetId.toolType(): ToolType {
    return when (this) {
        BrushPresetId.PEN_1, BrushPresetId.PEN_2, BrushPresetId.PENCIL -> ToolType.PEN
        BrushPresetId.HIGHLIGHTER_1, BrushPresetId.HIGHLIGHTER_2 -> ToolType.HIGHLIGHTER
    }
}

@Stable
internal class BrushPresetState(
    val id: BrushPresetId,
    initialColor: ComposeColor,
    initialSize: Float,
    initialAlpha: Float,
) {
    var color by mutableStateOf(initialColor)
    var size by mutableStateOf(initialSize)
    var alpha by mutableStateOf(initialAlpha)
    var paletteBaseColor by mutableStateOf(initialColor)
    var paletteBrightness by mutableStateOf(colorBrightness(initialColor))
    val paletteColors: List<ComposeColor> = defaultPaletteColors()

    val effectiveColor: ComposeColor
        get() = color.copy(alpha = if (id.supportsOpacity()) alpha else 1f)

    fun selectPaletteColor(selectedColor: ComposeColor) {
        color = selectedColor.copy(alpha = 1f)
        paletteBaseColor = color
        paletteBrightness = colorBrightness(color)
    }

    fun updatePaletteBaseColor(baseColor: ComposeColor) {
        paletteBaseColor = baseColor.copy(alpha = 1f)
        color = applyBrightness(paletteBaseColor, paletteBrightness)
    }

    fun updatePaletteBrightness(brightness: Float) {
        paletteBrightness = brightness.coerceIn(0f, 1f)
        color = applyBrightness(paletteBaseColor, paletteBrightness)
    }

    fun snapshot(): BrushPresetSnapshot {
        return BrushPresetSnapshot(
            colorArgb = color.copy(alpha = 1f).toArgb(),
            size = size,
            alpha = alpha
        )
    }

    fun restore(snapshot: BrushPresetSnapshot) {
        color = ComposeColor(snapshot.colorArgb)
        size = snapshot.size
        alpha = snapshot.alpha
        paletteBaseColor = color.copy(alpha = 1f)
        paletteBrightness = colorBrightness(color)
    }
}
