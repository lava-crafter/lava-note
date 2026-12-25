// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
    fun selectionMenuAnchorContainsTheRaisedRotationHandleAndFrame() {
        val viewport = com.lavacrafter.notes.model.CanvasViewportTransform(
            scale = 2f,
            offsetX = 0f,
            offsetY = 0f,
        )
        val bounds = SelectionBounds(left = 100f, top = 150f, right = 300f, bottom = 350f)

        val anchor = requireNotNull(selectionMenuAnchorForBounds(bounds, SelectionTransform(), viewport))
        val rotation = selectionHandlePositions(
            bounds,
            SelectionTransform(),
            SELECTION_ROTATION_HANDLE_OFFSET_PX / viewport.safeScale,
        ).rotation

        assertEquals(viewport.documentToScreen(rotation).x, anchor.centerX, 0.001f)
        assertEquals(viewport.documentToScreen(rotation).y, anchor.top, 0.001f)
        assertEquals(
            SELECTION_ROTATION_HANDLE_OFFSET_PX,
            viewport.documentToScreen(Offset(bounds.centerX, bounds.top)).y - anchor.top,
            0.001f,
        )
    }

    @Test
    fun selectionMenuAnchorContainsRotationHandleBelowAHalfTurnFrame() {
        val viewport = com.lavacrafter.notes.model.CanvasViewportTransform(2f, 0f, 0f)
        val bounds = SelectionBounds(left = 100f, top = 150f, right = 300f, bottom = 350f)
        val transform = SelectionTransform(rotationDegrees = 180f)
        val anchor = requireNotNull(selectionMenuAnchorForBounds(bounds, transform, viewport))
        val positions = selectionHandlePositions(
            bounds,
            transform,
            SELECTION_ROTATION_HANDLE_OFFSET_PX / viewport.safeScale,
        )

        assertEquals(viewport.documentToScreen(positions.rotation).y, anchor.bottom, 0.001f)
        assertTrue(anchor.top <= viewport.documentToScreen(positions.bottomCenter).y)
    }

    @Test
    fun selectionMenuMovesBelowChromeWhenTopSpaceIsUnavailable() {
        val anchor = SelectionMenuAnchor(left = 80f, top = 20f, right = 240f, bottom = 180f)
        val offset = selectionMenuOffset(
            anchor = anchor,
            overlayWidth = 160f,
            overlayHeight = 50f,
            viewportWidth = 320f,
            viewportHeight = 300f,
            margin = 8f,
            gap = 12f,
        )

        assertEquals(80f, offset.x, 0.001f)
        assertEquals(192f, offset.y, 0.001f)
    }

    @Test
    fun raisedRotationHandleRemainsHitTestable() {
        val bounds = SelectionBounds(left = 100f, top = 150f, right = 300f, bottom = 350f)
        val rotationPoint = selectionHandlePositions(
            bounds,
            SelectionTransform(),
            SELECTION_ROTATION_HANDLE_OFFSET_PX,
        ).rotation

        assertEquals(
            SelectionHandle.ROTATE,
            hitTestSelectionTouchHandle(
                point = rotationPoint,
                bounds = bounds,
                transform = SelectionTransform(),
                // Mirrors a 3.75-density device where the former ordering let the
                // 48dp top-edge target steal the rotation handle hit.
                cornerRadius = 180f,
                edgeRadius = 104.4f,
                rotationRadius = 86.4f,
                rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX,
            ),
        )
    }

    @Test
    fun rotationHandleDragComputesQuarterTurnWithoutScaling() {
        val bounds = SelectionBounds(left = 100f, top = 150f, right = 300f, bottom = 350f)
        val start = SelectionGestureStart(
            handle = SelectionHandle.ROTATE,
            pointerCanvas = Offset(bounds.centerX, bounds.top - SELECTION_ROTATION_HANDLE_OFFSET_PX),
            bounds = bounds,
            transform = SelectionTransform(),
        )

        val transform = computeSelectionTransform(
            start,
            Offset(bounds.right + SELECTION_ROTATION_HANDLE_OFFSET_PX, bounds.centerY),
        )

        assertEquals(90f, transform.rotationDegrees, 0.001f)
        assertEquals(1f, transform.scaleX, 0.001f)
        assertEquals(1f, transform.scaleY, 0.001f)
    }

    @Test
    fun committedImageFrameKeepsItsRotationWhenNextGestureBeginsOrCancels() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 220f, bottom = 280f)
        val controller = SelectionController()
        controller.setSelection(bounds, SelectionTransform(rotationDegrees = 90f))

        val rightHandle = selectionHandlePositions(
            bounds,
            controller.transform,
            SELECTION_ROTATION_HANDLE_OFFSET_PX,
        ).rightCenter
        controller.beginTransform(SelectionHandle.RIGHT_CENTER, rightHandle)

        assertEquals(90f, controller.transform.rotationDegrees, 0.001f)
        assertEquals(90f, requireNotNull(controller.gestureStart).transform.rotationDegrees, 0.001f)

        controller.cancelTransform()
        assertEquals(90f, controller.transform.rotationDegrees, 0.001f)
    }

    @Test
    fun edgeResizeAfterRotationUsesRotatedLocalAxisWithoutAddingRotationAgain() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 220f, bottom = 280f)
        val frameTransform = SelectionTransform(rotationDegrees = 90f)
        val rightHandle = selectionHandlePositions(
            bounds,
            frameTransform,
            SELECTION_ROTATION_HANDLE_OFFSET_PX,
        ).rightCenter
        val start = SelectionGestureStart(
            handle = SelectionHandle.RIGHT_CENTER,
            pointerCanvas = rightHandle,
            bounds = bounds,
            transform = frameTransform,
        )

        val overlayTransform = computeSelectionTransform(
            start,
            Offset(rightHandle.x, rightHandle.y + 60f),
        )
        val contentTransform = selectionContentTransform(overlayTransform, start.transform)
        val image = ImageObjectData(
            id = 1L,
            pageIndex = 0,
            sourcePath = "images/rotated.webp",
            xOnPage = bounds.left,
            yOnPage = bounds.top,
            width = bounds.width,
            height = bounds.height,
            rotationDegrees = 90f,
        )
        val resized = transformImageObject(image, bounds, contentTransform, pageLayout = null)

        assertEquals(90f, overlayTransform.rotationDegrees, 0.001f)
        assertEquals(1.5f, overlayTransform.scaleX, 0.001f)
        assertEquals(1f, overlayTransform.scaleY, 0.001f)
        assertEquals(180f, resized.width, 0.001f)
        assertEquals(80f, resized.height, 0.001f)
        assertEquals(90f, resized.rotationDegrees, 0.001f)
        assertEquals(bounds.centerX, resized.xOnPage + resized.width * 0.5f, 0.001f)
        assertEquals(bounds.centerY + 30f, resized.yOnPage + resized.height * 0.5f, 0.001f)
    }

    @Test
    fun previewDeltaMapsAnAlreadyRotatedFrameToItsLocallyScaledFrame() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 220f, bottom = 280f)
        val base = SelectionTransform(rotationDegrees = 90f)
        val target = SelectionTransform(
            translationY = 30f,
            scaleX = 1.5f,
            rotationDegrees = 90f,
        )
        val baseRight = selectionHandlePositions(bounds, base, SELECTION_ROTATION_HANDLE_OFFSET_PX).rightCenter
        val expectedRight = selectionHandlePositions(bounds, target, SELECTION_ROTATION_HANDLE_OFFSET_PX).rightCenter
        val point = floatArrayOf(baseRight.x, baseRight.y)

        requireNotNull(buildSelectionDeltaMatrix(bounds, base, target)).mapPoints(point)

        assertEquals(expectedRight.x, point[0], 0.001f)
        assertEquals(expectedRight.y, point[1], 0.001f)
    }

    @Test
    fun committedMixedSelectionKeepsOrientedFrameInsteadOfAxisAlignedBounds() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 300f, bottom = 320f)
        val (frame, transform) = selectionFrameAfterTransform(
            bounds,
            SelectionTransform(
                translationX = 40f,
                translationY = -20f,
                scaleX = 1.5f,
                scaleY = 0.75f,
                rotationDegrees = 135f,
            ),
        )

        assertEquals(300f, frame.width, 0.001f)
        assertEquals(90f, frame.height, 0.001f)
        assertEquals(bounds.centerX + 40f, frame.centerX, 0.001f)
        assertEquals(bounds.centerY - 20f, frame.centerY, 0.001f)
        assertEquals(135f, transform.rotationDegrees, 0.001f)
    }

    @Test
    fun visibleRotatedEdgeHandleWinsOverOverlappingCornerTouchTargets() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 180f, bottom = 250f)
        val transform = SelectionTransform(rotationDegrees = 90f)
        val positions = selectionHandlePositions(bounds, transform, SELECTION_ROTATION_HANDLE_OFFSET_PX)

        val edgeHit = hitTestSelectionTouchHandle(
            point = positions.rightCenter,
            bounds = bounds,
            transform = transform,
            cornerRadius = 180f,
            edgeRadius = 104.4f,
            rotationRadius = 86.4f,
            rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX,
        )
        val centerHit = hitTestSelectionTouchHandle(
            point = positions.center,
            bounds = bounds,
            transform = transform,
            cornerRadius = 180f,
            edgeRadius = 104.4f,
            rotationRadius = 86.4f,
            rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX,
        )

        assertEquals(SelectionHandle.RIGHT_CENTER, edgeHit)
        assertEquals(SelectionHandle.MOVE, centerHit)
    }

    @Test
    fun mathEmbedSelectionRejectsEdgeResizeButKeepsCornerResize() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 300f, bottom = 320f)
        val positions = selectionHandlePositions(bounds, SelectionTransform(), 40f)

        val edgeHit = hitTestSelectionTouchHandle(
            point = Offset(positions.rightCenter.x + 10f, positions.rightCenter.y),
            bounds = bounds,
            transform = SelectionTransform(),
            cornerRadius = 5f,
            edgeRadius = 20f,
            rotationRadius = 5f,
            rotationHandleOffset = 40f,
            edgeResizeEnabled = false,
        )
        val cornerHit = hitTestSelectionTouchHandle(
            point = positions.bottomRight,
            bounds = bounds,
            transform = SelectionTransform(),
            cornerRadius = 20f,
            edgeRadius = 20f,
            rotationRadius = 5f,
            rotationHandleOffset = 40f,
            edgeResizeEnabled = false,
        )

        assertEquals(SelectionHandle.NONE, edgeHit)
        assertEquals(SelectionHandle.BOTTOM_RIGHT, cornerHit)

        val controller = SelectionController()
        controller.setSelection(bounds, edgeResizeEnabled = false)
        controller.beginTransform(SelectionHandle.RIGHT_CENTER, positions.rightCenter)
        assertEquals(SelectionMode.SELECTED, controller.mode)
        controller.beginTransform(SelectionHandle.BOTTOM_RIGHT, positions.bottomRight)
        assertEquals(SelectionMode.TRANSFORMING, controller.mode)
        controller.cancelTransform()
        assertEquals(false, controller.edgeResizeEnabled)
    }

    @Test
    fun expandedRotationAndEdgeTargetsFollowAFramePastNinetyDegrees() {
        val bounds = SelectionBounds(left = 100f, top = 200f, right = 220f, bottom = 280f)
        val transform = SelectionTransform(rotationDegrees = 135f)
        val positions = selectionHandlePositions(bounds, transform, SELECTION_ROTATION_HANDLE_OFFSET_PX)
        fun outwardPoint(handle: Offset): Offset {
            val dx = handle.x - positions.center.x
            val dy = handle.y - positions.center.y
            val length = kotlin.math.hypot(dx, dy)
            return Offset(handle.x + dx / length * 20f, handle.y + dy / length * 20f)
        }
        fun hit(point: Offset) = hitTestSelectionTouchHandle(
            point = point,
            bounds = bounds,
            transform = transform,
            cornerRadius = 180f,
            edgeRadius = 104.4f,
            rotationRadius = 86.4f,
            rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX,
        )

        assertEquals(SelectionHandle.ROTATE, hit(outwardPoint(positions.rotation)))
        assertEquals(SelectionHandle.RIGHT_CENTER, hit(outwardPoint(positions.rightCenter)))
        assertEquals(SelectionHandle.TOP_CENTER, hit(outwardPoint(positions.topCenter)))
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
    fun imageInMixedSelectionRotatesItsOwnCenterAroundSelectionCenter() {
        val image = ImageObjectData(
            id = 1L,
            pageIndex = 0,
            sourcePath = "images/a.webp",
            xOnPage = 240f,
            yOnPage = 180f,
            width = 40f,
            height = 20f,
        )
        val selection = SelectionBounds(100f, 100f, 300f, 300f)

        val transformed = transformImageObject(
            imageObject = image,
            startBounds = selection,
            transform = SelectionTransform(rotationDegrees = 90f),
            pageLayout = null,
        )
        val transformedBounds = requireNotNull(imageObjectFrameBounds(transformed, null))

        assertEquals(210f, transformedBounds.centerX, 0.001f)
        assertEquals(260f, transformedBounds.centerY, 0.001f)
        assertEquals(90f, transformed.rotationDegrees, 0.001f)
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

    @Test
    fun menusStayClearOfWhatLiesOverThePage() {
        val tabs = androidx.compose.ui.geometry.Rect(100f, 6f, 314f, 54f)
        fun menu(top: Float, bottom: Float, covered: androidx.compose.ui.geometry.Rect?) = selectionMenuOffset(
            SelectionMenuAnchor(20f, top, 300f, bottom), overlayWidth = 160f, overlayHeight = 48f,
            viewportWidth = 320f, viewportHeight = 600f, margin = 8f, gap = 12f, covered = covered,
        )
        assertEquals(20f, menu(80f, 200f, null).y, 0.001f)
        assertEquals("below the selection", 212f, menu(80f, 200f, tabs).y, 0.001f)
        assertEquals("under the bar where nothing else is free", 62f, menu(80f, 590f, tabs).y, 0.001f)
        assertEquals("away from the bar nothing changes", 100f, menu(160f, 200f, tabs).y, 0.001f)

        fun paste(y: Float) = constrainOverlayToViewport(Offset(200f, y), 80f, 48f, 320f, 600f, 8f, tabs).y
        assertEquals(62f, paste(-20f), 0.001f)
        assertEquals(300f, paste(300f), 0.001f)
    }
}
