// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

enum class ToolType { PEN, HIGHLIGHTER, ERASER, LASSO, SHAPES }

enum class PenMode(val storageValue: Int) {
    FOUNTAIN_PEN(0),
    BALLPOINT_PEN(1),
    PENCIL(2),
    FIXED(3),
    /** Fixed-width, square-tipped brush used only for recognized geometric outlines. */
    SHARP_SHAPE(4);

    companion object {
        fun fromStorageValue(value: Int): PenMode {
            return entries.firstOrNull { it.storageValue == value } ?: FOUNTAIN_PEN
        }
    }
}

sealed class StrokeStyle {
    data object Solid : StrokeStyle()
    data class Dashed(
        val dashLengthPx: Float,
        val gapLengthPx: Float,
    ) : StrokeStyle()
}

data class Brush(
    val type: ToolType = ToolType.PEN,
    val color: Int,
    val size: Float,
    val alpha: Float = 1.0f,
    val penMode: PenMode = PenMode.FIXED,
    val epsilon: Float = 0.01f,
    val style: StrokeStyle = StrokeStyle.Solid,
    val pressureResponse: PressureResponse = PressureResponse(),
) {
    companion object {
        fun createDefault(): Brush {
            return Brush(
                type = ToolType.PEN,
                color = android.graphics.Color.BLACK,
                size = 4.2f,
                penMode = PenMode.FOUNTAIN_PEN,
                epsilon = 0.01f
            )
        }

        fun createWithColorInt(colorInt: Int, size: Float, epsilon: Float = 0.01f): Brush {
            return Brush(color = colorInt, size = size, epsilon = epsilon)
        }
    }
}
