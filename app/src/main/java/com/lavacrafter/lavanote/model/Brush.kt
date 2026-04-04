package com.lavacrafter.lavanote.model

enum class ToolType { PEN, HIGHLIGHTER, ERASER, LASSO }

enum class PenMode(val storageValue: Int) {
    FOUNTAIN_PEN(0),
    BALLPOINT_PEN(1),
    PENCIL(2),
    FIXED(3);

    companion object {
        fun fromStorageValue(value: Int): PenMode {
            return entries.firstOrNull { it.storageValue == value } ?: FOUNTAIN_PEN
        }
    }
}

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
