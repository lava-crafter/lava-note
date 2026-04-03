package com.lavacrafter.lavanote.model

enum class ToolType { PEN, HIGHLIGHTER, ERASER, LASSO }
enum class PenMode { FOUNTAIN_PEN, BALLPOINT_PEN, FIXED }

data class Brush(
    val type: ToolType = ToolType.PEN,
    val color: Int,
    val size: Float,
    val alpha: Float = 1.0f,
    val penMode: PenMode = PenMode.FIXED,
    val epsilon: Float = 0.01f
) {
    companion object {
        fun createDefault(): Brush {
            return Brush(
                type = ToolType.PEN,
                color = android.graphics.Color.BLACK,
                size = 5f,
                penMode = PenMode.FOUNTAIN_PEN,
                epsilon = 0.01f
            )
        }

        fun createWithColorInt(colorInt: Int, size: Float, epsilon: Float = 0.01f): Brush {
            return Brush(color = colorInt, size = size, epsilon = epsilon)
        }
    }
}
