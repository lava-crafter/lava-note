package com.lavacrafter.notes.canvas.input

import android.graphics.Color
import android.view.MotionEvent
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.ImmediateHistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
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
        val controller = CanvasEraserController(
            state = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null)),
            eraseStrokesAt = { _, _, radius, _ ->
                requestedRadius = radius
                listOf(removedStroke)
            },
            eraserSizeProvider = { 60f },
            historyRedrawScheduler = ImmediateHistoryRedrawScheduler(onCommittedRedraw = { redrawCount += 1 }),
            persistChanges = { _, block -> runBlocking { block() }; Job() },
            recordPendingOperation = {},
            compactNow = { null },
            currentBranchIdProvider = { "main" },
            noteId = 1L,
            contentRepository = testDocumentSource(onAppendRemoveMany = { persistedIds = it }),
            pendingOperationCount = AtomicInteger(0),
        )

        val event = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_MOVE, 10f, 20f, 0)
        try {
            controller.handleMove(
                pointerIndex = 0,
                eraserPageIndex = 2,
                currentScale = 1f,
                documentEvent = event,
            )
        } finally {
            event.recycle()
        }

        assertEquals(1, redrawCount)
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
            persistChanges = { _, block -> runBlocking { block() }; Job() },
            recordPendingOperation = {},
            compactNow = { null },
            currentBranchIdProvider = { "main" },
            noteId = 1L,
            contentRepository = testDocumentSource(),
            pendingOperationCount = AtomicInteger(0),
        )

        val event = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_MOVE, 10f, 20f, 0)
        try {
            listOf(0.5f, 1f, 2f, 4f).forEach { scale ->
                controller.handleMove(
                    pointerIndex = 0,
                    eraserPageIndex = 2,
                    currentScale = scale,
                    documentEvent = event,
                )
            }
        } finally {
            event.recycle()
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

    private fun testDocumentSource(
        onAppendRemoveMany: (List<Int>) -> Unit = {},
    ): DocumentSource {
        return object : DocumentSource {
            override suspend fun loadNote(noteId: Long): NoteLoadResult = throw UnsupportedOperationException()

            override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot = throw UnsupportedOperationException()

            override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): String? = null

            override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

            override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
                onAppendRemoveMany(targetIds)
            }

            override suspend fun appendClear(noteId: Long) = Unit

            override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = null

            override fun deleteNoteFiles(noteId: Long) = Unit

            override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) = Unit
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
