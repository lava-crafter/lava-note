// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.lavacrafter.notes.data.math.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** PDF and cold preview draw the labels the screen overlay shows, with exact text when valid. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MathExportLabelsTest {
    private class RecordingCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        val texts = mutableListOf<String>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { texts += text; super.drawText(text, x, y, paint) }
    }

    private fun exact(value: MathValueNode, approx: Double) =
        MathCalculation(1, "a".repeat(64), "engine", MathCalculationStatus.EXACT, value, approx.toString(), 53)
    private fun int(n: Int) = MathValueNode(MathValueKind.INTEGER, n.toString())
    private fun meta(vararg values: Pair<String, Pair<Double, MathValueNode>>) = MathObjectMetadata("id",
        derivedValues = values.associate { (key, v) -> key to MathDerivedValue.of(v.first, exact(v.second, v.first)) })

    private val pi = Math.PI
    private val radius = Math.sqrt(8.0)
    private fun widget(mode: MathMeasurementDisplayMode) = MathWidget(id = 1, bounds = RectF(0f, 0f, 400f, 400f),
        contentViewport = RectF(-4f, -4f, 4f, 4f), measurementDisplayMode = mode, label = "W",
        geoObjects = listOf(
            GeoObject.Point(0.5, pi, metadata = meta("x" to (0.5 to MathValueNode(MathValueKind.RATIONAL, "1", "2")),
                "y" to (pi to MathValueNode(MathValueKind.SYMBOL, "Pi")))),
            GeoObject.LineSegment(0.0, 0.0, 1.0, 1.0, label = "L"),
            GeoObject.Circle(0.0, 0.0, radius, metadata = meta("radius" to (radius to MathValueNode(MathValueKind.APPLY,
                operator = MathOperator.TIMES, arguments = listOf(int(2), MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT, arguments = listOf(int(2))))))))
        ))

    private fun drawn(widget: MathWidget, documentLabels: Boolean): List<String> {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        try {
            val canvas = RecordingCanvas(bitmap)
            canvas.drawMathWidget(widget, RectF(0f, 0f, 400f, 400f), 1f, MathWidgetRenderer(), showDocumentLabels = documentLabels)
            return canvas.texts
        } finally { bitmap.recycle() }
    }

    @Test fun alwaysOnWidgetsExportExactAndMarkedApproximateLabels() {
        val texts = drawn(widget(MathMeasurementDisplayMode.ALWAYS_ON), documentLabels = true)
        val places = MathRenderConfig.Default.decimalPlaces
        assertTrue(texts.toString(), "(1/2, π)" in texts)
        assertTrue(texts.toString(), "(r=2√2)" in texts)
        assertTrue(texts.toString(), "(L, ${approximateLabelText(Math.sqrt(2.0), places)})" in texts)
        assertTrue(texts.toString(), texts.any { it.startsWith("(L, ≈1.41") })
    }

    @Test fun hoverAndOffWidgetsAndLiveCanvasDrawNoLabels() {
        assertTrue(drawn(widget(MathMeasurementDisplayMode.HOVER_TAP_ONLY), documentLabels = true).isEmpty())
        assertTrue(drawn(widget(MathMeasurementDisplayMode.OFF), documentLabels = true).isEmpty())
        // The screen overlay draws live labels itself; the shared renderer adds none there.
        assertTrue(drawn(widget(MathMeasurementDisplayMode.ALWAYS_ON), documentLabels = false).isEmpty())
    }

    @Test fun invalidatedExactValueFallsBackToMarkedDecimal() {
        val moved = widget(MathMeasurementDisplayMode.ALWAYS_ON).let { w ->
            w.copy(geoObjects = w.geoObjects.map { if (it is GeoObject.Circle) it.copy(radius = 3.0) else it })
        }
        val texts = drawn(moved, documentLabels = true)
        assertTrue(texts.toString(), "(r=3)" in texts)
        assertFalse(texts.toString(), texts.any { "2√2" in it })
    }
}
