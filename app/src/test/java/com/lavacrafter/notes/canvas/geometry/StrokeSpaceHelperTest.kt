// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StrokeSpaceHelperTest {
    @Test
    fun documentGlobalBoundsStayInDocumentSpace() {
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(100f, 200f, 140f, 260f),
        )

        val resolved = StrokeSpaceHelper.strokeBoundsInDocument(stroke, RectF(500f, 700f, 900f, 1200f))

        requireNotNull(resolved)
        assertEquals(100f, resolved.left, 0.001f)
        assertEquals(200f, resolved.top, 0.001f)
        assertEquals(140f, resolved.right, 0.001f)
        assertEquals(260f, resolved.bottom, 0.001f)
    }

    @Test
    fun pageLocalBoundsTranslateIntoDocumentSpace() {
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(20f, 30f, 80f, 120f),
        )
        val pageRect = RectF(400f, 600f, 1000f, 1400f)

        val resolved = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRect)

        requireNotNull(resolved)
        assertEquals(420f, resolved.left, 0.001f)
        assertEquals(630f, resolved.top, 0.001f)
        assertEquals(480f, resolved.right, 0.001f)
        assertEquals(720f, resolved.bottom, 0.001f)
    }

    @Test
    fun documentPointConvertsToPageLocalStrokeSpace() {
        val stroke = testStroke(coordinateSpace = StrokeCoordinateSpace.PageLocal)
        val point = StrokeSpaceHelper.documentPointToStrokeSpace(
            x = 470f,
            y = 910f,
            stroke = stroke,
            pageRect = RectF(400f, 800f, 1000f, 1600f),
        )

        requireNotNull(point)
        assertEquals(70f, point.x, 0.001f)
        assertEquals(110f, point.y, 0.001f)
    }

    @Test
    fun missingPageRectReturnsNullForPageLocalStroke() {
        val stroke = testStroke(coordinateSpace = StrokeCoordinateSpace.PageLocal)

        assertNull(StrokeSpaceHelper.strokeBoundsInDocument(stroke, null))
        assertNull(StrokeSpaceHelper.documentPointToStrokeSpace(1f, 2f, stroke, null))
    }

    @Test
    fun pageLocalScreenMatrixSupportsTileLocalOriginWithoutChangingScreenBounds() {
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(20f, 30f, 80f, 120f),
        )
        val pageRect = RectF(0f, 16_800_000f, 1200f, 16_801_000f)
        val viewport = CanvasViewportTransform(
            scale = 3.4f,
            offsetX = -340f,
            offsetY = -57_120_000f,
        )

        val directMatrix = StrokeSpaceHelper.pageLocalToScreenMatrix(
            pageRect = pageRect,
            viewportTransform = viewport,
        )
        val tileLocalScreenBounds = StrokeSpaceHelper.strokeBoundsInScreen(
            stroke = stroke,
            pageRect = pageRect,
            viewportTransform = CanvasViewportTransform(scale = 3.4f, offsetX = 0f, offsetY = 0f),
            localDocumentOriginX = pageRect.left.toDouble(),
            localDocumentOriginY = pageRect.top.toDouble(),
        )

        requireNotNull(tileLocalScreenBounds)
        val matrixValues = FloatArray(9)
        directMatrix.getValues(matrixValues)
        assertTrue(abs(matrixValues[2]) < 2_000f)
        assertTrue(abs(matrixValues[5]) < 2_000f)
        assertEquals(68f, tileLocalScreenBounds.left, 0.001f)
        assertEquals(102f, tileLocalScreenBounds.top, 0.001f)
        assertEquals(272f, tileLocalScreenBounds.right, 0.001f)
        assertEquals(408f, tileLocalScreenBounds.bottom, 0.001f)
    }

    @Test
    fun inflatedDocumentBoundsIncludeBrushPadding() {
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(20f, 30f, 80f, 120f),
        ).copy(
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 5f),
        )

        val inflated = StrokeSpaceHelper.inflatedStrokeBoundsInDocument(
            stroke = stroke,
            pageRect = RectF(400f, 600f, 1000f, 1400f),
        )

        requireNotNull(inflated)
        assertEquals(410f, inflated.left, 0.001f)
        assertEquals(620f, inflated.top, 0.001f)
        assertEquals(490f, inflated.right, 0.001f)
        assertEquals(730f, inflated.bottom, 0.001f)
    }

    private fun testStroke(
        coordinateSpace: StrokeCoordinateSpace,
        bounds: RectF? = RectF(0f, 0f, 1f, 1f),
    ): Stroke {
        return Stroke(
            id = 11,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = bounds,
            points = listOf(StrokePoint(0f, 0f, 1f, 0L)),
            pageIndex = 3,
            coordinateSpace = coordinateSpace,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
