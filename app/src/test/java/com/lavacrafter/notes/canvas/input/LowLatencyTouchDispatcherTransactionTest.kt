// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.PageGeometryResolver
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LowLatencyTouchDispatcherTransactionTest {
    @Test
    fun completedFastSwipeCommitsBeforeStartingFlingEvenWithoutDraggingFrame() {
        val fixture = fixture(palmConfirmationTimeMs = 32L)
        val initial = fixture.viewport
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        fixture.dispatch(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(180f)))
        assertEquals(listOf("begin"), fixture.callbacks.order)
        fixture.dispatch(motionEvent(24, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(240f)))
        assertEquals(initial, fixture.viewport)
        assertEquals(listOf("begin", "interactionStart", "commit", "interactionEnd", "canStartFling", "fling"), fixture.callbacks.order)
        assertTrue(fixture.callbacks.flingStartedAfterCommit)
        assertEquals(0, fixture.callbacks.rollbackCount)
    }

    @Test
    fun settlingContactIsRejectedWithoutStartingInteractionOrMovingViewport() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        val initial = fixture.viewport
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))
        fixture.dispatch(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(140f)))
        assertEquals(initial, fixture.viewport)
        fixture.dispatch(motionEvent(32, MotionEvent.ACTION_CANCEL, floatArrayOf(100f), floatArrayOf(140f)))
        assertEquals(initial, fixture.viewport)
        assertEquals(listOf("begin", "rollback"), fixture.callbacks.order)
        assertEquals(0, fixture.callbacks.commitCount)
        assertEquals(0, fixture.callbacks.flingCount)
    }

    @Test
    fun normalSingleDragCommitsBeforeItCanStartFling() {
        val fixture = fixture()

        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(80f)))
        fixture.dispatch(motionEvent(32L, MotionEvent.ACTION_UP, floatArrayOf(0f), floatArrayOf(160f)))

        assertEquals(1, fixture.callbacks.beginCount)
        assertEquals(1, fixture.callbacks.commitCount)
        assertEquals(0, fixture.callbacks.rollbackCount)
        assertEquals(1, fixture.callbacks.flingCount)
        assertEquals(
            listOf("begin", "interactionStart", "commit", "interactionEnd", "canStartFling", "fling"),
            fixture.callbacks.order,
        )
        assertTrue(fixture.callbacks.flingStartedAfterCommit)
    }

    @Test
    fun acceptedDragCommitsImmediatelyAndLatePalmShapeCannotRollbackIt() {
        val fixture = fixture()
        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)))

        assertEquals(listOf("begin", "interactionStart", "commit"), fixture.callbacks.order)
        fixture.dispatch(motionEvent(2_016L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(80f),
            touchMajors = floatArrayOf(150f), sizes = floatArrayOf(0.2f)))

        assertEquals(0, fixture.callbacks.rollbackCount)
        assertEquals(TouchNavigationState.Dragging, fixture.navigation.navigationState())
        assertTrue(fixture.viewport.screenOriginDocumentY < 0.0)
    }

    @Test
    fun thirdPointerAfterDraggingCannotRollbackAcceptedMotion() {
        val fixture = fixture()

        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)))
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 32L,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(0f, 20f, 40f),
                ys = floatArrayOf(40f, 40f, 40f),
                actionIndex = 2,
            ),
        )

        assertEquals(1, fixture.callbacks.beginCount)
        assertEquals(0, fixture.callbacks.rollbackCount)
        assertEquals(1, fixture.callbacks.commitCount)
        assertEquals(0, fixture.callbacks.flingCount)
        assertEquals(listOf("begin", "interactionStart", "commit"), fixture.callbacks.order)
        assertEquals(TouchNavigationState.Dragging, fixture.navigation.navigationState())
    }

    @Test
    fun secondPointerInterruptsAnActiveDirectTouchPull() {
        val fixture = fixture()
        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)))

        fixture.dispatch(
            motionEvent(
                eventTimeMs = 32L,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(0f, 20f),
                ys = floatArrayOf(40f, 40f),
                actionIndex = 1,
            ),
        )

        assertEquals(1, fixture.clearDirectTouchOverscrollCount)
    }

    @Test
    fun draggingCancelPreservesCommittedViewportWithoutFling() {
        val fixture = fixture()

        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)))
        fixture.dispatch(motionEvent(32L, MotionEvent.ACTION_CANCEL, floatArrayOf(0f), floatArrayOf(40f)))

        assertEquals(1, fixture.callbacks.beginCount)
        assertEquals(0, fixture.callbacks.rollbackCount)
        assertEquals(1, fixture.callbacks.commitCount)
        assertEquals(0, fixture.callbacks.flingCount)
        assertEquals(listOf("begin", "interactionStart", "commit", "interactionEnd"), fixture.callbacks.order)
        assertEquals(TouchNavigationState.Idle, fixture.navigation.navigationState())
    }

    @Test
    fun canceledAcceptedPointerPreservesCommittedViewportAndRemainingGesture() {
        val fixture = fixture()

        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 8L,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(0f, 20f),
                ys = floatArrayOf(0f, 0f),
                actionIndex = 1,
            ),
        )
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 16L,
                action = MotionEvent.ACTION_MOVE,
                xs = floatArrayOf(0f, 40f),
                ys = floatArrayOf(0f, 0f),
            ),
        )
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 24L,
                action = MotionEvent.ACTION_POINTER_UP,
                xs = floatArrayOf(0f, 40f),
                ys = floatArrayOf(0f, 0f),
                actionIndex = 1,
                flags = MotionEvent.FLAG_CANCELED,
            ),
        )

        assertEquals(1, fixture.callbacks.beginCount)
        assertEquals(0, fixture.callbacks.rollbackCount)
        assertEquals(1, fixture.callbacks.commitCount)
        assertEquals(0, fixture.callbacks.flingCount)
        assertEquals(listOf("begin", "interactionStart", "commit"), fixture.callbacks.order)
        assertEquals(TouchNavigationState.Dragging, fixture.navigation.navigationState())
    }

    @Test
    fun canceledPendingPointerRestartsTransactionForRemainingPendingContact() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(8, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(0f, 20f), floatArrayOf(0f, 0f), actionIndex = 1))

        fixture.dispatch(motionEvent(16, MotionEvent.ACTION_POINTER_UP, floatArrayOf(0f, 20f), floatArrayOf(0f, 0f),
            actionIndex = 1, flags = MotionEvent.FLAG_CANCELED))

        assertEquals(listOf("begin", "rollback", "begin"), fixture.callbacks.order)
        assertTrue(fixture.navigation.hasPendingContactAdmission())
        fixture.dispatch(motionEvent(24, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(20f)))
        fixture.dispatch(motionEvent(80, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(80f)))
        assertEquals(listOf("begin", "rollback", "begin", "interactionStart", "commit"), fixture.callbacks.order)
        assertEquals(TouchNavigationState.Dragging, fixture.navigation.navigationState())
    }

    @Test
    fun acceptedPointerUpDoesNotEndInteractionWhilePendingMembershipRemains() {
        val fixture = fixture()
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)))
        fixture.dispatch(motionEvent(24, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(0f, 20f), floatArrayOf(40f, 40f), actionIndex = 1))

        fixture.dispatch(motionEvent(32, MotionEvent.ACTION_POINTER_UP, floatArrayOf(0f, 20f), floatArrayOf(40f, 40f), actionIndex = 0))

        assertEquals(listOf("begin", "interactionStart", "commit", "begin"), fixture.callbacks.order)
        assertTrue(fixture.navigation.hasPendingContactAdmission())
        fixture.dispatch(motionEvent(48, MotionEvent.ACTION_MOVE, floatArrayOf(20f), floatArrayOf(60f)))
        assertEquals(listOf("begin", "interactionStart", "commit", "begin", "commit"), fixture.callbacks.order)
        assertEquals(TouchNavigationState.Dragging, fixture.navigation.navigationState())
    }

    @Test
    fun rejectedThirdPointerDoesNotStartTransactionOrBlockAcceptedMovement() {
        val fixture = fixture()

        fixture.dispatch(motionEvent(0L, MotionEvent.ACTION_DOWN, floatArrayOf(0f), floatArrayOf(0f)))
        fixture.dispatch(motionEvent(16L, MotionEvent.ACTION_MOVE, floatArrayOf(0f), floatArrayOf(40f)))
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 32L,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(0f, 20f, 40f),
                ys = floatArrayOf(40f, 40f, 40f),
                actionIndex = 2,
            ),
        )
        val orderAtRejection = fixture.callbacks.order.toList()
        val viewportAtRejection = fixture.viewport

        fixture.dispatch(
            motionEvent(
                eventTimeMs = 40L,
                action = MotionEvent.ACTION_MOVE,
                xs = floatArrayOf(0f, 20f, 40f),
                ys = floatArrayOf(100f, 100f, 100f),
            ),
        )

        assertEquals(orderAtRejection, fixture.callbacks.order)
        assertTrue(fixture.viewport != viewportAtRejection)
        assertEquals(1, fixture.callbacks.beginCount)
        assertEquals(0, fixture.callbacks.rollbackCount)
        assertEquals(1, fixture.callbacks.commitCount)
        assertEquals(0, fixture.callbacks.flingCount)
        assertEquals(TouchNavigationState.Dragging, fixture.navigation.navigationState())
    }

    @Test
    fun recreatedDispatcherRetainsPendingTransactionAndEndsAcceptedPinchInteraction() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)

        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(460f), floatArrayOf(1_000f)))
        fixture.recreateDispatcher()
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 0,
                action = MotionEvent.ACTION_POINTER_DOWN,
                xs = floatArrayOf(460f, 620f),
                ys = floatArrayOf(1_000f, 1_000f),
                actionIndex = 1,
            ),
        )
        fixture.dispatch(motionEvent(96, MotionEvent.ACTION_MOVE, floatArrayOf(320f, 620f), floatArrayOf(1_000f, 1_000f)))
        fixture.dispatch(motionEvent(192, MotionEvent.ACTION_MOVE, floatArrayOf(320f, 760f), floatArrayOf(1_000f, 1_000f)))
        fixture.recreateDispatcher()
        fixture.dispatch(
            motionEvent(
                eventTimeMs = 312,
                action = MotionEvent.ACTION_POINTER_UP,
                xs = floatArrayOf(320f, 760f),
                ys = floatArrayOf(1_000f, 1_000f),
                actionIndex = 1,
            ),
        )
        assertEquals(
            listOf("begin", "interactionStart", "commit"),
            fixture.callbacks.order,
        )
        assertTrue(fixture.navigation.hasAcceptedContact())
        fixture.dispatch(motionEvent(312, MotionEvent.ACTION_UP, floatArrayOf(320f), floatArrayOf(1_000f)))

        assertEquals(
            listOf("begin", "interactionStart", "commit", "interactionEnd"),
            fixture.callbacks.order,
        )
        assertEquals(TouchNavigationState.Idle, fixture.navigation.navigationState())
    }

    @Test
    fun stylusSuppressionRollsBackPendingAdmissionOnlyOnceAcrossLaterEvents() {
        val fixture = fixture(palmConfirmationTimeMs = 48L)
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(100f), floatArrayOf(100f)))

        fixture.stylusPresent = true
        fixture.dispatch(motionEvent(16, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(120f)))
        fixture.recreateDispatcher()
        fixture.dispatch(motionEvent(24, MotionEvent.ACTION_MOVE, floatArrayOf(100f), floatArrayOf(120f)))
        fixture.dispatch(motionEvent(32, MotionEvent.ACTION_UP, floatArrayOf(100f), floatArrayOf(120f)))

        assertEquals(listOf("begin", "rollback"), fixture.callbacks.order)
        assertEquals(TouchNavigationState.Idle, fixture.navigation.navigationState())
    }

    private class CallbackLog {
        val order = mutableListOf<String>()
        var beginCount = 0
        var commitCount = 0
        var rollbackCount = 0
        var flingCount = 0
        var flingStartedAfterCommit = false

        fun begin() {
            beginCount += 1
            order += "begin"
        }

        fun commit() {
            commitCount += 1
            order += "commit"
        }

        fun rollback() {
            rollbackCount += 1
            order += "rollback"
        }

        fun interactionStart() {
            order += "interactionStart"
        }

        fun interactionEnd() {
            order += "interactionEnd"
        }

        fun canStartFling(): Boolean {
            order += "canStartFling"
            return true
        }

        fun startFling() {
            flingCount += 1
            flingStartedAfterCommit = commitCount > 0
            order += "fling"
        }
    }

    private class Fixture(
        val navigation: TouchNavigationController,
        val callbacks: CallbackLog,
        val inkView: InProgressStrokesView,
        var viewport: PreciseViewportPosition,
        var stylusPresent: Boolean = false,
    ) {
        var clearDirectTouchOverscrollCount = 0
        lateinit var dispatcher: LowLatencyTouchDispatcher
        lateinit var dispatcherFactory: () -> LowLatencyTouchDispatcher

        fun recreateDispatcher() {
            dispatcher = dispatcherFactory()
        }

        fun dispatch(event: MotionEvent): Boolean {
            return try {
                dispatcher.onTouch(inkView, event)
            } finally {
                event.recycle()
            }
        }
    }

    @Test
    fun twoFingerOnlyKeepsAdmittedGestureOwnershipUntilLastFingerLifts() {
        val fixture = fixture(palmConfirmationTimeMs = 48L, twoFingerOnly = true)
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_DOWN, floatArrayOf(460f), floatArrayOf(1000f)))
        fixture.dispatch(motionEvent(0, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(460f, 620f),
            floatArrayOf(1000f, 1000f), actionIndex = 1))
        fixture.dispatch(motionEvent(96, MotionEvent.ACTION_MOVE, floatArrayOf(320f, 620f), floatArrayOf(1000f, 1000f)))
        fixture.dispatch(motionEvent(192, MotionEvent.ACTION_MOVE, floatArrayOf(320f, 760f), floatArrayOf(1000f, 1000f)))
        assertTrue(fixture.navigation.interactionCallbackActive)
        fixture.recreateDispatcher()
        fixture.dispatch(motionEvent(312, MotionEvent.ACTION_POINTER_UP, floatArrayOf(320f, 760f),
            floatArrayOf(1000f, 1000f), actionIndex = 1))
        assertTrue(fixture.navigation.hasTouchNavigationStream())
        assertTrue(fixture.navigation.interactionCallbackActive)
        assertEquals(0, fixture.callbacks.order.count { it == "interactionEnd" })
        fixture.recreateDispatcher()
        fixture.dispatch(motionEvent(320, MotionEvent.ACTION_UP, floatArrayOf(320f), floatArrayOf(1000f)))
        assertEquals(1, fixture.callbacks.order.count { it == "interactionEnd" })
        assertFalse(fixture.navigation.interactionCallbackActive)
    }

    /**
     * PR #162 review: a pen that leaves the page while erasing and comes back somewhere else does not erase along the
     * straight line between where it left and where it returned. Its MOVEs off the page are dropped, so the first one
     * back sweeps only its own point.
     */
    @Test
    fun anEraserThatLeavesThePageDoesNotSweepAcrossTheGapWhenItReturns() {
        val uiState = CanvasUiState(initialSavedCanvasPageHeight = null)
        val inputState = StrokeInputState(uiState)
        val sweeps = mutableListOf<Pair<Offset, Offset>>()
        val brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 1f)
        val dispatcher = LowLatencyTouchDispatcher(
            state = inputState,
            isSamsungSpenLike = { false },
            environment = CanvasInputEnvironment(
                viewportTransformProvider = { CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f) },
                pageGeometryResolver = PageGeometryResolver(
                    pageLayoutProvider = { null },
                    currentDocumentHeightPxProvider = { null },
                    canvasConfigProvider = { CanvasConfig(format = CanvasFormat.A4) },
                    currentScaleProvider = { 1f },
                    currentBrushProvider = { brush },
                ),
                currentStrokeUnitLengthCm = { 0.01f },
                selectedToolType = { ToolType.ERASER },
                palmRejectionEnabled = { true },
            ),
            touchNavigationController = TouchNavigationController(
                state = inputState,
                configuration = TouchNavigationConfiguration(touchSlopPx = 8f, minimumFlingVelocityPxPerSecond = 0f),
            ),
            stylusPresent = { true },
            onApplyTouchNavigationGesture = { error("a stylus eraser does not navigate") },
            cancelViewportFling = {},
            beginSpeculativeViewportTransactionCallback = {},
            commitSpeculativeViewportTransactionCallback = {},
            rollbackSpeculativeViewportTransactionCallback = {},
            onTouchNavigationInteractionStart = {},
            onTouchNavigationInteractionEnd = {},
            canStartViewportFling = { false },
            startViewportFling = { _, _ -> },
            onRealtimeInkInputActivity = {},
            strokeInputController = noOpStrokeInputController(uiState),
            eraserController = CanvasEraserController(
                state = inputState,
                eraseStrokesAlong = { from, to, _, _ -> sweeps += from to to; emptyList() },
                eraserSizeProvider = { 1f },
                historyRedrawScheduler = NoOpHistoryRedrawScheduler,
                currentBranchIdProvider = { "main" },
                persistRemovedStrokeIds = { _, _ -> },
            ),
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        fun pen(time: Long, action: Int, x: Float, y: Float) {
            val event = motionEvent(time, action, floatArrayOf(x), floatArrayOf(y), toolType = MotionEvent.TOOL_TYPE_STYLUS,
                source = InputDevice.SOURCE_STYLUS)
            try { dispatcher.onTouch(inkView, event) } finally { event.recycle() }
        }

        // The A4 page is 794 wide; its input area reaches 24 past each edge.
        pen(0, MotionEvent.ACTION_DOWN, 700f, 100f)
        pen(8, MotionEvent.ACTION_MOVE, 780f, 100f)
        pen(16, MotionEvent.ACTION_MOVE, 900f, 100f)
        pen(24, MotionEvent.ACTION_MOVE, 900f, 600f)
        pen(32, MotionEvent.ACTION_MOVE, 780f, 600f)
        pen(40, MotionEvent.ACTION_MOVE, 760f, 610f)
        pen(48, MotionEvent.ACTION_UP, 760f, 610f)

        assertEquals(
            listOf(
                Offset(700f, 100f) to Offset(700f, 100f),
                Offset(700f, 100f) to Offset(780f, 100f),
                Offset(780f, 600f) to Offset(780f, 600f),
                Offset(780f, 600f) to Offset(760f, 610f),
            ),
            sweeps,
        )
    }

    private fun fixture(palmConfirmationTimeMs: Long = 0L, twoFingerOnly: Boolean = false): Fixture {
        val uiState = CanvasUiState(initialSavedCanvasPageHeight = null)
        val inputState = StrokeInputState(uiState)
        val navigation = TouchNavigationController(
            state = inputState,
            configuration = TouchNavigationConfiguration(
                touchSlopPx = 8f,
                minimumFlingVelocityPxPerSecond = 0f,
                palmConfirmationTimeMs = palmConfirmationTimeMs,
            ),
        )
        val callbacks = CallbackLog()
        val fixture = Fixture(
            navigation = navigation,
            callbacks = callbacks,
            inkView = allocateWithoutConstructor(InProgressStrokesView::class.java),
            viewport = PreciseViewportPosition(1f, 0.0, 0.0),
        )
        fixture.dispatcherFactory = {
            LowLatencyTouchDispatcher(
                state = inputState,
                isSamsungSpenLike = { false },
                environment = testEnvironment().copy(twoFingerScrollOnlyEnabled = { twoFingerOnly }),
                touchNavigationController = navigation,
                stylusPresent = { fixture.stylusPresent },
                onApplyTouchNavigationGesture = { event ->
                    navigation.applyTouchNavigationGesture(
                        event = event,
                        currentViewportPosition = fixture.viewport,
                        minCanvasScale = 1f,
                        viewportWidth = 1_000f,
                        viewportHeight = 1_000f,
                        normalizeViewportOffsets = { _, _, _, _, _ -> Offset.Zero },
                        normalizeViewportPosition = { x, y, scale, _, _ ->
                            PreciseViewportPosition(scale, x, y)
                        },
                        resolveDirectDragViewportPosition = { x, y, scale, _, _ ->
                            PreciseViewportPosition(scale, x, y)
                        },
                        applyViewportPosition = { fixture.viewport = it },
                        palmRejectionEnabled = true,
                        isSamsungSpenLike = { false },
                        twoFingerScrollOnly = twoFingerOnly,
                    )
                },
                cancelViewportFling = {},
                beginSpeculativeViewportTransactionCallback = callbacks::begin,
                commitSpeculativeViewportTransactionCallback = callbacks::commit,
                rollbackSpeculativeViewportTransactionCallback = callbacks::rollback,
                onTouchNavigationInteractionStart = callbacks::interactionStart,
                onTouchNavigationInteractionEnd = callbacks::interactionEnd,
                canStartViewportFling = callbacks::canStartFling,
                startViewportFling = { _, _ -> callbacks.startFling() },
                onRealtimeInkInputActivity = {},
                strokeInputController = noOpStrokeInputController(uiState),
                eraserController = noOpEraserController(inputState),
                clearDirectTouchOverscroll = { fixture.clearDirectTouchOverscrollCount += 1 },
            )
        }
        fixture.recreateDispatcher()
        return fixture
    }

    private fun testEnvironment(): CanvasInputEnvironment {
        val brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 1f)
        return CanvasInputEnvironment(
            viewportTransformProvider = {
                CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f)
            },
            pageGeometryResolver = PageGeometryResolver(
                pageLayoutProvider = { null },
                currentDocumentHeightPxProvider = { null },
                canvasConfigProvider = { CanvasConfig() },
                currentScaleProvider = { 1f },
                currentBrushProvider = { brush },
            ),
            currentStrokeUnitLengthCm = { 0.01f },
            selectedToolType = { ToolType.PEN },
            palmRejectionEnabled = { true },
        )
    }

    private fun noOpStrokeInputController(uiState: CanvasUiState): CanvasStrokeInputController {
        return CanvasStrokeInputController(
            noteId = 1L,
            currentBranchId = { "main" },
            currentSceneGeneration = { 0L },
            state = uiState,
            strokePredictionEnabledProvider = { false },
            currentBrush = { Brush(type = ToolType.PEN, color = Color.BLACK, size = 1f) },
            currentStrokeUnitLengthCm = { 0.01f },
            commitAndDrainFinishedSdkStrokes = { _, _ -> 0 },
            onUpdateTouchNavigationTracking = { _ -> },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            onRealtimeInputStarted = {},
            onRealtimeInputEnded = {},
            viewportProvider = {
                CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f)
            },
            inkBackend = unusedInkBackend(),
            inProgressInkBrushes = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(),
            pendingFinishedInkIds = mutableMapOf(),
            completionTracker = AndroidxInkCompletionTracker(),
        )
    }

    private fun noOpEraserController(inputState: StrokeInputState): CanvasEraserController {
        return CanvasEraserController(
            state = inputState,
            eraseStrokesAlong = { _, _, _, _ -> emptyList() },
            eraserSizeProvider = { 1f },
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "main" },
            persistRemovedStrokeIds = { _, _ -> },
        )
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private fun unusedInkBackend(): InkInputBackend {
        return Proxy.newProxyInstance(
            InkInputBackend::class.java.classLoader,
            arrayOf(InkInputBackend::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getName", "getDisplayName", "toString" -> "unused"
                "hashCode" -> 0
                "equals" -> false
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    else -> null
                }
            }
        } as InkInputBackend
    }

    private fun motionEvent(
        eventTimeMs: Long,
        action: Int,
        xs: FloatArray,
        ys: FloatArray,
        actionIndex: Int = 0,
        flags: Int = 0,
        touchMajors: FloatArray = FloatArray(xs.size),
        sizes: FloatArray = FloatArray(xs.size) { 0.1f },
        toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
        source: Int = InputDevice.SOURCE_TOUCHSCREEN,
    ): MotionEvent {
        val pointerProperties = Array(xs.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = index
                this.toolType = toolType
            }
        }
        val pointerCoords = Array(xs.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = xs[index]
                y = ys[index]
                pressure = 1f
                size = sizes[index]
                touchMajor = touchMajors[index]
            }
        }
        val actionWithIndex = when (action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> action
        }
        return MotionEvent.obtain(
            0L,
            eventTimeMs,
            actionWithIndex,
            xs.size,
            pointerProperties,
            pointerCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            source,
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
