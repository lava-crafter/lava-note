package com.lavacrafter.lavanote.model

enum class ToolType { PEN, HIGHLIGHTER, ERASER }
enum class PenMode { FOUNTAIN_PEN, BALLPOINT_PEN, FIXED }

data class Brush(
    val type: ToolType = ToolType.PEN,
    val color: Int,
    val size: Float,
    val alpha: Float = 1.0f,
    val penMode: PenMode = PenMode.FIXED
) {
    companion object {
        fun createDefault(): Brush {
            return Brush(
                type = ToolType.PEN,
                color = android.graphics.Color.BLACK,
                size = 5f,
                penMode = PenMode.FOUNTAIN_PEN
            )
        }

        fun createWithColorInt(colorInt: Int, size: Float, epsilon: Float = 0.5f): Brush {
            return Brush(color = colorInt, size = size)
        }
    }
}
