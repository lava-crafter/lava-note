package com.lavacrafter.notes.canvas.input

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.ImmediateHistoryRedrawScheduler
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasEraserControllerTest {
    @Test
    fun handleMoveRequestsRedrawWhenStrokesAreErased() {
        val removedStroke = testStroke(id = 7)
        var redrawCount = 0
        var persistedIds: List<Int>? = null
        var discardedHandoffIds: Set<Int>? = null
        var requestedRadius = -1f
        var requestedPoint: Offset? = null
        val inputState = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null))
        val controller = CanvasEraserController(
            state = inputState,
            eraseStrokesAt = { x, y, radius, _ ->
                requestedPoint = Offset(x, y)
                requestedRadius = radius
                listOf(removedStroke)
            },
            eraserSizeProvider = { 60f },
            historyRedrawScheduler = ImmediateHistoryRedrawScheduler(onCommittedRedraw = { redrawCount += 1 }),
            currentBranchIdProvider = { "main" },
            persistRemovedStrokeIds = { _, ids -> persistedIds = ids },
            discardErasedStrokeHandoffs = { discardedHandoffIds = it },
        )

        controller.handleMove(
            eraserPageIndex = 2,
            currentScale = 1f,
            documentPoint = Offset(10f, 20f),
        )

        assertEquals(1, redrawCount)
        assertEquals(Offset(10f, 20f), requestedPoint)
        assertEquals(30f, requestedRadius, 0.0001f)
        assertEquals(listOf(7), persistedIds)
        assertEquals(setOf(7), discardedHandoffIds)
        assertEquals(Offset(10f, 20f), inputState.cursorPosition)
        assertEquals(true, inputState.isEraserActive)
    }

    @Test
    fun handleDownOwnsOnePointerUntilTheEraserStreamIsCancelled() {
        val inputState = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null))
        val controller = CanvasEraserController(
            state = inputState,
            eraseStrokesAt = { _, _, _, _ -> emptyList() },
            eraserSizeProvider = { 40f },
            historyRedrawScheduler = ImmediateHistoryRedrawScheduler(onCommittedRedraw = { _, _ -> }),
            currentBranchIdProvider = { "main" },
            persistRemovedStrokeIds = { _, _ -> },
        )

        controller.handleDown(
            pointerId = 7,
            eventToDocumentMatrix = Matrix(),
            currentScale = 2f,
            pageGeometry = PageGeometry(
                pageIndex = 3,
                pageId = 4L,
                visualPageRect = RectF(0f, 0f, 100f, 100f),
                inputAcceptRect = RectF(-5f, -5f, 105f, 105f),
            ),
            documentPoint = Offset(12f, 24f),
        )

        assertEquals(7, inputState.activePointerId)
        assertEquals(3, inputState.activeStrokePageIndex)
        assertEquals(Offset(12f, 24f), inputState.cursorPosition)
        assertEquals(true, inputState.isEraserActive)

        controller.handleUpOrCancel()

        assertEquals(-1, inputState.activePointerId)
        assertEquals(null, inputState.activeStrokePageIndex)
        assertEquals(null, inputState.cursorPosition)
        assertEquals(false, inputState.isEraserActive)
    }

    /** Phase 8C §3.6: the history groups a gesture's erasures between these two calls. */
    @Test
    fun aGestureStartsBeforeTheFirstHitTestAndEndsOnUpOrCancel() {
        val calls = mutableListOf<String>()
        val controller = CanvasEraserController(
            state = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null)),
            eraseStrokesAt = { _, _, _, _ -> calls += "erase"; emptyList() },
            eraserSizeProvider = { 40f },
            historyRedrawScheduler = ImmediateHistoryRedrawScheduler(onCommittedRedraw = { _, _ -> }),
            currentBranchIdProvider = { "main" },
            persistRemovedStrokeIds = { _, _ -> },
            onEraseGestureStarted = { calls += "start" },
            onEraseGestureEnded = { calls += "end" },
        )
        controller.handleDown(
            pointerId = 1,
            eventToDocumentMatrix = Matrix(),
            currentScale = 1f,
            pageGeometry = PageGeometry(pageIndex = 0, pageId = 1L, visualPageRect = RectF(0f, 0f, 100f, 100f),
                inputAcceptRect = RectF(0f, 0f, 100f, 100f)),
            documentPoint = Offset(1f, 1f),
        )
        controller.handleMove(eraserPageIndex = 0, currentScale = 1f, documentPoint = Offset(2f, 2f))
        controller.handleUpOrCancel()

        assertEquals(listOf("start", "erase", "erase", "end"), calls)
    }

    @Test
    fun handleMoveUsesScreenStableRadiusAcrossZoomLevels() {
        val requestedRadii = mutableListOf<Float>()
        val controller = CanvasEraserController(
            state = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null)),
            eraseStrokesAt = { _, _, radius, _ ->
                requestedRadii += radius
                emptyList()
            },
            eraserSizeProvider = { 40f },
            historyRedrawScheduler = ImmediateHistoryRedrawScheduler(onCommittedRedraw = { _, _ -> }),
            currentBranchIdProvider = { "main" },
            persistRemovedStrokeIds = { _, _ -> },
        )

        listOf(0.5f, 1f, 2f, 4f).forEach { scale ->
            controller.handleMove(
                eraserPageIndex = 2,
                currentScale = scale,
                documentPoint = Offset(10f, 20f),
            )
        }

        assertEquals(listOf(40f, 20f, 10f, 5f), requestedRadii)
    }

    private fun testStroke(id: Int): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            pageIndex = 0,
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
