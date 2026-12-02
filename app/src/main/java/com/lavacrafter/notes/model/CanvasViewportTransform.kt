// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

import android.graphics.Matrix
import androidx.compose.ui.geometry.Offset

data class CanvasViewportTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val invertYAxis: Boolean = false,
    val screenOriginDocumentX: Double = -offsetX.toDouble() / scale.coerceAtLeast(0.001f).toDouble(),
    val screenOriginDocumentY: Double = if (invertYAxis) {
        offsetY.toDouble() / scale.coerceAtLeast(0.001f).toDouble()
    } else {
        -offsetY.toDouble() / scale.coerceAtLeast(0.001f).toDouble()
    },
) {
    val safeScale: Float
        get() = scale.coerceAtLeast(0.001f)

    fun documentToScreenTranslation(
        documentOriginX: Double = 0.0,
        documentOriginY: Double = 0.0,
    ): Offset {
        val scale = safeScale.toDouble()
        return Offset(
            x = ((documentOriginX - screenOriginDocumentX) * scale).toFloat(),
            y = if (invertYAxis) {
                ((screenOriginDocumentY - documentOriginY) * scale).toFloat()
            } else {
                ((documentOriginY - screenOriginDocumentY) * scale).toFloat()
            },
        )
    }

    fun documentToScreenMatrix(
        documentOriginX: Double = 0.0,
        documentOriginY: Double = 0.0,
    ): Matrix {
        val translation = documentToScreenTranslation(
            documentOriginX = documentOriginX,
            documentOriginY = documentOriginY,
        )
        return Matrix().apply {
            if (invertYAxis) {
                setValues(
                    floatArrayOf(
                        safeScale, 0f, translation.x,
                        0f, -safeScale, translation.y,
                        0f, 0f, 1f
                    )
                )
            } else {
                setValues(
                    floatArrayOf(
                        safeScale, 0f, translation.x,
                        0f, safeScale, translation.y,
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
                        1f / safeScale, 0f, screenOriginDocumentX.toFloat(),
                        0f, -1f / safeScale, screenOriginDocumentY.toFloat(),
                        0f, 0f, 1f
                    )
                )
            } else {
                setValues(
                    floatArrayOf(
                        1f / safeScale, 0f, screenOriginDocumentX.toFloat(),
                        0f, 1f / safeScale, screenOriginDocumentY.toFloat(),
                        0f, 0f, 1f
                    )
                )
            }
        }
    }

    fun documentToScreen(point: Offset): Offset {
        return if (invertYAxis) {
            Offset(
                ((point.x.toDouble() - screenOriginDocumentX) * safeScale.toDouble()).toFloat(),
                ((screenOriginDocumentY - point.y.toDouble()) * safeScale.toDouble()).toFloat(),
            )
        } else {
            Offset(
                ((point.x.toDouble() - screenOriginDocumentX) * safeScale.toDouble()).toFloat(),
                ((point.y.toDouble() - screenOriginDocumentY) * safeScale.toDouble()).toFloat(),
            )
        }
    }

    fun screenToDocument(point: Offset): Offset {
        return if (invertYAxis) {
            Offset(
                (screenOriginDocumentX + point.x.toDouble() / safeScale.toDouble()).toFloat(),
                (screenOriginDocumentY - point.y.toDouble() / safeScale.toDouble()).toFloat(),
            )
        } else {
            Offset(
                (screenOriginDocumentX + point.x.toDouble() / safeScale.toDouble()).toFloat(),
                (screenOriginDocumentY + point.y.toDouble() / safeScale.toDouble()).toFloat(),
            )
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
