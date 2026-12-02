// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.model.CanvasConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasViewportControllerTransactionTest {
    @Test
    fun beginSpeculativeViewportTransactionKeepsTheFirstCheckpoint() {
        val state = preparedState()
        val controller = controller(state)
        val checkpoint = PreciseViewportPosition(1.375f, 123.456789, 987.654321)
        state.updateViewport(checkpoint)

        controller.beginSpeculativeViewportTransaction()
        state.updateViewport(PreciseViewportPosition(2f, 8.0, 9.0))
        controller.beginSpeculativeViewportTransaction()

        assertTrue(controller.rollbackSpeculativeViewportTransaction())
        assertEquals(checkpoint, state.preciseViewportPosition())
    }

    @Test
    fun commitSpeculativeViewportTransactionDiscardsTheCheckpoint() {
        val state = preparedState()
        val controller = controller(state)
        state.updateViewport(PreciseViewportPosition(1.25f, 10.0, 20.0))

        controller.beginSpeculativeViewportTransaction()
        val committed = PreciseViewportPosition(1.75f, 30.0, 40.0)
        state.updateViewport(committed)
        controller.commitSpeculativeViewportTransaction()

        assertFalse(controller.rollbackSpeculativeViewportTransaction())
        assertEquals(committed, state.preciseViewportPosition())
    }

    @Test
    fun rollbackBeforeAnExternalInputResetClearsTheOldCheckpointForTheNextStream() {
        val state = preparedState()
        val controller = controller(state)
        val firstCheckpoint = PreciseViewportPosition(1f, 10.0, 20.0)
        val secondCheckpoint = PreciseViewportPosition(1.5f, 30.0, 40.0)
        state.updateViewport(firstCheckpoint)
        controller.beginSpeculativeViewportTransaction()

        // Tool/mode changes resolve pending admission before resetting input routing.
        assertTrue(controller.rollbackSpeculativeViewportTransaction())
        state.updateViewport(secondCheckpoint)
        controller.beginSpeculativeViewportTransaction()
        state.updateViewport(PreciseViewportPosition(2f, 50.0, 60.0))

        assertTrue(controller.rollbackSpeculativeViewportTransaction())
        assertEquals(secondCheckpoint, state.preciseViewportPosition())
    }

    @Test
    fun rollbackRestoresExactPositionCancelsFlingAndClearsDirectTouchOverscroll() {
        val state = preparedState()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val scroller = RecordingViewportFlingScroller()
        val controller = controller(
            state = state,
            scope = scope,
            scroller = scroller,
            awaitFrameNanos = { suspendCancellableCoroutine<Long> { } },
        )
        val checkpoint = PreciseViewportPosition(1f, 111.125, 400.75)
        state.updateViewport(checkpoint)
        controller.beginSpeculativeViewportTransaction()

        val overscrolled = controller.positionForDirectDrag(
            proposedScreenOriginDocumentX = checkpoint.screenOriginDocumentX,
            proposedScreenOriginDocumentY = -10_000.0,
            currentScale = checkpoint.scale,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
            maximumOverscrollPx = 200f,
        )
        state.updateViewport(overscrolled)
        assertTrue(controller.hasDirectTouchOverscroll())

        try {
            controller.startFling(
                velocityX = 0f,
                velocityY = 1_000f,
                viewportWidth = VIEWPORT_WIDTH,
                viewportHeight = VIEWPORT_HEIGHT,
                toolbarHeightPx = TOOLBAR_HEIGHT,
                canvasTopGapPx = 0f,
            )
            assertTrue(state.isTransforming)
            val flingJob = requireNotNull(state.viewportFlingJob)

            assertTrue(controller.rollbackSpeculativeViewportTransaction())

            assertEquals(checkpoint, state.preciseViewportPosition())
            assertFalse(controller.hasDirectTouchOverscroll())
            assertTrue(flingJob.isCancelled)
            assertNull(state.viewportFlingJob)
            assertFalse(state.isTransforming)
            assertTrue(scroller.forceFinishedCount >= 2)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bottomPullReleaseStartsSpringBackAndExposesPullDistance() {
        val state = preparedState()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = controller(
            state = state,
            scope = scope,
            awaitFrameNanos = { suspendCancellableCoroutine<Long> { } },
        )
        val bottomBoundary = controller.normalizedViewportPosition(
            proposedScreenOriginDocumentX = 0.0,
            proposedScreenOriginDocumentY = 10_000.0,
            currentScale = 1f,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )
        state.updateViewport(bottomBoundary)
        val overscrolled = controller.positionForDirectDrag(
            proposedScreenOriginDocumentX = bottomBoundary.screenOriginDocumentX,
            proposedScreenOriginDocumentY = bottomBoundary.screenOriginDocumentY + 200.0,
            currentScale = 1f,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
            maximumOverscrollPx = 72f,
        )
        state.updateViewport(overscrolled)
        var release: BottomEdgePullRelease? = null

        try {
            val springBackStarted = controller.springBackIfNeeded(
                BottomEdgePullReleaseListener { release = it },
            )

            assertTrue(springBackStarted)
            assertEquals(200f, requireNotNull(release).pullDistancePx, 0.001f)
            assertTrue(controller.hasDirectTouchOverscroll())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearingDirectTouchOverscrollRestoresTheStrictPositionWithoutReleasingThePull() {
        val state = preparedState()
        val controller = controller(state)
        val bottomBoundary = controller.normalizedViewportPosition(
            proposedScreenOriginDocumentX = 0.0,
            proposedScreenOriginDocumentY = 10_000.0,
            currentScale = 1f,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )
        state.updateViewport(bottomBoundary)
        state.updateViewport(
            controller.positionForDirectDrag(
                proposedScreenOriginDocumentX = bottomBoundary.screenOriginDocumentX,
                proposedScreenOriginDocumentY = bottomBoundary.screenOriginDocumentY + 200.0,
                currentScale = 1f,
                viewportWidth = VIEWPORT_WIDTH,
                viewportHeight = VIEWPORT_HEIGHT,
                toolbarHeightPx = TOOLBAR_HEIGHT,
                canvasTopGapPx = 0f,
                maximumOverscrollPx = 72f,
            ),
        )
        var releaseCount = 0

        controller.clearDirectTouchOverscroll()

        assertFalse(controller.hasDirectTouchOverscroll())
        assertEquals(bottomBoundary, state.preciseViewportPosition())
        assertFalse(controller.springBackIfNeeded(BottomEdgePullReleaseListener { releaseCount += 1 }))
        assertEquals(0, releaseCount)
    }

    private fun controller(
        state: CanvasUiState,
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        scroller: ViewportFlingScroller = RecordingViewportFlingScroller(),
        awaitFrameNanos: suspend () -> Long = { 0L },
    ): CanvasViewportController {
        return CanvasViewportController(
            noteId = 1L,
            state = state,
            scope = scope,
            viewportScroller = scroller,
            defaultCanvasConfigProvider = { CanvasConfig() },
            canvasPageGapPxProvider = { 0f },
            pageContentsProvider = { emptyList() },
            imageObjectsProvider = { emptyList() },
            mathWidgetsProvider = { emptyList() },
            layoutRevisionProvider = { 0 },
            strokePageCountProvider = { 1 },
            noteDao = unusedNoteDao(),
            persistChanges = { _, _ -> Job().apply { complete() } },
            historyCanvasViewProvider = { null },
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            onViewportFlingFinished = {},
            awaitFrameNanos = awaitFrameNanos,
        )
    }

    private fun preparedState(): CanvasUiState {
        return CanvasUiState(initialSavedCanvasPageHeight = DOCUMENT_HEIGHT).apply {
            savedCanvasWidth = DOCUMENT_WIDTH
            savedCanvasHeight = DOCUMENT_HEIGHT
            toolbarBoundsPx = Rect(0f, 0f, VIEWPORT_WIDTH, TOOLBAR_HEIGHT)
        }
    }

    private fun unusedNoteDao(): NoteDao {
        return Proxy.newProxyInstance(
            NoteDao::class.java.classLoader,
            arrayOf(NoteDao::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        } as NoteDao
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private class RecordingViewportFlingScroller : ViewportFlingScroller {
        override val currentX: Int = 0
        override val currentY: Int = 0
        var forceFinishedCount = 0

        override fun fling(
            startX: Int,
            startY: Int,
            velocityX: Int,
            velocityY: Int,
            minX: Int,
            maxX: Int,
            minY: Int,
            maxY: Int,
        ) = Unit

        override fun computeScrollOffset(): Boolean = true

        override fun forceFinished(finished: Boolean) {
            assertTrue(finished)
            forceFinishedCount += 1
        }
    }

    private companion object {
        const val DOCUMENT_WIDTH = 1_000f
        const val DOCUMENT_HEIGHT = 2_000f
        const val VIEWPORT_WIDTH = 1_000f
        const val VIEWPORT_HEIGHT = 1_000f
        const val TOOLBAR_HEIGHT = 100f
    }
}
