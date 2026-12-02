// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import android.graphics.RectF
import android.view.MotionEvent
import android.view.InputDevice
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.CanvasElementClipboardPayload
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.matchesCanvasNotePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectionSessionControllerTest {
    @Test
    fun stylusHoverIsNeverClaimedAsLassoInput() {
        assertFalse(isLassoGestureAction(MotionEvent.ACTION_HOVER_ENTER))
        assertFalse(isLassoGestureAction(MotionEvent.ACTION_HOVER_MOVE))
        assertFalse(isLassoGestureAction(MotionEvent.ACTION_HOVER_EXIT))
        assertTrue(isLassoGestureAction(MotionEvent.ACTION_DOWN))
        assertTrue(isLassoGestureAction(MotionEvent.ACTION_MOVE))
        assertTrue(isLassoGestureAction(MotionEvent.ACTION_UP))
    }

    @Test
    fun fingerDoesNotStartLassoWhenStylusOnlyPreferenceIsOff() {
        val drawingData = DrawingData()
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = mutableListOf(),
            selectionController = SelectionController(),
            strokeSelectionState = StrokeSelectionState(),
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
        )
        val event = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        try {
            assertFalse(controller.isAllowedLassoInput(event, 0, true, false) { false })
        } finally {
            event.recycle()
        }
    }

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
    fun flaggedLassoReleaseCancelsInsteadOfFinalizing() {
        val drawingData = DrawingData()
        val selectionController = SelectionController().apply { beginLasso() }
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = mutableListOf(),
            selectionController = selectionController,
            strokeSelectionState = StrokeSelectionState(),
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
        )
        var finalized = 0
        var cleared = 0
        val event = motionEvent(MotionEvent.ACTION_UP, 10f, 10f, MotionEvent.FLAG_CANCELED)

        try {
            assertTrue(controller.handleLassoTouchEvent(
                event = event,
                activePointerId = 0,
                selectedToolIsLasso = true,
                palmRejectionEnabled = false,
                isSamsungSpenLike = { false },
                currentScale = 1f,
                screenToDocument = { it },
                resolvePageIndexForPoint = { 0 },
                hitSelectionHandle = { _, _, _, _, _, _, _ -> SelectionHandle.NONE },
                hitImageObject = { null },
                onRequestDisallowIntercept = {},
                onSetActivePointerId = {},
                onBeginSelectionMoveOrTransform = { _, _ -> },
                onSelectImageObject = {},
                onBeginNewLasso = { _, _ -> },
                onAppendLassoPoint = {},
                onTransformingMove = {},
                onFinalizeLassoSelection = { finalized += 1 },
                onCommitSelectionTransform = {},
                onClearSelectionUi = { cleared += 1 },
                onCancelSelectionTransform = {},
                onClearActiveLassoPageIndex = {},
                selectionHandleTouchRadiusPx = 24f,
            ))
        } finally {
            event.recycle()
        }

        assertEquals(0, finalized)
        assertEquals(1, cleared)
    }

    @Test
    fun flaggedTransformReleaseCancelsInsteadOfCommitting() {
        val drawingData = DrawingData()
        val selectionController = SelectionController().apply {
            setSelection(SelectionBounds(0f, 0f, 100f, 100f))
            beginTransform(SelectionHandle.MOVE, Offset(10f, 10f))
        }
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = mutableListOf(),
            selectionController = selectionController,
            strokeSelectionState = StrokeSelectionState(),
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
        )
        var committed = 0
        var canceled = 0
        val event = motionEvent(MotionEvent.ACTION_UP, 10f, 10f, MotionEvent.FLAG_CANCELED)

        try {
            controller.handleLassoTouchEvent(
                event = event, activePointerId = 0, selectedToolIsLasso = true,
                palmRejectionEnabled = false, isSamsungSpenLike = { false }, currentScale = 1f,
                screenToDocument = { it }, resolvePageIndexForPoint = { 0 },
                hitSelectionHandle = { _, _, _, _, _, _, _ -> SelectionHandle.NONE },
                hitImageObject = { null }, onRequestDisallowIntercept = {}, onSetActivePointerId = {},
                onBeginSelectionMoveOrTransform = { _, _ -> }, onSelectImageObject = {},
                onBeginNewLasso = { _, _ -> }, onAppendLassoPoint = {}, onTransformingMove = {},
                onFinalizeLassoSelection = {}, onCommitSelectionTransform = { committed += 1 },
                onClearSelectionUi = {}, onCancelSelectionTransform = { canceled += 1 },
                onClearActiveLassoPageIndex = {}, selectionHandleTouchRadiusPx = 24f,
            )
        } finally {
            event.recycle()
        }

        assertEquals(0, committed)
        assertEquals(1, canceled)
    }

    @Test
    fun flaggedSecondaryPointerReleaseDoesNotCancelActiveLasso() {
        val drawingData = DrawingData()
        val selectionController = SelectionController().apply { beginLasso() }
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = mutableListOf(),
            selectionController = selectionController,
            strokeSelectionState = StrokeSelectionState(),
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
        )
        var cleared = 0
        val event = twoPointerEvent(
            MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            flags = MotionEvent.FLAG_CANCELED,
        )
        try {
            controller.handleLassoTouchEvent(
                event = event, activePointerId = 0, selectedToolIsLasso = true,
                palmRejectionEnabled = false, isSamsungSpenLike = { false }, currentScale = 1f,
                screenToDocument = { it }, resolvePageIndexForPoint = { 0 },
                hitSelectionHandle = { _, _, _, _, _, _, _ -> SelectionHandle.NONE },
                hitImageObject = { null }, onRequestDisallowIntercept = {}, onSetActivePointerId = {},
                onBeginSelectionMoveOrTransform = { _, _ -> }, onSelectImageObject = {},
                onBeginNewLasso = { _, _ -> }, onAppendLassoPoint = {}, onTransformingMove = {},
                onFinalizeLassoSelection = {}, onCommitSelectionTransform = {},
                onClearSelectionUi = { cleared += 1 }, onCancelSelectionTransform = {},
                onClearActiveLassoPageIndex = {}, selectionHandleTouchRadiusPx = 24f,
            )
        } finally {
            event.recycle()
        }
        assertEquals(0, cleared)
        assertEquals(com.lavacrafter.notes.SelectionMode.LASSOING, selectionController.mode)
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
            sourcePageRectForIndex = { null },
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

    @Test
    fun applicationClipboardPastesMultipleImagesAsUnifiedSelection() {
        val drawingData = DrawingData()
        val imageObjects = mutableListOf<ImageObjectData>()
        val state = StrokeSelectionState().apply {
            clipboardElements = CanvasElementClipboardPayload(
                images = listOf(
                    ImageObjectData(1L, 0, sourcePath = "images/a.webp", xOnPage = 100f, yOnPage = 120f, width = 40f, height = 30f),
                    ImageObjectData(2L, 0, sourcePath = "images/b.webp", xOnPage = 180f, yOnPage = 160f, width = 50f, height = 35f),
                ),
                sourceBounds = SelectionBounds(100f, 120f, 230f, 195f),
                copiedAtMillis = 10L,
            )
        }
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = imageObjects,
            selectionController = SelectionController(),
            strokeSelectionState = state,
            historyController = CanvasHistoryController(drawingData, imageObjects),
        )

        val result = requireNotNull(controller.pasteSelectionAt(
            anchorDocument = Offset(400f, 500f),
            targetPageIndex = 0,
            targetPageId = 8L,
            targetPageRect = RectF(0f, 0f, 800f, 1000f),
            sourcePageRectForIndex = { null },
            selectionBoundsFromStrokeData = { null },
            selectionBoundsFromStrokes = { null },
            buildStrokeFromData = { _, _, _ -> null },
        ))

        assertEquals(2, result.pastedImageObjects.size)
        assertEquals(2, state.selectedImageObjectIds.size)
        assertEquals(2, imageObjects.size)
    }

    @Test
    fun applicationClipboardPastesEmbedWithStoredPageOffsetSoItRemainsVisible() {
        val drawingData = DrawingData()
        val mathWidgets = mutableListOf<MathWidget>()
        val state = StrokeSelectionState().apply {
            clipboardElements = CanvasElementClipboardPayload(
                mathWidgets = listOf(
                    MathWidget(
                        id = 7L,
                        bounds = RectF(100f, 200f, 300f, 400f),
                        pageIndex = 1,
                        notePageId = 10L,
                        storageRole = MathWidgetStorageRole.EMBED,
                        interactionMode = MathWidgetInteractionMode.EMBED,
                    ),
                ),
                sourceBounds = SelectionBounds(100f, 200f, 300f, 400f),
                copiedAtMillis = 10L,
            )
        }
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = mutableListOf(),
            mathWidgets = mathWidgets,
            selectionController = SelectionController(),
            strokeSelectionState = state,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
        )

        val result = requireNotNull(controller.pasteSelectionAt(
            anchorDocument = Offset(400f, 1_500f),
            targetPageIndex = 1,
            targetPageId = 11L,
            targetPageRect = RectF(0f, 1_100f, 800f, 2_100f),
            sourcePageRectForIndex = { null },
            selectionBoundsFromStrokeData = { null },
            selectionBoundsFromStrokes = { null },
            buildStrokeFromData = { _, _, _ -> null },
        ))

        val pasted = result.pastedMathWidgets.single()
        assertEquals(2, pasted.pageIndex)
        assertEquals(11L, pasted.notePageId)
        assertTrue(pasted.matchesCanvasNotePage(11L, 1))
        assertEquals(setOf(pasted.id), state.selectedMathWidgetIds)
        assertEquals(listOf(pasted), mathWidgets)
    }

    @Test
    fun applicationClipboardConvertsPageLocalStrokeTranslationAcrossPages() {
        val drawingData = DrawingData()
        val imageObjects = mutableListOf<ImageObjectData>()
        val state = StrokeSelectionState().apply {
            clipboardElements = CanvasElementClipboardPayload(
                strokes = listOf(
                    StrokeData(
                        id = 1,
                        points = listOf(PointData(10f, 20f, 1f, 0L)),
                        color = 0xff000000.toInt(),
                        width = 2f,
                        toolType = 0,
                        pageIndex = 0,
                        pageId = 10L,
                        coordinateSpace = StrokeCoordinateSpace.PageLocal,
                    ),
                ),
                images = listOf(
                    ImageObjectData(2L, 0, sourcePath = "images/a.webp", xOnPage = 10f, yOnPage = 120f, width = 20f, height = 20f),
                ),
                sourceBounds = SelectionBounds(10f, 120f, 100f, 200f),
                copiedAtMillis = 10L,
            )
        }
        val controller = SelectionSessionController(
            drawingData = drawingData,
            imageObjects = imageObjects,
            selectionController = SelectionController(),
            strokeSelectionState = state,
            historyController = CanvasHistoryController(drawingData, imageObjects),
        )
        var capturedTranslation = Offset.Unspecified

        val result = controller.pasteSelectionAt(
            anchorDocument = Offset(55f, 1_300f),
            targetPageIndex = 1,
            targetPageId = 11L,
            targetPageRect = RectF(0f, 1_200f, 800f, 2_200f),
            sourcePageRectForIndex = { RectF(0f, 100f, 800f, 1_100f) },
            selectionBoundsFromStrokeData = { null },
            selectionBoundsFromStrokes = { null },
            buildStrokeFromData = { _, dx, dy ->
                capturedTranslation = Offset(dx, dy)
                null
            },
        )

        assertTrue(result != null)
        assertEquals(0f, capturedTranslation.x)
        assertEquals(40f, capturedTranslation.y)
        assertEquals(1, result?.pastedImageObjects?.size)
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

    private fun motionEvent(action: Int, x: Float, y: Float, flags: Int = 0): MotionEvent = MotionEvent.obtain(
        0L,
        0L,
        action,
        1,
        arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_STYLUS
        }),
        arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 0.1f
        }),
        0,
        0,
        1f,
        1f,
        0,
        0,
        InputDevice.SOURCE_STYLUS,
        flags,
    )

    private fun twoPointerEvent(action: Int, flags: Int): MotionEvent = MotionEvent.obtain(
        0L, 1L, action, 2,
        Array(2) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_STYLUS } },
        Array(2) { index -> MotionEvent.PointerCoords().apply { x = index * 10f; y = index * 10f; pressure = 1f; size = 0.1f } },
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, flags,
    )
}
