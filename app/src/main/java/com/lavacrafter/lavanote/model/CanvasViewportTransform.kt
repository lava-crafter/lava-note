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
