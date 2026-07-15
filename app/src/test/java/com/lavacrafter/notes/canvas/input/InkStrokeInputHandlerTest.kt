package com.lavacrafter.notes.canvas.input

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.canvas.stroke.StrokeCommitSource
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InkStrokeInputHandlerTest {
    @Test
    fun actionUpCommitsPendingStrokeAndQueuesCanonicalHandoffWithoutFinishingSdkStroke() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val dispatcher = TestInkStrokeInputCallbackDispatcher()
        val inkId = InProgressStrokeId()
        val backend = FinishingStrokeBackend(
            finishedStrokes = linkedMapOf(),
            strokeById = mapOf(101 to finishedStroke(101)),
        )
        val commitCalls = mutableListOf<Pair<InProgressStrokeId, StrokeCommitSource>>()
        val handoffCalls = mutableListOf<InProgressStrokeId>()
        val handoffCleanupActions = mutableListOf<Int>()
        val drainCalls = mutableListOf<Set<InProgressStrokeId>>()
        val handler = testHandler(
            state = state,
            backend = backend,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
            commitPendingStrokeOnce = { committedInkId, source ->
                commitCalls += committedInkId to source
                true
            },
            queueCommittedPendingStrokeHandoff = { _, queuedInkId, cleanupEvent ->
                handoffCalls += queuedInkId
                cleanupEvent?.let { handoffCleanupActions += it.actionMasked }
                cleanupEvent?.recycle()
                true
            },
            commitAndDrainFinishedSdkStrokes = { _, finished ->
                val drained = requireNotNull(finished)
                drainCalls += drained.keys
                drained.size
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        state.inProgressStrokeClipBounds = RectF(0f, 0f, 100f, 100f)

        finishStroke(handler, state, inkView, inkId, 101)

        assertEquals(listOf(inkId to StrokeCommitSource.PendingOnUp), commitCalls)
        assertEquals(listOf(inkId), handoffCalls)
        assertEquals(listOf(MotionEvent.ACTION_CANCEL), handoffCleanupActions)
        assertEquals(emptyList<Set<InProgressStrokeId>>(), drainCalls)
        assertEquals(emptyList<InProgressStrokeId>(), backend.finishInkStrokeCalls)
        assertEquals(0, dispatcher.scheduledTaskCount())
        assertEquals(RectF(0f, 0f, 100f, 100f), state.inProgressStrokeClipBounds)
    }

    @Test
    fun actionUpClearsActiveStateWhenFinishInkStrokeThrows() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val dispatcher = TestInkStrokeInputCallbackDispatcher()
        val inkId = InProgressStrokeId()
        val backend = FinishingStrokeBackend(
            finishedStrokes = linkedMapOf(),
            strokeById = mapOf(101 to finishedStroke(101)),
            throwOnFinishInkStroke = true,
        )
        val commitCalls = mutableListOf<StrokeCommitSource>()
        val handler = testHandler(
            state = state,
            backend = backend,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
            commitPendingStrokeOnce = { _, source ->
                commitCalls += source
                true
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        finishStroke(handler, state, inkView, inkId, 101)

        assertEquals(listOf(StrokeCommitSource.PendingOnUp), commitCalls)
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertEquals(-1, state.activePointerId)
        assertTrue(backend.cancelInkStrokeCalls.contains(inkId))
        assertEquals(0, dispatcher.scheduledTaskCount())
    }

    @Test
    fun finishedInkDrainCoalescesMultiplePendingInkIdsIntoOneRetry() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val dispatcher = TestInkStrokeInputCallbackDispatcher()
        val firstInkId = InProgressStrokeId()
        val secondInkId = InProgressStrokeId()
        val finishedInkStrokes = linkedMapOf(
            firstInkId to allocateWithoutConstructor(InkStroke::class.java),
            secondInkId to allocateWithoutConstructor(InkStroke::class.java),
        )
        val backend = FinishingStrokeBackend(
            finishedStrokes = finishedInkStrokes,
            strokeById = mapOf(
                101 to finishedStroke(101),
                202 to finishedStroke(202),
            ),
        )
        val drainCalls = mutableListOf<Set<InProgressStrokeId>>()
        val handler = testHandler(
            state = state,
            backend = backend,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
            commitAndDrainFinishedSdkStrokes = { _, finished ->
                val drained = requireNotNull(finished)
                drainCalls += drained.keys
                backend.finishedStrokes.keys.removeAll(drained.keys)
                drained.size
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        finishStroke(handler, state, inkView, firstInkId, 101)
        finishStroke(handler, state, inkView, secondInkId, 202)

        assertEquals(1, dispatcher.scheduledTaskCount())
        dispatcher.advanceTimeBy(63L)
        assertEquals(emptyList<Set<InProgressStrokeId>>(), drainCalls)

        dispatcher.advanceTimeBy(1L)
        assertEquals(listOf(setOf(firstInkId, secondInkId)), drainCalls)
        assertEquals(0, dispatcher.scheduledTaskCount())
    }

    @Test
    fun shapesStartStrokeInPageLocalSpace() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = CapturingStartStrokeBackend()
        val handler = testHandler(
            state = state,
            backend = backend,
            currentBrush = { Brush(type = ToolType.SHAPES, color = Color.BLACK, size = 8f) },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val event = motionEvent(
            downTimeMs = 0L,
            eventTimeMs = 0L,
            action = MotionEvent.ACTION_DOWN,
            x = 10f,
            y = 20f,
        )

        try {
            try {
                handler.handleTouchEvent(
                    inkView = inkView,
                    event = event,
                    rawEvent = event,
                    activePointerId = -1,
                    actionIndex = 0,
                    pointerId = 0,
                    documentEvent = event,
                    pageGeometry = PageGeometry(
                        pageIndex = 18119,
                        visualPageRect = RectF(91f, 15_040_364f, 703f, 15_041_156f),
                        inputAcceptRect = RectF(86f, 15_040_360f, 707f, 15_041_160f),
                    ),
                    eventToDocumentMatrix = Matrix(),
                    isStylusLikeTool = true,
                )
            } catch (_: StopAfterStartStroke) {
                // Expected: backend stops immediately after startStroke capture.
            }
        } finally {
            event.recycle()
        }

        val capturedPageBounds = requireNotNull(backend.capturedPageBounds)
        assertEquals(StrokeCoordinateSpace.PageLocal, backend.capturedCoordinateSpace)
        assertEquals(0f, capturedPageBounds.left, 0.001f)
        assertEquals(0f, capturedPageBounds.top, 0.001f)
        assertEquals(612f, capturedPageBounds.right, 0.001f)
        assertEquals(792f, capturedPageBounds.bottom, 0.001f)
        assertEquals(listOf(5L), backend.preparedHandoffDebounceMs)
        assertEquals(false, backend.capturedPostStrokeCorrectionEnabled)
        assertNotNull(state.inProgressStrokeId)
    }

    @Test
    fun actionDownSnapshotsPostStrokeCorrectionSettingForTheStroke() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = CapturingStartStrokeBackend()
        var correctionEnabled = false
        val handler = testHandler(
            state = state,
            backend = backend,
            postStrokeCorrectionEnabled = { correctionEnabled },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val event = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            try {
                handler.handleTouchEvent(
                    inkView = inkView,
                    event = event,
                    rawEvent = event,
                    activePointerId = -1,
                    actionIndex = 0,
                    pointerId = 0,
                    documentEvent = event,
                    pageGeometry = PageGeometry(
                        pageIndex = 0,
                        visualPageRect = RectF(0f, 0f, 100f, 100f),
                        inputAcceptRect = RectF(0f, 0f, 100f, 100f),
                    ),
                    eventToDocumentMatrix = Matrix(),
                    isStylusLikeTool = true,
                )
            } catch (_: StopAfterStartStroke) {
                // Expected: backend stops immediately after startStroke capture.
            }
            correctionEnabled = true
        } finally {
            event.recycle()
        }

        assertEquals(false, backend.capturedPostStrokeCorrectionEnabled)
    }

    private fun testHandler(
        state: CanvasUiState,
        backend: InkInputBackend,
        currentBrush: () -> Brush = { Brush(type = ToolType.HIGHLIGHTER, color = Color.YELLOW, size = 10f) },
        postStrokeCorrectionEnabled: () -> Boolean = { false },
        callbackDispatcher: InkStrokeInputCallbackDispatcher = TestInkStrokeInputCallbackDispatcher(),
        clock: () -> Long = { 0L },
        commitPendingStrokeOnce: (InProgressStrokeId, StrokeCommitSource) -> Boolean = { _: InProgressStrokeId, _: StrokeCommitSource -> false },
        queueCommittedPendingStrokeHandoff: (InProgressStrokesView, InProgressStrokeId, MotionEvent?) -> Boolean = { _: InProgressStrokesView, _: InProgressStrokeId, cleanupEvent: MotionEvent? ->
            cleanupEvent?.recycle()
            false
        },
        commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int = { _: InProgressStrokesView, _: Map<InProgressStrokeId, InkStroke>? -> 0 },
    ): InkStrokeInputHandler {
        return InkStrokeInputHandler(
            state = state,
            currentBrush = currentBrush,
            postStrokeCorrectionEnabled = postStrokeCorrectionEnabled,
            currentStrokeUnitLengthCm = { 0.01f },
            displayRefreshRate = { 60f },
            isSamsungSpenLike = { false },
            commitPendingStrokeOnce = commitPendingStrokeOnce,
            queueCommittedPendingStrokeHandoff = queueCommittedPendingStrokeHandoff,
            commitPendingStrokeAfterSdkUnavailable = { _: InProgressStrokesView, _: InProgressStrokeId, _: MotionEvent? -> false },
            commitAndDrainFinishedSdkStrokes = commitAndDrainFinishedSdkStrokes,
            commitOrQueueFinishedStroke = {},
            onUpdateTouchNavigationTracking = { _: List<Offset> -> },
            onActivePointerIdChanged = { pointerId -> state.activePointerId = pointerId },
            onActivePredictionSessionChanged = { session: StrokePredictionSession? -> state.activePredictionSession = session },
            onInProgressInkIdChanged = { inkId -> state.inProgressInkId = inkId },
            onInProgressStrokeIdChanged = { strokeId -> state.inProgressStrokeId = strokeId },
            onActiveStrokePageIndexChanged = { pageIndex -> state.activeStrokePageIndex = pageIndex },
            onActiveStrokePageBoundsChanged = { bounds -> state.activeStrokePageBounds = bounds },
            onActiveStrokeCoordinateSpaceChanged = { coordinateSpace -> state.activeStrokeCoordinateSpace = coordinateSpace },
            onActiveStrokeEventToDocumentMatrixChanged = { matrix -> state.activeStrokeEventToDocumentMatrix = matrix },
            onInProgressOverlayVisibleChanged = { visible -> state.inProgressOverlayVisible = visible },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            onRealtimeInputStarted = {},
            onRealtimeInputEnded = {},
            viewportProvider = { CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f) },
            inkBackend = backend,
            inProgressInkBrushes = mutableMapOf(),
            committedInkIds = mutableMapOf(),
            pendingStrokesByInkId = mutableMapOf(),
            pendingFinishedInkIds = mutableMapOf(),
            callbackDispatcher = callbackDispatcher,
            clock = clock,
        )
    }

    private fun finishStroke(
        handler: InkStrokeInputHandler,
        state: CanvasUiState,
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        strokeId: Int,
    ) {
        state.activePointerId = 0
        state.inProgressInkId = inkId
        state.inProgressStrokeId = strokeId
        state.activeStrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal
        val event = motionEvent(
            downTimeMs = 0L,
            eventTimeMs = 0L,
            action = MotionEvent.ACTION_UP,
            x = 10f,
            y = 20f,
        )

        try {
            handler.handleTouchEvent(
                inkView = inkView,
                event = event,
                rawEvent = event,
                activePointerId = 0,
                actionIndex = 0,
                pointerId = 0,
                documentEvent = event,
                pageGeometry = null,
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )
        } finally {
            event.recycle()
        }
    }

    private fun finishedStroke(id: Int): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            pageIndex = 0,
        )
    }

    private class CapturingStartStrokeBackend : InkInputBackend {
        override val name: String = "test"
        override val displayName: String = "Test"
        var capturedPageBounds: RectF? = null
            private set
        var capturedCoordinateSpace: StrokeCoordinateSpace? = null
            private set
        var capturedPostStrokeCorrectionEnabled: Boolean? = null
            private set
        val preparedHandoffDebounceMs = mutableListOf<Long>()

        override fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long) {
            preparedHandoffDebounceMs += handoffDebounceTimeMs
        }

        override fun createInkBrush(brush: Brush): InkBrush {
            throw StopAfterStartStroke()
        }

        override fun startStroke(
            event: MotionEvent,
            brush: Brush,
            pageIndex: Int,
            pageBounds: RectF,
            strokeUnitLengthCm: Float,
            coordinateSpace: StrokeCoordinateSpace,
            postStrokeCorrectionEnabled: Boolean,
        ): Int {
            capturedPageBounds = RectF(pageBounds)
            capturedCoordinateSpace = coordinateSpace
            capturedPostStrokeCorrectionEnabled = postStrokeCorrectionEnabled
            return 42
        }

        override fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) = Unit
        override fun finishStroke(id: Int, event: MotionEvent?): Stroke? = null
        override fun cancelStroke(id: Int) = Unit
        override fun allocateStrokeId(): Int = 42
        override fun ensureNextIdAtLeast(nextValue: Int) = Unit
        override fun toStrokeData(stroke: Stroke): StrokeData = throw UnsupportedOperationException()
        override fun buildStrokeFromData(strokeData: StrokeData): Stroke? = null
        override fun buildStrokeFromData(strokeData: StrokeData, strokeId: Int, translationX: Float, translationY: Float): Stroke? = null
        override fun buildStrokeFromPoints(
            strokeId: Int,
            brush: Brush,
            points: List<StrokePoint>,
            pageIndex: Int,
            strokeUnitLengthCm: Float,
            coordinateSpace: StrokeCoordinateSpace,
        ): Stroke? = null
        override fun buildStrokeFromInkStroke(
            strokeId: Int,
            brush: Brush,
            inkStroke: InkStroke,
            pageIndex: Int,
            points: List<StrokePoint>,
            strokeUnitLengthCm: Float,
            coordinateSpace: StrokeCoordinateSpace,
        ): Stroke = throw UnsupportedOperationException()
        override fun buildStrokeFromInkStroke(
            brush: Brush,
            inkStroke: InkStroke,
            pageIndex: Int,
            coordinateSpace: StrokeCoordinateSpace,
        ): Stroke = throw UnsupportedOperationException()
        override fun startInkStroke(
            view: InProgressStrokesView,
            event: MotionEvent,
            pointerId: Int,
            brush: InkBrush,
            motionEventToWorldMatrix: Matrix,
            strokeToWorldMatrix: Matrix,
        ): InProgressStrokeId = throw UnsupportedOperationException()
        override fun addToInkStroke(
            view: InProgressStrokesView,
            event: MotionEvent,
            pointerId: Int,
            strokeId: InProgressStrokeId,
            predictedEvent: MotionEvent?,
        ) = Unit
        override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) = Unit
        override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) = Unit
        override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> = emptyMap()
        override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) = Unit
    }

    private class FinishingStrokeBackend(
        val finishedStrokes: LinkedHashMap<InProgressStrokeId, InkStroke>,
        private val strokeById: Map<Int, Stroke>,
        private val throwOnFinishInkStroke: Boolean = false,
    ) : InkInputBackend {
        override val name: String = "test"
        override val displayName: String = "Test"
        val cancelInkStrokeCalls = mutableListOf<InProgressStrokeId>()
        val finishInkStrokeCalls = mutableListOf<InProgressStrokeId>()

        override fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long) = Unit
        override fun createInkBrush(brush: Brush): InkBrush = throw UnsupportedOperationException()
        override fun startStroke(
            event: MotionEvent,
            brush: Brush,
            pageIndex: Int,
            pageBounds: RectF,
            strokeUnitLengthCm: Float,
            coordinateSpace: StrokeCoordinateSpace,
            postStrokeCorrectionEnabled: Boolean,
        ): Int = throw UnsupportedOperationException()

        override fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) = Unit
        override fun finishStroke(id: Int, event: MotionEvent?): Stroke? = strokeById[id]
        override fun cancelStroke(id: Int) = Unit
        override fun allocateStrokeId(): Int = 0
        override fun ensureNextIdAtLeast(nextValue: Int) = Unit
        override fun toStrokeData(stroke: Stroke): StrokeData = throw UnsupportedOperationException()
        override fun buildStrokeFromData(strokeData: StrokeData): Stroke? = null
        override fun buildStrokeFromData(strokeData: StrokeData, strokeId: Int, translationX: Float, translationY: Float): Stroke? = null
        override fun buildStrokeFromPoints(
            strokeId: Int,
            brush: Brush,
            points: List<StrokePoint>,
            pageIndex: Int,
            strokeUnitLengthCm: Float,
            coordinateSpace: StrokeCoordinateSpace,
        ): Stroke? = null
        override fun buildStrokeFromInkStroke(
            strokeId: Int,
            brush: Brush,
            inkStroke: InkStroke,
            pageIndex: Int,
            points: List<StrokePoint>,
            strokeUnitLengthCm: Float,
            coordinateSpace: StrokeCoordinateSpace,
        ): Stroke = throw UnsupportedOperationException()
        override fun buildStrokeFromInkStroke(
            brush: Brush,
            inkStroke: InkStroke,
            pageIndex: Int,
            coordinateSpace: StrokeCoordinateSpace,
        ): Stroke = throw UnsupportedOperationException()
        override fun startInkStroke(
            view: InProgressStrokesView,
            event: MotionEvent,
            pointerId: Int,
            brush: InkBrush,
            motionEventToWorldMatrix: Matrix,
            strokeToWorldMatrix: Matrix,
        ): InProgressStrokeId = throw UnsupportedOperationException()
        override fun addToInkStroke(
            view: InProgressStrokesView,
            event: MotionEvent,
            pointerId: Int,
            strokeId: InProgressStrokeId,
            predictedEvent: MotionEvent?,
        ) = Unit
        override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) {
            finishInkStrokeCalls += strokeId
            if (throwOnFinishInkStroke) {
                throw IllegalStateException("finish failed")
            }
        }
        override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) {
            cancelInkStrokeCalls += strokeId
        }
        override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> = LinkedHashMap(finishedStrokes)
        override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) = Unit
    }

    private class StopAfterStartStroke : RuntimeException()

    private class TestInkStrokeInputCallbackDispatcher : InkStrokeInputCallbackDispatcher {
        private data class ScheduledTask(
            val runnable: Runnable,
            val dueAtMs: Long,
            val sequenceNumber: Long,
        )

        var currentTimeMs: Long = 0L
            private set

        private var nextSequenceNumber: Long = 0L
        private val tasks = mutableListOf<ScheduledTask>()

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            tasks += ScheduledTask(
                runnable = runnable,
                dueAtMs = currentTimeMs + delayMs.coerceAtLeast(0L),
                sequenceNumber = nextSequenceNumber++,
            )
        }

        override fun removeCallbacks(runnable: Runnable) {
            tasks.removeAll { it.runnable === runnable }
        }

        fun scheduledTaskCount(): Int = tasks.size

        fun advanceTimeBy(deltaMs: Long) {
            currentTimeMs += deltaMs
            while (true) {
                val nextTask = tasks
                    .filter { it.dueAtMs <= currentTimeMs }
                    .minWithOrNull(compareBy<ScheduledTask>({ it.dueAtMs }, { it.sequenceNumber }))
                    ?: return
                tasks.remove(nextTask)
                nextTask.runnable.run()
            }
        }
    }

    private fun motionEvent(
        downTimeMs: Long,
        eventTimeMs: Long,
        action: Int,
        x: Float,
        y: Float,
    ): MotionEvent {
        val pointerProperties = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            }
        )
        val pointerCoords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            }
        )
        return MotionEvent.obtain(
            downTimeMs,
            eventTimeMs,
            action,
            1,
            pointerProperties,
            pointerCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_STYLUS,
            0,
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
