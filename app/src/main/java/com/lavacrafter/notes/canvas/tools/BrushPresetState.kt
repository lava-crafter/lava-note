// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.data.AdvancedPressureSettings
import com.lavacrafter.notes.data.BrushPresetSnapshot
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType

internal data class BrushPresetId(val value: String) {
    companion object {
        val DefaultPen1 = BrushPresetId("fountain-pen-1")
        val DefaultPen2 = BrushPresetId("fountain-pen-2")
        val DefaultPencil = BrushPresetId("pencil")
        val DefaultHighlighter1 = BrushPresetId("highlighter-1")
        val DefaultHighlighter2 = BrushPresetId("highlighter-2")
    }
}

@Stable
internal class BrushPresetState(
    val id: BrushPresetId,
    val kind: BrushKind,
    name: String?,
    initialColor: ComposeColor,
    initialSize: Float,
    initialAlpha: Float,
    initialPressureSettings: AdvancedPressureSettings = AdvancedPressureSettings(),
) {
    var name by mutableStateOf(name)
        private set
    var color by mutableStateOf(initialColor)
    var size by mutableStateOf(initialSize)
    var alpha by mutableStateOf(initialAlpha)
    var pressureSettings by mutableStateOf(initialPressureSettings)
    val effectiveColor: ComposeColor
        get() = color.copy(alpha = if (kind.supportsOpacity()) alpha else 1f)

    fun rename(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isBlank() || trimmed.codePointCount(0, trimmed.length) !in 1..10) return false
        name = trimmed
        return true
    }

    fun snapshot(): BrushPresetSnapshot {
        return BrushPresetSnapshot(
            id = id.value,
            kind = kind,
            name = name,
            colorArgb = color.copy(alpha = 1f).toArgb(),
            size = size,
            alpha = alpha,
            pressureSettings = pressureSettings,
        )
    }

    fun restore(snapshot: BrushPresetSnapshot) {
        name = snapshot.name
        color = ComposeColor(snapshot.colorArgb)
        size = snapshot.size
        alpha = snapshot.alpha
        pressureSettings = snapshot.pressureSettings
    }
}

internal fun BrushKind.label(): String = when (this) {
    BrushKind.FOUNTAIN_PEN -> "钢笔"
    BrushKind.BALLPOINT_PEN -> "圆珠笔"
    BrushKind.PENCIL -> "铅笔"
    BrushKind.HIGHLIGHTER -> "荧光笔"
}

internal fun BrushKind.subtitle(): String = when (this) {
    BrushKind.FOUNTAIN_PEN -> "压感笔"
    BrushKind.BALLPOINT_PEN -> "圆珠"
    BrushKind.PENCIL -> "铅笔"
    BrushKind.HIGHLIGHTER -> "荧光"
}

internal fun BrushKind.penMode(): PenMode = when (this) {
    BrushKind.FOUNTAIN_PEN -> PenMode.FOUNTAIN_PEN
    BrushKind.BALLPOINT_PEN -> PenMode.BALLPOINT_PEN
    BrushKind.PENCIL -> PenMode.PENCIL
    BrushKind.HIGHLIGHTER -> PenMode.FIXED
}

/** Pencil opacity remains part of the stored/rendered brush contract even though its panel hides the control. */
internal fun BrushKind.supportsOpacity(): Boolean = this == BrushKind.PENCIL || this == BrushKind.HIGHLIGHTER

internal fun BrushKind.toolType(): ToolType = when (this) {
    BrushKind.FOUNTAIN_PEN, BrushKind.BALLPOINT_PEN, BrushKind.PENCIL -> ToolType.PEN
    BrushKind.HIGHLIGHTER -> ToolType.HIGHLIGHTER
}
