package com.lavacrafter.notes.canvas.input

import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.ImmediateHistoryRedrawScheduler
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
        var requestedRadius = -1f
        var requestedPoint: Offset? = null
        val controller = CanvasEraserController(
            state = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null)),
            eraseStrokesAt = { x, y, radius, _ ->
                requestedPoint = Offset(x, y)
                requestedRadius = radius
                listOf(removedStroke)
            },
            eraserSizeProvider = { 60f },
            historyRedrawScheduler = ImmediateHistoryRedrawScheduler(onCommittedRedraw = { redrawCount += 1 }),
            currentBranchIdProvider = { "main" },
            persistRemovedStrokeIds = { _, ids -> persistedIds = ids },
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
