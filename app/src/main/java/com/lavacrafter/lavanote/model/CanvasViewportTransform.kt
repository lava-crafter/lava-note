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
