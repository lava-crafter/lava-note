// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import com.lavacrafter.notes.canvas.input.PendingInkStrokeMetadata
import com.lavacrafter.notes.canvas.input.AndroidxInkCompletionTracker
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasStrokeControllerTest {

    @Test
    fun sdkFinishedStrokeIsAuthoritativeEvenWhenLegacyPendingStrokeExists() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val drawingData = DrawingData()
        val inkId = InProgressStrokeId()
        val brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f)
        val legacyPending = testStroke(
            id = 51,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
            bounds = RectF(100f, 100f, 100f, 100f),
        )
        val sdkInkStroke = allocateWithoutConstructor(InkStroke::class.java)
        val sdkPoints = listOf(
            StrokePoint(1f, 2f, 0.4f, 0L),
            StrokePoint(5f, 6f, 0.8f, 8L),
        )
        val committed = mutableListOf<Stroke>()
        val persistedBranches = mutableListOf<String>()
        val backend = RecordingInkBackend(finishedPoints = sdkPoints)
        lateinit var controller: CanvasStrokeController
        controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "test" },
            noteId = 1L,
            currentSceneGenerationProvider = { 1L },
            currentViewportGenerationProvider = { 1L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { branchId, _ -> persistedBranches += branchId },
            inProgressInkBrushes = mutableMapOf(inkId to brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(
                inkId to PendingInkStrokeMetadata(
                    noteId = 1L,
                    branchId = "test",
                    strokeId = 51,
                    brush = brush,
                    pageIndex = 3,
                    pageId = 77L,
                    strokeUnitLengthCm = 0.01f,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                )
            ),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { stroke, metadata ->
                controller.commitFinishedStroke(stroke, metadata.branchId)
                committed += stroke
            },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        val handled = controller.commitAndDrainFinishedSdkStrokes(
            inkView,
            mapOf(inkId to sdkInkStroke),
        )
        val duplicateHandled = controller.commitAndDrainFinishedSdkStrokes(
            inkView,
            mapOf(inkId to sdkInkStroke),
        )

        assertEquals(1, handled)
        assertEquals(1, duplicateHandled)
        assertEquals(1, committed.size)
        assertEquals(listOf("test"), persistedBranches)
        assertEquals(listOf(51), drawingData.strokes.map { it.id })
        val result = committed.single()
        assertSame(sdkInkStroke, result.inkStroke)
        assertEquals(51, result.id)
        assertEquals(77L, result.pageId)
        assertEquals(2, result.points.size)
        assertEquals(1f, result.points.first().x, 0f)
        assertEquals(5f, result.points.last().x, 0f)
    }

    @Test
    fun branchChangeBeforeFinishedCallbackDoesNotCommitToNewBranch() {
        var branchId = "other"
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val drawingData = DrawingData()
        val inkId = InProgressStrokeId()
        val stroke = testStroke(61, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 10f, 10f))
        val tracker = AndroidxInkCompletionTracker()
        val committed = mutableListOf<Stroke>()
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { branchId },
            noteId = 1L,
            currentSceneGenerationProvider = { 1L },
            currentViewportGenerationProvider = { 1L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke, branchId = "main")),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { committedStroke, _ -> committed += committedStroke },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = RecordingInkBackend(finishedPoints = stroke.points),
            completionTracker = tracker,
        )

        val handled = controller.commitAndDrainFinishedSdkStrokes(
            allocateWithoutConstructor(InProgressStrokesView::class.java),
            mapOf(inkId to stroke.inkStroke),
        )

        assertEquals(0, handled)
        assertTrue(committed.isEmpty())
        assertTrue(drawingData.strokes.isEmpty())
        assertEquals("captured-stroke-owner-is-not-active", tracker.currentFailure?.reason)
        assertFalse(tracker.hasBlockingAndroidxInkCompletion)
    }

    @Test
    fun failedCommitCanRetryWithoutDuplicateCommit() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val drawingData = DrawingData()
        val inkId = InProgressStrokeId()
        val stroke = testStroke(62, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 10f, 10f))
        val tracker = AndroidxInkCompletionTracker()
        var attempts = 0
        val committed = mutableListOf<Stroke>()
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "main" },
            noteId = 1L,
            currentSceneGenerationProvider = { 1L },
            currentViewportGenerationProvider = { 1L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke, branchId = "main")),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { committedStroke, _ ->
                attempts += 1
                if (attempts == 1) error("injected commit failure")
                committed += committedStroke
            },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = RecordingInkBackend(finishedPoints = stroke.points),
            completionTracker = tracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val finished = mapOf(inkId to stroke.inkStroke)

        assertEquals(0, controller.commitAndDrainFinishedSdkStrokes(inkView, finished))
        assertEquals("finished-stroke-commit-failed", tracker.currentFailure?.reason)
        assertEquals(1, controller.commitAndDrainFinishedSdkStrokes(inkView, finished))

        assertEquals(2, attempts)
        assertEquals(1, committed.size)
        assertEquals(null, tracker.currentFailure)
    }

    @Test
    fun missingMetadataNeverFallsBackToAppOwnedGeometry() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val drawingData = DrawingData()
        val inkId = InProgressStrokeId()
        val legacyStroke = testStroke(63, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 10f, 10f))
        val tracker = AndroidxInkCompletionTracker()
        var commitCount = 0
        val backend = RecordingInkBackend(finishedPoints = legacyStroke.points)
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "main" },
            noteId = 1L,
            currentSceneGenerationProvider = { 1L },
            currentViewportGenerationProvider = { 1L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to legacyStroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { _, _ -> commitCount += 1 },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
            completionTracker = tracker,
        )

        val handled = controller.commitAndDrainFinishedSdkStrokes(
            allocateWithoutConstructor(InProgressStrokesView::class.java),
            mapOf(inkId to legacyStroke.inkStroke),
        )

        assertEquals(0, handled)
        assertEquals(0, commitCount)
        assertTrue(drawingData.strokes.isEmpty())
        assertEquals("missing-pending-ink-metadata", tracker.currentFailure?.reason)
    }

    @Test
    fun historyConfirmationRemovesRealtimeStrokeImmediatelyAfterExactHistoryDraw() {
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
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "test" },
            noteId = 1L,
            currentSceneGenerationProvider = { 3L },
            currentViewportGenerationProvider = { 3L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke)),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { _, _ -> },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        val replacementInkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        assertEquals(
            1,
            controller.commitAndDrainFinishedSdkStrokes(
                inkView,
                mapOf(inkId to stroke.inkStroke),
            ),
        )
        val confirmation = renderedConfirmation(stroke.id, sceneGeneration = 3L)
        controller.onHistoryStrokeIdsRendered(replacementInkView, confirmation)
        controller.onHistoryStrokeIdsRendered(replacementInkView, confirmation)

        assertTrue(backend.cancelInkStrokeCalls.isEmpty())
        assertEquals(listOf(inkId), backend.removeFinishedInkStrokeCalls)
        assertSame(inkView, backend.removeFinishedInkStrokeAttemptViews.single())
    }

    @Test
    fun failedRealtimeRemovalRetainsHandoffUntilRemovalCanBeRetried() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null).apply {
            inProgressOverlayVisible = true
        }
        val drawingData = DrawingData()
        val inkId = allocateWithoutConstructor(InProgressStrokeId::class.java)
        val stroke = testStroke(12, StrokeCoordinateSpace.PageLocal, RectF(10f, 20f, 40f, 60f))
        val backend = RecordingInkBackend(removeFailuresRemaining = 1)
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "test" },
            noteId = 1L,
            currentSceneGenerationProvider = { 3L },
            currentViewportGenerationProvider = { 3L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke)),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { _, _ -> },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        assertEquals(1, controller.commitAndDrainFinishedSdkStrokes(inkView, mapOf(inkId to stroke.inkStroke)))
        val confirmation = renderedConfirmation(stroke.id, sceneGeneration = 3L)
        controller.onHistoryStrokeIdsRendered(inkView, confirmation)
        controller.onHistoryStrokeIdsRendered(inkView, confirmation)

        assertEquals(listOf(inkId, inkId), backend.removeFinishedInkStrokeAttempts)
        assertEquals(listOf(inkId), backend.removeFinishedInkStrokeCalls)
    }

    @Test
    fun historyTimeoutRetainsRealtimeStrokeAndRequestsImmediateRepair() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null).apply {
            inProgressOverlayVisible = true
        }
        val drawingData = DrawingData()
        val inkId = allocateWithoutConstructor(InProgressStrokeId::class.java)
        val stroke = testStroke(21, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 20f, 20f))
        val backend = RecordingInkBackend()
        val redrawScheduler = RecordingHistoryRedrawScheduler()
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = redrawScheduler,
            currentBranchIdProvider = { "test" },
            noteId = 1L,
            currentSceneGenerationProvider = { 4L },
            currentViewportGenerationProvider = { 4L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke)),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { committedStroke, _ -> drawingData.strokes.add(committedStroke) },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)

        assertEquals(1, controller.commitAndDrainFinishedSdkStrokes(inkView, mapOf(inkId to stroke.inkStroke)))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(1_501L))

        assertTrue(backend.cancelInkStrokeCalls.isEmpty())
        assertEquals(listOf("finished-stroke-history-timeout-repair"), redrawScheduler.flushReasons)
    }

    @Test
    fun erasingPendingHistoryHandoffRemovesRealtimeStrokeAndStopsRepair() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null).apply {
            inProgressOverlayVisible = true
        }
        val drawingData = DrawingData()
        val inkId = allocateWithoutConstructor(InProgressStrokeId::class.java)
        val stroke = testStroke(22, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 20f, 20f))
        val backend = RecordingInkBackend(removeFailuresRemaining = 1)
        val redrawScheduler = RecordingHistoryRedrawScheduler()
        val completionTracker = AndroidxInkCompletionTracker()
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = redrawScheduler,
            currentBranchIdProvider = { "test" },
            noteId = 1L,
            currentSceneGenerationProvider = { 4L },
            currentViewportGenerationProvider = { 4L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke)),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { committedStroke, _ -> drawingData.strokes.add(committedStroke) },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
            completionTracker = completionTracker,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        assertEquals(1, controller.commitAndDrainFinishedSdkStrokes(inkView, mapOf(inkId to stroke.inkStroke)))

        controller.discardErasedStrokes(setOf(stroke.id))
        assertFalse(completionTracker.hasBlockingAndroidxInkCompletion)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(1_501L))

        assertEquals(listOf(inkId, inkId), backend.removeFinishedInkStrokeAttempts)
        assertEquals(listOf(inkId), backend.removeFinishedInkStrokeCalls)
        assertTrue(redrawScheduler.flushReasons.isEmpty())
        assertFalse(completionTracker.hasPendingAndroidxInkCompletion)
    }

    @Test
    fun staleGenerationAndWrongBranchConfirmationCannotRemoveRealtimeStroke() {
        var currentGeneration = 8L
        var branchId = "main"
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val drawingData = DrawingData()
        val inkId = allocateWithoutConstructor(InProgressStrokeId::class.java)
        val stroke = testStroke(31, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 20f, 20f))
        val backend = RecordingInkBackend()
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { branchId },
            noteId = 1L,
            currentSceneGenerationProvider = { currentGeneration },
            currentViewportGenerationProvider = { currentGeneration },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(inkId to metadataFor(stroke, branchId = "main")),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { committedStroke, _ -> drawingData.strokes.add(committedStroke) },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        assertEquals(1, controller.commitAndDrainFinishedSdkStrokes(inkView, mapOf(inkId to stroke.inkStroke)))

        currentGeneration = 9L
        controller.onHistoryStrokeIdsRendered(inkView, renderedConfirmation(stroke.id, sceneGeneration = 8L, branchId = "main"))

        branchId = "other"
        controller.onHistoryStrokeIdsRendered(inkView, renderedConfirmation(stroke.id, sceneGeneration = 9L, branchId = "main"))
        assertTrue(backend.removeFinishedInkStrokeCalls.isEmpty())

        branchId = "main"
        controller.onHistoryStrokeIdsRendered(inkView, renderedConfirmation(stroke.id, sceneGeneration = 9L, branchId = "main"))

        assertTrue(backend.cancelInkStrokeCalls.isEmpty())
        assertEquals(listOf(inkId), backend.removeFinishedInkStrokeCalls)
    }

    @Test
    fun confirmationMustMatchCommittedOwnerRevisionAndCurrentGenerationsBeforeCleanup() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        val drawingData = DrawingData()
        val inkId = allocateWithoutConstructor(InProgressStrokeId::class.java)
        val stroke = testStroke(32, StrokeCoordinateSpace.PageLocal, RectF(0f, 0f, 20f, 20f))
        val backend = RecordingInkBackend()
        val controller = CanvasStrokeController(
            state = state,
            drawingData = drawingData,
            historyController = CanvasHistoryController(drawingData, mutableListOf()),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            currentBranchIdProvider = { "main" },
            noteId = 1L,
            currentSceneGenerationProvider = { 5L },
            currentViewportGenerationProvider = { 6L },
            onCommittedContentChanged = {},
            persistStrokeAdded = { _, _ -> },
            inProgressInkBrushes = mutableMapOf(inkId to stroke.brush),
            committedInkIds = mutableMapOf(),
            pendingInkStrokeMetadataByInkId = mutableMapOf(
                inkId to metadataFor(stroke, branchId = "main", sceneGeneration = 5L),
            ),
            pendingFinishedInkIds = mutableMapOf(inkId to true),
            onCommitFinishedStroke = { committedStroke, _ -> drawingData.strokes.add(committedStroke) },
            onRefreshInProgressOverlayVisibility = {},
            onLowLatencyHostRender = {},
            inkBackend = backend,
        )
        val inkView = allocateWithoutConstructor(InProgressStrokesView::class.java)
        assertEquals(1, controller.commitAndDrainFinishedSdkStrokes(inkView, mapOf(inkId to stroke.inkStroke)))

        controller.onHistoryStrokeIdsRendered(
            inkView,
            renderedConfirmation(stroke.id, sceneGeneration = 5L, viewportGeneration = 6L, noteId = 2L, branchId = "main", contentRevision = 1L),
        )
        controller.onHistoryStrokeIdsRendered(
            inkView,
            renderedConfirmation(stroke.id, sceneGeneration = 5L, viewportGeneration = 6L, branchId = "other", contentRevision = 1L),
        )
        controller.onHistoryStrokeIdsRendered(
            inkView,
            renderedConfirmation(stroke.id, sceneGeneration = 5L, viewportGeneration = 6L, branchId = "main", contentRevision = 0L),
        )
        controller.onHistoryStrokeIdsRendered(
            inkView,
            renderedConfirmation(stroke.id, sceneGeneration = 4L, viewportGeneration = 6L, branchId = "main", contentRevision = 1L),
        )
        controller.onHistoryStrokeIdsRendered(
            inkView,
            renderedConfirmation(stroke.id, sceneGeneration = 5L, viewportGeneration = 5L, branchId = "main", contentRevision = 1L),
        )

        assertTrue(backend.cancelInkStrokeCalls.isEmpty())

        val validConfirmation = renderedConfirmation(
            stroke.id,
            sceneGeneration = 5L,
            viewportGeneration = 6L,
            branchId = "main",
            contentRevision = 1L,
        )
        controller.onHistoryStrokeIdsRendered(inkView, validConfirmation)
        controller.onHistoryStrokeIdsRendered(inkView, validConfirmation)

        assertEquals(listOf(inkId), backend.removeFinishedInkStrokeCalls)
    }

    private fun renderedConfirmation(
        strokeId: Int,
        sceneGeneration: Long,
        viewportGeneration: Long = sceneGeneration,
        noteId: Long = 1L,
        branchId: String = "test",
        contentRevision: Long = Long.MAX_VALUE,
    ): RenderedStrokeConfirmation {
        return RenderedStrokeConfirmation(
            noteId = noteId,
            branchId = branchId,
            contentRevision = contentRevision,
            viewportGeneration = viewportGeneration,
            sceneGeneration = sceneGeneration,
            strokeIds = setOf(strokeId),
        )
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

    private fun metadataFor(
        stroke: Stroke,
        branchId: String = "test",
        sceneGeneration: Long = 1L,
    ): PendingInkStrokeMetadata {
        return PendingInkStrokeMetadata(
            noteId = 1L,
            branchId = branchId,
            strokeId = stroke.id,
            brush = stroke.brush,
            pageIndex = stroke.pageIndex,
            pageId = stroke.pageId,
            strokeUnitLengthCm = stroke.strokeUnitLengthCm,
            coordinateSpace = stroke.coordinateSpace,
            startSceneGeneration = sceneGeneration,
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

    private class RecordingHistoryRedrawScheduler : HistoryRedrawScheduler {
        val flushReasons = mutableListOf<String>()
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) {
            flushReasons += reason
        }
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private class RecordingInkBackend(
        private val finishedPoints: List<StrokePoint> = emptyList(),
        private var removeFailuresRemaining: Int = 0,
    ) : InkInputBackend {
        override val name: String = "test"
        override val displayName: String = "Test"
        val cancelInkStrokeCalls = mutableListOf<InProgressStrokeId>()
        val removeFinishedInkStrokeAttempts = mutableListOf<InProgressStrokeId>()
        val removeFinishedInkStrokeCalls = mutableListOf<InProgressStrokeId>()
        val removeFinishedInkStrokeAttemptViews = mutableListOf<InProgressStrokesView>()

        override fun createInkBrush(brush: Brush): InkBrush = throw UnsupportedOperationException()
        override fun allocateStrokeId(): Int = 0
        override fun ensureNextIdAtLeast(nextValue: Int) = Unit
        override fun toStrokeData(stroke: Stroke): StrokeData = throw UnsupportedOperationException()
        override fun buildStrokeFromData(strokeData: StrokeData): Stroke? = null
        override fun buildStrokeFromData(strokeData: StrokeData, strokeId: Int, translationX: Float, translationY: Float): Stroke? = null
        override fun buildStrokeFromPoints(strokeId: Int, brush: Brush, points: List<StrokePoint>, pageIndex: Int, strokeUnitLengthCm: Float, coordinateSpace: StrokeCoordinateSpace): Stroke? = null
        override fun buildStrokeFromInkStroke(strokeId: Int, brush: Brush, inkStroke: InkStroke, pageIndex: Int, points: List<StrokePoint>, strokeUnitLengthCm: Float, coordinateSpace: StrokeCoordinateSpace): Stroke = Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            points = finishedPoints,
            pageIndex = pageIndex,
            strokeUnitLengthCm = strokeUnitLengthCm,
            coordinateSpace = coordinateSpace,
        )
        override fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke, pageIndex: Int, coordinateSpace: StrokeCoordinateSpace): Stroke = throw UnsupportedOperationException()
        override fun startInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, brush: InkBrush, motionEventToWorldMatrix: Matrix, strokeToWorldMatrix: Matrix): InProgressStrokeId = throw UnsupportedOperationException()
        override fun addToInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId, predictedEvent: MotionEvent?) = Unit
        override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) = Unit
        override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) {
            cancelInkStrokeCalls += strokeId
        }
        override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> = emptyMap()
        override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) {
            removeFinishedInkStrokeAttempts += ids
            removeFinishedInkStrokeAttemptViews += view
            if (removeFailuresRemaining > 0) {
                removeFailuresRemaining -= 1
                error("injected remove failure")
            }
            removeFinishedInkStrokeCalls += ids
        }
    }
}
