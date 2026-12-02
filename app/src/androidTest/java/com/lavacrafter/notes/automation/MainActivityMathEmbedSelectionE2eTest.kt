// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.math.matchesCanvasNotePage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityMathEmbedSelectionE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun lassoedEmbedMovesRotatesScalesAndRemainsVisibleAfterCopyPaste() {
        val fixture = DeviceTestFixture()
        val testId = "MATH-EMBED-SELECTION-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math embed selection note")
        val original = fixture.seedMathEmbed(noteId, RectF(247f, 411.5f, 547f, 611.5f))

        openNote(noteId)
        val initialScreenBounds = mathWidgetScreenBounds(original.id)
        val center = Offset(initialScreenBounds.centerX(), initialScreenBounds.centerY())

        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.runOnUiThread {
                findSelectionOverlayView(composeRule.activity.window.decorView)?.isShown == true
            }
        }
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                Offset(initialScreenBounds.left - 80f, initialScreenBounds.top - 80f),
                Offset(initialScreenBounds.right + 80f, initialScreenBounds.top - 80f),
                Offset(initialScreenBounds.right + 80f, initialScreenBounds.bottom + 80f),
                Offset(initialScreenBounds.left - 80f, initialScreenBounds.bottom + 80f),
                Offset(initialScreenBounds.left - 80f, initialScreenBounds.top - 80f),
            ),
        )
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithText(text(R.string.canvas_copy)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(text(R.string.canvas_open_source_workspace)).fetchSemanticsNode()

        val beforeFingerNavigation = fixture.mathWidgets(noteId).single()
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_FINGER,
            source = InputDevice.SOURCE_TOUCHSCREEN,
            points = listOf(center, Offset(center.x + 120f, center.y)),
        )
        SystemClock.sleep(300L)
        val afterFingerNavigation = fixture.mathWidgets(noteId).single()
        assertTrue(afterFingerNavigation.bounds == beforeFingerNavigation.bounds)

        // Finger navigation is allowed to clear the selection. Select the embed again with
        // the stylus, then verify that only the stylus can transform it.
        val navigatedScreenBounds = mathWidgetScreenBounds(original.id)
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                Offset(navigatedScreenBounds.left - 80f, navigatedScreenBounds.top - 80f),
                Offset(navigatedScreenBounds.right + 80f, navigatedScreenBounds.top - 80f),
                Offset(navigatedScreenBounds.right + 80f, navigatedScreenBounds.bottom + 80f),
                Offset(navigatedScreenBounds.left - 80f, navigatedScreenBounds.bottom + 80f),
                Offset(navigatedScreenBounds.left - 80f, navigatedScreenBounds.top - 80f),
            ),
        )
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithText(text(R.string.canvas_copy)).fetchSemanticsNodes().isNotEmpty()
        }
        val moveHandle = Offset(navigatedScreenBounds.centerX(), navigatedScreenBounds.centerY())
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(moveHandle, Offset(moveHandle.x + 120f, moveHandle.y)),
        )
        composeRule.waitUntil(15_000L) {
            runCatching { fixture.mathWidgets(noteId).single().bounds.centerX() > original.bounds.centerX() + 20f }
                .getOrDefault(false)
        }
        val moved = fixture.mathWidgets(noteId).single()
        val rotationHandle = selectionHandleScreenPoint(SelectionHandle.ROTATE)
        val selectionCenter = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val rotationRadius = kotlin.math.hypot(
            rotationHandle.x - selectionCenter.x,
            rotationHandle.y - selectionCenter.y,
        )
        val diagonal = rotationRadius / kotlin.math.sqrt(2f)

        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                rotationHandle,
                Offset(selectionCenter.x + diagonal, selectionCenter.y + diagonal),
            ),
        )
        composeRule.waitUntil(15_000L) {
            runCatching { kotlin.math.abs(fixture.mathWidgets(noteId).single().rotationDegrees) > 110f }
                .getOrDefault(false)
        }
        val rotated = fixture.mathWidgets(noteId).single()
        assertTrue(kotlin.math.abs(rotated.bounds.centerX() - moved.bounds.centerX()) < 0.01f)
        assertTrue(kotlin.math.abs(rotated.bounds.centerY() - moved.bounds.centerY()) < 0.01f)
        assertTrue(kotlin.math.abs(rotated.bounds.width() - moved.bounds.width()) < 0.01f)
        assertTrue(kotlin.math.abs(rotated.bounds.height() - moved.bounds.height()) < 0.01f)
        assertTrue(mathWidgetScreenBounds(rotated.id).width() > 0f)
        assertSelectionFrameIsRotated()
        assertSelectionEdgeHandlesHidden()

        val resizeCenter = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val cornerHandle = selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT)
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                cornerHandle,
                Offset(
                    resizeCenter.x + (cornerHandle.x - resizeCenter.x) * 1.6f,
                    resizeCenter.y + (cornerHandle.y - resizeCenter.y) * 1.6f,
                ),
            ),
        )
        composeRule.waitUntil(15_000L) {
            runCatching { fixture.mathWidgets(noteId).single().bounds.width() > rotated.bounds.width() * 1.1f }
                .getOrDefault(false)
        }
        val resized = fixture.mathWidgets(noteId).single()
        assertTrue(kotlin.math.abs(resized.rotationDegrees - rotated.rotationDegrees) < 0.5f)
        assertTrue(
            kotlin.math.abs(
                resized.bounds.width() / resized.bounds.height() -
                    rotated.bounds.width() / rotated.bounds.height(),
            ) < 0.01f,
        )
        assertTrue(mathWidgetScreenBounds(resized.id).width() > 0f)

        composeRule.onNodeWithText(text(R.string.canvas_copy))
            .assertIsDisplayed()
            .assertHasClickAction()
        composeRule.onNodeWithText(text(R.string.canvas_copy))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithText(text(R.string.canvas_paste)).fetchSemanticsNodes().any { node ->
                !node.config.contains(SemanticsProperties.Disabled)
            }
        }
        val pasteText = text(R.string.canvas_paste)
        val pasteNodes = composeRule.onAllNodesWithText(pasteText).fetchSemanticsNodes()
        val enabledPasteIndex = pasteNodes.indexOfFirst { node ->
            !node.config.contains(SemanticsProperties.Disabled)
        }
        check(enabledPasteIndex >= 0) { "Enabled Paste action was not found" }
        composeRule.onAllNodesWithText(pasteText)[enabledPasteIndex]
            .assertIsDisplayed()
        composeRule.onAllNodesWithText(pasteText)[enabledPasteIndex]
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(15_000L) {
            runCatching { fixture.mathWidgets(noteId).size == 2 }.getOrDefault(false)
        }
        val pastedWidgets = fixture.mathWidgets(noteId)
        assertTrue(pastedWidgets.all { it.bounds.width() > 0f && it.bounds.height() > 0f })
        assertTrue(pastedWidgets.all { kotlin.math.abs(it.rotationDegrees - resized.rotationDegrees) < 0.5f })
        assertTrue(pastedWidgets.all { it.matchesCanvasNotePage(original.notePageId!!, 0) })
        composeRule.onNodeWithText(text(R.string.canvas_open_source_workspace)).fetchSemanticsNode()

        // A successful mixed-element selection used to leave a separate full-screen
        // input target behind. Switch with the S Pen and verify the very next stroke.
        val penButtonCenter = composeRule.onNodeWithTag("canvas-action-pen")
            .fetchSemanticsNode().boundsInRoot.center
            .let(::screenPoint)
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(penButtonCenter, penButtonCenter),
        )
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                Offset(center.x - 70f, center.y + 260f),
                Offset(center.x + 70f, center.y + 280f),
            ),
        )
        composeRule.waitUntil(15_000L) {
            runCatching { fixture.strokeCount(noteId) == 1 }.getOrDefault(false)
        }
    }

    @Test
    fun strokeImageAndMathEmbedKeepRotatedFrameThroughScaleAndSecondRotation() {
        val fixture = DeviceTestFixture()
        val testId = "MIXED-SELECTION-ROTATE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Mixed selection rotation note")
        val image = fixture.seedCheckerboardImages(
            noteId = noteId,
            pageIndices = listOf(0),
            imageSizePx = 256,
            checkerSizePx = 8,
            xOnPage = 300f,
            yOnPage = 460f,
            width = 140f,
            height = 90f,
        ).single()
        val embed = fixture.seedMathEmbed(noteId, RectF(247f, 411.5f, 547f, 611.5f))
        val stroke = fixture.seedStroke(
            noteId,
            listOf(Offset(280f, 440f), Offset(360f, 580f), Offset(510f, 490f)),
        )
        val selectionCenter = Offset(embed.bounds.centerX(), embed.bounds.centerY())
        val initialImageCenter = Offset(
            image.xOnPage + image.width * 0.5f,
            image.yOnPage + image.height * 0.5f,
        )

        openNote(noteId)
        val selectionArea = mathWidgetScreenBounds(embed.id)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.runOnUiThread {
                findSelectionOverlayView(composeRule.activity.window.decorView)?.isShown == true
            }
        }
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                Offset(selectionArea.left - 50f, selectionArea.top - 50f),
                Offset(selectionArea.right + 50f, selectionArea.top - 50f),
                Offset(selectionArea.right + 50f, selectionArea.bottom + 50f),
                Offset(selectionArea.left - 50f, selectionArea.bottom + 50f),
                Offset(selectionArea.left - 50f, selectionArea.top - 50f),
            ),
        )
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithText(text(R.string.canvas_copy)).fetchSemanticsNodes().isNotEmpty()
        }
        assertSelectionEdgeHandlesHidden()

        val initialStroke = fixture.strokeData(noteId).single { it.id == stroke.id }
        rotateSelectionByDegrees(135f)
        composeRule.waitUntil(15_000L) {
            runCatching {
                kotlin.math.abs(fixture.mathWidgets(noteId).single().rotationDegrees) > 110f &&
                    kotlin.math.abs(fixture.imageObjects(noteId).single { it.id == image.id }.rotationDegrees) > 110f
            }.getOrDefault(false)
        }
        composeRule.waitUntil(15_000L) {
            runCatching {
                fixture.strokeData(noteId).single { it.id == stroke.id }.points != initialStroke.points
            }.getOrDefault(false)
        }
        val rotatedImage = fixture.imageObjects(noteId).single { it.id == image.id }
        val rotatedMath = fixture.mathWidgets(noteId).single()
        val rotatedStroke = fixture.strokeData(noteId).single { it.id == stroke.id }
        val rotatedImageCenter = Offset(
            rotatedImage.xOnPage + rotatedImage.width * 0.5f,
            rotatedImage.yOnPage + rotatedImage.height * 0.5f,
        )
        val expectedRotatedImageCenter = rotateAround(
            point = initialImageCenter,
            center = selectionCenter,
            degrees = rotatedImage.rotationDegrees,
        )
        assertTrue(rotatedStroke.points != initialStroke.points)
        assertOffsetNear(expectedRotatedImageCenter, rotatedImageCenter, 6f)
        assertTrue(distance(rotatedImageCenter, selectionCenter) > 10f)
        assertSelectionFrameIsRotated()
        assertSelectionEdgeHandlesHidden()

        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val corner = selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT)
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(
                corner,
                Offset(
                    center.x + (corner.x - center.x) * 1.35f,
                    center.y + (corner.y - center.y) * 1.35f,
                ),
            ),
        )
        composeRule.waitUntil(15_000L) {
            runCatching {
                fixture.imageObjects(noteId).single { it.id == image.id }.width > rotatedImage.width * 1.15f
            }.getOrDefault(false)
        }
        composeRule.waitUntil(15_000L) {
            runCatching {
                strokeLength(fixture.strokeData(noteId).single { it.id == stroke.id }.points) >
                    strokeLength(rotatedStroke.points) * 1.15f
            }.getOrDefault(false)
        }
        val scaledImage = fixture.imageObjects(noteId).single { it.id == image.id }
        val scaledMath = fixture.mathWidgets(noteId).single()
        val scaledStroke = fixture.strokeData(noteId).single { it.id == stroke.id }
        val scaledImageCenter = Offset(
            scaledImage.xOnPage + scaledImage.width * 0.5f,
            scaledImage.yOnPage + scaledImage.height * 0.5f,
        )
        val scale = scaledImage.width / rotatedImage.width
        // Corner scaling anchors the opposite handle, so the frame center moves too.
        // The image and embed must undergo the same translation and uniform scale.
        val expectedScaledImageCenter = Offset(
            scaledMath.bounds.centerX() + (rotatedImageCenter.x - rotatedMath.bounds.centerX()) * scale,
            scaledMath.bounds.centerY() + (rotatedImageCenter.y - rotatedMath.bounds.centerY()) * scale,
        )
        assertTrue(scaledImage.height > rotatedImage.height * 1.15f)
        assertOffsetNear(expectedScaledImageCenter, scaledImageCenter, 8f)
        assertTrue(scaledMath.bounds.width() > rotatedMath.bounds.width() * 1.15f)
        assertTrue(scaledMath.bounds.height() > rotatedMath.bounds.height() * 1.15f)
        assertTrue(strokeLength(scaledStroke.points) > strokeLength(rotatedStroke.points) * 1.15f)
        assertSelectionFrameIsRotated()

        val angleBeforeSecondRotation = scaledImage.rotationDegrees
        rotateSelectionByDegrees(45f)
        composeRule.waitUntil(15_000L) {
            runCatching {
                kotlin.math.abs(
                    fixture.imageObjects(noteId).single { it.id == image.id }.rotationDegrees - angleBeforeSecondRotation,
                ) > 20f
            }.getOrDefault(false)
        }
        val twiceRotatedImage = fixture.imageObjects(noteId).single { it.id == image.id }
        val twiceRotatedMath = fixture.mathWidgets(noteId).single()
        assertTrue(kotlin.math.abs(twiceRotatedMath.rotationDegrees - scaledMath.rotationDegrees) > 20f)
        assertTrue(kotlin.math.abs(twiceRotatedImage.rotationDegrees - twiceRotatedMath.rotationDegrees) < 1f)
        assertSelectionFrameIsRotated()
    }

    private fun rotateAround(point: Offset, center: Offset, degrees: Float): Offset {
        val radians = Math.toRadians(degrees.toDouble())
        val cosine = kotlin.math.cos(radians).toFloat()
        val sine = kotlin.math.sin(radians).toFloat()
        val dx = point.x - center.x
        val dy = point.y - center.y
        return Offset(
            center.x + cosine * dx - sine * dy,
            center.y + sine * dx + cosine * dy,
        )
    }

    private fun distance(first: Offset, second: Offset): Float {
        return kotlin.math.hypot(first.x - second.x, first.y - second.y)
    }

    private fun assertOffsetNear(expected: Offset, actual: Offset, tolerance: Float) {
        assertTrue("expected=$expected actual=$actual", distance(expected, actual) <= tolerance)
    }

    private fun openNote(noteId: Long) {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun injectPath(toolType: Int, source: Int, points: List<Offset>) {
        require(points.size >= 2)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val sampledPoints = buildList {
            add(points.first())
            points.zipWithNext().forEach { (start, end) ->
                for (step in 1..8) {
                    val fraction = step / 8f
                    add(
                        Offset(
                            x = start.x + (end.x - start.x) * fraction,
                            y = start.y + (end.y - start.y) * fraction,
                        )
                    )
                }
            }
        }
        sampledPoints.forEachIndexed { index, point ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                sampledPoints.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                this.toolType = toolType
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = point.x
                y = point.y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
                size = 0.1f
            }
            val event = MotionEvent.obtain(
                downTime,
                downTime + index * 12L,
                action,
                1,
                arrayOf(properties),
                arrayOf(coordinates),
                0,
                0,
                1f,
                1f,
                0,
                0,
                source,
                0,
            )
            try {
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        composeRule.waitForIdle()
    }

    private fun mathWidgetScreenBounds(widgetId: Long): RectF {
        var result: RectF? = null
        composeRule.runOnUiThread {
            val view = findDocumentContentView(composeRule.activity.window.decorView)
                ?: error("CanvasDocumentContentView is absent")
            val localBounds = view.mathWidgetScreenBounds(widgetId)
                ?: error("Math widget $widgetId is absent from the published scene")
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            result = RectF(localBounds).apply { offset(location[0].toFloat(), location[1].toFloat()) }
        }
        return requireNotNull(result)
    }

    private fun selectionHandleScreenPoint(handle: SelectionHandle): Offset {
        var result: Offset? = null
        composeRule.runOnUiThread {
            val view = findSelectionOverlayView(composeRule.activity.window.decorView)
                ?: error("SelectionOverlayView is absent")
            val localPoint = view.selectionHandleScreenPoint(handle)
                ?: error("Selection handle $handle is absent")
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            result = Offset(location[0] + localPoint.x, location[1] + localPoint.y)
        }
        return requireNotNull(result)
    }

    private fun rotateSelectionByDegrees(degrees: Float) {
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val handle = selectionHandleScreenPoint(SelectionHandle.ROTATE)
        val radians = Math.toRadians(degrees.toDouble())
        val dx = handle.x - center.x
        val dy = handle.y - center.y
        val target = Offset(
            center.x + (dx * kotlin.math.cos(radians) - dy * kotlin.math.sin(radians)).toFloat(),
            center.y + (dx * kotlin.math.sin(radians) + dy * kotlin.math.cos(radians)).toFloat(),
        )
        injectPath(
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            source = InputDevice.SOURCE_STYLUS,
            points = listOf(handle, target),
        )
    }

    private fun strokeLength(points: List<com.lavacrafter.notes.data.PointData>): Float =
        points.zipWithNext().sumOf { (start, end) ->
            kotlin.math.hypot(end.x - start.x, end.y - start.y).toDouble()
        }.toFloat()

    private fun assertSelectionFrameIsRotated() {
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val topLeft = selectionHandleScreenPoint(SelectionHandle.TOP_LEFT)
        assertTrue(kotlin.math.abs(topLeft.x - center.x) > 10f)
        assertTrue(kotlin.math.abs(topLeft.y - center.y) > 10f)
    }

    private fun assertSelectionEdgeHandlesHidden() {
        composeRule.runOnUiThread {
            val view = findSelectionOverlayView(composeRule.activity.window.decorView)
                ?: error("SelectionOverlayView is absent")
            assertTrue(view.selectionHandleScreenPoint(SelectionHandle.TOP_CENTER) == null)
            assertTrue(view.selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER) == null)
            assertTrue(view.selectionHandleScreenPoint(SelectionHandle.BOTTOM_CENTER) == null)
            assertTrue(view.selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER) == null)
        }
    }

    private fun screenPoint(pointInRoot: Offset): Offset {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return Offset(location[0] + pointInRoot.x, location[1] + pointInRoot.y)
    }

    private fun findDocumentContentView(root: View): CanvasDocumentContentView? {
        if (root is CanvasDocumentContentView) return root
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findDocumentContentView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun findSelectionOverlayView(root: View): SelectionOverlayView? {
        if (root is SelectionOverlayView) return root
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findSelectionOverlayView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)
}
