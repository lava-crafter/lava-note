// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MathComputedGeometryTest {
    private fun widget() = MathWidget(id = 1, bounds = RectF(20f, 20f, 220f, 220f),
        contentViewport = RectF(-1f, -1f, 1f, 1f), storageRole = MathWidgetStorageRole.EMBED,
        gridVisible = false, axisVisible = false, showMeasurements = false,
        geoObjects = listOf(GeoObject.FunctionGraph("must_not_be_evaluated")))

    @Test fun explicitBreakHasNeitherDrawnNorHittableBridge() {
        val geometry = MathComputedGeometry(listOf(MathCurvePoint(-1.0, -.5, false), MathCurvePoint(-.2, -.5, true),
            MathCurvePoint(.2, .5, false), MathCurvePoint(1.0, .5, true)))
        val widget = widget()
        val bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        try {
            MathWidgetRenderer(computedContent = mapOf(1L to MathComputedContent(geometry)))
                .drawBody(Canvas(bitmap), widget, 1f)
            assertEquals(Color.WHITE, bitmap.getPixel(120, 120))
            assertFalse(geometry.hitTest(widget, 120f, 120f, 3f))
            assertTrue(geometry.hitTest(widget, 70f, 170f, 3f))
            assertTrue(Color.blue(bitmap.getPixel(70, 170)) > Color.red(bitmap.getPixel(70, 170)))
        } finally { bitmap.recycle() }
    }

    @Test fun geometryAndHitTestFollowPlacementRotationAndClipping() {
        val geometry = MathComputedGeometry(listOf(MathCurvePoint(-1.0, 0.0, false), MathCurvePoint(1.0, 0.0, true)))
        val rotated = widget().copy(rotationDegrees = 90f)
        val bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        try {
            MathWidgetRenderer(computedContent = mapOf(1L to MathComputedContent(geometry)))
                .drawBody(Canvas(bitmap), rotated, 1f)
            assertTrue(geometry.hitTest(rotated, 120f, 70f, 3f))
            assertFalse(geometry.hitTest(rotated, 70f, 120f, 3f))
            assertFalse(geometry.hitTest(rotated, 120f, 0f, 100f))
            val pixel = bitmap.getPixel(120, 70)
            assertTrue(Color.blue(pixel) > Color.red(pixel))
        } finally { bitmap.recycle() }
    }

    @Test fun pendingComputedInputDoesNotFallBackToHostExpressionEvaluator() {
        val widget = widget().copy(geoObjects = listOf(GeoObject.FunctionGraph("0", color = Color.RED)))
        val bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        try {
            MathWidgetRenderer(computedContent = mapOf(1L to MathComputedContent(null)))
                .drawBody(Canvas(bitmap), widget, 1f)
            assertEquals(Color.WHITE, bitmap.getPixel(120, 120))
        } finally { bitmap.recycle() }
    }
    /** Records the segments drawn, under a 10 px/unit canvas whose clip (0..40, −20..20) covers the geometry. */
    private class RecordingCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        val drawn = mutableListOf<Float>()
        init { scale(10f, 10f); translate(0f, 20f) }
        override fun drawLines(pts: FloatArray, offset: Int, count: Int, paint: android.graphics.Paint) { for (i in offset until offset + count) drawn += pts[i] }
    }

    @Test fun pixelColumnsKeepTheirEntryExtremesAndExitOnly() {
        // A zigzag 100 times denser than the pixels (10 vertices per pixel column), then a sparse parabola.
        val zigzag = (0..1000).map { MathCurvePoint(it * .01, if (it % 2 == 0) -1.0 + it * 1e-4 else 1.0 - it * 1e-4, it > 0) }
        val parabola = (0..20).map { MathCurvePoint(12.0 + it, (it * it) / 40.0, it > 0) }
        val geometry = MathComputedGeometry(zigzag + parabola)
        val canvas = RecordingCanvas(Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888))
        geometry.draw(canvas, android.graphics.Paint().apply { strokeWidth = .2f })
        val segments = canvas.drawn.chunked(4)
        val inputVertices = (zigzag + parabola).map { it.x.toFloat() to it.y.toFloat() }.toSet()
        // Every drawn vertex is an input vertex, consecutive segments join, and the zigzag shrank.
        assertTrue(segments.all { (x0, y0, x1, y1) -> (x0 to y0) in inputVertices && (x1 to y1) in inputVertices })
        assertTrue(segments.zipWithNext().all { (a, b) -> (a[2] == b[0] && a[3] == b[1]) || b[0] == 12f })
        val zigzagSegments = segments.filter { it[2] <= 10f }
        assertTrue("${zigzagSegments.size}", zigzagSegments.size in 100..400)
        // Each pixel column still spans what the zigzag covered there.
        for (column in 0 until 100) {
            fun columnOf(x: Float) = kotlin.math.floor(x / .1f).toInt()
            val inColumn = zigzag.filter { columnOf(it.x.toFloat()) == column }
            if (inColumn.isEmpty()) continue
            val drawnYs = zigzagSegments.flatMap { listOf(it[0] to it[1], it[2] to it[3]) }.filter { columnOf(it.first) == column }.map { it.second }
            assertEquals(inColumn.minOf { it.y }.toFloat(), drawnYs.min(), 0f)
            assertEquals(inColumn.maxOf { it.y }.toFloat(), drawnYs.max(), 0f)
        }
        // The parabola is sparser than the pixels: drawn as it is.
        assertEquals(20, segments.count { it[0] >= 12f })
    }
}
