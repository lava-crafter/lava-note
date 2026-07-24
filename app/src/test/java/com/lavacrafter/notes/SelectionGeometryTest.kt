package com.lavacrafter.notes

import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectionGeometryTest {
    @Test
    fun pageLocalStrokeIntersectsDocumentLassoWhenPageRectProvided() {
        val pageRect = RectF(91f, 15_040_364f, 703f, 15_041_156f)
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            pageIndex = 18119,
            bounds = RectF(20f, 30f, 60f, 70f),
            points = listOf(
                StrokePoint(20f, 30f, 1f, 0L),
                StrokePoint(40f, 50f, 1f, 8L),
                StrokePoint(60f, 70f, 1f, 16L),
            ),
        )

        val lassoPoints = listOf(
            Offset(100f, 15_040_380f),
            Offset(170f, 15_040_450f),
        )

        assertTrue(strokeIntersectsLasso(stroke, lassoPoints, pageRect))
    }

    @Test
    fun pageLocalSelectionBoundsTranslateIntoDocumentSpace() {
        val pageRect = RectF(91f, 15_040_364f, 703f, 15_041_156f)
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            pageIndex = 18119,
            bounds = RectF(20f, 30f, 60f, 70f),
        )

        val bounds = requireNotNull(selectionBoundsFromStrokes(listOf(stroke)) { pageRect })

        assertEquals(111f, bounds.left, 0.001f)
        assertEquals(15_040_394f, bounds.top, 0.001f)
        assertEquals(151f, bounds.right, 0.001f)
        assertEquals(15_040_434f, bounds.bottom, 0.001f)
    }

    @Test
    fun overlayAnchorIsConstrainedInsideViewport() {
        val constrained = constrainOverlayToViewport(
            anchor = Offset(980f, 760f),
            overlayWidth = 240f,
            overlayHeight = 96f,
            viewportWidth = 1_000f,
            viewportHeight = 800f,
            margin = 8f,
        )

        assertEquals(752f, constrained.x, 0.001f)
        assertEquals(696f, constrained.y, 0.001f)
    }

    @Test
    fun overlayAnchorKeepsMarginWhenAnchorIsOutsideTopLeft() {
        val constrained = constrainOverlayToViewport(
            anchor = Offset(-40f, -20f),
            overlayWidth = 180f,
            overlayHeight = 80f,
            viewportWidth = 1_000f,
            viewportHeight = 800f,
            margin = 8f,
        )

        assertEquals(8f, constrained.x, 0.001f)
        assertEquals(8f, constrained.y, 0.001f)
    }

    @Test
    fun selectedImageBodyClaimsViewportGestureStart() {
        val viewport = com.lavacrafter.notes.model.CanvasViewportTransform(
            scale = 2f,
            offsetX = -100f,
            offsetY = -200f,
        )
        val bounds = SelectionBounds(left = 100f, top = 150f, right = 300f, bottom = 350f)
        val screenCenter = viewport.documentToScreen(Offset(200f, 250f))

        assertTrue(
            isSelectionInteractionHit(
                screenPoint = screenCenter,
                bounds = bounds,
                transform = SelectionTransform(),
                viewportTransform = viewport,
                touchRadiusPx = 48f,
            )
        )
    }

    private fun testStroke(
        coordinateSpace: StrokeCoordinateSpace,
        pageIndex: Int,
        bounds: RectF,
        points: List<StrokePoint> = listOf(
            StrokePoint(bounds.left, bounds.top, 1f, 0L),
            StrokePoint(bounds.right, bounds.bottom, 1f, 10L),
        ),
    ): Stroke {
        return Stroke(
            id = 42,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = RectF(bounds),
            points = points,
            pageIndex = pageIndex,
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
