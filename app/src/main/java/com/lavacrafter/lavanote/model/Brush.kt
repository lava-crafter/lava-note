package com.lavacrafter.lavanote.model

import android.graphics.Paint

enum class ToolType { PEN, HIGHLIGHTER, ERASER }
enum class PenMode { STANDARD, BALLPOINT }

data class Brush(
    val toolType: ToolType = ToolType.PEN,
    val colorInt: Int,
    val size: Float,
    val alpha: Float = 1.0f,
    val penMode: PenMode = PenMode.STANDARD
) {
    fun toPaint(): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            if (toolType == ToolType.HIGHLIGHTER) {
                this.alpha = (alpha * 255).toInt().coerceIn(0, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = size
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
            // 为荧光笔设置混合模式（可选，默认是叠加，荧光笔通常应该是透明的）
        }
    }

    companion object {
        fun createWithColorInt(colorInt: Int, size: Float, epsilon: Float = 0.5f): Brush {
            return Brush(colorInt = colorInt, size = size)
        }
    }
}
