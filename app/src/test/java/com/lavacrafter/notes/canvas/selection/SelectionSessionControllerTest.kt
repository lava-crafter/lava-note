package com.lavacrafter.notes.canvas.selection

import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectionSessionControllerTest {
    @Test
    fun moveUsesAppendCallbackSoOverlayCanRefresh() {
        val drawingData = DrawingData()
        val selectionController = SelectionController()
        val sessionController = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = mutableListOf(),
            selectionController = selectionController,
            strokeSelectionState = StrokeSelectionState(),
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
        )
        var activePointerId = -1
        var appendCallbackCount = 0

        dispatch(
            controller = sessionController,
            event = motionEvent(MotionEvent.ACTION_DOWN, x = 10f, y = 10f),
            activePointerId = { activePointerId },
            setActivePointerId = { activePointerId = it },
            onBeginNewLasso = sessionController::beginNewLasso,
            onAppendLassoPoint = {
                appendCallbackCount += 1
                sessionController.appendLassoPoint(it)
            },
        )
        dispatch(
            controller = sessionController,
            event = motionEvent(MotionEvent.ACTION_MOVE, x = 30f, y = 30f),
            activePointerId = { activePointerId },
            setActivePointerId = { activePointerId = it },
            onBeginNewLasso = sessionController::beginNewLasso,
            onAppendLassoPoint = {
                appendCallbackCount += 1
                sessionController.appendLassoPoint(it)
            },
        )

        assertEquals(1, appendCallbackCount)
        assertEquals(2, selectionController.lassoPoints.size)
    }

    @Test
    fun copiedImageCanBePastedAsNewSelectedObjectOnTargetPage() {
        val drawingData = DrawingData()
        val selectionController = SelectionController()
        val imageObjects = mutableListOf(
            ImageObjectData(
                id = 7L,
                pageIndex = 0,
                pageId = 10L,
                sourcePath = "images/source.webp",
                xOnPage = 20f,
                yOnPage = 30f,
                width = 120f,
                height = 80f,
                intrinsicWidth = 600,
                intrinsicHeight = 400,
            ),
        )
        val selectionState = StrokeSelectionState()
        val historyController = CanvasHistoryController(drawingData, imageObjects)
        val sessionController = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = imageObjects,
            selectionController = selectionController,
            strokeSelectionState = selectionState,
            historyController = historyController,
        )

        assertTrue(sessionController.copySelection(imageObjects.single()) { error("No stroke conversion expected") })
        val pasted = sessionController.pasteSelectionAt(
            anchorDocument = Offset(300f, 450f),
            targetPageIndex = 1,
            targetPageId = 11L,
            targetPageRect = RectF(100f, 200f, 700f, 1000f),
            selectionBoundsFromStrokeData = { null },
            selectionBoundsFromStrokes = { null },
            buildStrokeFromData = { _, _, _ -> null },
        )

        val pastedImage = requireNotNull(pasted?.pastedImageObject)
        assertEquals(8L, pastedImage.id)
        assertEquals(1, pastedImage.pageIndex)
        assertEquals(11L, pastedImage.pageId)
        assertEquals("images/source.webp", pastedImage.sourcePath)
        assertEquals(140f, pastedImage.xOnPage)
        assertEquals(210f, pastedImage.yOnPage)
        assertEquals(2, imageObjects.size)
        assertEquals(imageObjects.first(), selectionState.clipboardImageObject)
        assertTrue(selectionController.hasSelection())

        assertTrue(historyController.performUndo()?.imageObjectsChanged == true)
        assertEquals(listOf(7L), imageObjects.map { it.id })
    }

    private fun dispatch(
        controller: SelectionSessionController,
        event: MotionEvent,
        activePointerId: () -> Int,
        setActivePointerId: (Int) -> Unit,
        onBeginNewLasso: (Offset) -> Unit,
        onAppendLassoPoint: (Offset) -> Unit,
    ) {
        try {
            assertTrue(
                controller.handleLassoTouchEvent(
                    event = event,
                    activePointerId = activePointerId(),
                    selectedToolIsLasso = true,
                    palmRejectionEnabled = false,
                    isSamsungSpenLike = { false },
                    currentScale = 1f,
                    screenToDocument = { it },
                    resolvePageIndexForPoint = { 0 },
                    hitSelectionHandle = { _, _, _, _, _, _, _ -> SelectionHandle.NONE },
                    hitImageObject = { null },
                    onRequestDisallowIntercept = {},
                    onSetActivePointerId = setActivePointerId,
                    onBeginSelectionMoveOrTransform = { _, _ -> },
                    onSelectImageObject = {},
                    onBeginNewLasso = { point, _ -> onBeginNewLasso(point) },
                    onAppendLassoPoint = onAppendLassoPoint,
                    onTransformingMove = {},
                    onFinalizeLassoSelection = {},
                    onCommitSelectionTransform = {},
                    onClearSelectionUi = {},
                    onCancelSelectionTransform = {},
                    onClearActiveLassoPageIndex = {},
                    selectionHandleTouchRadiusPx = 24f,
                ),
            )
        } finally {
            event.recycle()
        }
    }

    private fun motionEvent(action: Int, x: Float, y: Float): MotionEvent = MotionEvent.obtain(
        0L,
        0L,
        action,
        x,
        y,
        0,
    )
}
