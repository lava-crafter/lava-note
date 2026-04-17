package com.lavacrafter.lavanote.model

import android.graphics.Matrix
import androidx.compose.ui.geometry.Offset

data class CanvasViewportTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val invertYAxis: Boolean = false
) {
    val safeScale: Float
        get() = scale.coerceAtLeast(0.001f)

    fun documentToScreenMatrix(): Matrix {
        return Matrix().apply {
            if (invertYAxis) {
                setValues(
                    floatArrayOf(
                        safeScale, 0f, offsetX,
                        0f, -safeScale, offsetY,
                        0f, 0f, 1f
                    )
                )
            } else {
                setValues(
                    floatArrayOf(
                        safeScale, 0f, offsetX,
                        0f, safeScale, offsetY,
                        0f, 0f, 1f
                    )
                )
            }
        }
    }

    fun screenToDocumentMatrix(): Matrix {
        return Matrix().apply {
            if (invertYAxis) {
                setValues(
                    floatArrayOf(
                        1f / safeScale, 0f, -offsetX / safeScale,
                        0f, -1f / safeScale, offsetY / safeScale,
                        0f, 0f, 1f
                    )
                )
            } else {
                setValues(
                    floatArrayOf(
                        1f / safeScale, 0f, -offsetX / safeScale,
                        0f, 1f / safeScale, -offsetY / safeScale,
                        0f, 0f, 1f
                    )
                )
            }
        }
    }

    fun documentToScreen(point: Offset): Offset {
        return if (invertYAxis) {
            Offset(point.x * safeScale + offsetX, offsetY - point.y * safeScale)
        } else {
            Offset(point.x * safeScale + offsetX, point.y * safeScale + offsetY)
        }
    }

    fun screenToDocument(point: Offset): Offset {
        return if (invertYAxis) {
            Offset((point.x - offsetX) / safeScale, (offsetY - point.y) / safeScale)
        } else {
            Offset((point.x - offsetX) / safeScale, (point.y - offsetY) / safeScale)
        }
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
