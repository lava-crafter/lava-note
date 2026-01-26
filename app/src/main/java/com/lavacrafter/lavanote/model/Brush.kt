package com.lavacrafter.lavanote.model

import android.graphics.Paint

enum class ToolType { PEN, HIGHLIGHTER, ERASER }
enum class PenMode { FOUNTAIN_PEN, BALLPOINT_PEN, FIXED }

data class Brush(
    val type: ToolType = ToolType.PEN,
    val color: Int,
    val size: Float,
    val alpha: Float = 1.0f,
    val penMode: PenMode = PenMode.FIXED
) {
    fun toPaint(): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = this@Brush.color
            style = Paint.Style.STROKE
            strokeWidth = size
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
            
            if (type == ToolType.HIGHLIGHTER) {
                // 荧光笔特殊处理，如果 alpha 还没混进 color，这里可以设置
                // 但是通常建议在构造 Brush 时就处理好 color 的 alpha
            }
        }
    }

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
