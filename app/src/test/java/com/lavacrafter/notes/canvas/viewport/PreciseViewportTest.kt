// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class PreciseViewportTest {
    @Test
    fun latePageSmallPanChangesPreciseViewportEvenWhenFloatOffsetRoundsAway() {
        val current = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.0,
        )

        val next = PreciseViewport.applyGesture(
            current = current,
            centroid = androidx.compose.ui.geometry.Offset(100f, 100f),
            pan = androidx.compose.ui.geometry.Offset(0f, 0.5f),
            nextScale = 4f,
        )

        assertNotEquals(current.screenOriginDocumentY, next.screenOriginDocumentY)
        assertEquals(PreciseViewport.offsetY(current), PreciseViewport.offsetY(next))
    }

    @Test
    fun viewportTransformUsesPreciseDocumentOriginForScreenMapping() {
        val current = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.0,
        )
        val next = current.copy(screenOriginDocumentY = current.screenOriginDocumentY + 0.125)

        assertEquals(PreciseViewport.offsetY(current), PreciseViewport.offsetY(next))

        val transform = CanvasViewportTransform(
            scale = next.scale,
            offsetX = PreciseViewport.offsetX(next),
            offsetY = PreciseViewport.offsetY(next),
            screenOriginDocumentX = next.screenOriginDocumentX,
            screenOriginDocumentY = next.screenOriginDocumentY,
        )

        val mappedDocumentPoint = transform.screenToDocument(androidx.compose.ui.geometry.Offset.Zero)

        assertEquals(100_000_000.125f, mappedDocumentPoint.y, 0.0001f)
    }

    @Test
    fun relativeScreenDeltaPreservesLatePagePrecisionLostByRoundedOffsets() {
        val current = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.125,
        )

        val next = PreciseViewport.translateByScreenDelta(
            current = current,
            deltaX = 0f,
            deltaY = 1f,
        )
        val legacyNext = PreciseViewport.fromOffsets(
            scale = current.scale,
            offsetX = PreciseViewport.offsetX(current).roundToInt().toFloat(),
            offsetY = PreciseViewport.offsetY(current).roundToInt().toFloat() + 1f,
        )

        assertEquals(99_999_999.875, next.screenOriginDocumentY, 0.0)
        assertNotEquals(legacyNext.screenOriginDocumentY, next.screenOriginDocumentY)
    }

    @Test
    fun screenToDocumentMatrixUsesExplicitPreciseOrigin() {
        val transform = CanvasViewportTransform(
            scale = 4f,
            offsetX = -400f,
            offsetY = -400f,
            screenOriginDocumentX = 123.25,
            screenOriginDocumentY = 456.5,
        )
        val point = androidx.compose.ui.geometry.Offset(8f, 12f)

        val mapped = transform.screenToDocument(point)

        assertEquals(125.25f, mapped.x, 0.0001f)
        assertEquals(459.5f, mapped.y, 0.0001f)
    }

    @Test
    fun pageLocalTranslationPreservesLatePageSubpixelTranslation() {
        val position = PreciseViewportPosition(
            scale = 4f,
            screenOriginDocumentX = 0.0,
            screenOriginDocumentY = 100_000_000.125,
        )
        val transform = CanvasViewportTransform(
            scale = position.scale,
            offsetX = PreciseViewport.offsetX(position),
            offsetY = PreciseViewport.offsetY(position),
            screenOriginDocumentX = position.screenOriginDocumentX,
            screenOriginDocumentY = position.screenOriginDocumentY,
        )

        val globalTranslation = transform.documentToScreenTranslation()
        val pageLocalTranslation = transform.documentToScreenTranslation(documentOriginY = 100_000_000.0)

        assertEquals(-400_000_000f, globalTranslation.y, 0.001f)
        assertEquals(-0.5f, pageLocalTranslation.y, 0.001f)
        assertTrue(pageLocalTranslation.y != globalTranslation.y)
    }
}
