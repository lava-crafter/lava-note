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
}
