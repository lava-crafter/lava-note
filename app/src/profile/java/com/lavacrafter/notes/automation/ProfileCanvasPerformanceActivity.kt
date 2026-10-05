package com.lavacrafter.notes.automation

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.BranchMathEmbedStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.ImageBranchStore
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.CanvasPerformanceSnapshot
import com.lavacrafter.notes.ui.adaptive.calculateLavaWindowClass
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel
import com.lavacrafter.notes.workspace.ui.WorkspaceRoute
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONObject

/**
 * Phase 5.0 profile driver. Unlike the retained Phase 4 micro workload, every scenario below is
 * hosted by WorkspaceRoute -> CanvasScreen -> CanvasPersistentLayerHost and uses production data,
 * document sessions, input routing, render coordinators, and lifecycle callbacks.
 */
@OptIn(ExperimentalSerializationApi::class)
class ProfileCanvasPerformanceActivity : AppCompatActivity() {
    private lateinit var appContainer: AppContainer
    private lateinit var workspaceViewModel: WorkspaceViewModel
    private lateinit var libraryViewModel: WorkspaceLibraryViewModel
    private lateinit var settingsViewModel: SettingsViewModel
    private lateinit var runId: String
    private var iteration: Int = 1
    private val workloadStarted = AtomicBoolean(false)
    private var backgroundExpected = false
    private var backgroundStopped = CompletableDeferred<Unit>()
    private var backgroundResumed = CompletableDeferred<Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        iteration = intent.getIntExtra(EXTRA_ITERATION, 1)
        if (intent.getBooleanExtra(EXTRA_RESUME_EXISTING, false)) {
            event(
                "profile-canvas-performance-failed",
                mapOf("error" to "Activity process was recreated during background resume"),
            )
            finish()
            return
        }
        requestRefreshRate(intent.getStringExtra(EXTRA_TARGET_REFRESH_HZ)?.toFloatOrNull())
        if (workloadStarted.compareAndSet(false, true)) {
            lifecycleScope.launch {
                runCatching { runWorkload() }
                    .onFailure { error ->
                        event(
                            "profile-canvas-performance-failed",
                            mapOf("error" to (error.message ?: error::class.java.simpleName)),
                        )
                    }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RESUME_EXISTING, false)) {
            backgroundResumed.complete(Unit)
        }
    }

    override fun onStop() {
        super.onStop()
        if (backgroundExpected) backgroundStopped.complete(Unit)
    }

    override fun onResume() {
        super.onResume()
        if (backgroundExpected && backgroundStopped.isCompleted) backgroundResumed.complete(Unit)
    }

    private suspend fun runWorkload() {
        CanvasPerformanceMetrics.reset()
        ProfileCanvasAutomationBridge.clear()
        val targetRefresh = intent.getStringExtra(EXTRA_TARGET_REFRESH_HZ)?.toFloatOrNull()
        val initialRuntime = runtimeSample()
        val battery = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val batteryLevel = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val batteryScale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        event(
            "profile-canvas-performance-start",
            mapOf(
                "buildType" to BuildConfig.BUILD_TYPE,
                "profileable" to true,
                "iteration" to iteration,
                "refreshRateHz" to (display?.refreshRate ?: 60f),
                "targetRefreshHz" to (targetRefresh ?: 0f),
                "thermalStatus" to initialRuntime.thermalStatus,
                "batteryPercent" to if (batteryLevel >= 0 && batteryScale > 0) batteryLevel * 100.0 / batteryScale else null,
                "energyCounterAvailable" to (initialRuntime.energyNwh != null),
                "chargeCounterAvailable" to (initialRuntime.chargeCounterUah != null),
                "wakeupsAvailable" to (initialRuntime.wakeups != null),
            ),
        )

        appContainer = AppContainer(applicationContext)
        val fixtures = withContext(Dispatchers.IO) { prepareFixtures() }
        withContext(Dispatchers.Main) {
            workspaceViewModel = ViewModelProvider(this@ProfileCanvasPerformanceActivity, appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
            libraryViewModel = ViewModelProvider(this@ProfileCanvasPerformanceActivity, appContainer.viewModelFactory)[WorkspaceLibraryViewModel::class.java]
            settingsViewModel = ViewModelProvider(this@ProfileCanvasPerformanceActivity, appContainer.viewModelFactory)[SettingsViewModel::class.java]
            check(workspaceViewModel.openStandaloneNote(fixtures.strokeNotes.getValue(1_000)) != OpenNoteResult.MaxDocuments)
            setContent {
                val settings by settingsViewModel.uiState.collectAsState()
                LavaNoteTheme(settings) {
                    WorkspaceRoute(
                        workspaceViewModel = workspaceViewModel,
                        strokeManager = appContainer.strokeManager,
                        contentRepository = appContainer.noteContentRepository,
                        appPreferences = appContainer.appPreferences,
                        brushController = appContainer.canvasBrushController,
                        noteDao = appContainer.noteDao,
                        onPreviewPathUpdated = { _, _ -> },
                        onWorkspaceEmpty = {},
                        libraryViewModel = libraryViewModel,
                        pendingPlacementNoteIds = emptySet(),
                        onPlaceExternalNote = { _, _ -> },
                        onDismissExternalNote = {},
                        windowClass = calculateLavaWindowClass(this@ProfileCanvasPerformanceActivity),
                    )
                }
            }
        }

        for (strokeCount in STROKE_COUNTS) {
            runStrokeScenario(fixtures.strokeNotes.getValue(strokeCount), strokeCount)
        }
        runHistoryHandoffScenario(fixtures.strokeNotes.getValue(50_000))
        for (pageCount in PDF_PAGE_COUNTS) {
            runPdfScenario(fixtures.pdfNotes.getValue(pageCount), pageCount)
        }
        runMixedScenario(fixtures.mixedNoteId)
        runReadingIdleScenario(fixtures.mixedNoteId)
        runHiddenIdleScenario(fixtures)
        runBackgroundIdleScenario(fixtures.mixedNoteId)
        runPaneScenarios(fixtures.mixedNoteId)

        val counters = CanvasPerformanceMetrics.snapshot()
        val finalRuntime = runtimeSample()
        event(
            "profile-canvas-performance-complete",
            mapOf(
                "buildType" to BuildConfig.BUILD_TYPE,
                "profileable" to true,
                "iteration" to iteration,
                "scenarioCount" to REQUIRED_SCENARIO_COUNT,
                "productionPathHit" to (
                    counters.workspaceRouteEntries > 0 && counters.canvasScreenEntries > 0 &&
                        counters.persistentLayerHostCreations > 0
                    ),
                "thermalStatus" to finalRuntime.thermalStatus,
                "counters" to counters.asMap(),
            ),
        )
    }

    private suspend fun runStrokeScenario(noteId: Long, seededStrokeCount: Int) {
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        val openProbe = FrameProbe()
        withContext(Dispatchers.Main) { openProbe.start() }
        val openAt = SystemClock.elapsedRealtimeNanos()
        val session = switchToSingleNote(noteId, requireLoadedStrokes = true)
        val openMs = elapsedMs(openAt)
        delay(SETTLE_MS)
        val openFrames = withContext(Dispatchers.Main) { openProbe.stop() }

        val beforeAppend = session.strokeCountOnMain()
        val operationProbe = FrameProbe()
        withContext(Dispatchers.Main) { operationProbe.start() }
        val appendAt = SystemClock.elapsedRealtimeNanos()
        repeat(APPEND_STROKE_COUNT) { index -> dispatchStylusStroke(session, index, erase = false) }
        awaitStrokeCount(session, beforeAppend + APPEND_STROKE_COUNT, STROKE_COMMIT_TIMEOUT_MS)
        val appendMs = elapsedMs(appendAt)
        val afterAppend = session.strokeCountOnMain()

        val beforeUndoMetrics = CanvasPerformanceMetrics.snapshot()
        val undoAt = SystemClock.elapsedRealtimeNanos()
        var undoOnMainMs = 0.0
        withContext(Dispatchers.Main) {
            val mainAt = SystemClock.elapsedRealtimeNanos()
            session.undo()
            undoOnMainMs = elapsedMs(mainAt)
        }
        val undoDispatchMs = elapsedMs(undoAt)
        awaitCondition(STROKE_COMMIT_TIMEOUT_MS) { session.strokeCountOnMain() < afterAppend }
        val undoMs = elapsedMs(undoAt)
        val undoHistoryCounters = metricsDelta(beforeUndoMetrics, CanvasPerformanceMetrics.snapshot())
        val afterUndo = session.strokeCountOnMain()

        val eraseAt = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) { session.selectTool(ToolType.ERASER) }
        repeat(3) { index -> dispatchStylusStroke(session, 100 + index, erase = true) }
        delay(SETTLE_MS)
        val eraseMs = elapsedMs(eraseAt)
        val afterErase = session.strokeCountOnMain()
        withContext(Dispatchers.Main) { session.selectTool(ToolType.PEN) }

        val panAt = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) { session.beginViewportInteraction() }
        repeat(8) {
            withContext(Dispatchers.Main) { session.panBy(0.0, 24.0) }
            delay(16L)
        }
        withContext(Dispatchers.Main) { session.endViewportInteraction() }
        val panMs = elapsedMs(panAt)

        val zoomAt = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) { session.beginViewportInteraction() }
        listOf(1.08f, 1.08f, 0.94f).forEach { factor ->
            withContext(Dispatchers.Main) { session.zoomBy(factor) }
            delay(32L)
        }
        withContext(Dispatchers.Main) { session.endViewportInteraction() }
        delay(SETTLE_MS)
        val zoomMs = elapsedMs(zoomAt)
        val operationFrames = withContext(Dispatchers.Main) { operationProbe.stop() }
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-strokes",
                "strokeCount" to seededStrokeCount,
                "persistedStrokeCount" to seededStrokeCount,
                "documentPageCount" to ((seededStrokeCount + STROKES_PER_PAGE - 1) / STROKES_PER_PAGE),
                "openMs" to openMs,
                "appendMs" to appendMs,
                "undoMs" to undoMs,
                "undoDispatchMs" to undoDispatchMs,
                "undoOnMainMs" to undoOnMainMs,
                "undoWaitMs" to (undoMs - undoDispatchMs),
                "undoHistoryCounters" to undoHistoryCounters,
                "eraseMs" to eraseMs,
                "panMs" to panMs,
                "zoomMs" to zoomMs,
                "strokeCountBeforeAppend" to beforeAppend,
                "strokeCountAfterAppend" to afterAppend,
                "strokeCountAfterUndo" to afterUndo,
                "strokeCountAfterErase" to afterErase,
                "handoffMissingStrokeCount" to (beforeAppend + APPEND_STROKE_COUNT - afterAppend).coerceAtLeast(0),
                "openFrameP95Ms" to percentile(openFrames, 0.95),
                "operationFrameP95Ms" to percentile(operationFrames, 0.95),
                "mainThreadStallMaxMs" to operationFrames.maxOrNull(),
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runHistoryHandoffScenario(noteId: Long) {
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        // This immediately follows the 50k scenario. Reuse its live session rather than closing
        // and reopening the same note, which could briefly expose the disposing bridge entry.
        val session = awaitReadySessions(noteId, 1).first()
        val beforeCount = session.strokeCountOnMain()
        val bounds = withContext(Dispatchers.Main) { session.surfaceBoundsInRoot() }
        val sourceRect = bounds?.centerCrop(360)
        val baselineDarkPixels = sourceRect?.let { captureDarkPixels(it) }
        // The preceding 50k scenario pans and zooms. The surface may now include paper margins
        // and page gaps, so synthetic pen strokes must be placed on the actual visible page.
        val writablePage = requireNotNull(withContext(Dispatchers.Main) { session.writablePageBoundsInRoot() }) {
            "No writable page visible for history handoff"
        }
        val outsidePageAttempts = (300..305).count { index ->
            val (start, end) = strokeEndpoints(writablePage, index, erase = false)
            !writablePage.contains(start.first, start.second) ||
                !writablePage.contains(end.first, end.second)
        }
        check(outsidePageAttempts == 0) { "History handoff input leaves the visible page" }
        val probe = FrameProbe()
        withContext(Dispatchers.Main) { probe.start() }
        repeat(6) { dispatchStylusStroke(session, 300 + it, erase = false, boundsOverride = writablePage) }
        val sampledDarkPixels = mutableListOf<Int>()
        repeat(10) {
            sourceRect?.let { rect -> captureDarkPixels(rect)?.let(sampledDarkPixels::add) }
            delay(20L)
        }
        awaitStrokeCount(session, beforeCount + 6, STROKE_COMMIT_TIMEOUT_MS)
        val frames = withContext(Dispatchers.Main) { probe.stop() }
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        val afterCount = session.strokeCountOnMain()
        val reference = baselineDarkPixels?.coerceAtLeast(1)
        val blankFrames = if (reference == null) null else sampledDarkPixels.count { it < reference * 0.6 }
        event(
            "scenario-result",
            mapOf(
                "scenario" to "history-handoff",
                "appendedStrokeCount" to 6,
                "handoffMissingStrokeCount" to (beforeCount + 6 - afterCount).coerceAtLeast(0),
                "outsideWritablePageAttempts" to outsidePageAttempts,
                "baselineDarkPixelCount" to baselineDarkPixels,
                "minimumDarkPixelCount" to sampledDarkPixels.minOrNull(),
                "blankFrameCount" to blankFrames,
                "flashDetected" to blankFrames?.let { it > 0 },
                "frameP95Ms" to percentile(frames, 0.95),
                "mainThreadStallMaxMs" to frames.maxOrNull(),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runPdfScenario(noteId: Long, pageCount: Int) {
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        val openAt = SystemClock.elapsedRealtimeNanos()
        val session = switchToSingleNote(noteId)
        val openMs = elapsedMs(openAt)
        val probe = FrameProbe()
        withContext(Dispatchers.Main) {
            probe.start()
            session.beginViewportInteraction()
        }
        val scrollAt = SystemClock.elapsedRealtimeNanos()
        listOf(0, pageCount / 5, pageCount / 2, pageCount * 4 / 5, pageCount - 1).forEach { page ->
            withContext(Dispatchers.Main) { session.jumpToPage(page) }
            delay(48L)
        }
        withContext(Dispatchers.Main) { session.endViewportInteraction() }
        val fastScrollMs = elapsedMs(scrollAt)
        val settleAt = SystemClock.elapsedRealtimeNanos()
        val exact = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
            CanvasPerformanceMetrics.snapshot().let { snapshot ->
                snapshot.pdfExactHighNoteId == noteId &&
                    snapshot.pdfExactHighPageIndex == (pageCount - 1).toLong() &&
                    snapshot.pdfExactHighConverged
            }
        }
        val settleMs = elapsedMs(settleAt)
        val frames = withContext(Dispatchers.Main) { probe.stop() }
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-pdf",
                "pageCount" to pageCount,
                "openMs" to openMs,
                "fastScrollMs" to fastScrollMs,
                "exactHighSettleMs" to settleMs,
                "exactHighConverged" to exact,
                "frameP95Ms" to percentile(frames, 0.95),
                "mainThreadStallMaxMs" to frames.maxOrNull(),
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runMixedScenario(noteId: Long) {
        val before = CanvasPerformanceMetrics.snapshot()
        val openAt = SystemClock.elapsedRealtimeNanos()
        val session = switchToSingleNote(noteId)
        withContext(Dispatchers.Main) { session.requestDraw() }
        val productionRenderersHit = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
            val delta = metricsDelta(before, CanvasPerformanceMetrics.snapshot())
            (delta["pdfDraws"] as Long) > 0L &&
                (delta["imageRendererEntries"] as Long) > 0L &&
                (delta["mathRendererEntries"] as Long) > 0L &&
                (delta["historyFullCaptures"] as Long) > 0L
        }
        val after = CanvasPerformanceMetrics.snapshot()
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-mixed",
                "openMs" to elapsedMs(openAt),
                "pdfImageMathHistoryPathHit" to productionRenderersHit,
                "pdfPageCount" to 3,
                "imageObjectCount" to 1,
                "mathWidgetCount" to 2,
                "strokeCount" to session.strokeCountOnMain(),
                "counters" to metricsDelta(before, after),
            ),
        )
    }

    private suspend fun runReadingIdleScenario(noteId: Long) {
        val session = switchToSingleNote(noteId)
        withContext(Dispatchers.Main) { session.setReadingMode(true) }
        delay(500L)
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        delay(IDLE_OBSERVATION_MS)
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        withContext(Dispatchers.Main) { session.setReadingMode(false) }
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-reading-idle",
                "idleDurationMs" to IDLE_OBSERVATION_MS,
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runHiddenIdleScenario(fixtures: Fixtures) {
        val noteId = fixtures.mixedNoteId
        val session = switchToSingleNote(noteId)
        val paneId = workspaceViewModel.state.value.focusedPaneId
        withContext(Dispatchers.Main) {
            workspaceViewModel.openMath(
                paneId,
                noteId,
                MathEmbedReturnTarget(
                    noteId = noteId,
                    workspaceId = fixtures.mathWorkspaceId,
                    workspacePageId = fixtures.mathWorkspacePageId,
                    viewportCenterDocumentX = 500f,
                    viewportCenterDocumentY = 700f,
                ),
            )
        }
        val suspended = awaitCondition(10_000L) {
            ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
                ?.let { !it.isRuntimeActiveOnMain() } == true
        }
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        delay(IDLE_OBSERVATION_MS)
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        withContext(Dispatchers.Main) { workspaceViewModel.showCanvas(paneId, noteId) }
        val resumed = awaitCondition(CANVAS_READY_TIMEOUT_MS) {
            ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
                ?.let { it.isReadyOnMain() && it.isRuntimeActiveOnMain() } == true
        }
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-hidden-idle",
                "idleDurationMs" to IDLE_OBSERVATION_MS,
                "suspended" to suspended,
                "resumed" to resumed,
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runBackgroundIdleScenario(noteId: Long) {
        val session = switchToSingleNote(noteId)
        backgroundStopped = CompletableDeferred()
        backgroundResumed = CompletableDeferred()
        backgroundExpected = true
        event("background-idle-ready", mapOf("scenario" to "canvas-background-idle"))
        val activityStopped = withTimeoutResult(BACKGROUND_TRANSITION_TIMEOUT_MS) { backgroundStopped.await() }
        val canvasRuntimeActiveWhileStopped = if (activityStopped) {
            ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
                ?.isRuntimeActiveOnMain()
        } else {
            null
        }
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        delay(IDLE_OBSERVATION_MS)
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        event("background-idle-observed", mapOf("scenario" to "canvas-background-idle"))
        val resumeRequested = withTimeoutResult(BACKGROUND_TRANSITION_TIMEOUT_MS) { backgroundResumed.await() }
        val activityResumed = resumeRequested && awaitCondition(BACKGROUND_TRANSITION_TIMEOUT_MS) {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        val canvasRuntimeResumed = activityResumed && awaitCondition(BACKGROUND_TRANSITION_TIMEOUT_MS) {
            val currentSession = ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
            currentSession != null && currentSession.isReadyOnMain() && currentSession.isRuntimeActiveOnMain()
        }
        backgroundExpected = false
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-background-idle",
                "idleDurationMs" to IDLE_OBSERVATION_MS,
                "suspended" to activityStopped,
                "resumed" to (activityResumed && canvasRuntimeResumed),
                "activityStopped" to activityStopped,
                "activityResumed" to activityResumed,
                "canvasRuntimeActiveWhileStopped" to canvasRuntimeActiveWhileStopped,
                "canvasRuntimeResumed" to canvasRuntimeResumed,
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runPaneScenarios(noteId: Long) {
        switchToSingleNote(noteId)
        for (paneCount in 1..3) {
            if (paneCount > 1) {
                withContext(Dispatchers.Main) {
                    val state = workspaceViewModel.state.value
                    val target = state.focusedPaneId
                    val newPane = SplitDirection.entries.firstNotNullOfOrNull { direction ->
                        workspaceViewModel.splitPaneWithNote(target, direction, noteId)
                    }
                    check(newPane != null) { "Unable to create pane $paneCount" }
                }
            }
            val sessions = awaitReadySessions(noteId, paneCount)
            sessions.forEach { session -> withContext(Dispatchers.Main) { session.requestDraw() } }
            delay(SETTLE_MS)
            val state = workspaceViewModel.state.value
            val focusedPane = state.focusedPaneId
            val focusedSessionId = state.panes[focusedPane]?.activeTabId?.value
            event(
                "scenario-result",
                mapOf(
                    "scenario" to "canvas-panes",
                    "paneCount" to paneCount,
                    "visibleFocusedCount" to 1,
                    "visibleUnfocusedCount" to (paneCount - 1),
                    "runtimeActiveSessionCount" to sessions.count { it.isRuntimeActiveOnMain() },
                    "focusedPaneId" to focusedPane.value,
                    "focusedTabId" to focusedSessionId,
                    "exactHighConverged" to CanvasPerformanceMetrics.snapshot().pdfExactHighConverged,
                ),
            )
        }
    }

    private suspend fun switchToSingleNote(
        noteId: Long,
        requireLoadedStrokes: Boolean = false,
    ): ProfileCanvasAutomationSession {
        val previousSessionIds = ProfileCanvasAutomationBridge.sessionsForNote(noteId)
            .mapTo(hashSetOf(), ProfileCanvasAutomationSession::sessionId)
        withContext(Dispatchers.Main) {
            val state = workspaceViewModel.state.value
            val refs = state.tabs.values.mapNotNull { tab ->
                val pane = state.panes.values.firstOrNull { tab.tabId in it.tabIds } ?: return@mapNotNull null
                WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId)
            }
            refs.forEach(workspaceViewModel::close)
            check(workspaceViewModel.openStandaloneNote(noteId) != OpenNoteResult.MaxDocuments)
        }
        return awaitReadySessions(
            noteId = noteId,
            count = 1,
            excludedSessionIds = previousSessionIds,
            minimumStrokeCount = if (requireLoadedStrokes) 1 else null,
        ).first()
    }

    private suspend fun awaitReadySessions(
        noteId: Long,
        count: Int,
        excludedSessionIds: Set<String> = emptySet(),
        minimumStrokeCount: Int? = null,
    ): List<ProfileCanvasAutomationSession> {
        var result = emptyList<ProfileCanvasAutomationSession>()
        val ready = awaitCondition(CANVAS_READY_TIMEOUT_MS) {
            result = buildList {
                ProfileCanvasAutomationBridge.sessionsForNote(noteId).forEach { session ->
                    if (session.sessionId !in excludedSessionIds &&
                        session.isReadyOnMain() &&
                        (minimumStrokeCount == null || session.strokeCountOnMain() >= minimumStrokeCount)
                    ) {
                        add(session)
                    }
                }
            }
            result.size >= count
        }
        check(ready) { "Canvas sessions not ready noteId=$noteId expected=$count actual=${result.size}" }
        return result.take(count)
    }

    private suspend fun awaitStrokeCount(
        session: ProfileCanvasAutomationSession,
        expected: Int,
        timeoutMs: Long,
    ): Boolean = awaitCondition(timeoutMs) { session.strokeCountOnMain() >= expected }

    private suspend fun awaitCondition(timeoutMs: Long, condition: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            delay(25L)
        }
        return condition()
    }

    private suspend fun ProfileCanvasAutomationSession.isReadyOnMain(): Boolean =
        withContext(Dispatchers.Main) { isReady() }

    private suspend fun ProfileCanvasAutomationSession.isRuntimeActiveOnMain(): Boolean =
        withContext(Dispatchers.Main) { isRuntimeActive() }

    private suspend fun ProfileCanvasAutomationSession.strokeCountOnMain(): Int =
        withContext(Dispatchers.Main) { strokeCount() }

    private suspend fun dispatchStylusStroke(
        session: ProfileCanvasAutomationSession,
        index: Int,
        erase: Boolean,
        boundsOverride: RectF? = null,
    ) {
        val bounds = boundsOverride ?: withContext(Dispatchers.Main) { session.surfaceBoundsInRoot() }
            ?: error("Canvas surface bounds unavailable")
        val (start, end) = strokeEndpoints(bounds, index, erase)
        val (startX, startY) = start
        val (endX, endY) = end
        withContext(Dispatchers.Main) {
            val downTime = SystemClock.uptimeMillis()
            for (step in 0..5) {
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    5 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val fraction = step / 5f
                val event = stylusEvent(
                    downTime = downTime,
                    eventTime = downTime + step * 8L,
                    action = action,
                    x = startX + (endX - startX) * fraction,
                    y = startY + (endY - startY) * fraction,
                    eraser = erase,
                )
                try {
                    dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
        }
        delay(18L)
    }

    private fun strokeEndpoints(bounds: RectF, index: Int, erase: Boolean): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        val startX = if (erase) bounds.left + bounds.width() * 0.25f else bounds.left + bounds.width() * (0.30f + (index % 5) * 0.06f)
        val startY = bounds.top + bounds.height() * (0.36f + (index % 7) * 0.035f)
        val endX = if (erase) bounds.right - bounds.width() * 0.25f else startX + bounds.width() * 0.12f
        val endY = if (erase) startY else startY + bounds.height() * 0.025f
        return (startX to startY) to (endX to endY)
    }

    private fun stylusEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        eraser: Boolean,
    ): MotionEvent {
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = if (eraser) MotionEvent.TOOL_TYPE_ERASER else MotionEvent.TOOL_TYPE_STYLUS
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 0.72f
            size = 0.02f
        }
        return MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            if (eraser) MotionEvent.BUTTON_STYLUS_PRIMARY else 0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_STYLUS,
            0,
        )
    }

    private suspend fun captureDarkPixels(source: Rect): Int? {
        if (source.width() <= 0 || source.height() <= 0) return null
        val bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
        val result = suspendCancellableCoroutine<Int> { continuation ->
            PixelCopy.request(window, source, bitmap, { copyResult ->
                if (continuation.isActive) continuation.resume(copyResult)
            }, Handler(Looper.getMainLooper()))
        }
        if (result != PixelCopy.SUCCESS) {
            bitmap.recycle()
            return null
        }
        var dark = 0
        val step = 4
        for (y in 0 until bitmap.height step step) {
            for (x in 0 until bitmap.width step step) {
                val color = bitmap.getPixel(x, y)
                val luminance = (Color.red(color) * 3 + Color.green(color) * 6 + Color.blue(color)) / 10
                if (luminance < 96) dark += 1
            }
        }
        bitmap.recycle()
        return dark
    }

    private fun RectF.centerCrop(edge: Int): Rect {
        val resolvedEdge = minOf(edge.toFloat(), width(), height()).roundToInt().coerceAtLeast(1)
        val left = (centerX() - resolvedEdge / 2f).roundToInt().coerceAtLeast(0)
        val top = (centerY() - resolvedEdge / 2f).roundToInt().coerceAtLeast(0)
        return Rect(left, top, left + resolvedEdge, top + resolvedEdge)
    }

    private data class Fixtures(
        val strokeNotes: Map<Int, Long>,
        val pdfNotes: Map<Int, Long>,
        val mixedNoteId: Long,
        val mathWorkspaceId: Long,
        val mathWorkspacePageId: Long,
    )

    private suspend fun prepareFixtures(): Fixtures {
        val database = AppDatabase.getDatabase(applicationContext)
        val fileStore = NoteContentFileStore(applicationContext)
        database.noteDao().getAllNotesSnapshot().forEach { fileStore.deleteNoteFiles(it.id) }
        database.clearAllTables()
        val repository = appContainer.noteContentRepository
        val strokeStore = StrokeBranchStore(fileStore, appContainer.strokeManager, ProtoBuf)
        val pageStore = BranchPageStore(fileStore, appContainer.strokeManager, ProtoBuf)
        val pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)

        suspend fun createNote(title: String): Long {
            val noteId = database.noteDao().insertNote(NoteEntity(title = title, folderId = null))
            repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
            return noteId
        }

        val strokeNotes = STROKE_COUNTS.associateWith { count ->
            val noteId = createNote("Profile Canvas $count strokes")
            val firstPage = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).first()
            val pageCount = (count + STROKES_PER_PAGE - 1) / STROKES_PER_PAGE
            val extraPageIds = pageMetadataStore.allocatePageIds(noteId, pageCount - 1)
            val now = System.currentTimeMillis()
            val pages = (listOf(firstPage.pageId) + extraPageIds).mapIndexed { pageIndex, pageId ->
                firstPage.copy(
                    pageId = pageId,
                    pageIndex = pageIndex,
                    createdAt = if (pageIndex == 0) firstPage.createdAt else now,
                    updatedAt = now,
                )
            }
            val strokes = strokeData(count, pages)
            repository.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, pages)
            strokeStore.writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
            // Seed the production page-backed store directly so opening a 50k-stroke long note
            // materializes only visible/adjacent pages instead of rebuilding all native Ink meshes.
            pageStore.replaceFromLegacy(
                noteId = noteId,
                branchId = DEFAULT_NOTE_BRANCH_ID,
                pages = pages,
                strokes = strokes,
                images = emptyList(),
                mathWidgets = emptyList(),
                pendingOperationCount = 0,
            )
            noteId
        }
        val pdfNotes = PDF_PAGE_COUNTS.associateWith { pages ->
            val noteId = createNote("Profile Canvas PDF $pages")
            val source = createPdfFixture("canvas-$pages", pages)
            try {
                check(repository.importPdf(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), 0) != null)
                val imported = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
                    .filter { it.pageKind == NotePageKind.PDF }
                    .mapIndexed { index, page -> page.copy(pageIndex = index) }
                check(imported.size == pages)
                repository.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, imported)
            } finally {
                source.delete()
            }
            noteId
        }

        val mixedNoteId = createNote("Profile Canvas mixed")
        val mixedPdf = createPdfFixture("canvas-mixed", 3)
        try {
            check(repository.importPdf(mixedNoteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(mixedPdf), 0) != null)
        } finally {
            mixedPdf.delete()
        }
        val mixedPages = repository.loadPageContents(mixedNoteId, DEFAULT_NOTE_BRANCH_ID)
            .filter { it.pageKind == NotePageKind.PDF }
            .mapIndexed { index, page -> page.copy(pageIndex = index) }
        repository.savePageContents(mixedNoteId, DEFAULT_NOTE_BRANCH_ID, mixedPages)
        val mixedPage = mixedPages.first()
        strokeStore.writeSnapshot(
            mixedNoteId,
            DEFAULT_NOTE_BRANCH_ID,
            strokeData(1_000, listOf(mixedPage)),
        )
        seedMixedImage(fileStore, mixedNoteId, mixedPage.pageId)
        BranchMathEmbedStore(fileStore, ProtoBuf).writeWidgets(
            mixedNoteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                MathWidget(
                    id = 7_001L,
                    geoObjects = listOf(
                        GeoObject.LineSegment(
                            startX = -80.0,
                            startY = -40.0,
                            endX = 100.0,
                            endY = 70.0,
                        ),
                    ),
                    bounds = RectF(420f, 280f, 900f, 680f),
                    pageIndex = 0,
                    notePageId = mixedPage.pageId,
                    storageRole = MathWidgetStorageRole.EMBED,
                    interactionMode = MathWidgetInteractionMode.EMBED,
                ),
                MathWidget(
                    id = 7_002L,
                    geoObjects = listOf(GeoObject.Point(x = 0.0, y = 0.0)),
                    bounds = RectF(20_000f, 20_000f, 20_480f, 20_400f),
                    pageIndex = 0,
                    notePageId = mixedPage.pageId,
                    storageRole = MathWidgetStorageRole.EMBED,
                    interactionMode = MathWidgetInteractionMode.EMBED,
                ),
            ),
        )
        val mathPage = repository.ensureDefaultMathWorkspacePage(mixedNoteId)
        return Fixtures(
            strokeNotes = strokeNotes,
            pdfNotes = pdfNotes,
            mixedNoteId = mixedNoteId,
            mathWorkspaceId = mathPage.workspaceId,
            mathWorkspacePageId = mathPage.workspacePageId,
        )
    }

    private fun strokeData(count: Int, pages: List<PageContentData>): List<StrokeData> = List(count) { index ->
        val pageIndex = (index / STROKES_PER_PAGE).coerceAtMost(pages.lastIndex)
        val page = pages[pageIndex]
        val indexOnPage = index % STROKES_PER_PAGE
        val x = 24f + (indexOnPage % 50) * 12.0f
        val y = 24f + (indexOnPage / 50) * 24.0f
        StrokeData(
            id = index + 1,
            points = listOf(
                PointData(x, y, 0.65f, 0L),
                PointData(x + 4.5f, y + 3f, 0.72f, 8L),
            ),
            color = Color.BLACK,
            width = 2.2f,
            toolType = 0,
            penMode = PenMode.FIXED.storageValue,
            epsilon = 0.01f,
            strokeUnitLengthCm = StrokeInput.NO_STROKE_UNIT_LENGTH,
            pageIndex = pageIndex,
            pageId = page.pageId,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
        )
    }

    private fun seedMixedImage(fileStore: NoteContentFileStore, noteId: Long, pageId: Long) {
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val paint = Paint()
        android.graphics.Canvas(bitmap).run {
            drawColor(Color.WHITE)
            for (y in 0 until 512 step 32) {
                for (x in 0 until 512 step 32) {
                    paint.color = if (((x + y) / 32) % 2 == 0) Color.rgb(20, 70, 140) else Color.rgb(230, 170, 40)
                    drawRect(x.toFloat(), y.toFloat(), (x + 32).toFloat(), (y + 32).toFloat(), paint)
                }
            }
        }
        val file = File(fileStore.ensureImageAssetsDir(noteId), "profile-mixed.png")
        file.outputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
        bitmap.recycle()
        ImageBranchStore(fileStore, ProtoBuf).writeImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 8_001L,
                    pageIndex = 0,
                    pageId = pageId,
                    sourcePath = "images/${file.name}",
                    xOnPage = 80f,
                    yOnPage = 120f,
                    width = 300f,
                    height = 300f,
                    intrinsicWidth = 512,
                    intrinsicHeight = 512,
                )
            ),
        )
    }

    private fun createPdfFixture(name: String, pages: Int): File {
        val destination = File(cacheDir, "$name.pdf")
        val document = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 18f }
        try {
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(PDF_WIDTH, PDF_HEIGHT, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText("Canvas profile page ${index + 1}", 32f, 56f, paint)
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return destination
    }

    private data class RuntimeSample(
        val elapsedMs: Long,
        val processCpuMs: Long,
        val wakeups: Long?,
        val energyNwh: Long?,
        val chargeCounterUah: Long?,
        val thermalStatus: Int,
    )

    private fun runtimeSample(): RuntimeSample {
        val battery = getSystemService(BATTERY_SERVICE) as BatteryManager
        val power = getSystemService(POWER_SERVICE) as PowerManager
        return RuntimeSample(
            elapsedMs = SystemClock.elapsedRealtime(),
            processCpuMs = android.os.Process.getElapsedCpuTime(),
            wakeups = readProcessWakeups(),
            energyNwh = battery.longPropertyOrNull(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER),
            chargeCounterUah = battery.longPropertyOrNull(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
            thermalStatus = power.currentThermalStatus,
        )
    }

    private fun processDelta(before: RuntimeSample, after: RuntimeSample): Map<String, Any?> {
        val elapsed = (after.elapsedMs - before.elapsedMs).coerceAtLeast(1L)
        val cpu = (after.processCpuMs - before.processCpuMs).coerceAtLeast(0L)
        return linkedMapOf(
            "elapsedMs" to elapsed,
            "processCpuTimeMs" to cpu,
            "processCpuPercent" to cpu * 100.0 / elapsed,
            "wakeups" to nullableDelta(before.wakeups, after.wakeups),
            "energyCounterNwh" to nullableDelta(before.energyNwh, after.energyNwh),
            "chargeCounterUah" to nullableDelta(before.chargeCounterUah, after.chargeCounterUah),
            "thermalStatusStart" to before.thermalStatus,
            "thermalStatusEnd" to after.thermalStatus,
        )
    }

    private fun nullableDelta(before: Long?, after: Long?): Long? =
        if (before == null || after == null) null else after - before

    private fun BatteryManager.longPropertyOrNull(id: Int): Long? =
        getLongProperty(id).takeUnless { it == Long.MIN_VALUE || it == Long.MAX_VALUE }

    private fun readProcessWakeups(): Long? = runCatching {
        val samples = File("/proc/self/task").listFiles().orEmpty().mapNotNull { task ->
            runCatching {
                File(task, "sched").useLines { lines ->
                    lines.firstOrNull { it.trimStart().startsWith("nr_wakeups") }
                        ?.substringAfter(':')?.trim()?.toLongOrNull()
                }
            }.getOrNull()
        }
        samples.takeIf { it.isNotEmpty() }?.sum()
    }.getOrNull()

    private fun metricsDelta(before: CanvasPerformanceSnapshot, after: CanvasPerformanceSnapshot): Map<String, Any> {
        val beforeMap = before.asMap()
        return after.asMap().mapValues { (key, value) ->
            val old = beforeMap[key]
            if (value is Long && old is Long && !key.startsWith("pdfQuality")) value - old else value
        }
    }

    private class FrameProbe {
        private val intervalsMs = mutableListOf<Double>()
        private var running = false
        private var previousNanos = 0L
        private val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                if (previousNanos != 0L) intervalsMs += (frameTimeNanos - previousNanos) / 1_000_000.0
                previousNanos = frameTimeNanos
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun start() {
            if (running) return
            running = true
            previousNanos = 0L
            Choreographer.getInstance().postFrameCallback(callback)
        }

        fun stop(): List<Double> {
            running = false
            Choreographer.getInstance().removeFrameCallback(callback)
            return intervalsMs.toList()
        }
    }

    private fun percentile(values: List<Double>, percentile: Double): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * percentile).roundToInt().coerceIn(0, sorted.lastIndex)]
    }

    private fun requestRefreshRate(targetRefreshHz: Float?) {
        if (targetRefreshHz == null) return
        val mode = display?.supportedModes?.minByOrNull { kotlin.math.abs(it.refreshRate - targetRefreshHz) } ?: return
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = mode.modeId
            preferredRefreshRate = mode.refreshRate
        }
    }

    private fun event(name: String, values: Map<String, Any?>) {
        val payload = JSONObject()
            .put("runId", runId)
            .put("step", "profile-canvas-performance")
            .put("event", name)
            .put("iteration", iteration)
            .put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
        values.forEach { (key, value) -> payload.put(key, JSONObject.wrap(value)) }
        Log.i(LOG_TAG, payload.toString())
    }

    private fun elapsedMs(startNanos: Long): Double =
        (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0

    private suspend fun withTimeoutResult(timeoutMs: Long, block: suspend () -> Unit): Boolean {
        return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { block(); true } ?: false
    }

    private companion object {
        const val EXTRA_RUN_ID = "runId"
        const val EXTRA_ITERATION = "iteration"
        const val EXTRA_TARGET_REFRESH_HZ = "targetRefreshHz"
        const val EXTRA_RESUME_EXISTING = "resumeExisting"
        const val LOG_TAG = "LavaProfileCanvas"
        val STROKE_COUNTS = intArrayOf(1_000, 10_000, 50_000)
        val PDF_PAGE_COUNTS = intArrayOf(100, 300, 1_000)
        const val APPEND_STROKE_COUNT = 12
        const val STROKES_PER_PAGE = 500
        const val CANVAS_READY_TIMEOUT_MS = 45_000L
        const val STROKE_COMMIT_TIMEOUT_MS = 15_000L
        const val PDF_CONVERGENCE_TIMEOUT_MS = 20_000L
        const val BACKGROUND_TRANSITION_TIMEOUT_MS = 15_000L
        const val SETTLE_MS = 750L
        const val IDLE_OBSERVATION_MS = 3_000L
        const val PDF_WIDTH = 595
        const val PDF_HEIGHT = 842
        const val REQUIRED_SCENARIO_COUNT = 14
    }
}
