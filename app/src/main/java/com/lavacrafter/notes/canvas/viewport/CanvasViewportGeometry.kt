package com.lavacrafter.notes.canvas.viewport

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

/** Geometry used to keep a document viewport stable as its surface changes. */
internal data class CanvasViewportGeometry(
    val documentWidth: Float,
    val documentHeight: Float,
    val viewportWidth: Float,
    val viewportHeight: Float,
    val topAnchorY: Float,
    val minScale: Float,
)

/**
 * Pure viewport reconciliation calculations. The initial fit is top-anchored and horizontally
 * centered; subsequent reconciliations retain the old visible document center when possible.
 */
internal object CanvasViewportGeometryCalculator {
    fun initialFit(geometry: CanvasViewportGeometry): PreciseViewportPosition {
        val scale = boundedMinScale(geometry)
        return normalize(
            position = PreciseViewportPosition(
                scale = scale,
                screenOriginDocumentX =
                    -((geometry.viewportWidth - geometry.documentWidth * scale) / (2f * scale)).toDouble(),
                screenOriginDocumentY = -geometry.topAnchorY.toDouble() / scale.toDouble(),
            ),
            geometry = geometry,
        )
    }

    fun reconcile(
        current: PreciseViewportPosition,
        previousGeometry: CanvasViewportGeometry,
        newGeometry: CanvasViewportGeometry,
    ): PreciseViewportPosition {
        val oldScale = current.scale.coerceAtLeast(MIN_SCALE).toDouble()
        val oldCenterX = current.screenOriginDocumentX + previousGeometry.viewportWidth.toDouble() / (2.0 * oldScale)
        val oldVisibleHeight = (previousGeometry.viewportHeight - previousGeometry.topAnchorY).coerceAtLeast(1f)
        val oldCenterY = current.screenOriginDocumentY +
            (previousGeometry.topAnchorY.toDouble() + oldVisibleHeight.toDouble() / 2.0) / oldScale
        val scale = current.scale.coerceIn(boundedMinScale(newGeometry), MAX_SCALE)
        val newVisibleHeight = (newGeometry.viewportHeight - newGeometry.topAnchorY).coerceAtLeast(1f)
        val newCenterScreenY = newGeometry.topAnchorY + newVisibleHeight / 2f
        return normalize(
            position = PreciseViewportPosition(
                scale = scale,
                screenOriginDocumentX = oldCenterX - newGeometry.viewportWidth.toDouble() / (2.0 * scale.toDouble()),
                screenOriginDocumentY = oldCenterY - newCenterScreenY.toDouble() / scale.toDouble(),
            ),
            geometry = newGeometry,
        )
    }

    fun restore(
        persisted: PreciseViewportPosition,
        geometry: CanvasViewportGeometry,
    ): PreciseViewportPosition? {
        if (
            !persisted.scale.isFinite() ||
            !persisted.screenOriginDocumentX.isFinite() ||
            !persisted.screenOriginDocumentY.isFinite() ||
            persisted.scale <= 0f
        ) {
            return null
        }
        return normalize(persisted, geometry)
    }

    fun normalize(
        position: PreciseViewportPosition,
        geometry: CanvasViewportGeometry,
    ): PreciseViewportPosition {
        val scale = position.scale.coerceIn(boundedMinScale(geometry), MAX_SCALE)
        val visibleHeight = (geometry.viewportHeight - geometry.topAnchorY).coerceAtLeast(1f)
        val minDocumentLeft = if (geometry.documentWidth * scale <= geometry.viewportWidth) {
            -((geometry.viewportWidth - geometry.documentWidth * scale) / (2f * scale)).toDouble()
        } else {
            0.0
        }
        val maxDocumentLeft = if (geometry.documentWidth * scale <= geometry.viewportWidth) {
            minDocumentLeft
        } else {
            (geometry.documentWidth - geometry.viewportWidth / scale).toDouble()
        }
        val minDocumentTop = -geometry.topAnchorY.toDouble() / scale.toDouble()
        val maxDocumentTop = if (geometry.documentHeight * scale <= visibleHeight) {
            minDocumentTop
        } else {
            geometry.documentHeight.toDouble() - geometry.viewportHeight.toDouble() / scale.toDouble()
        }
        return PreciseViewportPosition(
            scale = scale,
            screenOriginDocumentX = position.screenOriginDocumentX.coerceIn(minDocumentLeft, maxDocumentLeft),
            screenOriginDocumentY = position.screenOriginDocumentY.coerceIn(minDocumentTop, maxDocumentTop),
        )
    }

    private fun boundedMinScale(geometry: CanvasViewportGeometry): Float {
        return geometry.minScale.coerceIn(MIN_SCALE, MAX_SCALE)
    }

    private const val MIN_SCALE = 0.001f
    private const val MAX_SCALE = 10f
}
