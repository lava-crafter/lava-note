// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MathEmbedRenderingTest {
    @Test
    fun directMathPointKeepsItsOriginalPositionAndRadius() {
        val widget = MathWidget(
            id = 3L,
            bounds = RectF(0f, 0f, 100f, 100f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            geoObjects = listOf(GeoObject.Point(50.0, 50.0, radius = 12f)),
            gridVisible = false,
            axisVisible = false,
        )
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            MathWidgetRenderer().drawBody(Canvas(bitmap), widget, zoom = 1f)
            assertEquals(Color.BLACK, bitmap.getPixel(50, 50))
            assertEquals(Color.WHITE, bitmap.getPixel(50, 30))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun rotatedWidgetDrawsPointOutsideItsUnrotatedBounds() {
        val widget = MathWidget(
            id = 4L,
            bounds = RectF(100f, 100f, 200f, 200f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            rotationDegrees = 45f,
            geoObjects = listOf(GeoObject.Point(5.0, 5.0, radius = 8f)),
            gridVisible = false,
            axisVisible = false,
            backgroundColor = Color.TRANSPARENT,
        )
        val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            MathWidgetRenderer().drawBody(Canvas(bitmap), widget, zoom = 1f)

            assertEquals(Color.BLACK, bitmap.getPixel(150, 86))
            assertEquals(Color.WHITE, bitmap.getPixel(150, 70))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun twoRegionsFromSameWorkspacePageKeepPointSizeWhenOneViewportIsVeryWide() {
        val points = listOf(
            GeoObject.Point(5.0, 5.0, radius = 12f),
            GeoObject.Point(500.0, 5.0, radius = 12f),
        )
        val square = embed(1L, RectF(0f, 0f, 100f, 100f), RectF(0f, 0f, 10f, 10f), points)
        val wide = embed(2L, RectF(200f, 0f, 300f, 100f), RectF(0f, 0f, 1000f, 10f), points)
        val bitmap = Bitmap.createBitmap(320, 120, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val renderer = MathWidgetRenderer()
            renderer.drawBody(canvas, square, zoom = 1f)
            renderer.drawBody(canvas, wide, zoom = 1f)

            assertEquals(Color.BLACK, bitmap.getPixel(50, 50))
            assertEquals(Color.BLACK, bitmap.getPixel(250, 50))
            // A coordinate point must be a small dot in both embeds, not a 100px-tall blob.
            assertEquals(Color.WHITE, bitmap.getPixel(250, 15))
        } finally {
            bitmap.recycle()
        }
    }

    private fun embed(id: Long, bounds: RectF, viewport: RectF, points: List<GeoObject.Point>) = MathWidget(
        id = id,
        bounds = bounds,
        contentViewport = viewport,
        geoObjects = points,
        gridVisible = false,
        axisVisible = false,
        interactionMode = MathWidgetInteractionMode.EMBED,
        storageRole = MathWidgetStorageRole.EMBED,
        workspaceId = 1L,
        workspacePageId = 1L,
    )
}
