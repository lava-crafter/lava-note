package com.lavacrafter.notes.canvas.stroke

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasStrokeControllerTest {
    @Test
    fun canonicalCommittedStrokePrefersPendingPageLocalStroke() {
        val pendingStroke = testStroke(
            id = 7,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(10f, 20f, 40f, 60f),
        )
        val sdkStroke = testStroke(
            id = 7,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(1010f, 2020f, 1040f, 2060f),
        )

        val committed = canonicalCommittedStroke(pendingStroke, sdkStroke)

        assertSame(pendingStroke, committed)
        assertRectEquals(RectF(10f, 20f, 40f, 60f), committed.bounds)
    }

    @Test
    fun canonicalCommittedStrokeKeepsSdkInkStrokeForDocumentGlobalStroke() {
        val pendingStroke = testStroke(
            id = 9,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(1f, 2f, 3f, 4f),
        )
        val sdkStroke = testStroke(
            id = 9,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            bounds = RectF(100f, 200f, 300f, 400f),
        )

        val committed = canonicalCommittedStroke(pendingStroke, sdkStroke)

        assertSame(sdkStroke.inkStroke, committed.inkStroke)
        assertRectEquals(RectF(1f, 2f, 3f, 4f), committed.bounds)
    }

    @Test
    fun historyConfirmationKeepsRealtimeStrokeForTwoFramesBeforeCleanup() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null).apply {
            inProgressOverlayVisible = true
        }
        val drawingData = DrawingData()
        val inkId = allocateWithoutConstructor(InProgressStrokeId::class.java)
        val stroke = testStroke(
            id = 11,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(10f, 20f, 40f, 60f),
        )
        val backend = RecordingInkBackend()
        val scheduledFrames = ArrayDeque<() -> Unit>()
        var handoffStrokeAddCount = 0
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBrushProvider = { stroke.brush },
            currentStrokeUnitLengthCmProvider = { 0.01f },
            currentBranchIdProvider = { "test" },
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingStrokesByInkId = mutableMapOf(inkId to stroke),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = {},
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            onHandoffStrokeAdded = {
                handoffStrokeAddCount += 1
                true
            },
            onHandoffStrokeRemoveRequested = {},
            scheduleAfterNextFrame = { block -> scheduledFrames.addLast(block) },
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        assertTrue(controller.commitPendingStrokeOnce(inkId))
        assertTrue(
            controller.queueCommittedPendingStrokeHandoff(
                inkView = inkView,
                inkId = inkId,
                cleanupEvent = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0),
            )
        )
        assertEquals(0, handoffStrokeAddCount)

        controller.onHistoryStrokeIdsRendered(inkView, setOf(stroke.id))
        controller.onHistoryStrokeIdsRendered(inkView, setOf(stroke.id))

        assertTrue(backend.cancelInkStrokeCalls.isEmpty())
        assertEquals(1, scheduledFrames.size)

        scheduledFrames.removeFirst().invoke()
        assertTrue(backend.cancelInkStrokeCalls.isEmpty())
        assertEquals(1, scheduledFrames.size)

        scheduledFrames.removeFirst().invoke()
        assertEquals(listOf(inkId), backend.cancelInkStrokeCalls)
    }

    private fun assertRectEquals(expected: RectF, actual: RectF?) {
        requireNotNull(actual)
        assertEquals(expected.left, actual.left, 0.001f)
        assertEquals(expected.top, actual.top, 0.001f)
        assertEquals(expected.right, actual.right, 0.001f)
        assertEquals(expected.bottom, actual.bottom, 0.001f)
    }

    private fun testStroke(
        id: Int,
        coordinateSpace: StrokeCoordinateSpace,
        bounds: RectF,
    ): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = bounds,
            points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)),
            pageIndex = 2,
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

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private class RecordingInkBackend : InkInputBackend {
        override val name: String = "test"
        override val displayName: String = "Test"
        val cancelInkStrokeCalls = mutableListOf<InProgressStrokeId>()

        override fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long) = Unit
        override fun createInkBrush(brush: Brush): InkBrush = throw UnsupportedOperationException()
        override fun startStroke(event: MotionEvent, brush: Brush, pageIndex: Int, pageBounds: RectF, strokeUnitLengthCm: Float, coordinateSpace: StrokeCoordinateSpace, postStrokeCorrectionEnabled: Boolean): Int = throw UnsupportedOperationException()
        override fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) = Unit
        override fun finishStroke(id: Int, event: MotionEvent?): Stroke? = null
        override fun cancelStroke(id: Int) = Unit
        override fun allocateStrokeId(): Int = 0
        override fun ensureNextIdAtLeast(nextValue: Int) = Unit
        override fun toStrokeData(stroke: Stroke): StrokeData = throw UnsupportedOperationException()
        override fun buildStrokeFromData(strokeData: StrokeData): Stroke? = null
        override fun buildStrokeFromData(strokeData: StrokeData, strokeId: Int, translationX: Float, translationY: Float): Stroke? = null
        override fun buildStrokeFromPoints(strokeId: Int, brush: Brush, points: List<StrokePoint>, pageIndex: Int, strokeUnitLengthCm: Float, coordinateSpace: StrokeCoordinateSpace): Stroke? = null
        override fun buildStrokeFromInkStroke(strokeId: Int, brush: Brush, inkStroke: InkStroke, pageIndex: Int, points: List<StrokePoint>, strokeUnitLengthCm: Float, coordinateSpace: StrokeCoordinateSpace): Stroke = throw UnsupportedOperationException()
        override fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke, pageIndex: Int, coordinateSpace: StrokeCoordinateSpace): Stroke = throw UnsupportedOperationException()
        override fun startInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, brush: InkBrush, motionEventToWorldMatrix: Matrix, strokeToWorldMatrix: Matrix): InProgressStrokeId = throw UnsupportedOperationException()
        override fun addToInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId, predictedEvent: MotionEvent?) = Unit
        override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) = Unit
        override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) {
            cancelInkStrokeCalls += strokeId
        }
        override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> = emptyMap()
        override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) = Unit
    }
}
