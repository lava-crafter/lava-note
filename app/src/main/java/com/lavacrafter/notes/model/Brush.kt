package com.lavacrafter.notes.model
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
