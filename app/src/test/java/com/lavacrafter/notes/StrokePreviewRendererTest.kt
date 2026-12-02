// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.lavacrafter.notes.manager.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StrokePreviewRendererTest {
    @Test
    fun allOutlineGroupsFailOrAreEmptyFallsBackToSampledStroke() {
        val drawCalls = mutableListOf<DrawCall>()

        val drewOutlines = StrokePreviewRenderer.drawOutlineOrPointFallback(
            points = listOf(StrokePoint(4f, 16f, 1f, 0L), StrokePoint(28f, 16f, 1f, 10L)),
            color = Color.RED,
            alphaMultiplier = 1f,
            strokeWidth = 4f,
            renderGroupCount = { 2 },
            outlinePathForGroup = { index ->
                if (index == 0) error("outline unavailable") else Path()
            },
            drawPath = { _, paint -> drawCalls += paint.toDrawCall() },
        )

        assertFalse(drewOutlines)
        assertEquals(listOf(DrawCall(Paint.Style.STROKE, Color.RED, 255, 4f)), drawCalls)
    }

    @Test
    fun renderGroupCountFailureFallsBackToSampledStroke() {
        val drawCalls = mutableListOf<DrawCall>()
        val translucentRed = Color.argb(128, 255, 0, 0)

        val drewOutlines = StrokePreviewRenderer.drawOutlineOrPointFallback(
            points = listOf(StrokePoint(4f, 16f, 1f, 0L), StrokePoint(28f, 16f, 1f, 10L)),
            color = translucentRed,
            alphaMultiplier = 0.5f,
            strokeWidth = 4f,
            renderGroupCount = { error("render groups unavailable") },
            outlinePathForGroup = { error("must not read an outline without a group count") },
            drawPath = { _, paint -> drawCalls += paint.toDrawCall() },
        )

        assertFalse(drewOutlines)
        assertEquals(listOf(DrawCall(Paint.Style.STROKE, translucentRed, 64, 4f)), drawCalls)
    }

    @Test
    fun drawsEveryNonEmptyOutlineGroupWithoutPointFallback() {
        val drawCalls = mutableListOf<DrawCall>()
        val firstPath = triangle(2f, 2f)
        val secondPath = triangle(20f, 20f)
        var requestedGroups = 0

        val drewOutlines = StrokePreviewRenderer.drawOutlineOrPointFallback(
            points = listOf(StrokePoint(4f, 16f, 1f, 0L), StrokePoint(28f, 16f, 1f, 10L)),
            color = Color.BLUE,
            alphaMultiplier = 1f,
            strokeWidth = 4f,
            renderGroupCount = { 2 },
            outlinePathForGroup = { index ->
                requestedGroups += 1
                if (index == 0) firstPath else secondPath
            },
            drawPath = { _, paint -> drawCalls += paint.toDrawCall() },
        )

        assertTrue(drewOutlines)
        assertEquals(2, requestedGroups)
        assertEquals(
            listOf(
                DrawCall(Paint.Style.FILL, Color.BLUE, 255, 0f),
                DrawCall(Paint.Style.FILL, Color.BLUE, 255, 0f),
            ),
            drawCalls,
        )
    }

    private fun triangle(left: Float, top: Float): Path {
        return Path().apply {
            moveTo(left, top)
            lineTo(left + 8f, top)
            lineTo(left, top + 8f)
            close()
        }
    }

    private fun Paint.toDrawCall(): DrawCall {
        return DrawCall(style = style, color = color, alpha = alpha, strokeWidth = strokeWidth)
    }

    private data class DrawCall(
        val style: Paint.Style,
        val color: Int,
        val alpha: Int,
        val strokeWidth: Float,
    )

    @Test
    fun cachedMeshIsSkippedForHardwareAcceleratedSelectionOverlay() {
        assertFalse(StrokePreviewRenderer.shouldDrawCachedMesh(isHardwareAccelerated = true))
        assertTrue(StrokePreviewRenderer.shouldDrawCachedMesh(isHardwareAccelerated = false))
    }
}
