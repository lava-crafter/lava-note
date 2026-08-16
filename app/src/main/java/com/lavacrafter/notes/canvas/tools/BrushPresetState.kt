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
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.data.BrushPresetSnapshot
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType

internal data class BrushPresetId(val value: String) {
    companion object {
        val DefaultPen1 = BrushPresetId("fountain-pen-1")
        val DefaultPen2 = BrushPresetId("fountain-pen-2")
        val DefaultHighlighter1 = BrushPresetId("highlighter-1")
        val DefaultHighlighter2 = BrushPresetId("highlighter-2")
    }
}

@Stable
internal class BrushPresetState(
    val id: BrushPresetId,
    val kind: BrushKind,
    val name: String?,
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
        get() = color.copy(alpha = if (kind.supportsOpacity()) alpha else 1f)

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
            id = id.value,
            kind = kind,
            name = name,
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

internal fun BrushKind.label(): String = when (this) {
    BrushKind.FOUNTAIN_PEN -> "钢笔"
    BrushKind.HIGHLIGHTER -> "荧光笔"
}

internal fun BrushKind.subtitle(): String = when (this) {
    BrushKind.FOUNTAIN_PEN -> "压感笔"
    BrushKind.HIGHLIGHTER -> "荧光"
}

internal fun BrushKind.penMode(): PenMode = when (this) {
    BrushKind.FOUNTAIN_PEN -> PenMode.FOUNTAIN_PEN
    BrushKind.HIGHLIGHTER -> PenMode.FIXED
}

internal fun BrushKind.supportsOpacity(): Boolean = this == BrushKind.HIGHLIGHTER

internal fun BrushKind.toolType(): ToolType = when (this) {
    BrushKind.FOUNTAIN_PEN -> ToolType.PEN
    BrushKind.HIGHLIGHTER -> ToolType.HIGHLIGHTER
}
