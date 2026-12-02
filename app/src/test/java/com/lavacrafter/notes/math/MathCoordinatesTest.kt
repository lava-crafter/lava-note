// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** P7-B2: a math page's coordinate system (steps, labels, rectangular and polar grids). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MathCoordinatesTest {
    private fun calc(value: MathValueNode?, approx: Double, status: MathCalculationStatus = MathCalculationStatus.EXACT) =
        MathCalculation(1, "0".repeat(64), "fixture", status, value, approx.toString(), 53)
    private fun int(n: Long) = MathValueNode(MathValueKind.INTEGER, "$n")
    private fun rat(n: Long, d: Long) = MathValueNode(MathValueKind.RATIONAL, "$n", "$d")
    private val pi = MathValueNode(MathValueKind.SYMBOL, "Pi")
    private fun times(vararg a: MathValueNode) = MathValueNode(MathValueKind.APPLY, operator = MathOperator.TIMES, arguments = a.toList())

    @Test fun stepsAreReadFromThePluginsExactValueAndLabelledAsTyped() {
        val two = MathStep.from("2", calc(int(2), 2.0))!!
        assertEquals(listOf("-2", "2", "4"), listOf(-1L, 1, 2).map(two::label))
        val third = MathStep.from("1/3", calc(rat(1, 3), 1.0 / 3))!!
        assertEquals(listOf("1/3", "2/3", "1", "4/3"), (1L..4).map(third::label))
        val halfPi = MathStep.from("\\pi/2", calc(times(rat(1, 2), pi), Math.PI / 2))!!
        assertEquals(MathStepKind.PI, halfPi.kind)
        assertEquals(listOf("-π/2", "π/2", "π", "3π/2", "2π"), listOf(-1L, 1, 2, 3, 4).map(halfPi::label))
        assertEquals(listOf("π", "2π", "-π"), listOf(1L, 2, -1).map(MathStep.from("pi", calc(pi, Math.PI))!!::label))
        assertEquals(listOf("π/6", "π/3"), listOf(1L, 2).map(MathStep.from("2pi/12", calc(times(pi, rat(1, 6)), Math.PI / 6))!!::label))
        // Irrational or approximate steps are labelled in decimals.
        val root = MathStep.from("sqrt(2)", calc(MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT, arguments = listOf(int(2))), Math.sqrt(2.0)))!!
        assertEquals(MathStepKind.DECIMAL, root.kind)
        val quarter = MathStep.from("0.25", calc(MathValueNode(MathValueKind.DECIMAL, "0.25"), .25, MathCalculationStatus.APPROXIMATE))!!
        assertEquals(listOf("0.25", "0.5", "1"), listOf(1L, 2, 4).map(quarter::label))
        // Not a usable step.
        assertNull(MathStep.from("0", calc(int(0), 0.0)))
        assertNull(MathStep.from("-1", calc(int(-1), -1.0)))
        assertNull(MathStep.from("1/0", MathCalculation(1, "0".repeat(64), "fixture", MathCalculationStatus.UNDEFINED, null)))
    }

    @Test fun automaticStepsAreOneTwoOrFiveTimesAPowerOfTen() {
        assertEquals(1.0, MathStep.automatic(100.0).value, 0.0)
        assertEquals(10.0, MathStep.automatic(10.0).value, 0.0)
        assertEquals(5.0, MathStep.automatic(30.0).value, 0.0)
        assertEquals(.1, MathStep.automatic(1000.0).value, 1e-12)
        assertEquals(listOf("0.1", "0.2", "1"), listOf(1L, 2, 10).map(MathStep.automatic(1000.0)::label))
        assertEquals("400", MathStep.automatic(.5).label(2))
    }

    private fun render(settings: MathCoordinateSettings?, pxPerUnit: Float = 40f): Pair<Bitmap, List<MathCoordinateGrid.Label>> {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val canvas = Canvas(bitmap)
        // Math (−5..5)² onto 400px, y up.
        canvas.concat(Matrix().apply { setValues(floatArrayOf(pxPerUnit, 0f, 200f, 0f, -pxPerUnit, 200f, 0f, 0f, 1f)) })
        val half = 200f / pxPerUnit
        val labels = MathCoordinateGrid().draw(canvas, settings, RectF(-half, -half, half, half), { it.length * 7f })
        return bitmap to labels
    }

    @Test fun rectangularGridsPlaceLinesAndLabelsAtTheSteps() {
        val halfPi = MathStep("\\pi/2", Math.PI / 2, MathStepKind.PI, 1, 2)
        val (bitmap, labels) = render(MathCoordinateSettings(xStep = halfPi, yStep = MathStep("1", 1.0, MathStepKind.RATIONAL, 1, 1)))
        val x = labels.filter { it.place == MathCoordinateGrid.Place.BELOW_X_AXIS }.map { it.text }
        assertEquals(listOf("-3π/2", "-π", "-π/2", "π/2", "π", "3π/2"), x)
        assertEquals(listOf("-5", "-4", "-3", "-2", "-1", "1", "2", "3", "4", "5"), labels.filter { it.place == MathCoordinateGrid.Place.LEFT_OF_Y_AXIS }.map { it.text })
        // A major line at x = π/2 (200 + 40·π/2 ≈ 263px); minor lines every π/8 (≈15.7px), clear between them.
        val at = (200 + 40 * Math.PI / 2).toInt()
        assertTrue(Color.red(bitmap.getPixel(at, 50)) < 250)
        assertTrue(Color.red(bitmap.getPixel((200 + 40 * 5 * Math.PI / 8).toInt(), 50)) < 255)
        assertTrue(Color.red(bitmap.getPixel(at + 8, 50)) >= 250)
        // Default settings: automatic steps (1 unit at 40px is under 72px: every 2).
        val auto = render(null).second.filter { it.place == MathCoordinateGrid.Place.BELOW_X_AXIS }.map { it.text }
        assertEquals(listOf("-4", "-2", "2", "4"), auto)
    }

    @Test fun polarGridsDrawCirclesAndRadialLinesWithAngleLabels() {
        val (bitmap, labels) = render(MathCoordinateSettings(polar = true, xStep = MathStep("1", 1.0, MathStepKind.RATIONAL, 1, 1),
            angleStep = MathStep("\\pi/6", Math.PI / 6, MathStepKind.PI, 1, 6)))
        assertEquals(listOf("1", "2", "3", "4", "5"), labels.filter { it.place == MathCoordinateGrid.Place.BELOW_X_AXIS }.map { it.text }.take(5))
        val angles = labels.filter { it.place == MathCoordinateGrid.Place.ANGLE }.map { it.text }
        assertTrue(angles.toString(), angles.containsAll(listOf("π/6", "π/3", "π/2", "π", "3π/2")))
        // A circle of radius 2 crosses the 45° diagonal at 2/√2 units; the gap between circles is clear.
        val r2 = (200 + 40 * 2 / Math.sqrt(2.0)).toInt(); val between = (200 + 40 * 2.5 / Math.sqrt(2.0)).toInt()
        assertTrue(Color.red(bitmap.getPixel(r2, 400 - r2)) < 250)
        assertTrue(Color.red(bitmap.getPixel(between, 400 - between)) >= 250)
    }

    /** Pages saved before P7-B2 have no coordinate field: they read as the default. */
    @OptIn(ExperimentalSerializationApi::class)
    @Test fun pagesWithoutCoordinatesDecodeAsTheDefault() {
        val old = OldPage(7, 1, 0, null, 10, 20)
        val decoded = ProtoBuf.decodeFromByteArray(com.lavacrafter.notes.data.MathWorkspacePageData.serializer(),
            ProtoBuf.encodeToByteArray(OldPage.serializer(), old))
        assertNull(decoded.coordinates)
        val saved = decoded.copy(coordinates = MathCoordinateSettings(polar = true, angleStep = MathCoordinateSettings.AutomaticAngle))
        assertEquals(saved, ProtoBuf.decodeFromByteArray(com.lavacrafter.notes.data.MathWorkspacePageData.serializer(),
            ProtoBuf.encodeToByteArray(com.lavacrafter.notes.data.MathWorkspacePageData.serializer(), saved)))
    }

    @Serializable
    private data class OldPage(val workspacePageId: Long, val workspaceId: Long, val orderIndex: Int, val name: String? = null,
        val createdAt: Long, val updatedAt: Long)
}
