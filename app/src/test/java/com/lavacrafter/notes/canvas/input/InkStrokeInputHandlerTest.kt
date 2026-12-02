// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import androidx.input.motionprediction.MotionEventPredictor
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.manager.MotionEventPredictorFactory
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PressureResponse
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InkStrokeInputHandlerTest {
    @Test
    fun pressureChangesDuringAStrokeKeepTheCapturedResponseUntilNextDown() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val metadata = mutableMapOf<InProgressStrokeId, PendingInkStrokeMetadata>()
        val initial = Brush(type = ToolType.PEN, color = Color.BLACK, size = 30f,
            pressureResponse = PressureResponse(0.2f, 0.8f, 0.2f))
        var current = initial
        val handler = testHandler(state, backend, metadata = metadata, currentBrush = { current })
        val view = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)
        val move = motionEvent(0L, 16L, MotionEvent.ACTION_MOVE, 20f, 20f)
        try {
            assertTrue(dispatchInput(handler, view, down, -1, pageGeometry()))
            current = initial.copy(size = 50f, pressureResponse = PressureResponse(0.1f, 0.9f, 0.5f))
            assertTrue(dispatchInput(handler, view, move, 0, pageGeometry()))
            assertEquals(initial, metadata[backend.inkId]!!.brush)
            val nextState = CanvasUiState(initialSavedCanvasPageHeight = null)
            val nextBackend = RecordingInkBackend()
            val nextMetadata = mutableMapOf<InProgressStrokeId, PendingInkStrokeMetadata>()
            val nextHandler = testHandler(nextState, nextBackend, metadata = nextMetadata, currentBrush = { current })
            assertTrue(dispatchInput(nextHandler, view, down, -1, pageGeometry()))
            assertEquals(current, nextMetadata[nextBackend.inkId]!!.brush)
        } finally {
            down.recycle()
            move.recycle()
        }
    }

    @Test
    fun actionDownStartsOnlyAndroidxAndStoresPageLocalMetadata() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val metadata = mutableMapOf<InProgressStrokeId, PendingInkStrokeMetadata>()
        val handler = testHandler(state, backend, metadata = metadata)
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val event = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            val handled = handler.handleTouchEvent(
                inkView = inkView,
                event = event,
                rawEvent = event,
                activePointerId = -1,
                actionIndex = 0,
                pointerId = 0,
                documentPoint = Offset(10f, 20f),
                pageGeometry = PageGeometry(
                    pageIndex = 18119,
                    pageId = 77L,
                    visualPageRect = RectF(91f, 15_040_364f, 703f, 15_041_156f),
                    inputAcceptRect = RectF(86f, 15_040_360f, 707f, 15_041_160f),
                ),
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )

            assertTrue(handled)
        } finally {
            event.recycle()
        }

        assertEquals(1, backend.startInkStrokeCalls)
        assertTrue(state.activeStylusStroke)
        assertEquals(42, state.inProgressStrokeId)
        assertEquals(backend.inkId, state.inProgressInkId)
        val stored = requireNotNull(metadata[backend.inkId])
        assertEquals(42, stored.strokeId)
        assertEquals(1L, stored.noteId)
        assertEquals("main", stored.branchId)
        assertEquals(18119, stored.pageIndex)
        assertEquals(77L, stored.pageId)
        assertEquals(StrokeCoordinateSpace.PageLocal, stored.coordinateSpace)
        assertEquals(9L, stored.startSceneGeneration)
        assertNotNull(state.activePredictionSession)
    }

    @Test
    fun stylusPrimaryDownRequestsUnbufferedDispatchAfterAndroidxStart() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val requests = mutableListOf<UnbufferedDispatchRequest>()
        val handler = testHandler(
            state = state,
            backend = backend,
            unbufferedDispatchRequester = UnbufferedDispatchRequester { inkView, event ->
                requests += UnbufferedDispatchRequest(
                    inkView = inkView,
                    event = event,
                    startCallsWhenRequested = backend.startInkStrokeCalls,
                )
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            assertTrue(dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry()))
        } finally {
            down.recycle()
        }

        val request = requests.single()
        assertSame(inkView, request.inkView)
        assertSame(down, request.event)
        assertEquals(1, request.startCallsWhenRequested)
    }

    @Test
    fun unbufferedDispatchIsNotRequestedForNonPrimaryOrNonStylusDown() {
        val requests = mutableListOf<UnbufferedDispatchRequest>()
        val requester = UnbufferedDispatchRequester { inkView, event ->
            requests += UnbufferedDispatchRequest(inkView, event, 0)
        }
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        val nonPrimaryState = CanvasUiState(initialSavedCanvasPageHeight = null)
        val nonPrimaryEvent = motionEvent(0L, 0L, MotionEvent.ACTION_POINTER_DOWN, 10f, 20f)
        try {
            assertTrue(
                dispatchInput(
                    handler = testHandler(nonPrimaryState, RecordingInkBackend(), unbufferedDispatchRequester = requester),
                    inkView = inkView,
                    event = nonPrimaryEvent,
                    activePointerId = -1,
                    pageGeometry = pageGeometry(),
                ),
            )
        } finally {
            nonPrimaryEvent.recycle()
        }

        val nonStylusState = CanvasUiState(initialSavedCanvasPageHeight = null)
        val nonStylusEvent = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)
        try {
            assertTrue(
                dispatchInput(
                    handler = testHandler(nonStylusState, RecordingInkBackend(), unbufferedDispatchRequester = requester),
                    inkView = inkView,
                    event = nonStylusEvent,
                    activePointerId = -1,
                    pageGeometry = pageGeometry(),
                    isStylusLikeTool = false,
                ),
            )
        } finally {
            nonStylusEvent.recycle()
        }

        assertTrue(requests.isEmpty())
    }

    @Test
    fun actionDownDoesNotCreatePredictionSessionWhenUserPredictionIsDisabled() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        var predictorFactoryCalls = 0
        val handler = testHandler(
            state = state,
            backend = backend,
            strokePredictionEnabled = false,
            predictorFactory = MotionEventPredictorFactory {
                predictorFactoryCalls += 1
                null
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            assertTrue(dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry()))
        } finally {
            down.recycle()
        }

        assertEquals(1, backend.startInkStrokeCalls)
        assertNull(state.activePredictionSession)
        assertEquals(0, predictorFactoryCalls)
    }

    @Test
    fun preparedPredictorIsReusedWhenTheStrokeStarts() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val predictor = RecordingPredictor()
        var predictorFactoryCalls = 0
        val handler = testHandler(
            state = state,
            backend = backend,
            predictorFactory = MotionEventPredictorFactory {
                predictorFactoryCalls += 1
                predictor
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            handler.prepareStrokePrediction(inkView)
            dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry())
        } finally {
            down.recycle()
        }

        assertEquals(1, predictorFactoryCalls)
        assertEquals(1, predictor.recordCalls)
        assertNotNull(state.activePredictionSession)
    }

    @Test
    fun lazyPredictorCreationHappensAfterAndroidxStrokeStart() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        var startCallsAtPredictorCreation = -1
        val handler = testHandler(
            state = state,
            backend = backend,
            predictorFactory = MotionEventPredictorFactory {
                startCallsAtPredictorCreation = backend.startInkStrokeCalls
                RecordingPredictor()
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry())
        } finally {
            down.recycle()
        }

        assertEquals(1, startCallsAtPredictorCreation)
    }

    @Test
    fun moveForwardsPredictedEventToTheBackendAndRecyclesIt() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val predicted = motionEvent(0L, 18L, MotionEvent.ACTION_MOVE, 16f, 26f)
        val predictor = RecordingPredictor(null, predicted)
        val recycledEvents = mutableListOf<MotionEvent>()
        val handler = testHandler(
            state = state,
            backend = backend,
            predictorFactory = MotionEventPredictorFactory { predictor },
            recyclePredictedEvent = { event ->
                recycledEvents += event
                event.recycle()
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)
        val firstMove = motionEvent(0L, 5L, MotionEvent.ACTION_MOVE, 12f, 22f)
        val move = motionEvent(0L, 10L, MotionEvent.ACTION_MOVE, 14f, 24f)

        try {
            dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry())
            dispatchInput(handler, inkView, firstMove, activePointerId = 0)
            dispatchInput(handler, inkView, move, activePointerId = 0)
        } finally {
            down.recycle()
            firstMove.recycle()
            move.recycle()
        }

        val call = backend.addInkStrokeCalls.last()
        assertSame(move, call.event)
        assertSame(predicted, call.predictedEvent)
        assertEquals(listOf(predicted), recycledEvents)
        assertEquals(3, predictor.recordCalls)
        assertEquals(2, predictor.predictCalls)
    }

    @Test
    fun actionUpFinishesAndroidxWithoutFinishingAppOwnedStroke() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val dispatcher = TestInkStrokeInputCallbackDispatcher()
        val backend = RecordingInkBackend()
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            pendingFinished = pendingFinished,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        prepareActiveStroke(state, backend.inkId, 42)
        val event = motionEvent(0L, 10L, MotionEvent.ACTION_UP, 12f, 22f)

        try {
            handler.handleTouchEvent(
                inkView = inkView,
                event = event,
                rawEvent = event,
                activePointerId = 0,
                actionIndex = 0,
                pointerId = 0,
                documentPoint = Offset(12f, 22f),
                pageGeometry = null,
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )
        } finally {
            event.recycle()
        }

        assertEquals(listOf(backend.inkId), backend.finishInkStrokeCalls)
        assertEquals(true, pendingFinished[backend.inkId])
        assertEquals(1, dispatcher.scheduledTaskCount())
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertFalse(state.activeStylusStroke)
        assertEquals(-1, state.activePointerId)
        assertTrue(completionTracker.hasPendingAndroidxInkCompletion)
    }

    @Test
    fun actionUpClearsPendingStateWhenAndroidxFinishThrows() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend().apply {
            finishInkStrokeError = IllegalStateException("finish failed")
        }
        val metadata = mutableMapOf(
            backend.inkId to PendingInkStrokeMetadata(
                noteId = 1L,
                branchId = "main",
                strokeId = 42,
                brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
                pageIndex = 0,
                pageId = 1L,
                strokeUnitLengthCm = 0.01f,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            )
        )
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            metadata = metadata,
            pendingFinished = pendingFinished,
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        prepareActiveStroke(state, backend.inkId, 42)
        val event = motionEvent(0L, 10L, MotionEvent.ACTION_UP, 12f, 22f)

        try {
            handler.handleTouchEvent(
                inkView = inkView,
                event = event,
                rawEvent = event,
                activePointerId = 0,
                actionIndex = 0,
                pointerId = 0,
                documentPoint = Offset(12f, 22f),
                pageGeometry = null,
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )
        } finally {
            event.recycle()
        }

        assertEquals(listOf(backend.inkId), backend.finishInkStrokeCalls)
        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertFalse(metadata.containsKey(backend.inkId))
        assertFalse(pendingFinished.containsKey(backend.inkId))
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertFalse(completionTracker.hasPendingAndroidxInkCompletion)
        assertEquals("finish-stroke-failed", completionTracker.currentFailure?.reason)
        assertFalse(state.activeStylusStroke)
        assertFalse(state.inProgressOverlayVisible)
        assertNull(state.inProgressStrokeClipBounds)
    }

    @Test
    fun explicitCancellationDisposesBackendStrokeBeforeClearingRoutingState() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val brushes = mutableMapOf<InProgressStrokeId, Brush>()
        val metadata = mutableMapOf<InProgressStrokeId, PendingInkStrokeMetadata>()
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            inProgressBrushes = brushes,
            metadata = metadata,
            pendingFinished = pendingFinished,
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)

        try {
            dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry())
        } finally {
            down.recycle()
        }
        backend.onCancelInkStroke = {
            assertEquals(backend.inkId, state.inProgressInkId)
            assertEquals(42, state.inProgressStrokeId)
            assertEquals(0, state.activePointerId)
        }

        assertTrue(handler.cancelActiveStroke(reason = "tool-change"))

        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertEquals(listOf(MotionEvent.ACTION_CANCEL), backend.cancelInkStrokeActions)
        assertTrue(brushes.isEmpty())
        assertTrue(metadata.isEmpty())
        assertTrue(pendingFinished.isEmpty())
        assertFalse(completionTracker.hasPendingAndroidxInkCompletion)
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertNull(state.activePredictionSession)
        assertEquals(MotionEvent.INVALID_POINTER_ID, state.activePointerId)
        assertFalse(state.activeStylusStroke)
        assertFalse(state.inProgressOverlayVisible)
        assertNull(state.inProgressStrokeClipBounds)
    }

    @Test
    fun cancellationWithoutAnActiveStrokePreservesPendingHandoffPresentation() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null).apply {
            inProgressOverlayVisible = true
            inProgressStrokeClipBounds = RectF(0f, 0f, 100f, 100f)
        }
        val pendingInkId = InProgressStrokeId()
        val pendingFinished = mutableMapOf(pendingInkId to true)
        val handler = testHandler(
            state = state,
            backend = RecordingInkBackend(),
            pendingFinished = pendingFinished,
        )

        assertFalse(handler.cancelActiveStroke(reason = "tool-change-after-up"))

        assertEquals(true, pendingFinished[pendingInkId])
        assertTrue(state.inProgressOverlayVisible)
        assertEquals(RectF(0f, 0f, 100f, 100f), state.inProgressStrokeClipBounds)
    }

    @Test
    fun postStartInitializationFailureCancelsTheStartedBackendStroke() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend().apply {
            allocateStrokeIdError = IllegalStateException("id allocation failed")
        }
        val metadata = mutableMapOf<InProgressStrokeId, PendingInkStrokeMetadata>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            metadata = metadata,
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)
        var thrown = false

        try {
            try {
                dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry())
            } catch (error: IllegalStateException) {
                thrown = true
            }
        } finally {
            down.recycle()
        }

        assertTrue(thrown)
        assertEquals(1, backend.startInkStrokeCalls)
        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertTrue(metadata.isEmpty())
        assertFalse(completionTracker.hasPendingAndroidxInkCompletion)
        assertEquals("start-stroke-initialization-failed", completionTracker.currentFailure?.reason)
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertEquals(MotionEvent.INVALID_POINTER_ID, state.activePointerId)
        assertFalse(state.inProgressOverlayVisible)
        assertNull(state.inProgressStrokeClipBounds)
    }

    @Test
    fun failedAndroidxStartClearsActiveStylusBarrier() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend().apply {
            startInkStrokeError = IllegalStateException("start failed")
        }
        val requests = mutableListOf<UnbufferedDispatchRequest>()
        val handler = testHandler(
            state = state,
            backend = backend,
            unbufferedDispatchRequester = UnbufferedDispatchRequester { inkView, event ->
                requests += UnbufferedDispatchRequest(inkView, event, backend.startInkStrokeCalls)
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)
        var thrown = false

        try {
            try {
                dispatchInput(handler, inkView, down, activePointerId = -1, pageGeometry = pageGeometry())
            } catch (error: IllegalStateException) {
                thrown = true
            }
        } finally {
            down.recycle()
        }

        assertTrue(thrown)
        assertFalse(state.activeStylusStroke)
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun actionCancelCancelsAndroidxAndNeverCommits() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val metadata = mutableMapOf(
            backend.inkId to PendingInkStrokeMetadata(
                noteId = 1L,
                branchId = "main",
                strokeId = 42,
                brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
                pageIndex = 0,
                pageId = 1L,
                strokeUnitLengthCm = 0.01f,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            )
        )
        val pendingFinished = mutableMapOf(backend.inkId to true)
        val handler = testHandler(
            state = state,
            backend = backend,
            metadata = metadata,
            pendingFinished = pendingFinished,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        prepareActiveStroke(state, backend.inkId, 42)
        val event = motionEvent(0L, 10L, MotionEvent.ACTION_CANCEL, 12f, 22f)

        try {
            handler.handleTouchEvent(
                inkView = inkView,
                event = event,
                rawEvent = event,
                activePointerId = 0,
                actionIndex = 0,
                pointerId = 0,
                documentPoint = null,
                pageGeometry = null,
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )
        } finally {
            event.recycle()
        }

        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertTrue(backend.finishInkStrokeCalls.isEmpty())
        assertFalse(metadata.containsKey(backend.inkId))
        assertFalse(pendingFinished.containsKey(backend.inkId))
        assertNull(state.inProgressInkId)
        assertNull(state.inProgressStrokeId)
        assertFalse(state.activeStylusStroke)
        assertNull(state.inProgressStrokeClipBounds)
    }

    @Test
    fun flaggedActionUpCancelsAndroidxAndNeverFinishes() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val handler = testHandler(state = state, backend = backend, pendingFinished = pendingFinished)
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        prepareActiveStroke(state, backend.inkId, 42)
        val event = motionEvent(
            0L,
            10L,
            MotionEvent.ACTION_UP,
            12f,
            22f,
            flags = MotionEvent.FLAG_CANCELED,
        )

        try {
            dispatchInput(handler, inkView, event, activePointerId = 0)
        } finally {
            event.recycle()
        }

        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertTrue(backend.finishInkStrokeCalls.isEmpty())
        assertFalse(pendingFinished.containsKey(backend.inkId))
        assertNull(state.inProgressInkId)
        assertFalse(state.activeStylusStroke)
    }

    @Test
    fun finishedInkDrainCoalescesMultiplePendingInkIds() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val dispatcher = TestInkStrokeInputCallbackDispatcher()
        val firstInkId = InProgressStrokeId()
        val secondInkId = InProgressStrokeId()
        val finished = linkedMapOf(
            firstInkId to allocateWithoutConstructor(InkStroke::class.java),
            secondInkId to allocateWithoutConstructor(InkStroke::class.java),
        )
        val backend = RecordingInkBackend(finishedStrokes = finished)
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val drainCalls = mutableListOf<Set<InProgressStrokeId>>()
        val handler = testHandler(
            state = state,
            backend = backend,
            pendingFinished = pendingFinished,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
            commitAndDrain = { _, strokes ->
                val ids = requireNotNull(strokes).keys
                drainCalls += ids
                ids.forEach {
                    pendingFinished.remove(it)
                    backend.finishedStrokes.remove(it)
                }
                ids.size
            },
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        finishStroke(handler, state, inkView, firstInkId)
        finishStroke(handler, state, inkView, secondInkId)
        assertEquals(1, dispatcher.scheduledTaskCount())

        dispatcher.advanceTimeBy(64L)

        assertEquals(listOf(setOf(firstInkId, secondInkId)), drainCalls)
        assertEquals(0, dispatcher.scheduledTaskCount())
    }

    @Test
    fun unavailableFinishedStrokeRemainsRealtimeButBecomesObservableFailure() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val dispatcher = TestInkStrokeInputCallbackDispatcher()
        val backend = RecordingInkBackend()
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            pendingFinished = pendingFinished,
            callbackDispatcher = dispatcher,
            clock = { dispatcher.currentTimeMs },
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        finishStroke(handler, state, inkView, backend.inkId)
        listOf(64L, 128L, 256L, 512L, 1_024L).forEach(dispatcher::advanceTimeBy)

        assertEquals(true, pendingFinished[backend.inkId])
        assertTrue(completionTracker.hasPendingAndroidxInkCompletion)
        assertFalse(completionTracker.hasBlockingAndroidxInkCompletion)
        assertEquals("androidx-finished-stroke-unavailable", completionTracker.currentFailure?.reason)
        assertTrue(backend.cancelInkStrokeCalls.isEmpty())
    }

    @Test
    fun detachDiscardsPendingAndroidxStrokeAndClearsBarrier() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            pendingFinished = pendingFinished,
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val down = motionEvent(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 20f)
        try {
            handler.handleTouchEvent(
                inkView = inkView,
                event = down,
                rawEvent = down,
                activePointerId = -1,
                actionIndex = 0,
                pointerId = 0,
                documentPoint = Offset(10f, 20f),
                pageGeometry = PageGeometry(
                    pageIndex = 0,
                    pageId = 1L,
                    visualPageRect = RectF(0f, 0f, 100f, 100f),
                    inputAcceptRect = RectF(0f, 0f, 100f, 100f),
                ),
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )
        } finally {
            down.recycle()
        }

        assertTrue(completionTracker.hasPendingAndroidxInkCompletion)
        assertNotNull(state.activePredictionSession)
        handler.discardPendingAndroidxInkCompletion(inkView)

        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertFalse(completionTracker.hasPendingAndroidxInkCompletion)
        assertFalse(state.activeStylusStroke)
        assertNull(state.inProgressInkId)
        assertNull(state.activePredictionSession)
    }

    @Test
    fun detachUsesThePendingStrokeOwnerViewWhenTheCallerNoLongerHasOne() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val backend = RecordingInkBackend()
        val pendingFinished = mutableMapOf<InProgressStrokeId, Boolean>()
        val completionTracker = AndroidxInkCompletionTracker()
        val handler = testHandler(
            state = state,
            backend = backend,
            pendingFinished = pendingFinished,
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        finishStroke(handler, state, inkView, backend.inkId)
        handler.discardPendingAndroidxInkCompletion(inkView = null)

        assertEquals(listOf(backend.inkId), backend.cancelInkStrokeCalls)
        assertFalse(completionTracker.hasPendingAndroidxInkCompletion)
        assertTrue(pendingFinished.isEmpty())
    }

    private fun testHandler(
        state: CanvasUiState,
        backend: InkInputBackend,
        metadata: MutableMap<InProgressStrokeId, PendingInkStrokeMetadata> = mutableMapOf(),
        pendingFinished: MutableMap<InProgressStrokeId, Boolean> = mutableMapOf(),
        callbackDispatcher: InkStrokeInputCallbackDispatcher = TestInkStrokeInputCallbackDispatcher(),
        clock: () -> Long = { 0L },
        commitAndDrain: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int = { _, _ -> 0 },
        completionTracker: AndroidxInkCompletionTracker = AndroidxInkCompletionTracker(),
        strokePredictionEnabled: Boolean = true,
        predictorFactory: MotionEventPredictorFactory = MotionEventPredictorFactory { null },
        recyclePredictedEvent: (MotionEvent) -> Unit = MotionEvent::recycle,
        unbufferedDispatchRequester: UnbufferedDispatchRequester = UnbufferedDispatchRequester { _, _ -> },
        inProgressBrushes: MutableMap<InProgressStrokeId, Brush> = mutableMapOf(),
        currentBrush: () -> Brush = { Brush(type = ToolType.SHAPES, color = Color.BLACK, size = 8f) },
    ): InkStrokeInputHandler {
        return InkStrokeInputHandler(
            noteId = 1L,
            currentBranchId = { "main" },
            currentSceneGeneration = { 9L },
            state = state,
            strokePredictionEnabledProvider = { strokePredictionEnabled },
            currentBrush = currentBrush,
            currentStrokeUnitLengthCm = { 0.01f },
            commitAndDrainFinishedSdkStrokes = commitAndDrain,
            onUpdateTouchNavigationTracking = { _: List<Offset> -> },
            onActivePointerIdChanged = { state.activePointerId = it },
            onActivePredictionSessionChanged = { session: StrokePredictionSession? -> state.activePredictionSession = session },
            onInProgressInkIdChanged = { state.inProgressInkId = it },
            onInProgressStrokeIdChanged = { state.inProgressStrokeId = it },
            onActiveStrokePageIndexChanged = { state.activeStrokePageIndex = it },
            onActiveStrokePageBoundsChanged = { state.activeStrokePageBounds = it },
            onActiveStrokeCoordinateSpaceChanged = { state.activeStrokeCoordinateSpace = it },
            onActiveStrokeEventToDocumentMatrixChanged = { state.activeStrokeEventToDocumentMatrix = it },
            onInProgressOverlayVisibleChanged = { state.inProgressOverlayVisible = it },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            onRealtimeInputStarted = {},
            onRealtimeInputEnded = {},
            viewportProvider = { CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f) },
            inkBackend = backend,
            inProgressInkBrushes = inProgressBrushes,
            pendingInkStrokeMetadataByInkId = metadata,
            pendingFinishedInkIds = pendingFinished,
            completionTracker = completionTracker,
            callbackDispatcher = callbackDispatcher,
            clock = clock,
            predictorFactory = predictorFactory,
            recyclePredictedEvent = recyclePredictedEvent,
            unbufferedDispatchRequester = unbufferedDispatchRequester,
        )
    }

    private fun dispatchInput(
        handler: InkStrokeInputHandler,
        inkView: InProgressStrokesView,
        event: MotionEvent,
        activePointerId: Int,
        pageGeometry: PageGeometry? = null,
        isStylusLikeTool: Boolean = true,
    ): Boolean {
        return handler.handleTouchEvent(
            inkView = inkView,
            event = event,
            rawEvent = event,
            activePointerId = activePointerId,
            actionIndex = 0,
            pointerId = 0,
            documentPoint = Offset(event.x, event.y),
            pageGeometry = pageGeometry,
            eventToDocumentMatrix = Matrix(),
            isStylusLikeTool = isStylusLikeTool,
        )
    }

    private fun pageGeometry(): PageGeometry {
        return PageGeometry(
            pageIndex = 0,
            pageId = 1L,
            visualPageRect = RectF(0f, 0f, 100f, 100f),
            inputAcceptRect = RectF(0f, 0f, 100f, 100f),
        )
    }

    private fun prepareActiveStroke(state: CanvasUiState, inkId: InProgressStrokeId, strokeId: Int) {
        state.activePointerId = 0
        state.inProgressInkId = inkId
        state.inProgressStrokeId = strokeId
        state.activeStrokeCoordinateSpace = StrokeCoordinateSpace.PageLocal
        state.inProgressStrokeClipBounds = RectF(0f, 0f, 100f, 100f)
        state.inProgressOverlayVisible = true
        state.activeStylusStroke = true
    }

    private fun finishStroke(
        handler: InkStrokeInputHandler,
        state: CanvasUiState,
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
    ) {
        prepareActiveStroke(state, inkId, 42)
        val event = motionEvent(0L, 10L, MotionEvent.ACTION_UP, 10f, 20f)
        try {
            handler.handleTouchEvent(
                inkView = inkView,
                event = event,
                rawEvent = event,
                activePointerId = 0,
                actionIndex = 0,
                pointerId = 0,
                documentPoint = Offset(10f, 20f),
                pageGeometry = null,
                eventToDocumentMatrix = Matrix(),
                isStylusLikeTool = true,
            )
        } finally {
            event.recycle()
        }
    }

    private inner class RecordingInkBackend(
        val inkId: InProgressStrokeId = InProgressStrokeId(),
        val finishedStrokes: LinkedHashMap<InProgressStrokeId, InkStroke> = linkedMapOf(),
    ) : InkInputBackend {
        override val name: String = "test"
        override val displayName: String = "Test"
        var startInkStrokeCalls = 0
        var startInkStrokeError: Throwable? = null
        var allocateStrokeIdError: Throwable? = null
        val addInkStrokeCalls = mutableListOf<AddInkStrokeCall>()
        val finishInkStrokeCalls = mutableListOf<InProgressStrokeId>()
        val cancelInkStrokeCalls = mutableListOf<InProgressStrokeId>()
        val cancelInkStrokeActions = mutableListOf<Int>()
        var onCancelInkStroke: () -> Unit = {}
        var finishInkStrokeError: Throwable? = null

        override fun createInkBrush(brush: Brush): InkBrush = allocateWithoutConstructor(InkBrush::class.java)
        override fun allocateStrokeId(): Int {
            allocateStrokeIdError?.let { throw it }
            return 42
        }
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
        ): InProgressStrokeId {
            startInkStrokeCalls += 1
            startInkStrokeError?.let { throw it }
            return inkId
        }
        override fun addToInkStroke(
            view: InProgressStrokesView,
            event: MotionEvent,
            pointerId: Int,
            strokeId: InProgressStrokeId,
            predictedEvent: MotionEvent?,
        ) {
            addInkStrokeCalls += AddInkStrokeCall(event, predictedEvent)
        }
        override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) {
            finishInkStrokeCalls += strokeId
            finishInkStrokeError?.let { throw it }
        }
        override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) {
            onCancelInkStroke()
            cancelInkStrokeCalls += strokeId
            cancelInkStrokeActions += event.actionMasked
        }
        override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> = LinkedHashMap(finishedStrokes)
        override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) = Unit
    }

    private data class AddInkStrokeCall(
        val event: MotionEvent,
        val predictedEvent: MotionEvent?,
    )

    private data class UnbufferedDispatchRequest(
        val inkView: InProgressStrokesView,
        val event: MotionEvent,
        val startCallsWhenRequested: Int,
    )

    private class RecordingPredictor(
        vararg predictions: MotionEvent?,
    ) : MotionEventPredictor {
        private val predictions = ArrayDeque(predictions.toList())
        var recordCalls = 0
        var predictCalls = 0

        override fun record(event: MotionEvent) {
            recordCalls += 1
        }

        override fun predict(): MotionEvent? {
            predictCalls += 1
            return if (predictions.isEmpty()) null else predictions.removeFirst()
        }
    }

    private class TestInkStrokeInputCallbackDispatcher : InkStrokeInputCallbackDispatcher {
        private data class ScheduledTask(val runnable: Runnable, val dueAtMs: Long, val sequence: Long)
        var currentTimeMs: Long = 0L
            private set
        private var nextSequence = 0L
        private val tasks = mutableListOf<ScheduledTask>()

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            tasks += ScheduledTask(runnable, currentTimeMs + delayMs.coerceAtLeast(0L), nextSequence++)
        }

        override fun removeCallbacks(runnable: Runnable) {
            tasks.removeAll { it.runnable === runnable }
        }

        fun scheduledTaskCount(): Int = tasks.size

        fun advanceTimeBy(deltaMs: Long) {
            currentTimeMs += deltaMs
            while (true) {
                val next = tasks
                    .filter { it.dueAtMs <= currentTimeMs }
                    .minWithOrNull(compareBy<ScheduledTask>({ it.dueAtMs }, { it.sequence }))
                    ?: return
                tasks.remove(next)
                next.runnable.run()
            }
        }
    }

    private fun motionEvent(
        downTimeMs: Long,
        eventTimeMs: Long,
        action: Int,
        x: Float,
        y: Float,
        flags: Int = 0,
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
            flags,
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
