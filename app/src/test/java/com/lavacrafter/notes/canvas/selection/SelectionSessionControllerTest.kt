package com.lavacrafter.notes.canvas.selection

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DrawingData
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
