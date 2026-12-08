// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import android.util.Size
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.render.CanvasMotionPhase
import com.lavacrafter.notes.canvas.render.CanvasMotionSource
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
class CanvasViewportControllerFlingTest {
    @Test
    fun midDocumentFlingIsContinuousMonotonicAndUnaffectedByStableGeometryFrames() {
        val state = preparedState()
        val scroller = FakeViewportFlingScroller(
            samples = listOf(
                0 to 0,
                0 to -200,
                0 to -900,
                0 to -700,
                0 to -3_500,
            ),
        )
        val framePositions = mutableListOf<PreciseViewportPosition>()
        var flingFinishedCount = 0
        val motionStarts = mutableListOf<Pair<CanvasMotionSource, CanvasMotionPhase>>()
        var cancelledCount = 0
        var frameTimeNanos = 0L
        lateinit var controller: CanvasViewportController
        controller = controller(
            state = state,
            scroller = scroller,
            onFlingFinished = { flingFinishedCount += 1 },
            onViewportMotionStarted = { source, phase -> motionStarts += source to phase },
            onViewportMotionCancelled = { cancelledCount += 1 },
            awaitFrameNanos = {
                framePositions += state.preciseViewportPosition()
                controller.applyStableGeometry()
                frameTimeNanos += 32_000_000L
                frameTimeNanos
            },
        )
        controller.applyStableGeometry()
        val releasePosition = PreciseViewportPosition(1f, 0.0, 5_000.0)
        state.updateViewport(releasePosition)

        controller.startFling(
            velocityX = 0f,
            velocityY = -6_000f,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )

        assertEquals(releasePosition, framePositions.first())
        assertEquals(scroller.sampleCount, framePositions.size)
        assertTrue(framePositions.zipWithNext().all { (previous, next) ->
            next.screenOriginDocumentY >= previous.screenOriginDocumentY
        })
        assertTrue(framePositions.all { it.screenOriginDocumentY in -100.0..19_000.0 })
        assertEquals(1, flingFinishedCount)
        assertEquals(listOf(CanvasMotionSource.Fling to CanvasMotionPhase.Fling), motionStarts)
        assertEquals(0, cancelledCount)
        assertEquals(1, scroller.forceFinishedCount)
        assertFalse(controller.springBackIfNeeded())
        assertFalse(state.isTransforming)
        assertNull(state.viewportFlingJob)
    }

    @Test
    fun pageCreationScrollMovesThroughIntermediatePositionsAndDecelerates() {
        val state = preparedState()
        val observedDocumentY = mutableListOf<Double>()
        var frameTimeNanos = 0L
        var animationFinishedCount = 0
        val motionStarts = mutableListOf<Pair<CanvasMotionSource, CanvasMotionPhase>>()
        val controller = controller(
            state = state,
            scroller = FakeViewportFlingScroller(emptyList()),
            onFlingFinished = { animationFinishedCount += 1 },
            onViewportMotionStarted = { source, phase -> motionStarts += source to phase },
            awaitFrameNanos = {
                observedDocumentY += state.preciseViewportPosition().screenOriginDocumentY
                frameTimeNanos += 70_000_000L
                frameTimeNanos
            },
        )
        val startPosition = PreciseViewportPosition(1f, 0.0, 1_000.0)
        state.updateViewport(startPosition)

        val animationJob = requireNotNull(
            controller.animateToViewportOffsets(
                targetOffsetX = 0f,
                targetOffsetY = -2_000f,
                targetScale = 1f,
            ),
        )
        observedDocumentY += state.preciseViewportPosition().screenOriginDocumentY

        assertEquals(2_000.0, state.preciseViewportPosition().screenOriginDocumentY, 0.001)
        assertTrue(observedDocumentY.any { it > 1_000.0 && it < 2_000.0 })
        assertTrue(observedDocumentY.zipWithNext().all { (previous, next) -> next >= previous })
        val positiveFrameDeltas = observedDocumentY.zipWithNext()
            .map { (previous, next) -> next - previous }
            .filter { it > 0.0 }
        assertTrue(positiveFrameDeltas.first() > positiveFrameDeltas.last())
        assertEquals(1, animationFinishedCount)
        assertEquals(
            listOf(CanvasMotionSource.ProgrammaticNavigation to CanvasMotionPhase.Programmatic),
            motionStarts,
        )
        assertTrue(animationJob.isCompleted)
        assertFalse(state.isTransforming)
        assertNull(state.viewportFlingJob)
    }

    @Test
    fun pageCreationScrollEasingStartsFastAndEndsSlow() {
        val firstQuarter = fastDeceleratingViewportProgress(0.25f)
        val thirdQuarter = fastDeceleratingViewportProgress(0.75f)

        assertEquals(0f, fastDeceleratingViewportProgress(0f), 0.001f)
        assertEquals(1f, fastDeceleratingViewportProgress(1f), 0.001f)
        assertTrue(firstQuarter > 0.5f)
        assertTrue(firstQuarter > 1f - thirdQuarter)
    }

    @Test
    fun cancellingActiveFlingPublishesOneTerminalAfterClearingMotionState() {
        val state = preparedState()
        var cancelledCount = 0
        var stateWasClearedAtCancellation = false
        val controller = controller(
            state = state,
            scroller = FakeViewportFlingScroller(listOf(0 to 0, 0 to -100)),
            onFlingFinished = {},
            onViewportMotionCancelled = {
                cancelledCount += 1
                stateWasClearedAtCancellation = !state.isTransforming && state.viewportFlingJob == null
            },
            awaitFrameNanos = { suspendCancellableCoroutine<Long> { } },
        )
        controller.applyStableGeometry()
        controller.startFling(0f, -1_000f, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, TOOLBAR_HEIGHT, 0f)

        assertTrue(state.isTransforming)
        assertTrue(state.viewportFlingJob != null)
        controller.cancelFling()
        controller.cancelFling()

        assertEquals(1, cancelledCount)
        assertTrue(stateWasClearedAtCancellation)
        assertFalse(state.isTransforming)
        assertNull(state.viewportFlingJob)
    }

    @Test
    fun acceptedPageGeometryDoesNotCancelThePageCreationScroll() {
        val state = preparedState()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = CanvasViewportController(
            noteId = 1L,
            state = state,
            scope = scope,
            viewportScroller = FakeViewportFlingScroller(emptyList()),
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
            awaitFrameNanos = { suspendCancellableCoroutine<Long> { } },
        )
        controller.applyStableGeometry()
        state.updateViewport(PreciseViewportPosition(1f, 0.0, 1_000.0))
        controller.acceptDocumentGeometryForAnimatedTransition(
            documentWidthPx = DOCUMENT_WIDTH,
            documentHeightPx = DOCUMENT_HEIGHT + 1_000f,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            topAnchorY = TOOLBAR_HEIGHT,
            minCanvasScale = 1f,
        )

        try {
            val animationJob = requireNotNull(
                controller.animateToViewportOffsets(
                    targetOffsetX = 0f,
                    targetOffsetY = -2_000f,
                    targetScale = 1f,
                ),
            )
            controller.handleViewportSizeChanged(
                canvasDimensions = Size(DOCUMENT_WIDTH.toInt(), (DOCUMENT_HEIGHT + 1_000f).toInt()),
                isRealPageLayout = true,
                documentWidthPx = DOCUMENT_WIDTH,
                documentHeightPx = DOCUMENT_HEIGHT + 1_000f,
                viewportWidth = VIEWPORT_WIDTH,
                viewportHeight = VIEWPORT_HEIGHT,
                minCanvasScale = 1f,
                toolbarHeightPx = TOOLBAR_HEIGHT,
                canvasTopGapPx = 0f,
            )

            assertFalse(animationJob.isCancelled)
            assertTrue(state.isTransforming)
        } finally {
            scope.cancel()
        }
    }

    /**
     * The device turning during a fling stops it. The stop is published at the viewport fitted to the new
     * size: published before the fit, the layers would keep the old origin while images and math move.
     */
    @Test
    fun aResizeDuringAFlingPublishesTheStopAtTheViewportFittedToTheNewSize() {
        val state = preparedState()
        var stoppedAt: PreciseViewportPosition? = null
        val controller = controller(state, FakeViewportFlingScroller(listOf(0 to 0)), onFlingFinished = {},
            onViewportMotionCancelled = { stoppedAt = state.preciseViewportPosition() },
            awaitFrameNanos = { suspendCancellableCoroutine<Long> { } })
        controller.applyStableGeometry()
        state.updateViewport(PreciseViewportPosition(1f, 0.0, 1000.0))
        controller.startFling(0f, -1000f, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, TOOLBAR_HEIGHT, 0f)
        assertTrue(state.viewportFlingJob != null)
        val before = state.preciseViewportPosition()

        controller.handleViewportSizeChanged(
            canvasDimensions = Size(DOCUMENT_WIDTH.toInt(), DOCUMENT_HEIGHT.toInt()),
            isRealPageLayout = true,
            documentWidthPx = DOCUMENT_WIDTH,
            documentHeightPx = DOCUMENT_HEIGHT,
            viewportWidth = 2_000f,
            viewportHeight = 600f,
            minCanvasScale = 1f,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )

        val fitted = state.preciseViewportPosition()
        assertTrue("the resize fits the viewport anew: $before -> $fitted", before != fitted)
        assertEquals(fitted, stoppedAt)
        assertFalse(state.isTransforming)
    }

    @Test
    fun replacementSuppressesOldCompletionAndEqualTargetCancellationPublishesStop() {
        val state = preparedState()
        var natural = 0
        var cancelled = 0
        val starts = mutableListOf<CanvasMotionSource>()
        val controller = controller(state, FakeViewportFlingScroller(listOf(0 to 0)),
            onFlingFinished = { natural++ }, onViewportMotionCancelled = { cancelled++ },
            onViewportMotionStarted = { source, _ -> starts += source },
            awaitFrameNanos = { suspendCancellableCoroutine<Long> { } })
        controller.applyStableGeometry()
        state.updateViewport(PreciseViewportPosition(1f, 0.0, 1000.0))
        controller.startFling(0f, -1000f, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, TOOLBAR_HEIGHT, 0f)
        val old = state.viewportFlingJob!!
        controller.animateToViewportOffsets(0f, -2000f, 1f)
        assertTrue(old.isCancelled)
        assertEquals(0, natural)
        assertEquals(0, cancelled)
        assertEquals(listOf(CanvasMotionSource.Fling, CanvasMotionSource.ProgrammaticNavigation), starts)
        val current = state.preciseViewportPosition()
        controller.animateToViewportOffsets(PreciseViewport.offsetX(current), PreciseViewport.offsetY(current), current.scale)
        assertEquals(1, cancelled)
        assertEquals(0, natural)
        assertFalse(state.isTransforming)
    }

    @Test
    fun reboundPublishesOnlyAfterItsFinalPrecisePositionIsApplied() {
        val state = preparedState()
        var time = 0L
        var completed = 0
        val starts = mutableListOf<Pair<CanvasMotionSource, CanvasMotionPhase>>()
        val controller = controller(state, FakeViewportFlingScroller(emptyList()), onFlingFinished = {},
            onViewportMotionStarted = { source, phase -> starts += source to phase },
            onSpringBackFinished = { completed++; assertFalse(state.isTransforming) },
            awaitFrameNanos = { time += 60_000_000L; time })
        controller.applyStableGeometry()
        val strict = controller.normalizedViewportPosition(0.0, -1000.0, 1f, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, TOOLBAR_HEIGHT, 0f)
        state.updateViewport(controller.positionForDirectDrag(0.0, -1000.0, 1f, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, TOOLBAR_HEIGHT, 0f, 72f))
        assertTrue(controller.hasDirectTouchOverscroll())
        assertTrue(controller.springBackIfNeeded())
        assertEquals(1, completed)
        assertEquals(strict, state.preciseViewportPosition())
        assertEquals(listOf(CanvasMotionSource.ManualPan to CanvasMotionPhase.Rebound), starts)
    }

    private fun controller(
        state: CanvasUiState,
        scroller: ViewportFlingScroller,
        onFlingFinished: () -> Unit,
        onViewportMotionStarted: (CanvasMotionSource, CanvasMotionPhase) -> Unit = { _, _ -> },
        onViewportMotionCancelled: () -> Unit = {},
        onSpringBackFinished: () -> Unit = {},
        awaitFrameNanos: suspend () -> Long,
    ): CanvasViewportController {
        return CanvasViewportController(
            noteId = 1L,
            state = state,
            scope = CoroutineScope(Dispatchers.Unconfined),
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
            onViewportFlingFinished = onFlingFinished,
            onViewportMotionStarted = onViewportMotionStarted,
            onViewportMotionCancelled = onViewportMotionCancelled,
            onViewportSpringBackFinished = onSpringBackFinished,
            awaitFrameNanos = awaitFrameNanos,
        )
    }

    private fun CanvasViewportController.applyStableGeometry() {
        handleViewportSizeChanged(
            canvasDimensions = Size(DOCUMENT_WIDTH.toInt(), DOCUMENT_HEIGHT.toInt()),
            isRealPageLayout = true,
            documentWidthPx = DOCUMENT_WIDTH,
            documentHeightPx = DOCUMENT_HEIGHT,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            minCanvasScale = 1f,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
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

    private class FakeViewportFlingScroller(
        private val samples: List<Pair<Int, Int>>,
    ) : ViewportFlingScroller {
        val sampleCount: Int
            get() = samples.size
        private var sampleIndex = -1
        var forceFinishedCount = 0
            private set

        override val currentX: Int
            get() = samples[sampleIndex].first
        override val currentY: Int
            get() = samples[sampleIndex].second

        override fun fling(
            startX: Int,
            startY: Int,
            velocityX: Int,
            velocityY: Int,
            minX: Int,
            maxX: Int,
            minY: Int,
            maxY: Int,
        ) {
            sampleIndex = -1
            assertEquals(0, startX)
            assertEquals(0, startY)
            assertTrue(velocityY < 0)
            assertTrue(0 in minX..maxX)
            assertTrue(0 in minY..maxY)
        }

        override fun computeScrollOffset(): Boolean {
            sampleIndex += 1
            return sampleIndex < samples.size
        }

        override fun forceFinished(finished: Boolean) {
            assertTrue(finished)
            forceFinishedCount += 1
        }
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private companion object {
        const val DOCUMENT_WIDTH = 1_000f
        const val DOCUMENT_HEIGHT = 20_000f
        const val VIEWPORT_WIDTH = 1_000f
        const val VIEWPORT_HEIGHT = 1_000f
        const val TOOLBAR_HEIGHT = 100f
    }
}
