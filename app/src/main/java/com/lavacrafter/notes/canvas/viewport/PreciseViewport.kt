// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import androidx.compose.ui.geometry.Offset

internal data class PreciseViewportPosition(
    val scale: Float,
    val screenOriginDocumentX: Double,
    val screenOriginDocumentY: Double,
)

internal object PreciseViewport {
    fun fromOffsets(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        invertYAxis: Boolean = false,
    ): PreciseViewportPosition {
        val safeScale = scale.coerceAtLeast(0.001f).toDouble()
        return PreciseViewportPosition(
            scale = scale,
            screenOriginDocumentX = -offsetX.toDouble() / safeScale,
            screenOriginDocumentY = if (invertYAxis) {
                offsetY.toDouble() / safeScale
            } else {
                -offsetY.toDouble() / safeScale
            },
        )
    }

    fun offsetX(position: PreciseViewportPosition): Float {
        return (-position.screenOriginDocumentX * position.scale.coerceAtLeast(0.001f).toDouble()).toFloat()
    }

    fun offsetY(position: PreciseViewportPosition, invertYAxis: Boolean = false): Float {
        val safeScale = position.scale.coerceAtLeast(0.001f).toDouble()
        return if (invertYAxis) {
            (position.screenOriginDocumentY * safeScale).toFloat()
        } else {
            (-position.screenOriginDocumentY * safeScale).toFloat()
        }
    }

    fun applyGesture(
        current: PreciseViewportPosition,
        centroid: Offset,
        pan: Offset,
        nextScale: Float,
    ): PreciseViewportPosition {
        val currentScale = current.scale.coerceAtLeast(0.001f).toDouble()
        val safeNextScale = nextScale.coerceAtLeast(0.001f).toDouble()
        val nextCentroidX = centroid.x.toDouble() + pan.x.toDouble()
        val nextCentroidY = centroid.y.toDouble() + pan.y.toDouble()
        val anchorDocumentX = current.screenOriginDocumentX + centroid.x.toDouble() / currentScale
        val anchorDocumentY = current.screenOriginDocumentY + centroid.y.toDouble() / currentScale
        return PreciseViewportPosition(
            scale = nextScale,
            screenOriginDocumentX = anchorDocumentX - nextCentroidX / safeNextScale,
            screenOriginDocumentY = anchorDocumentY - nextCentroidY / safeNextScale,
        )
    }

    fun translateByScreenDelta(
        current: PreciseViewportPosition,
        deltaX: Float,
        deltaY: Float,
    ): PreciseViewportPosition {
        val safeScale = current.scale.coerceAtLeast(0.001f).toDouble()
        return PreciseViewportPosition(
            scale = current.scale,
            screenOriginDocumentX = current.screenOriginDocumentX - deltaX.toDouble() / safeScale,
            screenOriginDocumentY = current.screenOriginDocumentY - deltaY.toDouble() / safeScale,
        )
    }
}
