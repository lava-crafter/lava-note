package com.lavacrafter.lavanote.model

import android.graphics.Paint

data class Brush(val colorInt: Int, val size: Float, val epsilon: Float) {
    fun toPaint(): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.STROKE
            strokeWidth = size
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
        }
    }

    companion object {
        fun createWithColorInt(colorInt: Int, size: Float, epsilon: Float): Brush {
            return Brush(colorInt, size, epsilon)
        }
    }
}
