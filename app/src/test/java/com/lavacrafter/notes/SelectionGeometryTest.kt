package com.lavacrafter.notes

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.data.ImageObjectData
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
    fun pageLocalStrokeTransformRebasesCoordinatesWhenMovedToAnotherPage() {
        val sourcePage = RectF(0f, 100f, 800f, 1_100f)
        val targetPage = RectF(0f, 1_200f, 800f, 2_200f)
        val stroke = testStroke(
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            pageIndex = 0,
            bounds = RectF(10f, 20f, 30f, 40f),
        ).copy(pageId = 10L)
        val matrix = Matrix().apply { setTranslate(0f, 1_100f) }

        val transformedPoints = requireNotNull(
            transformStrokePointsToTargetSpace(
                stroke = stroke,
                matrix = matrix,
                sourcePageRect = sourcePage,
                targetPageRect = targetPage,
            )
        )

        assertEquals(20f, transformedPoints.first().y, 0.001f)
        assertEquals(40f, transformedPoints.last().y, 0.001f)
        assertEquals(1_220f, transformedPoints.first().y + targetPage.top, 0.001f)
        assertEquals(1_240f, transformedPoints.last().y + targetPage.top, 0.001f)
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

    @Test
    fun imageSupportsEdgeResizeAndRotationHandles() {
        assertTrue(isImageTransformHandle(SelectionHandle.LEFT_CENTER))
        assertTrue(isImageTransformHandle(SelectionHandle.TOP_CENTER))
        assertTrue(isImageTransformHandle(SelectionHandle.ROTATE))
    }

    @Test
    fun imageTransformPersistsRotationAndIndependentEdgeScale() {
        val image = ImageObjectData(
            id = 1L,
            pageIndex = 0,
            sourcePath = "images/a.webp",
            xOnPage = 100f,
            yOnPage = 200f,
            width = 120f,
            height = 80f,
        )

        val transformed = transformImageObject(
            imageObject = image,
            startBounds = SelectionBounds(100f, 200f, 220f, 280f),
            transform = SelectionTransform(scaleX = 1.5f, scaleY = 0.5f, rotationDegrees = 30f),
            pageLayout = null,
        )

        assertEquals(180f, transformed.width, 0.001f)
        assertEquals(40f, transformed.height, 0.001f)
        assertEquals(30f, transformed.rotationDegrees, 0.001f)
    }

    @Test
    fun lassoIntersectsRotatedImagePolygon() {
        val image = ImageObjectData(
            id = 1L,
            pageIndex = 0,
            sourcePath = "images/a.webp",
            xOnPage = 100f,
            yOnPage = 100f,
            width = 100f,
            height = 60f,
            rotationDegrees = 45f,
        )
        val lasso = listOf(
            Offset(80f, 70f), Offset(220f, 70f), Offset(220f, 190f), Offset(80f, 190f),
        )

        assertTrue(lassoIntersectsPolygon(lasso, imageObjectDocumentPolygon(image, null)))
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
