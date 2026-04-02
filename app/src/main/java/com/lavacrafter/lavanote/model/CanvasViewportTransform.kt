package com.lavacrafter.lavanote.model

import android.graphics.Matrix
import androidx.compose.ui.geometry.Offset

data class CanvasViewportTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float
) {
    val safeScale: Float
        get() = scale.coerceAtLeast(0.001f)

    fun documentToScreenMatrix(): Matrix {
        return Matrix().apply {
            postScale(safeScale, safeScale)
            postTranslate(offsetX, offsetY)
        }
    }

    fun screenToDocumentMatrix(): Matrix {
        return Matrix().apply {
            postTranslate(-offsetX, -offsetY)
            postScale(1f / safeScale, 1f / safeScale)
        }
    }

    fun documentToScreen(point: Offset): Offset {
        return Offset(point.x * safeScale + offsetX, point.y * safeScale + offsetY)
    }

    fun screenToDocument(point: Offset): Offset {
        return Offset((point.x - offsetX) / safeScale, (point.y - offsetY) / safeScale)
    }

    fun inkInputTransform(): InkInputTransform {
        return InkInputTransform(
            motionEventToWorldMatrix = screenToDocumentMatrix(),
            strokeToWorldMatrix = Matrix()
        )
    }
}

data class InkInputTransform(
    val motionEventToWorldMatrix: Matrix,
    val strokeToWorldMatrix: Matrix
)
