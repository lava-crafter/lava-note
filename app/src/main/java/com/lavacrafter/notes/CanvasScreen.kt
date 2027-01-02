// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.RectF
import android.view.GestureDetector
import android.view.InputDevice
import android.view.MotionEvent
import android.os.SystemClock
import android.view.ViewConfiguration
import android.net.Uri
import com.lavacrafter.notes.canvas.clipboard.AppClipboardOriginalHold
import com.lavacrafter.notes.canvas.clipboard.CanvasClipboardCopyRequest
import com.lavacrafter.notes.canvas.clipboard.PendingImageCopy
import com.lavacrafter.notes.canvas.clipboard.choosePasteCandidate
import java.io.File
import android.util.Log
import android.widget.OverScroller
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.activity.compose.BackHandler
import android.view.WindowManager
import com.lavacrafter.notes.canvas.math.placePendingMathEmbed
import com.lavacrafter.notes.canvas.viewport.MAX_CANVAS_SCALE
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicReference
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.*
import com.lavacrafter.notes.canvas.CanvasLifecyclePersistenceBridge
import com.lavacrafter.notes.canvas.launchCanvasPersistenceWork
import com.lavacrafter.notes.canvas.needsPageListRecovery
import com.lavacrafter.notes.canvas.DocumentPageMotionTracker
import com.lavacrafter.notes.data.DocumentPageDemandDebugDiagnostics
import com.lavacrafter.notes.canvas.CanvasLoadUiResetController
import com.lavacrafter.notes.canvas.CanvasDocumentLoadEffect
import com.lavacrafter.notes.canvas.CanvasHistoryRuntimeEffect
import com.lavacrafter.notes.canvas.CanvasMathRefreshEffect
import com.lavacrafter.notes.canvas.CanvasStrokeSessionReferenceEffect
import com.lavacrafter.notes.canvas.CanvasWindowExperienceEffect
import com.lavacrafter.notes.canvas.CanvasImportExportText
import com.lavacrafter.notes.canvas.rememberCanvasPageDefaultsState
import com.lavacrafter.notes.canvas.rememberCanvasController
import com.lavacrafter.notes.canvas.CanvasImportExportUiState
import com.lavacrafter.notes.canvas.rememberCanvasImportExportLaunchActions
import com.lavacrafter.notes.canvas.rememberCanvasToolChangeActions
import com.lavacrafter.notes.canvas.input.CanvasRouteInputEnvironmentFactory
import com.lavacrafter.notes.canvas.input.AccidentalTouchConfiguration
import com.lavacrafter.notes.canvas.clipboard.CanvasClipboardReader
import com.lavacrafter.notes.canvas.clipboard.CanvasClipboardWriter
import com.lavacrafter.notes.canvas.clipboard.CanvasPasteMenuState
import com.lavacrafter.notes.canvas.clipboard.PasteCandidate
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.canvas.input.currentStrokeUnitLengthCm
import com.lavacrafter.notes.canvas.input.CanvasStrokeSession
import com.lavacrafter.notes.canvas.input.AndroidxInkCompletionTracker
import com.lavacrafter.notes.canvas.input.rememberCanvasStrokeSession
import com.lavacrafter.notes.canvas.input.TouchNavigationController
import com.lavacrafter.notes.canvas.input.TouchNavigationConfiguration
import com.lavacrafter.notes.canvas.input.StylusPresenceTracker
import com.lavacrafter.notes.canvas.input.PenHandStream
import com.lavacrafter.notes.canvas.input.StylusInputPolicy
import com.lavacrafter.notes.canvas.input.WindowStylusSignals
import com.lavacrafter.notes.canvas.input.PalmInputPolicy
import com.lavacrafter.notes.canvas.input.PalmNavigationIntent
import com.lavacrafter.notes.canvas.input.PalmInputDiagnostics
import com.lavacrafter.notes.canvas.input.isCanceledTermination
import com.lavacrafter.notes.canvas.tools.QuickColorSettingsState
import com.lavacrafter.notes.canvas.input.rememberStrokeInputState
import com.lavacrafter.notes.canvas.rememberCanvasToolbarActions
import com.lavacrafter.notes.canvas.rememberCanvasImportExportActions
import com.lavacrafter.notes.canvas.math.CanvasMathOverlayBridge
import com.lavacrafter.notes.canvas.rememberCanvasMathActions
import com.lavacrafter.notes.canvas.rememberCanvasDialogActions
import com.lavacrafter.notes.canvas.rememberCanvasUiState
import com.lavacrafter.notes.canvas.rememberCanvasViewRefs
import com.lavacrafter.notes.canvas.selection.CanvasSelectionOverlayTouchInput
import com.lavacrafter.notes.canvas.selection.ImageCropInputHandler
import com.lavacrafter.notes.canvas.selection.singleSelectedMathEmbedId
import com.lavacrafter.notes.canvas.selection.rememberCanvasSelectionSession
import com.lavacrafter.notes.canvas.ui.CANVAS_DESK_COLOR
import com.lavacrafter.notes.canvas.ui.CanvasDialogsChrome
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarToggle
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.canvas.ui.CanvasToolbarChrome
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceCallbacks
import com.lavacrafter.notes.canvas.ui.CanvasOverlayLayer
import com.lavacrafter.notes.canvas.ui.UnreadablePagePlaceholders
import com.lavacrafter.notes.canvas.ui.ReadingGestureCallbacks
import com.lavacrafter.notes.canvas.ui.ReadingModeControls
import com.lavacrafter.notes.canvas.ui.messageRes
import com.lavacrafter.notes.canvas.ui.readingGestures
import com.lavacrafter.notes.canvas.ui.ReadingScreenOnPolicy
import com.lavacrafter.notes.canvas.ui.ReadingScreenOnStatus
import com.lavacrafter.notes.canvas.ui.rememberReadingPowerEnvironment
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceLayer
import com.lavacrafter.notes.canvas.ui.CanvasFastScrollInteraction
import com.lavacrafter.notes.canvas.ui.CanvasFastScrollDebugDiagnostics
import com.lavacrafter.notes.canvas.ui.CanvasFastScrollDebugSnapshot
import com.lavacrafter.notes.canvas.ui.FastScrollAdmission
import com.lavacrafter.notes.canvas.ui.canvasFastScrollTrack
import com.lavacrafter.notes.canvas.ui.fastScrollTopUnderTabs
import com.lavacrafter.notes.canvas.ui.CanvasInputOwnership
import com.lavacrafter.notes.canvas.ui.CanvasInputOwner
import com.lavacrafter.notes.canvas.ui.CanvasPointerAction
import com.lavacrafter.notes.canvas.ui.fastScrollContactRequiresPalmVeto
import com.lavacrafter.notes.canvas.ui.shouldDirectDispatchActiveStylusMove
import com.lavacrafter.notes.canvas.ui.CanvasInputRouteState
import com.lavacrafter.notes.canvas.ui.CanvasRouteMetrics
import com.lavacrafter.notes.canvas.ui.CanvasRouteViewportState
import com.lavacrafter.notes.canvas.ui.CanvasToolbarRouteBindings
import com.lavacrafter.notes.canvas.ui.CanvasRouteLayerStateFactory
import com.lavacrafter.notes.canvas.rememberCanvasSession
import com.lavacrafter.notes.canvas.history.CanvasHistoryActions
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.canvas.viewport.rememberCanvasFastScrollState
import com.lavacrafter.notes.canvas.viewport.CanvasViewportPersistenceCoordinator
import com.lavacrafter.notes.canvas.viewport.BottomEdgePageCreationPolicy
import com.lavacrafter.notes.canvas.viewport.BottomEdgePullReleaseListener
import com.lavacrafter.notes.canvas.page.CanvasNextPageRequest
import com.lavacrafter.notes.canvas.page.rememberCanvasRoutePageActions
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.ink.*
import com.lavacrafter.notes.manager.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.canvas.render.CanvasRuntimeState
import com.lavacrafter.notes.model.*
import com.lavacrafter.notes.workspace.ReadingPageViewportState
import com.lavacrafter.notes.workspace.ReadingPageBounds
import com.lavacrafter.notes.workspace.ReadingViewportPolicy
import com.lavacrafter.notes.workspace.WorkspaceDocumentPinReason
import com.lavacrafter.notes.workspace.WorkspaceDocumentRuntimeHooks
import com.lavacrafter.notes.workspace.WorkspaceRetainedDocumentState
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.ProfileCanvasAutomationBridge
import com.lavacrafter.notes.automation.ProfileCanvasAutomationSession
import com.lavacrafter.notes.automation.visibleWritablePageBoundsInRoot
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.PageDemandProbe

// Exact values are labels and caches, not interaction: compute them once edits settle.
private const val CANVAS_MATH_EXACT_GEOMETRY_DEBOUNCE_MS = 300L
private const val READING_CONTROLS_AUTO_HIDE_MS = 4_000L
private const val READING_TURN_OUT_MS = 140
private const val READING_TURN_IN_MS = 220
private const val READING_MIN_FLING_DP_PER_SECOND = 400
private val READING_STATUS_TOASTED = setOf(
    ReadingScreenOnStatus.DisabledByPowerSaver,
    ReadingScreenOnStatus.DisabledByLowBattery,
    ReadingScreenOnStatus.InteractionTimedOut,
)

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)

@Composable
internal fun CanvasScreen(
    noteId: Long,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    brushController: com.lavacrafter.notes.canvas.tools.CanvasBrushController,
    noteDao: NoteDao,
    onPreviewPathUpdated: (NotePreviewGenerationResult) -> Unit,
    pendingMathEmbedInsert: MathEmbedInsertPayload? = null,
    onConsumePendingMathEmbedInsert: () -> Unit = {},
    mathRefreshToken: Long = 0L,
    onNavigateToMathPage: (MathEmbedReturnTarget) -> Unit = {},
    onNavigateBack: () -> Unit = {},
    /** Copies this note, files as they are, under the given title; null where no library is at hand. */
    onCopyNote: (suspend (title: String) -> Unit)? = null,
    handleSystemBack: Boolean = true,
    notesSidebarContent: (@Composable () -> Unit)? = null,
    tasksSidebarContent: (@Composable () -> Unit)? = null,
    /** This note as the sidebar names it. */
    sidebarNote: com.lavacrafter.notes.canvas.ui.CanvasSidebarNote? = null,
    onRenameNote: (title: String) -> Unit = {},
    retainedDocumentState: com.lavacrafter.notes.canvas.CanvasDocumentState? = null,
    retainedCanvasUiState: com.lavacrafter.notes.canvas.CanvasUiState? = null,
    initialCanvasViewport: com.lavacrafter.notes.workspace.CanvasViewportSnapshot? = null,
    onCanvasViewportPersisted: suspend (com.lavacrafter.notes.workspace.CanvasViewportSnapshot) -> Unit = {},
    retainedLoadCoordinator: com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator? = null,
    retainedDocumentSession: DocumentSession? = null,
    documentDemandOwnerId: String = "canvas-$noteId",
    measurementPaneId: String = documentDemandOwnerId,
    retainedWorkspaceDocumentState: WorkspaceRetainedDocumentState? = null,
    branchDocumentSessionProvider: ((String) -> DocumentSession?)? = null,
    retainedHistoryStateProvider: ((String) -> com.lavacrafter.notes.canvas.history.CanvasHistoryState)? = null,
    retainedHistoryCoordinator: com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator? = null,
    runtimeState: CanvasRuntimeState = CanvasRuntimeState.VisibleFocused,
    showWorkspaceChrome: Boolean = true,
    branchDocumentStateProvider: ((String) -> com.lavacrafter.notes.canvas.CanvasDocumentState)? = null,
    onBranchActivated: (String) -> Unit = {},
    onBranchDeleted: (String, String) -> Unit = { _, _ -> },
    onBranchMetadataChanged: (List<NoteBranchMeta>) -> Unit = {},
    applySystemBarsInsets: Boolean = true,
    manageWindowExperience: Boolean = true,
    hostWorkspaceChrome: Boolean = false,
    onWorkspaceChromeContent: (CanvasHostedChromeContent?) -> Unit = {},
    workspaceSidebarState: CanvasSidebarHostState? = null,
    onWorkspaceSidebarContent: (CanvasSidebarContent?) -> Unit = {},
    workspaceChromeIdentity: Any? = null,
    workspaceToolbarBounds: Rect? = null,
    workspacePaneBounds: Rect? = null,
    workspaceTabsBounds: Rect? = null,
    onWorkspaceToolbarBoundsChanged: (Rect?) -> Unit = {},
    onDocumentInteractionStart: () -> Unit = {},
    /** The page is split: the pen may be on the page beside this one, where this canvas does not see it. */
    besideAnotherPage: Boolean = false,
    readingModeActive: Boolean = false,
    initialReadingViewports: Map<Long, ReadingPageViewportState> = emptyMap(),
    onReadingViewportChanged: (ReadingPageViewportState) -> Unit = {},
    onReadingModeChanged: (Boolean) -> Unit = {},
    initialReadingEntryViewport: PreciseViewportPosition? = null,
    onReadingEntryViewportChanged: (PreciseViewportPosition?) -> Unit = {},
) {
    // Profile-only composition markers: which part of this screen recomposes per frame.
    com.lavacrafter.notes.performance.MeasurementTrace.begin("p9b:cs-outer")
    val runtimeActive = runtimeState.renderingActive
    DisposableEffect(noteId, documentDemandOwnerId) {
        CanvasPerformanceMetrics.recordCanvasScreenEntry()
        onDispose { }
    }
    // --- State Management ---
    // drawingData holds the current set of strokes and history (undo/redo) for the active note.
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val noteLoadingWaitMessage = stringResource(R.string.canvas_note_loading_wait)
    val pdfImportWaitMessage = stringResource(R.string.canvas_pdf_import_wait)
    val operationWaitMessage = stringResource(R.string.canvas_operation_wait)
    val canvasImportExportText = CanvasImportExportText(
        pdfImportAlreadyInProgress = stringResource(R.string.canvas_pdf_import_already_in_progress),
        pdfImportStillInProgress = stringResource(R.string.canvas_pdf_import_still_in_progress),
        imageImported = stringResource(R.string.canvas_image_imported),
        pdfImportCompleted = stringResource(R.string.canvas_pdf_import_completed),
        pdfExported = stringResource(R.string.canvas_pdf_exported),
    )
    val unableToResolveCurrentPageMessage = stringResource(R.string.canvas_unable_resolve_current_page)
    val importInProgressMessage = stringResource(R.string.canvas_import_in_progress)
    val imagePastedMessage = stringResource(R.string.canvas_image_pasted)
    val pasteFailedMessage = stringResource(R.string.canvas_paste_failed)
    val copyImageFailedMessage = stringResource(R.string.canvas_copy_image_failed)
    val firstPageMessage = stringResource(R.string.canvas_first_page)
    val lastPageMessage = stringResource(R.string.canvas_last_page)
    var clipboardRevision by remember { mutableIntStateOf(0) }
    val clipboardReader = remember(context) {
        CanvasClipboardReader(context, onChanged = { clipboardRevision += 1 })
    }
    // Process-wide, so our snapshot still pastes as the app image after switching notes.
    val clipboardWriter = remember(context) { CanvasClipboardWriter.shared(context) }
    var pasteMenuState by remember(noteId) { mutableStateOf<CanvasPasteMenuState?>(null) }
    DisposableEffect(clipboardReader) {
        clipboardReader.start()
        onDispose { clipboardReader.stop() }
    }
    val activity = context as? ComponentActivity
    // Use lifecycleScope for operations that should be cancelled when the screen is destroyed.
    val persistenceScope = (context as? ComponentActivity)?.lifecycleScope ?: scope
    
    val viewRefs = rememberCanvasViewRefs()
    val selectionOverlayViewRef = viewRefs.selectionOverlayViewRef
    val inProgressViewRef = viewRefs.inProgressViewRef
    val lowLatencyHostRef = viewRefs.lowLatencyHostRef
    val persistentLayerHostRef = viewRefs.persistentLayerHostRef
    val pageBackgroundCanvasViewRef = viewRefs.pageBackgroundCanvasViewRef
    val historyCanvasViewRef = viewRefs.historyCanvasViewRef
    val mathOverlayViewRef = viewRefs.mathOverlayViewRef
    val documentContentViewRef = viewRefs.documentContentViewRef
    val strokeSessionRef = remember { AtomicReference<CanvasStrokeSession?>(null) }
    val androidxInkCompletionTracker = remember(noteId) { AndroidxInkCompletionTracker() }
    val historyRuntimeId = remember(noteId) { Any() }

    val lifecycleOwner = LocalLifecycleOwner.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val defaultCanvasConfig by appPreferences.defaultCanvasConfig.collectAsState(
        initial = CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    )
    val toolbarConfig: ToolbarLayoutConfig? by appPreferences.toolbarConfig.collectAsState(initial = null)
    val toolbarDockPolicy by appPreferences.toolbarDockPolicy.collectAsState(
        initial = ToolbarDockPolicy.DISABLED,
    )
    val isStylusOnlyFlow by appPreferences.isStylusOnly.collectAsState(initial = true)
    val strokePredictionEnabled by appPreferences.strokePredictionEnabled.collectAsState(initial = true)
    val readingKeepScreenOnEnabled by appPreferences.readingKeepScreenOnEnabled.collectAsState(initial = true)
    val readingScreenOnTimeoutMinutes by appPreferences.readingScreenOnTimeoutMinutes.collectAsState(
        initial = DEFAULT_READING_SCREEN_ON_TIMEOUT_MINUTES,
    )
    val readingPowerEnvironment = rememberReadingPowerEnvironment(context)
    val latestStrokePredictionEnabled = rememberUpdatedState(strokePredictionEnabled)
    val rememberedCanvasUiState = rememberCanvasUiState(
        noteId = noteId,
        initialSavedCanvasPageHeight = defaultCanvasConfig.dimensions?.height?.toFloat()
    )
    val canvasUiState = retainedCanvasUiState ?: rememberedCanvasUiState
    var readingMode by remember(noteId) { mutableStateOf(readingModeActive) }
    var readingTransformContactActive by remember(noteId) { mutableStateOf(false) }
    var twoFingerScrollOnlyEnabled by rememberSaveable { mutableStateOf(false) }
    var pendingReadingFit by remember(noteId) { mutableStateOf(readingModeActive) }
    val latestViewportPersistence = rememberUpdatedState(onCanvasViewportPersisted)
    val viewportPersistenceCoordinator = remember(noteId, canvasUiState) {
        CanvasViewportPersistenceCoordinator(
            scope = scope,
            currentViewport = {
                if (readingMode) {
                    null
                } else {
                    canvasUiState.preciseViewportPosition().let { position ->
                        position.takeIf { it.scale.isFinite() && it.scale > 0f &&
                            it.screenOriginDocumentX.isFinite() && it.screenOriginDocumentY.isFinite() }
                            ?.let { valid ->
                                com.lavacrafter.notes.workspace.CanvasViewportSnapshot(
                                    scale = valid.scale,
                                    originX = valid.screenOriginDocumentX,
                                    originY = valid.screenOriginDocumentY,
                                )
                            }
                    }
                }
            },
            persist = { latestViewportPersistence.value(it) },
            isEnabled = { !readingMode },
        )
    }
    val effectiveToolbarConfig = toolbarConfig ?: ToolbarLayoutConfig()
    val isHorizontalToolbarDocked = effectiveToolbarConfig.dockEdge == ToolbarDockEdge.TOP ||
        effectiveToolbarConfig.dockEdge == ToolbarDockEdge.BOTTOM
    val viewportScroller = remember(context.applicationContext) { OverScroller(context.applicationContext) }
    val notePdfExporter = remember(context.applicationContext) { NotePdfExporter(context.applicationContext) }
    val noteContentFileStore = remember(contentRepository) { contentRepository.noteContentFileStore() }
    var mathRenderConfig by remember(appPreferences) {
        mutableStateOf(com.lavacrafter.notes.math.MathRenderConfig.Default)
    }
    val canvasConfig = defaultCanvasConfig
    val canvasPageGapPx = with(density) { com.lavacrafter.notes.math.CANVAS_PAGE_GAP_DP.dp.toPx() }
    fun publishFinalViewportMotion(reason: String) {
        if (reason == "fling_finished" || reason == "motion_cancelled" || reason == "rebound_finished") {
            persistentLayerHostRef.value?.dispatchNavigationAnimationEnded()
        }
        // Background and ink hold a published stop until the next touch. A viewport that is not set yet is no
        // stop: held, it would keep them at its placeholder scale, with every page on screen.
        if (!canvasUiState.initialViewportSet) return
        val position = canvasUiState.preciseViewportPosition()
        persistentLayerHostRef.value?.dispatchFinalStoppedMotion(
            reason = reason,
            viewportTransform = CanvasViewportTransform(
                scale = position.scale,
                offsetX = PreciseViewport.offsetX(position),
                offsetY = PreciseViewport.offsetY(position),
                screenOriginDocumentX = position.screenOriginDocumentX,
                screenOriginDocumentY = position.screenOriginDocumentY,
            ),
        )
    }
    fun publishSettledViewportMotion(reason: String = "touch_stop") {
        publishFinalViewportMotion(reason)
        viewportPersistenceCoordinator.onSettled()
    }
    val session = rememberCanvasSession(
        noteId = noteId,
        contentRepository = contentRepository,
        brushController = brushController,
        strokeManager = strokeManager,
        canvasConfig = canvasConfig,
        canvasUiState = canvasUiState,
        noteDao = noteDao,
        viewportScroller = viewportScroller,
        notePdfExporter = notePdfExporter,
        canvasPageGapPx = canvasPageGapPx,
        noteContentFileStore = noteContentFileStore,
        mathRenderConfigProvider = { mathRenderConfig },
        historyCanvasViewProvider = { historyCanvasViewRef.value },
        completionTracker = androidxInkCompletionTracker,
        onPreviewPathUpdated = onPreviewPathUpdated,
        onChangeNotSaved = { failure -> showChangeNotSaved(context, failure) },
        scope = scope,
        persistenceScope = persistenceScope,
        historyRuntimeId = historyRuntimeId,
        retainedDocumentState = retainedDocumentState,
        retainedHistoryStateProvider = retainedHistoryStateProvider,
        retainedHistoryCoordinator = retainedHistoryCoordinator,
        branchDocumentStateProvider = branchDocumentStateProvider,
        onBranchActivated = onBranchActivated,
        onBranchDeleted = onBranchDeleted,
        onBranchMetadataChanged = onBranchMetadataChanged,
        onViewportSettled = ::publishSettledViewportMotion,
        onViewportMotionStopped = ::publishFinalViewportMotion,
        onViewportMotionStarted = { source, phase ->
            persistentLayerHostRef.value?.dispatchNavigationStarted(source, phase)
        },
        onHistoryContentInvalidated = {
            persistentLayerHostRef.value?.dispatchHistoryContentInvalidated()
        },
        documentSession = retainedDocumentSession,
        documentDemandOwnerId = documentDemandOwnerId,
        branchDocumentSessionProvider = branchDocumentSessionProvider,
    )
    CanvasHistoryRuntimeEffect(
        retainedHistoryCoordinator = retainedHistoryCoordinator,
        activeBranchId = session.documentState.activeNoteBranchId,
        historyRedrawScheduler = session.historyRedrawScheduler,
        runtimeId = historyRuntimeId,
    )
    val documentState = session.documentState
    val missingPreviewBackfillSession = remember(noteId) {
        com.lavacrafter.notes.canvas.MissingPreviewBackfillSession()
    }
    val sceneCoordinator = session.sceneCoordinator
    val drawingData = documentState.drawingData
    val mathWidgets = documentState.mathWidgets
    val pageContents = documentState.pageContents
    val imageObjects = documentState.imageObjects
    val selectionController = session.selectionController
    val strokeSelectionState = session.strokeSelectionState
    // This pane's own lease on the original behind its app clipboard image. The writer is
    // shared, so a change in one pane must not free the original another pane copied.
    val appClipboardHold = remember(strokeSelectionState, clipboardWriter) {
        AppClipboardOriginalHold(clipboardWriter)
    }
    DisposableEffect(appClipboardHold) { onDispose { appClipboardHold.close() } }
    LaunchedEffect(appClipboardHold) {
        snapshotFlow { strokeSelectionState.clipboardImageObject }.collect(appClipboardHold::follow)
    }
    val historyController = session.historyController
    val imageSelectionController = session.imageSelectionController
    val selectionSessionController = session.selectionSessionController
    val brushState = session.brushState
    val quickColorSettingsState = remember(appPreferences) { QuickColorSettingsState() }
    var quickColorSettingsLoaded by remember(appPreferences) { mutableStateOf(false) }
    val viewportState = canvasUiState.viewport
    val toolState = canvasUiState.tool
    val selectionState = canvasUiState.selection
    val inputState = canvasUiState.input
    val transientState = canvasUiState.transient
    // Remembered: it keys the viewport derived states below, and a new wrapper per composition would rebuild them
    // on every recomposition (PR-9B review).
    val routeViewportState = remember(viewportState, transientState) { CanvasRouteViewportState.from(viewportState, transientState) }
    val inputRouteState = CanvasInputRouteState.from(inputState, transientState)

    // Versioning to trigger redraws when content is loaded from disk.
    var loadVersion by routeViewportState::loadVersion
    var appliedLoadVersion by routeViewportState::appliedLoadVersion

    var selectionMenuVisible by selectionState::selectionMenuVisible
    var selectionMenuAnchor by selectionState::selectionMenuAnchor

    // Viewport transformation: scale and offset for panning and zooming.
    var scale by routeViewportState::scale
    var offsetX by routeViewportState::offsetX
    var offsetY by routeViewportState::offsetY
    var preciseScreenOriginDocumentX by routeViewportState::preciseScreenOriginDocumentX
    var preciseScreenOriginDocumentY by routeViewportState::preciseScreenOriginDocumentY
    var isTransforming by routeViewportState::isTransforming

    val toolbarRouteBindings = CanvasToolbarRouteBindings.from(toolState, brushState)
    var shapesModeEnabled by toolbarRouteBindings::shapesModeEnabled
    val effectiveSidebarVisible = workspaceSidebarState?.visible == true

    val useAndroidxInkBackend = true
    val inkBackend = remember(noteId) { InkBackendFactory.createInputBackend(strokeManager) }
    var activeLassoPageIndex by selectionState::activeLassoPageIndex
    val strokeInputState = rememberStrokeInputState(noteId, canvasUiState)
    val accidentalTouchConfiguration = remember { AccidentalTouchConfiguration.forCurrentDevice() }
    val touchNavigationConfiguration = remember(context, accidentalTouchConfiguration) {
        ViewConfiguration.get(context).let { viewConfiguration ->
            TouchNavigationConfiguration(
                touchSlopPx = viewConfiguration.scaledTouchSlop.toFloat(),
                minimumFlingVelocityPxPerSecond = viewConfiguration.scaledMinimumFlingVelocity.toFloat(),
                maximumFlingVelocityPxPerSecond = viewConfiguration.scaledMaximumFlingVelocity.toFloat(),
                releaseIdleTimeoutMs = 100L,
                palmConfirmationTimeMs = accidentalTouchConfiguration.admissionConfirmationTimeMs,
                palmInputConfiguration = accidentalTouchConfiguration.palmInputConfiguration,
            )
        }
    }
    val touchNavigationController = remember(noteId, strokeInputState, touchNavigationConfiguration) {
        TouchNavigationController(strokeInputState, touchNavigationConfiguration)
    }
    val stylusPresenceTracker = remember(noteId) {
        StylusPresenceTracker(::isSamsungSpenLike)
    }
    val canvasLongPressDetectorRef = remember(noteId) { arrayOfNulls<GestureDetector>(1) }
    fun cancelCanvasLongPress() {
        val now = SystemClock.uptimeMillis()
        val cancelEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            canvasLongPressDetectorRef[0]?.onTouchEvent(cancelEvent)
        } finally {
            cancelEvent.recycle()
        }
        pasteMenuState = null
    }
    val windowInfo = LocalWindowInfo.current
    val penHandStream = remember(noteId) { PenHandStream() }
    val besideAnotherPageState = rememberUpdatedState(besideAnotherPage)
    LaunchedEffect(windowInfo.isWindowFocused, stylusPresenceTracker) {
        if (!windowInfo.isWindowFocused) {
            stylusPresenceTracker.clear()
            cancelCanvasLongPress()
        }
    }
    DisposableEffect(stylusPresenceTracker) {
        val windowStylusListener: (MotionEvent) -> Unit = stylusPresenceTracker::onWindowEvent
        WindowStylusSignals.addListener(windowStylusListener)
        onDispose {
            WindowStylusSignals.removeListener(windowStylusListener)
            cancelCanvasLongPress()
            canvasLongPressDetectorRef[0] = null
            stylusPresenceTracker.clear()
        }
    }
    val mathState = session.mathState
    var selectedImageObjectId by selectionState::selectedImageObjectId
    var imageTransformStartObject by selectionState::imageTransformStartObject

    fun currentPasteCandidate(): PasteCandidate? {
        clipboardRevision // Observe system clipboard changes in Compose.
        val copiedImage = strokeSelectionState.clipboardImageObject
        val appCandidate = if (copiedImage != null && File(copiedImage.sourcePath).isFile) {
            PasteCandidate.AppImage(copiedImage, strokeSelectionState.clipboardCopiedAtMillis)
        } else if (
            strokeSelectionState.clipboardStrokeData.isNotEmpty() ||
            strokeSelectionState.clipboardElements != null
        ) {
            PasteCandidate.AppElements(strokeSelectionState.clipboardCopiedAtMillis)
        } else {
            null
        }
        return choosePasteCandidate(
            clipboardReader.currentSystemImage(clipboardWriter::isOwnSnapshot),
            appCandidate,
            clipboardWriter::ownSnapshotImage,
        )
    }
    var savedCanvasPageHeight by routeViewportState::savedCanvasPageHeight
    var viewportFlingJob by routeViewportState::viewportFlingJob
    val historyPrefetchJobRef = remember(noteId) { AtomicReference<Job?>(null) }
    var historyZoomPresentationActive by remember(noteId) { mutableStateOf(false) }
    val toolbarHeightDp = if (hostWorkspaceChrome) 0.dp else 45.dp
    val toolbarHeightPx = with(density) { toolbarHeightDp.toPx() }
    val canvasTopGapPx = with(density) { 12.dp.toPx() }
    val selectionHandleTouchRadiusPx = with(density) { 48.dp.toPx() }
    val dialogState = session.dialogState
    val pdfImport = dialogState.pdfImport
    val imageImport = dialogState.imageImport
    val pdfExport = dialogState.pdfExport
    val activeBranchId = documentState.activeNoteBranchId
    val workspaceRuntimeHooks = remember(
        retainedWorkspaceDocumentState,
        session,
        retainedLoadCoordinator,
        historyRuntimeId,
    ) {
        WorkspaceDocumentRuntimeHooks(
            flushJournalBarrier = { session.persistenceController.flush().join() },
            cancelLoadsAndPrefetch = { retainedLoadCoordinator?.reset() },
            pinReasons = {
                buildSet {
                    if (canvasUiState.inProgressStrokeId != null) add(WorkspaceDocumentPinReason.Writing)
                    if (session.strokeSelectionState.elementSelection().let { selection ->
                            selection.strokeIds.isNotEmpty() || selection.imageObjectIds.isNotEmpty() || selection.mathWidgetIds.isNotEmpty()
                        }) add(WorkspaceDocumentPinReason.Selection)
                    if (session.persistenceController.hasUnflushedChanges()) add(WorkspaceDocumentPinReason.DirtyJournal)
                    if (session.historyController.referencedPageIds().isNotEmpty()) add(WorkspaceDocumentPinReason.UndoRedo)
                    if (session.dialogState.pdfExport.inFlight) add(WorkspaceDocumentPinReason.ExportJob)
                    if (retainedLoadCoordinator?.state is com.lavacrafter.notes.canvas.session.DocumentLoadState.Loading) {
                        add(WorkspaceDocumentPinReason.LoadJob)
                    }
                }
            },
        )
    }
    DisposableEffect(retainedWorkspaceDocumentState, historyRuntimeId, workspaceRuntimeHooks) {
        retainedWorkspaceDocumentState?.registerRuntime(historyRuntimeId, workspaceRuntimeHooks)
        onDispose {
            retainedWorkspaceDocumentState?.detachRuntime(historyRuntimeId, workspaceRuntimeHooks)
        }
    }
    var noteLoading by remember(noteId, activeBranchId) { mutableStateOf(true) }
    val documentMutationBlocked = noteLoading || pdfImport.inFlight
    val documentMutationBlockedMessage = when {
        noteLoading -> noteLoadingWaitMessage
        pdfImport.inFlight -> pdfImportWaitMessage
        else -> operationWaitMessage
    }
    val modalUiVisible =
        documentMutationBlocked ||
        pdfExport.showExportScreen ||
            pdfImport.showDialog ||
            pdfImport.errorMessage != null ||
            imageImport.errorMessage != null ||
            pdfExport.errorMessage != null
    var pendingPdfExportOptions by routeViewportState::pendingPdfExportOptions
    var toolbarBoundsPx by routeViewportState::toolbarBoundsPx
    var statusBarHeightPx by routeViewportState::statusBarHeightPx
    var canvasLayerBoundsInRoot by remember(noteId) { mutableStateOf<Rect?>(null) }
    var sidebarToggleBoundsInRoot by remember(noteId) { mutableStateOf<Rect?>(null) }

    fun toCanvasLocalBounds(boundsInRoot: Rect?): Rect? {
        val origin = if (hostWorkspaceChrome) workspacePaneBounds else canvasLayerBoundsInRoot
        return if (boundsInRoot == null || origin == null) {
            null
        } else {
            Rect(
                left = boundsInRoot.left - origin.left,
                top = boundsInRoot.top - origin.top,
                right = boundsInRoot.right - origin.left,
                bottom = boundsInRoot.bottom - origin.top,
            )
        }
    }
    val sidebarToggleBounds = toCanvasLocalBounds(sidebarToggleBoundsInRoot)
    // Over the page like the toolbar, but it never moves the page: it is not part of the top inset.
    val tabsBounds = if (hostWorkspaceChrome) toCanvasLocalBounds(workspaceTabsBounds) else null

    LaunchedEffect(hostWorkspaceChrome, workspaceToolbarBounds, workspacePaneBounds) {
        if (hostWorkspaceChrome) {
            toolbarBoundsPx = if (workspaceToolbarBounds != null && workspacePaneBounds != null) {
                Rect(
                    left = workspaceToolbarBounds.left - workspacePaneBounds.left,
                    top = workspaceToolbarBounds.top - workspacePaneBounds.top,
                    right = workspaceToolbarBounds.right - workspacePaneBounds.left,
                    bottom = workspaceToolbarBounds.bottom - workspacePaneBounds.top,
                )
            } else {
                null
            }
        }
    }

    var savedCanvasWidth by routeViewportState::savedCanvasWidth
    var savedCanvasHeight by routeViewportState::savedCanvasHeight

    var selectedToolType by toolbarRouteBindings::selectedToolType
    var selectedShapeMode by toolbarRouteBindings::selectedShapeMode
    var regularShapeEnabled by toolbarRouteBindings::regularShapeEnabled

    var initialViewportSet by routeViewportState::initialViewportSet
    var lastViewportSize by routeViewportState::lastViewportSize

    val pdfImportController = session.pdfImportController

    fun refreshInProgressOverlayVisibility() {
        lowLatencyHostRef.value?.let { host ->
            host.visibility = android.view.View.VISIBLE
            val shown = inputRouteState.inProgressOverlayVisible && !isTransforming
            if (shown) {
                // Same clip the surface layer applies, but now: that composition may not run until the hand-off.
                val transform = CanvasViewportTransform(
                    scale = session.viewportController.currentCanvasScale(),
                    offsetX = routeViewportState.offsetX,
                    offsetY = routeViewportState.offsetY,
                    screenOriginDocumentX = routeViewportState.preciseScreenOriginDocumentX,
                    screenOriginDocumentY = routeViewportState.preciseScreenOriginDocumentY,
                )
                host.applyStrokeClip(inputRouteState.inProgressStrokeClipBounds(transform))
            }
            host.alpha = if (shown) 1f else 0f
            host.inProgressView.visibility = android.view.View.VISIBLE
        }
    }

    val mathOverlayBridge = remember(mathOverlayViewRef) {
        CanvasMathOverlayBridge { mathOverlayViewRef.value }
    }

    val loadUiResetController = remember(canvasUiState, selectionOverlayViewRef, mathOverlayViewRef) {
        CanvasLoadUiResetController(
            viewportState = viewportState,
            selectionState = selectionState,
            mathState = mathState,
            transientState = transientState,
            selectionOverlayViewProvider = { selectionOverlayViewRef.value },
            onMathOverlayInvalidated = mathOverlayBridge::syncMathOverlay,
        )
    }

    fun cancelHistoryPrefetch() {
        val existingJob = historyPrefetchJobRef.getAndSet(null)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("CanvasScreen", "historyPrefetch: cancel hadJob=${existingJob != null}")
        }
        existingJob?.cancel()
    }

    fun markHistoryZoomObserved() {
        historyZoomPresentationActive = true
        historyCanvasViewRef.value?.setViewportInteraction(HistoryViewportInteraction.Zoom)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d(
                "CanvasScreen",
                "historyPrefetch: zoomObserved presentationActive=$historyZoomPresentationActive isTransforming=$isTransforming"
            )
        }
    }
    
    fun scheduleHistoryPrefetch() {
        historyZoomPresentationActive = false
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("CanvasScreen", "historyPrefetch: schedule viewport-settle initialDelayMs=180 presentationActive=$historyZoomPresentationActive")
        }
        cancelHistoryPrefetch()
        val scheduledMotionGeneration = persistentLayerHostRef.value?.motionOperationGeneration
        val job = scope.launch {
            delay(180L)
            repeat(8) { attempt ->
                if (persistentLayerHostRef.value?.motionOperationGeneration != scheduledMotionGeneration) return@launch
                val view = historyCanvasViewRef.value
                if (view == null) {
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                        Log.d("CanvasScreen", "historyPrefetch: abort reason=no_history_view attempt=$attempt")
                    }
                    return@launch
                }
                val snapshotState = view.snapshotRenderState()
                if (snapshotState == null) {
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                        Log.d("CanvasScreen", "historyPrefetch: abort reason=no_snapshot_state attempt=$attempt")
                    }
                    return@launch
                }
                val unstable = snapshotState.isInteracting ||
                    snapshotState.pdfZoomingOutActive ||
                    snapshotState.viewportScaleUnsettled ||
                    isTransforming ||
                    viewportFlingJob != null
                if (!unstable) {
                    val targetScale = snapshotState.viewportTransform.safeScale
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                        Log.d(
                            "CanvasScreen",
                            "historyPrefetch: execute targetScale=$targetScale renderScaleBucket=${snapshotState.renderScaleBucket} historyRenderScaleBucket=${snapshotState.historyRenderScaleBucket} viewportRect=${snapshotState.viewportRect} interacting=${snapshotState.isInteracting} zoomOut=${snapshotState.pdfZoomingOutActive} scaleUnsettled=${snapshotState.viewportScaleUnsettled} viewportGeneration=${snapshotState.viewportGeneration} attempt=$attempt"
                        )
                    }
                    // The prefetch stability probe is also the terminal signal for the PDF
                    // renderer. For a user interaction it is a reliable fallback when a touch
                    // or fling terminal callback was missed; initial-load prefetch must not
                    // persist an untouched viewport.
                    if (canvasUiState.hasUserInteractedWithViewport) {
                        publishSettledViewportMotion(reason = "history_prefetch_settled")
                    } else {
                        publishFinalViewportMotion(reason = "history_prefetch_settled")
                    }
                    return@launch
                }
                if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                    Log.d(
                        "CanvasScreen",
                        "historyPrefetch: wait reason=unstable attempt=$attempt renderScaleBucket=${snapshotState.renderScaleBucket} historyRenderScaleBucket=${snapshotState.historyRenderScaleBucket} interacting=${snapshotState.isInteracting} zoomOut=${snapshotState.pdfZoomingOutActive} scaleUnsettled=${snapshotState.viewportScaleUnsettled} routeTransforming=$isTransforming viewportGeneration=${snapshotState.viewportGeneration}"
                    )
                }
                delay(80L)
            }
            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                Log.d("CanvasScreen", "historyPrefetch: abort reason=stable_wait_timeout")
            }
        }
        historyPrefetchJobRef.set(job)
    }

    fun setHistoryCanvasInteracting(interacting: Boolean) {
        pageBackgroundCanvasViewRef.value?.setInteracting(interacting)
        historyCanvasViewRef.value?.setInteracting(interacting)
        if (!interacting) {
            pageBackgroundCanvasViewRef.value?.postInvalidateOnAnimation()
            historyCanvasViewRef.value?.requestImmediateViewportCatchUp()
        }
    }

    fun beginViewportTouchInteraction(
        source: com.lavacrafter.notes.canvas.render.CanvasMotionSource = com.lavacrafter.notes.canvas.render.CanvasMotionSource.ManualPan,
        phase: com.lavacrafter.notes.canvas.render.CanvasMotionPhase = com.lavacrafter.notes.canvas.render.CanvasMotionPhase.Contact,
    ) {
        persistentLayerHostRef.value?.dispatchNavigationStarted(
            source,
            phase,
            contact = true,
        )
        canvasUiState.hasUserInteractedWithViewport = true
        viewportPersistenceCoordinator.onInteractionStarted()
        isTransforming = true
        setHistoryCanvasInteracting(true)
        cancelHistoryPrefetch()
    }

        fun endViewportTouchInteraction() {
            persistentLayerHostRef.value?.dispatchNavigationContactEnded()
            isTransforming = false
            setHistoryCanvasInteracting(false)
            scheduleHistoryPrefetch()
        }

    fun finishReadingViewportInteraction() {
        if (!readingTransformContactActive) return
        readingTransformContactActive = false
        endViewportTouchInteraction()
        publishSettledViewportMotion("reading_touch_stop")
    }

    fun applyProgrammaticViewport(position: PreciseViewportPosition, reason: String) {
        // An edge page change during an admitted reading gesture retains that contact's owner.
        if (readingTransformContactActive) {
            canvasUiState.updateViewport(position)
            return
        }
        session.viewportController.cancelFling()
        cancelHistoryPrefetch()
        persistentLayerHostRef.value?.dispatchNavigationStarted(
            com.lavacrafter.notes.canvas.render.CanvasMotionSource.ProgrammaticNavigation,
            com.lavacrafter.notes.canvas.render.CanvasMotionPhase.Programmatic,
            contact = true,
        )
        canvasUiState.updateViewport(position)
        persistentLayerHostRef.value?.dispatchNavigationContactEnded()
        publishSettledViewportMotion(reason)
    }

        fun markRealtimeInputActive() {
        historyCanvasViewRef.value?.markRealtimeInputActive()
    }

    fun notifyIfDocumentMutationBlocked(): Boolean {
        val currentMessage = when {
            noteLoading -> noteLoadingWaitMessage
            pdfImport.inFlight -> pdfImportWaitMessage
            else -> null
        }
        if (currentMessage == null) return false
        Toast.makeText(context, currentMessage, Toast.LENGTH_SHORT).show()
        return true
    }

    fun replaceImageObject(updated: ImageObjectData) {
        imageSelectionController.replaceImageObject(updated)
    }


    fun clearFinishedStrokeHandoff() {
        strokeSessionRef.get()?.discardPendingAndroidxInkCompletion(inProgressViewRef.value)
    }

    fun onHistoryStrokeIdsRendered(confirmation: com.lavacrafter.notes.ink.RenderedStrokeConfirmation) {
        strokeSessionRef.get()?.onHistoryStrokeIdsRendered(inProgressViewRef.value, confirmation)
    }

    fun drainFinishedInkCleanupQueue(inkView: InProgressStrokesView) {
        strokeSessionRef.get()?.commitAndDrainFinishedSdkStrokes(inkView, null)
    }

    val persistenceController = session.persistenceController
    val loadController = session.loadController
    val exitNavigationInProgress = persistenceController.exitNavigationInProgress

    fun persistChanges(label: String, block: suspend () -> Unit): Job {
        return persistenceController.persistChanges(label, block)
    }

    fun compactNow(): Job? {
        return persistenceController.compactNow()
    }

    val strokeSession = rememberCanvasStrokeSession(
        noteId = noteId,
        canvasUiState = canvasUiState,
        strokeInputState = strokeInputState,
        historyController = historyController,
        persistenceController = persistenceController,
        drawingData = drawingData,
        historyRedrawScheduler = session.historyRedrawScheduler,
        currentBrushProvider = { brushController.currentBrush(selectedToolType) },
        eraserSizeProvider = { brushState.eraserSize },
        currentStrokeUnitLengthCmProvider = { currentStrokeUnitLengthCm(context, session.viewportController.currentCanvasScale()) },
        currentBranchIdProvider = { documentState.activeNoteBranchId },
        currentSceneGenerationProvider = sceneCoordinator::currentGeneration,
        currentViewportGenerationProvider = { historyCanvasViewRef.value?.currentViewportGeneration() ?: 0L },
        onCommittedContentChanged = sceneCoordinator::invalidateContent,
        strokeManager = strokeManager,
        noteContentFileStore = noteContentFileStore,
        pageLayoutProvider = { session.viewportController.currentPageLayout() },
        selectedShapeMode = selectedShapeMode,
        regularShapeEnabled = regularShapeEnabled,
        onRefreshInProgressOverlayVisibility = ::refreshInProgressOverlayVisibility,
        strokePredictionEnabledProvider = { latestStrokePredictionEnabled.value },
        viewportProvider = {
            CanvasViewportTransform(
                scale = session.viewportController.currentCanvasScale(),
                offsetX = offsetX,
                offsetY = offsetY,
                screenOriginDocumentX = preciseScreenOriginDocumentX,
                screenOriginDocumentY = preciseScreenOriginDocumentY,
            )
        },
        onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
        inkBackend = inkBackend,
        touchNavigationController = touchNavigationController,
        shapeRecognitionScope = scope,
        completionTracker = androidxInkCompletionTracker,
    )
    CanvasStrokeSessionReferenceEffect(
        strokeSessionRef = strokeSessionRef,
        strokeSession = strokeSession,
        inProgressInkViewProvider = { inProgressViewRef.value },
    )

    val mathController = session.mathController
    var activeMathPageIndex by mathState::activeMathPageIndex
    var selectedMathWidgetIndex by mathState::selectedMathWidgetIndex

    val viewportController = session.viewportController

    LaunchedEffect(noteId, initialCanvasViewport) {
        initialCanvasViewport?.let { persisted ->
            viewportController.requestInitialViewport(
                com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition(
                    scale = persisted.scale,
                    screenOriginDocumentX = persisted.originX,
                    screenOriginDocumentY = persisted.originY,
                ),
            )
        }
    }

    val pageController = session.pageController
    val pageDefaultsState = rememberCanvasPageDefaultsState(noteId, contentRepository)

    fun persistMathWidgets() {
        mathController.persistMathWidgets()
    }

    // Exact coordinates and measurements for math widgets placed directly on note pages, computed
    // by the math plugin once edits settle (as on the math page). Embeds show their workspace
    // source's values and are not computed here. Geometry is never changed: answers are merged
    // only into widgets that are still identical, and are not user edits or history entries.
    val exactGeometry = remember(context) { com.lavacrafter.notes.math.compute.MathExactGeometrySolver.from(context) }
    LaunchedEffect(noteId, exactGeometry) {
        androidx.compose.runtime.snapshotFlow { mathWidgets.filter { it.isRenderableOnMainNote() && !it.isEmbedWidget() } }
            .distinctUntilChanged()
            .collectLatest { pageWidgets ->
                if (pageWidgets.isEmpty()) return@collectLatest
                delay(CANVAS_MATH_EXACT_GEOMETRY_DEBOUNCE_MS)
                val enriched = withContext(kotlinx.coroutines.Dispatchers.Default) { exactGeometry.enrich(pageWidgets) }
                val changed = mergeExactValues(mathWidgets.toList(), enriched).values
                if (changed.isEmpty()) return@collectLatest
                changed.forEach { merged ->
                    documentState.updateMathWidgetById(merged.id) { live -> mergeExactValues(listOf(live), enriched)[0] ?: live }
                }
                mathOverlayBridge.onWidgetsChanged()
                persistMathWidgets()
            }
    }

    fun persistImageObjects() {
        val branchId = documentState.activeNoteBranchId
        val snapshot = imageObjects.toList()
        val pageIds = documentState.materializedPageIds()
        persistenceController.persistChangesShownInPreview(branchId, "saveImageObjects noteId=$noteId") {
            contentRepository.saveImageObjectsForPages(noteId, branchId, pageIds, snapshot)
        }
    }

    fun canvasTopInsetPx(): Float {
        return viewportController.canvasTopInsetPx(
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
    }

    // Read the animated insets only when they are applied: a workspace pane discards them, and the
    // read alone recomposes the canvas every frame while immersive bars hide.
    val statusBarHeight = if (!applySystemBarsInsets) 0f else {
        with(density) { WindowInsets.systemBars.asPaddingValues().calculateTopPadding().toPx() }
    }
    LaunchedEffect(statusBarHeight, applySystemBarsInsets) {
        statusBarHeightPx = if (applySystemBarsInsets) statusBarHeight else 0f
    }
    CanvasWindowExperienceEffect(activity, manageWindowExperience)
    var pageListUnreadable by remember(noteId, activeBranchId) { mutableStateOf(false) }
    // Bumped after a page-list recovery, to load the note again.
    var recoveryReloads by remember(noteId, activeBranchId) { mutableIntStateOf(0) }
    CanvasDocumentLoadEffect(
        noteId = noteId,
        activeBranchId = activeBranchId,
        refreshToken = pdfImport.refreshToken + recoveryReloads,
        retainedLoadCoordinator = retainedLoadCoordinator,
        loadController = loadController,
        loadUiResetController = loadUiResetController,
        defaultCanvasPageHeight = defaultCanvasConfig.dimensions?.height?.toFloat(),
        clearFinishedStrokeHandoff = ::clearFinishedStrokeHandoff,
        refreshMissingPreview = { loadResult ->
            if (missingPreviewBackfillSession.shouldRefresh(activeBranchId, loadResult)) {
                persistenceController.refreshCover("preview-backfill")
            }
        },
        onLoadingChanged = { noteLoading = it },
        onLoaded = { pageListUnreadable = it.pageListUnreadable },
    )
    if (pageListUnreadable) {
        val copyTitle = stringResource(R.string.canvas_page_list_recovery_copy_title)
        com.lavacrafter.notes.canvas.ui.PageListRecoveryDialog(
            canCopy = onCopyNote != null,
            onBack = onNavigateBack,
            recover = { copyFirst ->
                if (copyFirst) {
                    val title = noteDao.getNoteById(noteId)?.title.orEmpty()
                    requireNotNull(onCopyNote)(copyTitle.format(title))
                }
                contentRepository.recoverPageListWithDefaults(noteId, activeBranchId)
                pageListUnreadable = false
                recoveryReloads += 1
            },
        )
    }
    // The viewport is set once the note has loaded and the toolbar is measured, in either order.
    LaunchedEffect(noteId, activeBranchId, noteLoading, initialViewportSet) {
        if (!noteLoading && initialViewportSet) {
            scheduleHistoryPrefetch()
        }
    }
    CanvasMathRefreshEffect(
        noteId = noteId,
        mathRefreshToken = mathRefreshToken,
        noteLoading = noteLoading,
        pendingMathEmbedInsert = pendingMathEmbedInsert,
        contentRepository = contentRepository,
        documentState = documentState,
        mathController = mathController,
        selectedMathWidgetIndex = selectedMathWidgetIndex,
        setSelectedMathWidgetIndex = { selectedMathWidgetIndex = it },
        onPageBackgroundInvalidated = { pageBackgroundCanvasViewRef.value?.invalidate() },
        mathOverlayBridge = mathOverlayBridge,
        documentSession = retainedDocumentSession,
        awaitPersistence = { persistenceController.flush().join() },
    )

    var palmRejectionEnabled by remember(isStylusOnlyFlow) { mutableStateOf(isStylusOnlyFlow) }
    var branchActionInFlight by remember(noteId) { mutableStateOf(false) }

    fun launchBranchAction(action: suspend () -> Unit) {
        if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return
        scope.launch {
            branchActionInFlight = true
            try {
                action()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                // Uncaught it would end the process, and with it any strokes not saved yet.
                android.util.Log.e("CanvasScreen", "branch action failed noteId=$noteId", failure)
                showChangeNotSaved(context, failure)
            } finally {
                branchActionInFlight = false
            }
        }
    }

    val canvasInputOwnership = remember(noteId) { CanvasInputOwnership() }
    val canvasFastScrollInteraction = remember(noteId, touchNavigationConfiguration) {
        CanvasFastScrollInteraction(
            touchSlopPx = touchNavigationConfiguration.touchSlopPx,
            confirmationTimeMs = touchNavigationConfiguration.palmConfirmationTimeMs,
        )
    }
    val fastScrollPalmIntent = remember(noteId, touchNavigationConfiguration) {
        PalmNavigationIntent(
            confirmationTimeMs = touchNavigationConfiguration.palmConfirmationTimeMs,
            palmInputConfiguration = touchNavigationConfiguration.palmInputConfiguration,
        )
    }


    LaunchedEffect(appPreferences) {
        appPreferences.quickColorSettings.collect { settings ->
            quickColorSettingsState.restore(settings)
            quickColorSettingsLoaded = true
        }
    }

    LaunchedEffect(appPreferences) {
        appPreferences.mathDecimalPlaces.collect {
            mathRenderConfig = com.lavacrafter.notes.math.MathRenderConfig.fromDecimalPlaces(it)
        }
    }

    LaunchedEffect(mathRenderConfig, documentContentViewRef.value) {
        documentContentViewRef.value?.setMathRenderConfig(mathRenderConfig)
    }

    val quickColorSettingsSnapshot = quickColorSettingsState.snapshot
    LaunchedEffect(quickColorSettingsLoaded, quickColorSettingsSnapshot) {
        if (!quickColorSettingsLoaded) return@LaunchedEffect
        delay(250)
        appPreferences.setQuickColorSettings(quickColorSettingsSnapshot)
    }

    val currentBrush = brushController.currentBrush(selectedToolType)
    val selectedToolTypeState = rememberUpdatedState(selectedToolType)
    val palmRejectionEnabledState = rememberUpdatedState(palmRejectionEnabled)
    val twoFingerScrollOnlyEnabledState = rememberUpdatedState(twoFingerScrollOnlyEnabled)
    val touchNavigationActiveState = rememberUpdatedState(inputRouteState.touchNavigationActive)
    val currentBrushState = rememberUpdatedState(currentBrush)

    fun resetLassoState() {
        inputRouteState.activePointerId = -1
        activeLassoPageIndex = null
        // This reset is invoked synchronously *before* the toolbar publishes a non-lasso
        // tool.  Compose removes the lasso AndroidView on its next frame, but a stylus DOWN
        // can arrive in that gap. Hide the full-screen overlay now so it cannot consume the
        // first pen DOWN before the low-latency ink host receives it.
        selectionOverlayViewRef.value?.let { overlay ->
            overlay.isClickable = false
            overlay.visibility = android.view.View.GONE
            overlay.parent?.requestDisallowInterceptTouchEvent(false)
        }
    }

    fun currentCanvasScale(): Float {
        return viewportController.currentCanvasScale()
    }

    // Derived states read where they are used, not here: this function body is the largest restart scope of the
    // screen and must not be invalidated by every viewport frame of a pan or fling. The route
    // content below still reads them while composing, so it recomposes per frame as before; callbacks read the
    // current value when they run.
    val viewportScaleState = remember(viewportController) { derivedStateOf { viewportController.currentCanvasScale() } }
    val viewportScale by viewportScaleState
    val viewportTransformState = remember(viewportController, routeViewportState) {
        derivedStateOf {
            CanvasViewportTransform(
                scale = viewportController.currentCanvasScale(),
                offsetX = routeViewportState.offsetX,
                offsetY = routeViewportState.offsetY,
                screenOriginDocumentX = routeViewportState.preciseScreenOriginDocumentX,
                screenOriginDocumentY = routeViewportState.preciseScreenOriginDocumentY,
            )
        }
    }
    val viewportTransform by viewportTransformState
    val selectionPageRectForIndex: (Int) -> android.graphics.RectF? = { pageIndex ->
        StrokeSpaceHelper.resolvePageRect(
            pageIndex = pageIndex,
            pageLayout = viewportController.currentPageLayout(),
            canvasDimensions = canvasConfig.dimensions,
            canvasConfig = canvasConfig,
        )
    }

    val selectionSession = rememberCanvasSelectionSession(
        noteId = noteId,
        selectionController = selectionController,
        strokeSelectionState = strokeSelectionState,
        historyCanvasViewProvider = { historyCanvasViewRef.value },
        selectionOverlayViewProvider = { selectionOverlayViewRef.value },
        documentContentViewProvider = { documentContentViewRef.value },
        selectedImageObjectIdSetter = { selectedImageObjectId = it },
        imageTransformStartObjectSetter = { imageTransformStartObject = it },
        selectionMenuVisibleSetter = { selectionMenuVisible = it },
        selectionMenuVisibleProvider = { selectionMenuVisible },
        selectionMenuAnchorSetter = { selectionMenuAnchor = it },
        activeLassoPageIndexSetter = { activeLassoPageIndex = it },
        activeLassoPageIndexProvider = { activeLassoPageIndex },
        currentPageLayoutProvider = { viewportController.currentPageLayout() },
        viewportTransformProvider = { viewportTransform },
        selectedToolTypeProvider = { selectedToolType },
        selectionSessionController = selectionSessionController,
        strokeIntersectsLasso = { stroke, lassoPoints ->
            strokeIntersectsLasso(
                stroke = stroke,
                lassoPoints = lassoPoints,
                pageRect = selectionPageRectForIndex(stroke.pageIndex),
            )
        },
        selectionBoundsFromStrokeDataProvider = ::selectionBoundsFromStrokeData,
        selectionBoundsFromStrokesProvider = { strokes ->
            selectionBoundsFromStrokes(strokes) { stroke -> selectionPageRectForIndex(stroke.pageIndex) }
        },
        selectedStrokesProvider = {
            synchronized(drawingData.lock) {
                drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
            }
        },
        imageSelectionController = imageSelectionController,
        historyController = historyController,
        persistImageObjects = ::persistImageObjects,
        persistMathWidgets = ::persistMathWidgets,
        removeMathWidgetById = mathController::removeMathWidgetById,
        updateMathWidgetById = mathController::updateMathWidgetById,
        persistSelectionMutation = { removedIds, addedStrokes ->
            persistenceController.persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
        },
        currentCanvasScaleProvider = ::currentCanvasScale,
        currentDocumentHeightProvider = { viewportController.currentDocumentHeightPx() },
        canvasConfigProvider = { canvasConfig },
        imageObjectsProvider = { imageObjects.toList() },
        mathWidgetsProvider = { mathController.currentMainNoteWidgets() },
        selectedImageObjectIdProvider = { selectedImageObjectId },
        selectedImageObjectProvider = { imageSelectionController.selectedImageObject(selectedImageObjectId) },
        imageTransformStartObjectProvider = { imageTransformStartObject },
        replaceImageObject = ::replaceImageObject,
        historyRedrawScheduler = session.historyRedrawScheduler,
        transformStroke = { stroke, matrix ->
            val layout = viewportController.currentPageLayout()
            val sourcePageRect = selectionPageRectForIndex(stroke.pageIndex)
            val mappedBounds = strokeSelectionBounds(stroke, sourcePageRect)?.let { bounds ->
                RectF(bounds.left, bounds.top, bounds.right, bounds.bottom).also(matrix::mapRect)
            }
            val targetPage = mappedBounds?.let { bounds ->
                layout?.pageSpecForCanvasPoint(bounds.centerX(), bounds.centerY())
            }
            val targetPageRect = targetPage?.let { page -> layout?.pageRect(page) } ?: sourcePageRect
            transformStroke(
                stroke = stroke,
                matrix = matrix,
                strokeManager = strokeManager,
                pageRect = sourcePageRect,
                targetPageRect = targetPageRect,
                targetPageIndex = targetPage?.index ?: stroke.pageIndex,
                targetPageId = targetPage?.pageId ?: stroke.pageId,
            )
        },
        buildStrokeFromData = { strokeData, translationX, translationY ->
            inkBackend.buildStrokeFromData(
                strokeData = strokeData,
                strokeId = inkBackend.allocateStrokeId(),
                translationX = translationX,
                translationY = translationY,
            )
        },
    )
    val selectionUiController = selectionSession.uiController
    val selectionOverlayController = selectionSession.overlayController
    // The image copy still writing its snapshot; a paste tapped meanwhile waits for it.
    var pendingImageCopy by remember(noteId) { mutableStateOf<PendingImageCopy?>(null) }
    // At most one paste waits for that copy, so repeated taps cannot paste twice.
    val queuedPaste = remember(noteId) { arrayOfNulls<Job>(1) }
    // Leaving or switching the note stops an unpublished copy (no clipboard change, no toast, no
    // half-done cut) and drops a paste still waiting, which would land in the next note.
    DisposableEffect(noteId) {
        onDispose {
            pendingImageCopy?.let { copy ->
                copy.request.cancel()
                copy.accepted.complete(false)
            }
            queuedPaste[0]?.cancel()
            queuedPaste[0] = null
        }
    }
    /** A stroke copy or cut replaces any image copy still writing. */
    fun supersedeImageCopy() {
        CanvasClipboardCopyRequest()
        pendingImageCopy?.accepted?.complete(false)
        pendingImageCopy = null
    }
    fun markAppClipboardCopied() {
        strokeSelectionState.clipboardCopiedAtMillis = maxOf(
            System.currentTimeMillis(), clipboardReader.currentSystemImage()?.copiedAtMillis ?: 0L,
        ) + 1L
        clipboardRevision += 1
    }
    fun retainImageClipboard(image: ImageObjectData) {
        selectionSessionController.copySelection(image, inkBackend::toStrokeData)
        // Take this pane's lease now, before another pane's copy can replace the writer's original.
        appClipboardHold.follow(strokeSelectionState.clipboardImageObject)
        markAppClipboardCopied()
    }
    val imageCropSession = selectionUiController.imageCropSession
    val imageCropDraft = imageCropSession.draft
    val imageCropInput = remember(imageCropSession) {
        ImageCropInputHandler(imageCropSession)
    }
    DisposableEffect(noteId, documentState.activeNoteBranchId, imageCropSession) {
        onDispose {
            imageCropInput.reset()
            imageCropSession.cancel()
            selectionOverlayViewRef.value?.setImageCrop(null)
        }
    }
    LaunchedEffect(loadVersion, selectedImageObjectId) {
        if (imageCropSession.draft?.before?.id != selectedImageObjectId) imageCropSession.cancel()
    }
    if (imageCropDraft != null) {
        LaunchedEffect(documentState.sceneContentRevision) {
            val before = imageCropSession.draft?.before
            if (before != null && imageSelectionController.selectedImageObject(before.id) != before) {
                selectionUiController.finishImageCrop(commit = false)
            }
        }
    }
    SideEffect {
        val full = imageCropDraft?.fullImage
        selectionOverlayViewRef.value?.setImageCrop(
            full?.let { imageObjectFrameBounds(it, viewportController.currentPageLayout()) },
            imageCropDraft?.crop ?: ImageCropRect(),
            full?.rotationDegrees ?: 0f,
            full?.let { viewportController.currentPageLayout()?.pageRect(it.pageIndex) },
        )
    }
    val toolChangeActions = rememberCanvasToolChangeActions(
        strokeSession = strokeSession,
        selectionUiController = selectionUiController,
        setShapesModeEnabled = { shapesModeEnabled = it },
        resetLassoState = ::resetLassoState,
        resetLassoInputState = selectionOverlayController::resetInputState,
        rollbackPendingViewportTransaction = { viewportController.rollbackSpeculativeViewportTransaction() },
    )

    // One thing floats over the page at a time: opening the sidebar closes the tool panel and the
    // menus over the page, and opening a tool panel, the PDF import or a math page closes the sidebar.
    fun setSidebarVisible(visible: Boolean) {
        val sidebar = workspaceSidebarState ?: return
        if (visible) {
            toolbarRouteBindings.activeMenuTool = null
            if (imageCropSession.draft == null) {
                selectionMenuVisible = false
                selectionMenuAnchor = null
            }
            pasteMenuState = null
            sidebar.open()
        } else {
            sidebar.close(SidebarCloseReason.Toggle)
        }
    }

    // Every tool transition must pass through this single synchronous path.  In
    // particular, do not repeat this work from a LaunchedEffect keyed by the
    // selected tool: that effect can run after the first stylus DOWN and clear
    // the just-created low-latency stroke, making the first pen stroke vanish.
    fun selectCanvasTool(toolType: ToolType) {
        if (selectedToolType == toolType) return
        toolbarRouteBindings.activeMenuTool = null
        toolChangeActions.onToolChanged(toolType)
        selectedToolType = toolType
    }

    LaunchedEffect(selectedToolType) {
        if (selectedToolType == ToolType.LASSO && selectedMathWidgetIndex != null) {
            selectedMathWidgetIndex = null
            mathOverlayBridge.syncMathOverlay()
        }
    }

    val imageImportController = session.imageImportController
    val pdfExportController = session.pdfExportController
    val importExportLaunchActions = rememberCanvasImportExportLaunchActions(
        pdfImport = pdfImport,
        imageImport = imageImport,
        pdfExport = pdfExport,
        text = canvasImportExportText,
        pdfImportController = pdfImportController,
        imageImportController = imageImportController,
        pdfExportController = pdfExportController,
        resolvePdfImportInsertAtPageIndex = ::resolvePdfImportInsertAtPageIndex,
        onImageImported = { imageObject ->
            com.lavacrafter.notes.canvas.activateImportedImageInteraction(
                imageObject = imageObject,
                selectTool = ::selectCanvasTool,
                selectImageObject = { selectionUiController.selectImageObject(it, showMenu = true) },
            )
        },
        showToast = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
        pendingPdfExportOptionsProvider = { pendingPdfExportOptions },
        setPendingPdfExportOptions = { pendingPdfExportOptions = it },
    )

    val pdfImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        importExportLaunchActions.onPdfImportResult(uri)
    }

    val imageImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        importExportLaunchActions.onImageImportResult(uri)
    }

    fun rebuildSelectionFromCurrentStrokes(showMenu: Boolean = false) {
        selectionUiController.rebuildSelectionFromCurrentStrokes(
            selectedStrokesSnapshot = {
                synchronized(drawingData.lock) {
                    drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
                }
            },
            selectionBoundsFromStrokes = ::selectionBoundsFromStrokes,
            showMenu = showMenu,
        )
    }

    val historyAvailability by com.lavacrafter.notes.canvas.history.rememberHistoryAvailability(
        historyController = historyController,
        activeBranchId = documentState.activeNoteBranchId,
        documentRevision = { documentState.sceneContentRevision },
    )
    val historyActions = remember(noteId, historyController, historyCanvasViewRef, persistenceController) {
        CanvasHistoryActions(
            historyController = historyController,
            historyRedrawScheduler = strokeSession.historyRedrawScheduler,
            flushPendingShapeStrokes = { reason -> strokeSession.flushPendingShapeStrokes(reason) },
            setSelectedImageObjectId = { selectedImageObjectId = it },
            persistSelectionMutation = { removedIds, addedStrokes ->
                persistenceController.persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
            },
            persistImageObjects = ::persistImageObjects,
            persistMathWidgets = ::persistMathWidgets,
            setSelectionMenuVisible = { selectionMenuVisible = it },
            rebuildSelectionFromCurrentStrokes = { rebuildSelectionFromCurrentStrokes(showMenu = false) },
            clearFinishedStrokeHandoff = ::clearFinishedStrokeHandoff,
            editingEnabled = { imageCropSession.draft == null },
        )
    }

    fun clearPageMutationUi() {
        selectionUiController.clearSelectionUi()
        resetLassoState()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        selectedImageObjectId = null
        clearFinishedStrokeHandoff()
    }

    val pageActions = rememberCanvasRoutePageActions(
        scope = scope,
        pageController = pageController,
        notifyIfDocumentMutationBlocked = ::notifyIfDocumentMutationBlocked,
        clearPageMutationUi = ::clearPageMutationUi,
        onPageDefaultsChanged = { pageDefaultsState.defaults = it },
    )

    CanvasLifecyclePersistenceBridge(
        lifecycleOwner = lifecycleOwner,
        noteId = noteId,
        exitNavigationInProgress = exitNavigationInProgress,
        persistenceScope = persistenceScope,
        compactNow = ::compactNow,
        flushJournal = persistenceController::flush,
        refreshStaleCover = { persistenceController.refreshStaleCover("app stopped noteId=$noteId") },
        flushViewport = viewportPersistenceCoordinator::flush,
        flushPendingShapeStrokes = { reason -> strokeSession.flushPendingShapeStrokes(reason) },
        onNavigateBack = onNavigateBack,
        backHandlerEnabled = handleSystemBack && imageCropDraft == null,
    )
    BackHandler(enabled = imageCropDraft != null) {
        imageCropInput.reset()
        selectionUiController.finishImageCrop(commit = false)
    }

    val pageLayout = viewportController.currentPageLayout()
    val latestPastePageLayout = rememberUpdatedState(pageLayout)

    /** Copies (or cuts) [image] to the clipboard; a paste tapped before it publishes waits for it. */
    fun launchImageCopy(image: ImageObjectData, onAccepted: (ImageObjectData) -> Unit) {
        val request = CanvasClipboardCopyRequest()
        val copy = PendingImageCopy(request)
        pendingImageCopy = copy
        scope.launch {
            try {
                clipboardWriter.writeImage(noteId, image, noteContentFileStore, request)
                    .onSuccess { clipboardImage ->
                        request.complete {
                            onAccepted(clipboardImage)
                            copy.accepted.complete(true)
                        }
                    }
                    .onFailure { error ->
                        if (error !is CancellationException && request.isCurrent()) {
                            Toast.makeText(context, copyImageFailedMessage, Toast.LENGTH_SHORT).show()
                        }
                    }
            } finally {
                copy.accepted.complete(false)
                if (pendingImageCopy === copy) pendingImageCopy = null
            }
        }
    }

    /**
     * Pastes the current clipboard candidate centred on [anchorOnPage] of page [pageId]. The target is
     * kept in page coordinates and resolved against the newest layout when the paste runs, because a
     * paste tapped during an image copy runs only after that copy publishes.
     */
    fun pasteAt(
        entry: String,
        pageId: Long,
        anchorOnPage: Offset,
        onImageImported: (ImageObjectData) -> Unit,
        onImageError: (String) -> Unit,
    ) {
        fun paste() {
            if (imageCropSession.draft != null) return
            val candidate = currentPasteCandidate() ?: return
            if (BuildConfig.DEBUG) {
                Log.d(
                    "CanvasPaste",
                    "paste entry=$entry candidate=${candidate.javaClass.simpleName} " +
                        "uri=${(candidate as? PasteCandidate.Image)?.uri} copiedAt=${candidate.copiedAtMillis}",
                )
            }
            if (pdfImport.inFlight || imageImport.inFlight) {
                Toast.makeText(context, importInProgressMessage, Toast.LENGTH_SHORT).show()
                return
            }
            val layout = latestPastePageLayout.value
            val page = layout?.pageSpecById(pageId)
            if (page == null) {
                Toast.makeText(context, pasteFailedMessage, Toast.LENGTH_SHORT).show()
                return
            }
            val pageRect = layout.pageRect(page)
            when (candidate) {
                is PasteCandidate.Image -> {
                    val lease = if (candidate is PasteCandidate.AppImage) {
                        appClipboardHold.acquire(candidate.image) ?: return
                    } else null
                    // Set before launching so a second paste in the same frame sees it.
                    imageImport.inFlight = true
                    imageImportController.importImage(
                        sourceUri = candidate.uri,
                        pageIndex = page.index,
                        pageWidthPx = page.widthPx,
                        pageHeightPx = page.heightPx,
                        pageId = page.pageId,
                        centerXOnPage = anchorOnPage.x,
                        centerYOnPage = anchorOnPage.y,
                        assetPolicy = candidate.assetPolicy,
                        placement = candidate.placement,
                        sourceLease = lease,
                        onStarted = {
                            imageImport.inFlight = true
                            imageImport.errorMessage = null
                        },
                        onImported = onImageImported,
                        onError = onImageError,
                        onFinished = { imageImport.inFlight = false },
                    )
                }
                is PasteCandidate.AppElements -> {
                    val pasted = selectionUiController.pasteSelectionAt(
                        anchorDocument = Offset(pageRect.left + anchorOnPage.x, pageRect.top + anchorOnPage.y),
                        targetPageIndex = page.index,
                        targetPageId = page.pageId,
                        targetPageRect = pageRect,
                        sourcePageRectForIndex = { pageIndex -> latestPastePageLayout.value?.pageRect(pageIndex) },
                        selectionBoundsFromStrokeData = ::selectionBoundsFromStrokeData,
                        selectionBoundsFromStrokes = { strokes ->
                            selectionBoundsFromStrokes(strokes) { stroke -> selectionPageRectForIndex(stroke.pageIndex) }
                        },
                        buildStrokeFromData = { data, dx, dy ->
                            inkBackend.buildStrokeFromData(data, inkBackend.allocateStrokeId(), dx, dy)
                        },
                    )
                    if (!pasted) Toast.makeText(context, pasteFailedMessage, Toast.LENGTH_SHORT).show()
                }
            }
        }
        queuedPaste[0]?.cancel()
        queuedPaste[0] = null
        val pending = pendingImageCopy ?: return paste()
        if (BuildConfig.DEBUG) Log.d("CanvasPaste", "paste waits for pending image copy")
        queuedPaste[0] = scope.launch {
            var copy: PendingImageCopy = pending
            // A failed or replaced copy must not let the older clipboard content paste instead;
            // a newer image copy that replaced it is waited for in turn.
            while (!copy.accepted.await()) {
                val newer = pendingImageCopy
                if (newer == null || newer === copy) {
                    if (queuedPaste[0] === coroutineContext[Job]) queuedPaste[0] = null
                    if (BuildConfig.DEBUG) Log.d("CanvasPaste", "queued paste dropped: image copy failed or was replaced")
                    return@launch
                }
                copy = newer
            }
            if (queuedPaste[0] === coroutineContext[Job]) queuedPaste[0] = null
            paste()
        }
    }
    val canvasDimensions = pageLayout?.let {
        android.util.Size(it.documentWidthPx.roundToInt(), it.documentHeightPx.roundToInt())
    } ?: if (savedCanvasWidth != null && savedCanvasHeight != null) {
        android.util.Size(savedCanvasWidth!!.toInt(), savedCanvasHeight!!.toInt())
    } else {
        canvasConfig.dimensions
    }

    val pdfExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        importExportLaunchActions.onPdfExportResult(uri)
    }

    LaunchedEffect(pageLayout?.renderSignature) {
        clearFinishedStrokeHandoff()
        viewportController.persistCanvasMetrics()
    }

    val drawingSurfaceModifier = Modifier.fillMaxSize()
    val historySurfaceModifier = drawingSurfaceModifier
    var readingPageIndex by remember(noteId) { mutableIntStateOf(0) }
    var readingControlsVisible by remember(noteId) { mutableStateOf(false) }
    var readingSliderHeld by remember(noteId) { mutableStateOf(false) }
    // Sideways offset of the reading page while it is dragged or slides during a page turn.
    // Read only in draw and layer lambdas, so a swipe redraws without recomposing.
    var readingSwipeOffsetPx by remember(noteId) { mutableFloatStateOf(0f) }
    var readingPageTurnJob by remember(noteId) { mutableStateOf<Job?>(null) }
    var readingPendingTurnTarget by remember(noteId) { mutableStateOf<Int?>(null) }
    var readingInteractionGeneration by remember(noteId) { mutableLongStateOf(0L) }
    var readingInteractionTimedOut by remember(noteId) { mutableStateOf(false) }
    var readingEntryViewport by remember(noteId) { mutableStateOf(initialReadingEntryViewport) }
    val readingViewports = remember(noteId) {
        mutableStateMapOf<Long, ReadingPageViewportState>().apply { putAll(initialReadingViewports) }
    }

    LaunchedEffect(readingModeActive) {
        if (readingModeActive && !readingMode) pendingReadingFit = true
        readingMode = readingModeActive
    }

    fun recordReadingInteraction() {
        readingInteractionTimedOut = false
        readingInteractionGeneration += 1L
    }

    LaunchedEffect(
        readingMode,
        readingKeepScreenOnEnabled,
        readingScreenOnTimeoutMinutes,
        readingInteractionGeneration,
    ) {
        readingInteractionTimedOut = false
        if (readingMode && readingKeepScreenOnEnabled) {
            delay(readingScreenOnTimeoutMinutes.coerceAtLeast(1) * 60_000L)
            readingInteractionTimedOut = true
        }
    }
    val readingScreenOnStatus = ReadingScreenOnPolicy.resolve(
        enabledByUser = readingKeepScreenOnEnabled,
        environment = readingPowerEnvironment,
        interactionTimedOut = readingInteractionTimedOut,
    )

    fun setReadingMode(enabled: Boolean) {
        if (enabled && !readingMode) {
            readingEntryViewport = PreciseViewportPosition(
                scale = currentCanvasScale(),
                screenOriginDocumentX = preciseScreenOriginDocumentX,
                screenOriginDocumentY = preciseScreenOriginDocumentY,
            ).also(onReadingEntryViewportChanged)
        } else if (!enabled && readingMode) {
            readingPageTurnJob?.cancel()
            readingPageTurnJob = null
            readingPendingTurnTarget = null
            readingSwipeOffsetPx = 0f
            readingControlsVisible = false
            finishReadingViewportInteraction()
            readingEntryViewport?.let { applyProgrammaticViewport(it, "reading_restore_programmatic_stop") }
            readingEntryViewport = null
            onReadingEntryViewportChanged(null)
        }
        readingMode = enabled
        if (enabled) recordReadingInteraction()
        if (!enabled) viewportPersistenceCoordinator.onSettled()
        onReadingModeChanged(enabled)
    }

    DisposableEffect(readingMode, activity, readingScreenOnStatus) {
        val keepScreenOn = readingMode && readingScreenOnStatus == ReadingScreenOnStatus.Active
        if (keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (keepScreenOn) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    BackHandler(enabled = readingMode) { setReadingMode(false) }
    // Accessibility users who asked for more time to act get it before the controls go.
    val readingControlsAutoHideMs = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        READING_CONTROLS_AUTO_HIDE_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
    ) ?: READING_CONTROLS_AUTO_HIDE_MS
    LaunchedEffect(readingMode, readingControlsVisible, readingInteractionGeneration, readingSliderHeld, readingControlsAutoHideMs) {
        if (readingMode && readingControlsVisible && !readingSliderHeld) {
            delay(readingControlsAutoHideMs)
            readingControlsVisible = false
        }
    }
    // The status line lives in the hidden controls; a change that ends keep-screen-on is told once.
    val readingScreenOnMessage = stringResource(readingScreenOnStatus.messageRes())
    LaunchedEffect(readingMode, readingScreenOnStatus) {
        if (readingMode && !readingControlsVisible && readingScreenOnStatus in READING_STATUS_TOASTED) {
            Toast.makeText(context, readingScreenOnMessage, Toast.LENGTH_SHORT).show()
        }
    }

    com.lavacrafter.notes.performance.MeasurementTrace.end()
    CanvasRoute(modifier = Modifier.fillMaxSize().background(CANVAS_DESK_COLOR)) {
        com.lavacrafter.notes.performance.MeasurementTrace.begin("p9b:cs-route-body")
        // This content must not read the viewport position while composing: a read here
        // recomposes all of it on every frame of a pan or fling. Values that follow the viewport are derived states,
        // read through delegates, so callbacks get the current value when they run and only the scopes that need
        // them per frame (surface, overlay, the CanvasRouteFrameScope blocks below) subscribe to them.
        val maxWidth = constraints.maxWidth.toFloat()
        val maxHeight = constraints.maxHeight.toFloat()
        val topAnchorY = canvasTopInsetPx()
        val minCanvasScale = CanvasRouteMetrics.minCanvasScale(pageLayout, maxWidth, maxHeight, topAnchorY)
        val pageCount = pageLayout?.pageCount ?: 0
        val viewportRectState = remember(routeViewportState, maxWidth, maxHeight) {
            derivedStateOf {
                CanvasRouteMetrics.viewportRect(
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    screenOriginDocumentX = routeViewportState.preciseScreenOriginDocumentX,
                    screenOriginDocumentY = routeViewportState.preciseScreenOriginDocumentY,
                    viewportScale = routeViewportState.scale,
                )
            }
        }
        val viewportRect by viewportRectState
        val currentPageIndexState = remember(pageLayout, viewportRectState) {
            derivedStateOf { CanvasRouteMetrics.currentPageIndex(pageLayout, viewportRectState.value) }
        }
        val currentPageIndex by currentPageIndexState
        val requiredBottomEdgePullDistancePx = with(density) { 180.dp.toPx() }
        // Read by the overlay only; the pull distance changes on every frame of a bottom edge pull.
        fun bottomEdgePageCreationProgress(): Float = if (
            !readingMode && currentPageIndex == pageCount - 1
        ) {
            BottomEdgePageCreationPolicy.progress(
                pullDistancePx = viewportController.currentBottomEdgePullDistancePx(),
                requiredPullDistancePx = requiredBottomEdgePullDistancePx,
            )
        } else {
            0f
        }

        fun showReadingPage(index: Int, forceFit: Boolean = false) {
            val layout = pageLayout ?: return
            val spec = layout.pageSpec(index.coerceIn(0, layout.pageCount - 1)) ?: return
            val restored = readingViewports[spec.pageId].takeUnless { forceFit }
            if (restored != null) {
                readingPageIndex = spec.index
                applyProgrammaticViewport(PreciseViewportPosition(restored.scale, restored.originX, restored.originY), "reading_page_programmatic_stop")
                return
            }
            val viewport = ReadingViewportPolicy.fit(
                pageId = spec.pageId,
                bounds = ReadingPageBounds(
                    left = layout.pageLeft(spec).toDouble(),
                    top = spec.topPx.toDouble(),
                    right = (layout.pageLeft(spec) + spec.widthPx).toDouble(),
                    bottom = (spec.topPx + spec.heightPx).toDouble(),
                ),
                viewportWidthPx = maxWidth,
                viewportHeightPx = maxHeight,
            )
            readingViewports[spec.pageId] = viewport
            readingPageIndex = spec.index
            onReadingViewportChanged(viewport)
            applyProgrammaticViewport(
                PreciseViewportPosition(
                    scale = viewport.scale,
                    screenOriginDocumentX = viewport.originX,
                    screenOriginDocumentY = viewport.originY,
                ), "reading_fit_programmatic_stop",
            )
        }

        // A page turn slides the page out sideways, shows the next one, and slides that in from the other side.
        fun completeReadingPageTurn() {
            readingPageTurnJob?.cancel()
            readingPageTurnJob = null
            readingPendingTurnTarget?.let { showReadingPage(it) }
            readingPendingTurnTarget = null
            readingSwipeOffsetPx = 0f
        }

        fun springBackReadingPage() {
            readingPageTurnJob?.cancel()
            if (readingSwipeOffsetPx == 0f) return
            readingPageTurnJob = scope.launch {
                animate(
                    initialValue = readingSwipeOffsetPx,
                    targetValue = 0f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                ) { value, _ -> readingSwipeOffsetPx = value }
            }
        }

        fun turnReadingPage(delta: Int) {
            val target = readingPageIndex + delta
            if (delta == 0 || target !in 0 until pageCount) {
                springBackReadingPage()
                return
            }
            readingPageTurnJob?.cancel()
            readingPendingTurnTarget = target
            val width = maxWidth
            readingPageTurnJob = scope.launch {
                animate(
                    initialValue = readingSwipeOffsetPx,
                    targetValue = -delta * width,
                    animationSpec = tween(READING_TURN_OUT_MS, easing = FastOutLinearInEasing),
                ) { value, _ -> readingSwipeOffsetPx = value }
                showReadingPage(target)
                readingPendingTurnTarget = null
                readingSwipeOffsetPx = delta * width
                animate(
                    initialValue = readingSwipeOffsetPx,
                    targetValue = 0f,
                    animationSpec = tween(READING_TURN_IN_MS, easing = LinearOutSlowInEasing),
                ) { value, _ -> readingSwipeOffsetPx = value }
            }
        }

        fun showReadingBoundaryToast(target: Int) {
            Toast.makeText(context, if (target < 0) firstPageMessage else lastPageMessage, Toast.LENGTH_SHORT).show()
        }

        val profileInputSnapshotProvider = remember(noteId) { java.util.concurrent.atomic.AtomicReference<((Boolean) -> Map<String, Any?>)?>(null) }
        val profileLastInputObservation = remember(noteId) { java.util.concurrent.atomic.AtomicReference<Map<String, Any?>>(emptyMap()) }
        // Chrome drawn over the canvas swallows touches there; edit targets must avoid it.
        val profileChromeBoundsInWindow = remember(noteId) { java.util.concurrent.atomic.AtomicReference<() -> List<RectF>>({ emptyList() }) }
        fun profileSurfaceBoundsInWindow(): RectF? {
            val view = persistentLayerHostRef.value?.takeIf { it.isAttachedToWindow && it.width > 0 && it.height > 0 } ?: return null
            val location = IntArray(2)
            view.getLocationInWindow(location)
            return RectF(location[0].toFloat(), location[1].toFloat(), (location[0] + view.width).toFloat(), (location[1] + view.height).toFloat())
        }
        if (ProfileCanvasAutomationBridge.enabled) {
            // Existing drivers may retain this session across pane/toolbar layout changes.
            // Read the current bound instead of capturing the registration-time geometry.
            val profileMinCanvasScale = rememberUpdatedState(minCanvasScale)
            val profileLayoutReady = rememberUpdatedState(!noteLoading && pageLayout != null &&
                initialViewportSet && maxWidth > 0f && maxHeight > 0f)
            val profileReadiness = rememberUpdatedState(mapOf(
                "noteLoading" to noteLoading, "pageLayoutAvailable" to (pageLayout != null),
                "initialViewportSet" to initialViewportSet, "viewportWidth" to maxWidth,
                "viewportHeight" to maxHeight, "runtimeActive" to runtimeActive))
            DisposableEffect(
                noteId,
                documentDemandOwnerId,
                pageLayout?.renderSignature,
                noteLoading,
                runtimeActive,
            ) {
                val profileSession = ProfileCanvasAutomationSession(
                    sessionId = documentDemandOwnerId,
                    noteId = noteId,
                    isReady = {
                        profileLayoutReady.value && profileSurfaceBoundsInWindow() != null
                    },
                    isRuntimeActive = { runtimeActive },
                    readinessSnapshot = {
                        profileReadiness.value + mapOf("surfaceAttached" to (profileSurfaceBoundsInWindow() != null))
                    },
                    contentRevision = { drawingData.contentRevision },
                    branchId = { activeBranchId },
                    strokeCount = { drawingData.lock.readLock().let { lock ->
                        lock.lock()
                        try {
                            drawingData.strokes.size
                        } finally {
                            lock.unlock()
                        }
                    } },
                    surfaceBoundsInWindow = ::profileSurfaceBoundsInWindow,
                    eraseTargetInWindow = {
                        val layout = viewportController.currentPageLayout()
                        val bounds = profileSurfaceBoundsInWindow()
                        val position = viewportController.currentPreciseViewportPosition()
                        if (layout == null || bounds == null) null else com.lavacrafter.notes.automation.visibleProfileEraseTarget(
                            drawingData, layout, CanvasViewportTransform(position.scale, 0f, 0f,
                                screenOriginDocumentX = position.screenOriginDocumentX,
                                screenOriginDocumentY = position.screenOriginDocumentY), bounds,
                            obstructions = profileChromeBoundsInWindow.get().invoke())
                    },
                    hasStroke = { id ->
                        val lock = drawingData.lock.readLock()
                        lock.lock()
                        try { drawingData.strokes.any { it.id == id } } finally { lock.unlock() }
                    },
                    strokeIdsForPage = { pageId ->
                        val layout = viewportController.currentPageLayout()
                        val page = layout?.orderedPageSpecs()?.firstOrNull { it.pageId == pageId }
                        if (layout == null || page == null) null else {
                            val lock = drawingData.lock.readLock()
                            lock.lock()
                            try {
                                drawingData.strokes.strokesInPage(pageId, page.index,
                                    pageRect = layout.pageRect(page)).mapTo(linkedSetOf()) { it.id }
                            } finally { lock.unlock() }
                        }
                    },
                    writablePageBoundsInWindow = {
                        val layout = viewportController.currentPageLayout()
                        val bounds = profileSurfaceBoundsInWindow()
                        if (layout == null || bounds == null) null else {
                            val position = viewportController.currentPreciseViewportPosition()
                            visibleWritablePageBoundsInRoot(
                                layout,
                                CanvasViewportTransform(
                                    scale = position.scale,
                                    offsetX = 0f,
                                    offsetY = 0f,
                                    screenOriginDocumentX = position.screenOriginDocumentX,
                                    screenOriginDocumentY = position.screenOriginDocumentY,
                                ),
                                RectF(bounds.left, bounds.top, bounds.right, bounds.bottom),
                            )
                        }
                    },
                    selectTool = ::selectCanvasTool,
                    undo = historyActions::performUndo,
                    beginViewportInteraction = {
                        beginViewportTouchInteraction(
                            com.lavacrafter.notes.canvas.render.CanvasMotionSource.ProgrammaticNavigation,
                            com.lavacrafter.notes.canvas.render.CanvasMotionPhase.Programmatic,
                        )
                    },
                    panBy = { dx, dy ->
                        val current = viewportController.currentPreciseViewportPosition()
                        viewportController.markUserViewportInteraction()
                        canvasUiState.updateViewport(
                            PreciseViewportPosition(
                                scale = current.scale,
                                screenOriginDocumentX = current.screenOriginDocumentX + dx,
                                screenOriginDocumentY = current.screenOriginDocumentY + dy,
                            )
                        )
                    },
                    jumpToPage = { requestedIndex ->
                        val layout = viewportController.currentPageLayout()
                        val spec = layout?.pageSpec(
                            requestedIndex.coerceIn(0, (layout.pageCount - 1).coerceAtLeast(0))
                        )
                        if (layout != null && spec != null) {
                            val current = viewportController.currentPreciseViewportPosition()
                            viewportController.markUserViewportInteraction()
                            canvasUiState.updateViewport(
                                PreciseViewportPosition(
                                    scale = current.scale,
                                    screenOriginDocumentX = layout.pageLeft(spec).toDouble(),
                                    screenOriginDocumentY = spec.topPx.toDouble(),
                                )
                            )
                        }
                    },
                    zoomBy = { factor ->
                        val current = viewportController.currentPreciseViewportPosition()
                        markHistoryZoomObserved()
                        viewportController.markUserViewportInteraction()
                        canvasUiState.updateViewport(
                                current.copy(scale = (current.scale * factor).coerceIn(profileMinCanvasScale.value, MAX_CANVAS_SCALE))
                        )
                    },
                    endViewportInteraction = {
                        endViewportTouchInteraction()
                        // Same production final publisher, with no forced scale/timer stabilization.
                        publishSettledViewportMotion("profile_programmatic_navigation_stop")
                    },
                    setReadingMode = ::setReadingMode,
                    requestDraw = {
                        pageBackgroundCanvasViewRef.value?.postInvalidateOnAnimation()
                        documentContentViewRef.value?.postInvalidateOnAnimation()
                        historyCanvasViewRef.value?.postInvalidateOnAnimation()
                    },
                    inputSnapshot = { profileInputSnapshotProvider.get()?.invoke(true).orEmpty() },
                    inputStateSnapshot = { profileInputSnapshotProvider.get()?.invoke(false).orEmpty() },
                    clearRasterCaches = {
                        val pdf = pageBackgroundCanvasViewRef.value?.clearRasterCachesForMeasurement().orEmpty()
                        pdf + historyCanvasViewRef.value?.clearRasterCachesForMeasurement().orEmpty().filterKeys { it.startsWith("ink") }
                    },
                )
                ProfileCanvasAutomationBridge.attach(profileSession)
                onDispose {
                    ProfileCanvasAutomationBridge.detach(documentDemandOwnerId, profileSession)
                }
            }
        }

        LaunchedEffect(readingMode, pageLayout?.renderSignature, maxWidth, maxHeight) {
            if (readingMode && pendingReadingFit && pageLayout != null) {
                showReadingPage(readingPageIndex)
                pendingReadingFit = false
            }
        }

        val fastScrollState = rememberCanvasFastScrollState()
        fun finishFastScrollInteraction(
            pointerId: Int? = null,
            reason: String = "fast_scroll_stop",
        ): Boolean {
            val wasAccepted = canvasFastScrollInteraction.admission() == FastScrollAdmission.Accepted
            if (!canvasFastScrollInteraction.finish(pointerId)) return false
            if (wasAccepted) {
                persistentLayerHostRef.value?.dispatchNavigationContactEnded()
                historyCanvasViewRef.value?.setHistoryFastScrollContactActive(false)
                fastScrollState.onDragStateChange(
                    dragging = false,
                    cancelViewportFling = viewportController::cancelFling,
                    setHistoryCanvasInteracting = ::setHistoryCanvasInteracting,
                )
                publishSettledViewportMotion(reason)
            }
            return true
        }
        val fastScrollDraggingState = rememberUpdatedState(fastScrollState.dragging)
        val currentScale by viewportScaleState
        val fastScrollDocumentHeightPx = viewportController.currentDocumentHeightPx()
        val fastScrollTopAnchorPx = viewportController.canvasTopInsetPx(
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
        // Derived from the scale (and the origin for the progress): read by the overlay, the debug scope and input
        // callbacks, not by this content while composing.
        val visibleDocumentHeightPxState = remember(viewportScaleState, maxHeight, fastScrollTopAnchorPx) {
            derivedStateOf {
                (maxHeight - fastScrollTopAnchorPx).coerceAtLeast(1f) /
                    viewportScaleState.value.coerceAtLeast(0.001f)
            }
        }
        val visibleDocumentHeightPx by visibleDocumentHeightPxState
        val fastScrollCanScroll by remember(visibleDocumentHeightPxState, fastScrollDocumentHeightPx) {
            derivedStateOf { (fastScrollDocumentHeightPx ?: 0f) > visibleDocumentHeightPxState.value }
        }
        val fastScrollTopPx = fastScrollTopUnderTabs(tabsBounds, maxWidth, maxHeight, density)
        val fastScrollTrack by remember(visibleDocumentHeightPxState, maxWidth, maxHeight, density, fastScrollDocumentHeightPx, fastScrollTopPx) {
            derivedStateOf {
                canvasFastScrollTrack(
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    density = density,
                    visibleDocumentHeightPx = visibleDocumentHeightPxState.value,
                    documentHeightPx = fastScrollDocumentHeightPx,
                    topPx = fastScrollTopPx,
                )
            }
        }
        val scrollProgress by remember(fastScrollState, routeViewportState, viewportScaleState, fastScrollDocumentHeightPx, maxHeight, fastScrollTopAnchorPx) {
            derivedStateOf {
                fastScrollState.scrollProgress(
                    viewportTopDocument = routeViewportState.preciseScreenOriginDocumentY,
                    documentHeightPx = fastScrollDocumentHeightPx,
                    currentScale = viewportScaleState.value,
                    viewportHeight = maxHeight,
                    topAnchorY = fastScrollTopAnchorPx,
                )
            }
        }
        if (ProfileCanvasAutomationBridge.enabled) {
            val chromeInCanvas = listOfNotNull(toolbarBoundsPx, sidebarToggleBounds, tabsBounds)
            profileChromeBoundsInWindow.set {
                val surface = profileSurfaceBoundsInWindow()
                if (surface == null) emptyList() else chromeInCanvas.map { bounds ->
                    RectF(surface.left + bounds.left, surface.top + bounds.top, surface.left + bounds.right, surface.top + bounds.bottom)
                } + RectF(surface.left + fastScrollTrack.left, surface.top + fastScrollTrack.top,
                    surface.left + fastScrollTrack.right, surface.top + fastScrollTrack.bottom)
            }
            profileInputSnapshotProvider.set { includeContent ->
                val position = viewportController.currentPreciseViewportPosition()
                val surface = profileSurfaceBoundsInWindow()
                val thumb = fastScrollTrack.thumbBounds(fastScrollState.scrollProgress(
                    position.screenOriginDocumentY, viewportController.currentDocumentHeightPx(), position.scale, maxHeight, fastScrollTopAnchorPx))
                val layout = viewportController.currentPageLayout()
                val viewport = RectF(position.screenOriginDocumentX.toFloat(), position.screenOriginDocumentY.toFloat(),
                    (position.screenOriginDocumentX + maxWidth / position.scale).toFloat(),
                    (position.screenOriginDocumentY + maxHeight / position.scale).toFloat())
                val visible = layout?.visiblePageSpecs(viewport).orEmpty()
                val lock = drawingData.lock.readLock()
                val visibleInk = if (!includeContent) null else lock.run {
                    lock()
                    try { visible.sumOf { spec -> drawingData.strokes.strokesInPage(spec.pageId, spec.index, viewport, layout!!.pageRect(spec)).size } }
                    finally { unlock() }
                }
                mapOf("scale" to position.scale, "originX" to position.screenOriginDocumentX,
                    "toolbarBoundsInWindow" to toolbarBoundsPx?.let { bounds -> surface?.let {
                        listOf(bounds.left + it.left, bounds.top + it.top,
                            bounds.right + it.left, bounds.bottom + it.top)
                    } },
                    "documentMotion" to persistentLayerHostRef.value?.measurementMotionState(),
                    "originY" to position.screenOriginDocumentY, "navigationActive" to (isTransforming || viewportController.isNavigationAnimationActive()),
                    "scrollbarInteractive" to fastScrollState.interactive,
                    "scrollbarAccepted" to (canvasFastScrollInteraction.admission() == FastScrollAdmission.Accepted),
                    "scrollbarAdmission" to canvasFastScrollInteraction.admission().name,
                    "inputOwner" to canvasInputOwnership.activeOwner().name,
                    "selectedToolType" to selectedToolTypeState.value.name,
                    "eraserActive" to transientState.isEraserActive,
                    "activeInputPointerId" to inputState.activePointerId,
                    "activeInputPageIndex" to inputState.activeStrokePageIndex,
                    "lastInputObservation" to profileLastInputObservation.get(),
                    "inputCoordinateSpace" to "window", "surfaceBounds" to surface?.let { listOf(it.left, it.top, it.right, it.bottom) },
                    "touchNavigationAccepted" to touchNavigationController.hasAcceptedContact(),
                    "acceptedTouchPointerCount" to inputState.touchNavigationPointerCount,
                    "lastViewportFlingEvidence" to touchNavigationController.profileLastFlingEvidence,
                    "flingStartCount" to viewportController.profileFlingStartCount,
                    "directTouchOverscroll" to viewportController.hasDirectTouchOverscroll(),
                    "chromeBoundsInWindow" to profileChromeBoundsInWindow.get().invoke().map { listOf(it.left, it.top, it.right, it.bottom) },
                    "scrollbarThumb" to surface?.let { RectF(it.left + thumb.left, it.top + thumb.top, it.left + thumb.right, it.top + thumb.bottom) },
                    "scrollbarTrack" to surface?.let { RectF(it.left + fastScrollTrack.left, it.top + fastScrollTrack.top,
                        it.left + fastScrollTrack.right, it.top + fastScrollTrack.bottom) },
                    "visibleStrokeCount" to visibleInk, "visiblePageCount" to visible.size,
                    "visiblePageIds" to visible.map { it.pageId }, "materializedPageIds" to documentState.materializedPageIds().toList()) +
                    mapOf("visiblePages" to visible.map { spec ->
                        val rect = layout!!.pageRect(spec)
                        mapOf("pageId" to spec.pageId, "rect" to listOf(rect.left, rect.top, rect.right, rect.bottom))
                    }, "documentViewport" to listOf(viewport.left, viewport.top, viewport.right, viewport.bottom))
                    .let { value -> if (!includeContent) value else value + mapOf("layerMeasurementState" to mapOf(
                        "pdf" to pageBackgroundCanvasViewRef.value?.measurementDisplayState(),
                        "ink" to historyCanvasViewRef.value?.measurementDisplayState())) }
            }
        }
        if (BuildConfig.DEBUG) CanvasRouteFrameScope {
            val thumbBounds = fastScrollTrack.thumbBounds(scrollProgress)
            CanvasFastScrollDebugDiagnostics.publish(
                CanvasFastScrollDebugSnapshot(
                    noteId = noteId,
                    trackTop = fastScrollTrack.top,
                    trackBottom = fastScrollTrack.bottom,
                    thumbCenterX = thumbBounds.center.x,
                    thumbCenterY = thumbBounds.center.y,
                    thumbHeight = thumbBounds.height,
                    observedUptimeMs = SystemClock.elapsedRealtime(),
                    visible = fastScrollState.visible,
                    interactive = fastScrollState.interactive,
                ),
            )
        }

        // Restarts on every viewport frame, so it composes in its own scope; keys and body unchanged.
        CanvasRouteFrameScope {
            LaunchedEffect(offsetY, isTransforming, viewportFlingJob != null, twoFingerScrollOnlyEnabled) {
                fun updateFastScrollVisibility() {
                    fastScrollState.updateScrollState(
                        offsetY = offsetY,
                        isTransforming = isTransforming,
                        flingActive = viewportFlingJob != null,
                        canScroll = fastScrollCanScroll && !twoFingerScrollOnlyEnabled,
                        nowUptimeMs = SystemClock.uptimeMillis(),
                        minimumFlingVelocityPxPerSecond = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat(),
                    )
                }
                updateFastScrollVisibility()
                if (!isTransforming && viewportFlingJob == null && !fastScrollState.dragging) {
                    delay(500L)
                    updateFastScrollVisibility()
                    delay(220L)
                    updateFastScrollVisibility()
                }
            }
        }

        LaunchedEffect(inputRouteState.touchNavigationActive, inputState.touchNavigationPointerCount, twoFingerScrollOnlyEnabled) {
            if (!twoFingerScrollOnlyEnabled && inputRouteState.touchNavigationActive && inputState.touchNavigationPointerCount >= 2) {
                markHistoryZoomObserved()
            }
        }

        LaunchedEffect(currentPageIndex) {
            mathController.onCurrentPageChanged(currentPageIndex)
            mathOverlayBridge.onCurrentPageChanged()
        }

        fun addNextPage(animateScrollToNewPage: Boolean = false) {
            pageActions.addNextPage(
                CanvasNextPageRequest(
                    currentOffsetX = offsetX,
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    currentScale = currentCanvasScale(),
                    topAnchorY = topAnchorY,
                    toolbarHeightPx = toolbarHeightPx,
                    canvasTopGapPx = canvasTopGapPx,
                    animateScrollToNewPage = animateScrollToNewPage,
                    setOffsets = { newOffsetX, newOffsetY ->
                        offsetX = newOffsetX
                        offsetY = newOffsetY
                        publishSettledViewportMotion("page_added")
                    },
                    clearSelectionUi = {
                        if (imageCropSession.draft != null) selectionUiController.clearSelectionUi()
                        selectionMenuVisible = false
                        selectionMenuAnchor = null
                    },
                ),
            )
        }
    
        LaunchedEffect(
            noteLoading,
            loadVersion,
            pageLayout?.renderSignature,
            canvasDimensions,
            minCanvasScale,
            maxWidth,
            maxHeight,
            toolbarBoundsPx,
            topAnchorY,
        ) {
            val wasFitted = initialViewportSet
            val positionBefore = canvasUiState.preciseViewportPosition()
            viewportController.handleViewportSizeChanged(
                canvasDimensions = canvasDimensions,
                isRealPageLayout = !noteLoading && pageLayout != null,
                documentWidthPx = pageLayout?.documentWidthPx,
                documentHeightPx = pageLayout?.documentHeightPx,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight,
                minCanvasScale = minCanvasScale,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            viewportController.keepRestingViewportInDocument(
                isRealPageLayout = !noteLoading && pageLayout != null,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            // Fitting to a new size or layout moves a resting viewport without any motion, and possibly
            // more than once while the window settles (the device turning: new size, then new toolbar
            // bounds). Background and ink keep the last stopped viewport while images and math follow
            // this one, so the fitted viewport is published as the new stop.
            if (
                wasFitted && !isTransforming && !viewportController.isNavigationAnimationActive() &&
                canvasUiState.preciseViewportPosition() != positionBefore
            ) {
                publishFinalViewportMotion("viewport_refitted")
            }
        }
        
        // Page demand: sampled on every viewport frame (the motion tracker and the visible page set), so it composes
        // in its own scope. Inputs, keys and body are unchanged; the timing is the same frame.
        CanvasRouteFrameScope {
            val selectedElementsForPagePins = strokeSelectionState.observableElementSelection()
            val selectedPageIds = buildSet {
                if (selectedElementsForPagePins.strokeIds.isNotEmpty()) {
                    synchronized(drawingData.lock) {
                        drawingData.strokes.asSequence()
                            .filter { it.id in selectedElementsForPagePins.strokeIds }
                            .map { it.pageId }
                            .filter { it > 0L }
                            .forEach(::add)
                    }
                }
                imageObjects.asSequence()
                    .filter { it.id in selectedElementsForPagePins.imageObjectIds }
                    .map(ImageObjectData::pageId)
                    .filter { it > 0L }
                    .forEach(::add)
                mathWidgets.asSequence()
                    .filter { it.id in selectedElementsForPagePins.mathWidgetIds }
                    .mapNotNull(MathWidget::notePageId)
                    .filter { it > 0L }
                    .forEach(::add)
            }
            val visibleDemandPageIds = if (pageLayout == null) {
                emptySet()
            } else {
                pageLayout.orderedPageSpecs().asSequence()
                    .filter { spec ->
                        RectF.intersects(pageLayout.pageRect(spec), viewportRect)
                    }
                    .map { it.pageId }
                    .toSet()
            }
            // Nothing is on screen before the viewport has a scale: no pages to ask for, none to let go.
            val viewportKnown = !viewportRect.isEmpty
            val historyPinnedPageIds = historyController.referencedPageIds()
            val materializedPageIds = documentState.materializedPageIds()
            val pageMotionTracker = remember(noteId, documentDemandOwnerId) { DocumentPageMotionTracker() }
            val documentMotion = when {
                !runtimeActive -> {
                    pageMotionTracker.reset()
                    DocumentViewportMotion.Background
                }
                readingPowerEnvironment.powerSaveMode -> {
                    pageMotionTracker.reset()
                    DocumentViewportMotion.PowerSaver
                }
                else -> pageMotionTracker.resolve(
                    viewport = viewportRect,
                    nowMs = SystemClock.uptimeMillis(),
                    transforming = isTransforming,
                    pinch = isTransforming && inputState.touchNavigationPointerCount >= 2,
                    flingOrFastScroll = viewportFlingJob != null || fastScrollState.dragging,
                )
            }
            LaunchedEffect(
                retainedDocumentSession,
                documentDemandOwnerId,
                visibleDemandPageIds,
                selectedPageIds,
                historyPinnedPageIds,
                materializedPageIds,
                documentMotion,
                noteLoading,
                viewportKnown,
            ) {
                val pageSession = retainedDocumentSession ?: return@LaunchedEffect
                if (noteLoading || !viewportKnown) return@LaunchedEffect
                // Profile-only slice: what building this map costs on every demand.
                val demandProbe = com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:page-demand-evidence") {
                    PageDemandProbe.start(mapOf(
                        "ownerId" to documentDemandOwnerId, "noteId" to noteId, "motion" to documentMotion.name,
                        "visiblePageCount" to visibleDemandPageIds.size,
                        "visibleNotMaterializedCount" to visibleDemandPageIds.count { it !in materializedPageIds },
                    ))
                }
                try {
                    if (documentMotion == DocumentViewportMotion.FastFling) {
                        // Changing landing pages cancels this delay, so a fling does not read every page
                        // that merely passes through the viewport. Pages already in memory cost no read
                        // and must not stay blank meanwhile; a page evicted after this check only loads
                        // without the delay, as a settled demand would.
                        if (pageSession.servesFromMemory(visibleDemandPageIds + selectedPageIds + historyPinnedPageIds)) {
                            demandProbe?.stage("fling-delay-skipped")
                        } else {
                            delay(120L)
                            demandProbe?.stage("fling-delay-ended")
                        }
                    }
                    while (true) {
                        // A stroke can be committed during either suspension. If so, flush and read
                        // again before replacing the live scene; panning need not be required to repair it.
                        val revisionAtStart = documentState.sceneContentRevision
                        persistenceController.flush().join()
                        demandProbe?.stage("flushed")
                        val pins = buildMap<DocumentPagePinReason, Set<Long>> {
                            if (canvasUiState.inProgressStrokeId != null) put(DocumentPagePinReason.Editing, visibleDemandPageIds)
                            if (selectedPageIds.isNotEmpty()) put(DocumentPagePinReason.Selection, selectedPageIds)
                            if (historyPinnedPageIds.isNotEmpty()) put(DocumentPagePinReason.UndoRedo, historyPinnedPageIds)
                            if (persistenceController.pendingOperationCount.get() > 0) {
                                put(DocumentPagePinReason.DirtyJournal, materializedPageIds)
                            }
                            if (pdfExport.inFlight) put(DocumentPagePinReason.Export, materializedPageIds)
                        }
                        val demand = DocumentPageDemand(
                            ownerId = documentDemandOwnerId,
                            visiblePageIds = visibleDemandPageIds,
                            predictedLandingPageIds = visibleDemandPageIds,
                            motion = documentMotion,
                            pins = pins,
                            adjacentPageCount = 1,
                        )
                        val materialization = try {
                            if (demandProbe == null) pageSession.updateDemand(demand)
                            else withContext(demandProbe) { pageSession.updateDemand(demand) }
                        } catch (_: DocumentSessionClosedException) {
                            // Session eviction can win the frame against disposal of this LaunchedEffect.
                            demandProbe?.finish("session-closed")
                            return@LaunchedEffect
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            // Unreadable pages come back as Failed states; only the manifest throws. Keep
                            // what is shown instead of taking the app down from a LaunchedEffect.
                            // Visible pages not loaded yet cannot be: they must not look empty and take ink.
                            // Loaded ones stay shown, but nothing could save their ink now.
                            android.util.Log.e("CanvasScreen", "page demand failed noteId=$noteId", failure)
                            documentState.markManifestUnreadable(visibleDemandPageIds)
                            if (failure.needsPageListRecovery()) pageListUnreadable = true
                            demandProbe?.finish("failed")
                            return@LaunchedEffect
                        }
                        demandProbe?.stage("demand-returned")
                        if (materialization.needsPageListRecovery()) pageListUnreadable = true
                        val changed = documentState.applyMaterializationIfCurrent(materialization, revisionAtStart)
                        if (changed == null) {
                            demandProbe?.stage("stale-retry")
                            continue
                        }
                        if (BuildConfig.DEBUG) {
                            DocumentPageDemandDebugDiagnostics.publish(
                                noteId, visibleDemandPageIds,
                                materialization.readyPages.mapTo(linkedSetOf()) { it.pageId }, documentMotion,
                            )
                        }
                        if (changed) {
                            // The scene can publish on the next frame, before a coalesced redraw callback.
                            // Record the narrow scope now; any pending Full still wins the merge.
                            session.historyRedrawScheduler.recordInvalidation(HistoryInvalidationScope.PageMaterialization)
                            sceneCoordinator.invalidateContent()
                            session.historyRedrawScheduler.requestRedraw(
                                reason = "document-page-demand",
                                invalidationScope = HistoryInvalidationScope.PageMaterialization,
                            )
                        }
                        demandProbe?.finish(if (changed) "applied" else "unchanged",
                            mapOf("readyPageCount" to materialization.readyPages.size))
                        break
                    }
                } catch (cancelled: CancellationException) {
                    // A newer key (landing page, motion, materialized set) restarts this effect.
                    demandProbe?.finish("cancelled")
                    throw cancelled
                } finally {
                    demandProbe?.finish("failed")
                }
            }
        }
        DisposableEffect(retainedDocumentSession, documentDemandOwnerId) {
            onDispose {
                retainedDocumentSession?.let { pageSession ->
                    persistenceScope.launchCanvasPersistenceWork {
                        runCatching { persistenceController.flush().join() }
                        runCatching { pageSession.removeDemand(documentDemandOwnerId) }
                    }
                }
            }
        }
        val currentMathPageWidgets = mathController.currentMainNoteWidgets()
        val selectedMathEmbedIdForMenu = singleSelectedMathEmbedId(
            selection = strokeSelectionState.observableElementSelection(),
            widgets = currentMathPageWidgets,
        )

        fun openMathWorkspaceFromCanvas(editingEmbedId: Long? = null) {
            // The math page hides the sidebar; left open, it would spring in again on return.
            workspaceSidebarState?.close(SidebarCloseReason.OtherPanel)
            val targetEmbedWidget = editingEmbedId
                ?.let { widgetId -> currentMathPageWidgets.firstOrNull { it.id == widgetId && it.isEmbedWidget() } }
            onNavigateToMathPage(
                MathEmbedReturnTarget(
                    noteId = noteId,
                    branchId = documentState.activeNoteBranchId,
                    notePageId = pageLayout?.pageIdForIndex(currentPageIndex) ?: 0L,
                    workspaceId = targetEmbedWidget?.workspaceId ?: DEFAULT_MATH_WORKSPACE_ID,
                    workspacePageId = targetEmbedWidget?.workspacePageId ?: DEFAULT_MATH_WORKSPACE_PAGE_ID,
                    notePageIndex = currentPageIndex,
                    viewportCenterDocumentX = viewportRect.centerX(),
                    viewportCenterDocumentY = viewportRect.centerY(),
                    editingEmbedId = editingEmbedId,
                    targetContentViewportLeft = targetEmbedWidget?.contentViewport?.left,
                    targetContentViewportTop = targetEmbedWidget?.contentViewport?.top,
                    targetContentViewportRight = targetEmbedWidget?.contentViewport?.right,
                    targetContentViewportBottom = targetEmbedWidget?.contentViewport?.bottom,
                ),
            )
        }

        LaunchedEffect(pendingMathEmbedInsert, pageLayout, noteLoading) {
            val payload = pendingMathEmbedInsert ?: return@LaunchedEffect
            if (payload.returnTarget.noteId != noteId || noteLoading) {
                return@LaunchedEffect
            }
            val layout = pageLayout ?: return@LaunchedEffect
            val targetPageIndex = payload.returnTarget.notePageId
                .takeIf { it > 0L }
                ?.let(layout::pageIndexForId)
                ?: payload.returnTarget.notePageIndex
            val notePageRect = layout.pageRect(targetPageIndex) ?: return@LaunchedEffect
            try {
                val branchId = documentState.activeNoteBranchId
                placePendingMathEmbed(
                    prepare = {
                        val latestWidgets = contentRepository.loadMathWidgets(noteId, branchId)
                        val built = upsertMathEmbedWidget(
                            widgets = latestWidgets,
                            payload = payload,
                            notePageRect = notePageRect,
                            visibleDocumentRect = viewportRect,
                        )
                        // The placed embed draws its source page's coordinate system (loaded embeds get it from the loader).
                        val sourcePage = contentRepository.loadMathWorkspacePages(noteId, payload.returnTarget.workspaceId)
                            .firstOrNull { it.workspacePageId == payload.returnTarget.workspacePageId }
                        val upsertResult = built.copy(widgets = built.widgets.map {
                            if (it.id != built.selectedWidgetId) it else it.copy(embedCoordinates = sourcePage?.coordinates,
                                embedSourcePageExists = sourcePage != null, embedSourceMissing = it.embedSourceMissing && sourcePage == null)
                                // A new embed has document bounds: tie it to its page so it is saved relative to the page.
                                .let { embed ->
                                    if (embed.pagePlacement != null) embed
                                    else {
                                        val ownPageRect = embed.notePageId?.let(layout::pageSpecById)?.let(layout::pageRect) ?: notePageRect
                                        embed.placedAt(ownPageRect.left, ownPageRect.top)
                                    }
                                }
                        })
                        latestWidgets to upsertResult
                    },
                    consume = onConsumePendingMathEmbedInsert,
                    place = { (latestWidgets, upsertResult) ->
                        val previewResult = contentRepository.saveMathWidgets(noteId, branchId, upsertResult.widgets)
                        onPreviewPathUpdated(previewResult)
                        documentState.replaceMathWidgets(upsertResult.widgets)
                        documentState.recordMathPersisted(documentState.materializedPageIds(), upsertResult.widgets)
                        // Placing an embed (or re-placing the one being edited) is undoable like a paste or a transform.
                        val placed = upsertResult.widgets.firstOrNull { it.id == upsertResult.selectedWidgetId }
                        val previous = latestWidgets.firstOrNull { it.id == upsertResult.selectedWidgetId }
                        when {
                            placed == null || placed == previous -> Unit
                            previous == null -> historyController.addUndoAction(HistoryAction.AddMathWidgets(listOf(placed)))
                            else -> historyController.addUndoAction(HistoryAction.ReplaceMathWidgets(listOf(previous), listOf(placed)))
                        }
                        val insertedWidgets = mathController.currentMainNoteWidgets()
                        selectedMathWidgetIndex = insertedWidgets
                            .indexOfFirst { it.id == upsertResult.selectedWidgetId }
                            .takeIf { it >= 0 }
                        pageBackgroundCanvasViewRef.value?.invalidate()
                        mathOverlayBridge.onWidgetsChanged()
                    },
                )
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.e("CanvasScreen", "upsert math embed failed noteId=$noteId", t)
            }
        }

        val inputEnvironment = CanvasRouteInputEnvironmentFactory.create(
            viewportTransformProvider = { viewportTransformState.value },
            currentCanvasScaleProvider = ::currentCanvasScale,
            currentPageLayoutProvider = { pageLayout },
            currentDocumentHeightPxProvider = { pageLayout?.documentHeightPx ?: viewportController.currentDocumentHeightPx() },
            currentViewportWidthPxProvider = { maxWidth },
            currentViewportHeightPxProvider = { maxHeight },
            canvasConfigProvider = { canvasConfig },
            currentBrushProvider = { currentBrushState.value },
            currentStrokeUnitLengthCmProvider = { currentStrokeUnitLengthCm(context, currentCanvasScale()) },
            selectedToolTypeProvider = { selectedToolTypeState.value },
            palmRejectionEnabledProvider = { palmRejectionEnabledState.value },
            twoFingerScrollOnlyEnabledProvider = { twoFingerScrollOnlyEnabledState.value },
            pageWritableProvider = { pageId -> documentState.isPageWritable(pageId) },
        )

        val lowLatencyTouchDispatcher = strokeSession.createLowLatencyTouchDispatcher(
            environment = inputEnvironment,
            isSamsungSpenLike = ::isSamsungSpenLike,
            stylusPresent = { stylusPresenceTracker.stylusPresent || penHandStream.active },
            onApplyTouchNavigationGesture = { event ->
                touchNavigationController.applyTouchNavigationGesture(
                    event = event,
                    currentViewportPosition = viewportController.currentPreciseViewportPosition(),
                    minCanvasScale = minCanvasScale,
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    normalizeViewportOffsets = { proposedOffsetX, proposedOffsetY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.normalizedViewportOffsets(
                            proposedOffsetX = proposedOffsetX,
                            proposedOffsetY = proposedOffsetY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    normalizeViewportPosition = { proposedDocumentX, proposedDocumentY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.normalizedViewportPosition(
                            proposedScreenOriginDocumentX = proposedDocumentX,
                            proposedScreenOriginDocumentY = proposedDocumentY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    resolveDirectDragViewportPosition = { proposedDocumentX, proposedDocumentY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.positionForDirectDrag(
                            proposedScreenOriginDocumentX = proposedDocumentX,
                            proposedScreenOriginDocumentY = proposedDocumentY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                            maximumOverscrollPx = with(density) { 72.dp.toPx() },
                        )
                    },
                    applyViewportPosition = { position ->
                        canvasUiState.updateViewport(position)
                    },
                    palmRejectionEnabled = palmRejectionEnabledState.value,
                    isSamsungSpenLike = ::isSamsungSpenLike,
                    stylusPresent = stylusPresenceTracker.stylusPresent || penHandStream.active,
                    twoFingerScrollOnly = twoFingerScrollOnlyEnabledState.value,
                )
            },
            cancelViewportFling = viewportController::cancelFling,
            beginSpeculativeViewportTransaction = viewportController::beginSpeculativeViewportTransaction,
            commitSpeculativeViewportTransaction = viewportController::commitSpeculativeViewportTransaction,
            rollbackSpeculativeViewportTransaction = { viewportController.rollbackSpeculativeViewportTransaction() },
            onTouchNavigationInteractionStart = {
                cancelCanvasLongPress()
                if (imageCropSession.draft == null) selectionUiController.clearSelectionUi()
                pasteMenuState = null
                beginViewportTouchInteraction()
            },
            onTouchNavigationInteractionEnd = {
                endViewportTouchInteraction()
            },
            springBackViewportIfNeeded = {
                var shouldAddPage = false
                val springBackStarted = viewportController.springBackIfNeeded(
                    BottomEdgePullReleaseListener { release ->
                        shouldAddPage = !readingMode &&
                            currentPageIndex == pageCount - 1 &&
                            !pageActions.inFlight &&
                            BottomEdgePageCreationPolicy.shouldCreatePage(
                                release = release,
                                requiredPullDistancePx = requiredBottomEdgePullDistancePx,
                            ) &&
                            !notifyIfDocumentMutationBlocked()
                        shouldAddPage
                    },
                )
                if (shouldAddPage) addNextPage(animateScrollToNewPage = true)
                springBackStarted
            },
            onViewportSettled = ::publishSettledViewportMotion,
            onTouchNavigationRejected = ::cancelCanvasLongPress,
            clearDirectTouchOverscroll = viewportController::clearDirectTouchOverscroll,
            canStartViewportFling = {
                canvasDimensions != null && pageLayout != null && !viewportController.hasDirectTouchOverscroll()
            },
            startViewportFling = { velocityX, velocityY ->
                viewportController.startFling(
                    velocityX = velocityX,
                    velocityY = velocityY,
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    toolbarHeightPx = toolbarHeightPx,
                    canvasTopGapPx = canvasTopGapPx,
                )
            },
            onRealtimeInkInputActivity = ::markRealtimeInputActive,
        )

        val latestLongPressPageLayout = rememberUpdatedState(pageLayout)
        // The derived state itself, not rememberUpdatedState(viewportTransform): reading the value here would recompose
        // this content on every viewport frame.
        // Wrapped so the detector follows a rebuilt state; reading .value.value in the callback subscribes nothing.
        val latestLongPressViewportTransform = rememberUpdatedState(viewportTransformState)
        val latestLongPressPasteCandidate = rememberUpdatedState(currentPasteCandidate())
        val canvasLongPressDetector = remember(context, noteId) {
            GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean =
                    e.pointerCount == 1 && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER

                override fun onLongPress(e: MotionEvent) {
                    if (e.pointerCount != 1 || e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) return
                    if (selectionController.mode == SelectionMode.TRANSFORMING) return
                    if (selectionController.hasSelection()) return
                    val layout = latestLongPressPageLayout.value ?: return
                    val documentPoint = latestLongPressViewportTransform.value.value.screenToDocument(Offset(e.x, e.y))
                    val pageSpec = layout.pageSpecForCanvasPoint(documentPoint.x, documentPoint.y)
                    pageSpec ?: return
                    val pageRect = layout.pageRect(pageSpec)
                    if (selectionController.mode == SelectionMode.LASSOING) {
                        selectionUiController.clearSelectionUi()
                        resetLassoState()
                    }
                    selectionMenuVisible = false
                    pasteMenuState = CanvasPasteMenuState(
                        anchorScreen = Offset(e.x, e.y),
                        anchorDocument = documentPoint,
                        pageIndex = pageSpec.index,
                        pageId = pageSpec.pageId,
                        pageWidthPx = pageSpec.widthPx,
                        pageHeightPx = pageSpec.heightPx,
                        centerXOnPage = documentPoint.x - pageRect.left,
                        centerYOnPage = documentPoint.y - pageRect.top,
                    )
                }
            })
        }
        canvasLongPressDetectorRef[0] = canvasLongPressDetector

        fun dispatchCanvasLongPressEvent(event: MotionEvent) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) pasteMenuState = null
            if (event.isCanceledTermination() || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
                twoFingerScrollOnlyEnabledState.value || stylusPresenceTracker.stylusPresent || penHandStream.active ||
                event.pointerCount == 0 || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER
            ) {
                cancelCanvasLongPress()
                return
            }
            canvasLongPressDetector.onTouchEvent(event)
        }

        fun enterReading() {
            if (imageCropSession.draft != null) selectionUiController.clearSelectionUi()
            readingPageIndex = currentPageIndex
            pendingReadingFit = true
            setReadingMode(true)
            readingControlsVisible = false
        }
        // Shared by the toolbar and the sidebar.
        val importExportActions = rememberCanvasImportExportActions(
            uiState = CanvasImportExportUiState.from(
                currentPageIndex = currentPageIndex,
                pageCount = pageCount,
                pageLayoutProvider = { pageLayout },
                pdfImport = pdfImport,
                imageImport = imageImport,
                pdfExport = pdfExport,
                pdfImportLauncher = { mimeTypes -> pdfImportLauncher.launch(mimeTypes) },
                importPdfPages = importExportLaunchActions.onPdfPagesChosen,
                imageImportLauncher = { mimeTypes -> imageImportLauncher.launch(mimeTypes) },
                pdfExportController = pdfExportController,
                setPendingPdfExportOptions = { pendingPdfExportOptions = it },
                launchPdfExport = { exportFileName -> pdfExportLauncher.launch(exportFileName) },
                documentMutationBlocked = documentMutationBlocked,
                documentMutationBlockedMessage = documentMutationBlockedMessage,
                unableToResolveCurrentPageMessage = unableToResolveCurrentPageMessage,
                showToast = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
            ),
            onPdfImportOpened = { workspaceSidebarState?.close(SidebarCloseReason.OtherPanel) },
        )
    com.lavacrafter.notes.performance.MeasurementTrace.end()
    CanvasRouteSlots(
        modifier = Modifier
            .fillMaxSize()
            .then(if (applySystemBarsInsets) Modifier.windowInsetsPadding(WindowInsets.systemBars) else Modifier)
            .onGloballyPositioned { canvasLayerBoundsInRoot = it.boundsInRoot() },
        contentAlignment = Alignment.TopStart,
        surfaceLayer = {
            com.lavacrafter.notes.performance.MeasurementTrace.begin("p9b:cs-surface")
            val sceneSnapshot = sceneCoordinator.snapshot(
                com.lavacrafter.notes.canvas.scene.CanvasSceneInput(
                    noteId = noteId,
                    branchId = documentState.activeNoteBranchId,
                    drawingData = drawingData,
                    sceneContentRevision = documentState.sceneContentRevision,
                    layoutRevision = documentState.layoutRevision.toLong(),
                    canvasConfig = canvasConfig,
                    canvasDimensions = canvasDimensions,
                    pageLayout = pageLayout,
                    pageGapPx = canvasPageGapPx,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    imagePreviewOverride = imageCropDraft?.fullImage,
                    mathWidgets = mathController.currentMainNoteWidgets(),
                    noteContentFileStore = noteContentFileStore,
                    viewportTransform = viewportTransform,
                    viewportRect = viewportRect,
                    isInteracting = isTransforming,
                )
            )
            val surfaceLayerState = CanvasRouteLayerStateFactory.surface(
                sceneSnapshot = sceneSnapshot,
                mathState = mathState,
                mathRenderConfig = mathRenderConfig,
                loadVersion = loadVersion,
                appliedLoadVersion = appliedLoadVersion,
                useAndroidxInkBackend = useAndroidxInkBackend,
                inputRouteState = inputRouteState,
                selectedToolType = selectedToolTypeState.value,
                runtimeState = runtimeState,
                minimumReachableViewportScale = minCanvasScale,
                historyZoomGestureActive = historyZoomPresentationActive,
                toolbarBoundsPx = toolbarBoundsPx,
                sidebarToggleBoundsPx = sidebarToggleBounds,
                tabsBoundsPx = tabsBounds,
            )
            CanvasSurfaceLayer(
                modifier = drawingSurfaceModifier
                    .graphicsLayer { translationX = readingSwipeOffsetPx }
                    .automationTag(AutomationTags.canvasSurface),
                contentState = surfaceLayerState.content,
                mathState = surfaceLayerState.math,
                renderState = surfaceLayerState.render,
                callbacks = CanvasSurfaceCallbacks(
                    onAppliedLoadVersionChange = { appliedLoadVersion = it },
                    onRequestHistoryRedraw = { reason, immediate ->
                        val invalidationScope = when (reason) {
                            "surface-presentation-settle",
                            "history-viewport-prefetch" -> HistoryInvalidationScope.None
                            else -> HistoryInvalidationScope.Full
                        }
                        if (immediate) {
                            session.historyRedrawScheduler.flushNow(reason, invalidationScope)
                        } else {
                            session.historyRedrawScheduler.requestRedraw(reason, invalidationScope)
                        }
                    },
                    onPageBackgroundCanvasViewCreated = { pageBackgroundCanvasViewRef.value = it },
                    onPersistentLayerHostCreated = {
                        persistentLayerHostRef.value = it
                        it?.configureMeasurement(documentDemandOwnerId, measurementPaneId, documentState.materializedPageIds())
                    },
                    onHistoryStrokeIdsRendered = { renderedStrokeIds -> onHistoryStrokeIdsRendered(renderedStrokeIds) },
                    onMathOverlayViewCreated = { mathOverlayViewRef.value = it },
                    onDocumentContentViewCreated = { documentContentViewRef.value = it },
                    onMathOverlayTouchEvent = { event ->
                        if (modalUiVisible || documentMutationBlocked) {
                            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                                Log.d("CanvasInput", "route=math-overlay-blocked note=$noteId loading=$noteLoading pdfImport=${pdfImport.inFlight} modal=$modalUiVisible")
                            }
                            true
                        } else {
                            // Main-note embeds are visual-only outside lasso selection.
                            false
                        }
                    },
                    onHistoryCanvasViewCreated = {
                        historyCanvasViewRef.value = it
                    },
                    onLowLatencyHostCreated = { lowLatencyHostRef.value = it },
                    onInProgressViewCreated = { inkView ->
                        inProgressViewRef.value = inkView
                        inkView?.let(strokeSession::prepareStrokePrediction)
                    },
                    onLowLatencyHoverEvent = { event ->
                        stylusPresenceTracker.onMotionEvent(event)
                        val palmTrace = PalmInputDiagnostics.begin(
                            event = event,
                            stylusPresent = stylusPresenceTracker.stylusPresent,
                            navigationStateBefore = touchNavigationController.navigationState(),
                            isSamsungSpenLike = ::isSamsungSpenLike,
                        )
                        try {
                            lowLatencyTouchDispatcher.onStylusPresenceChanged()
                            if (stylusPresenceTracker.stylusPresent) cancelCanvasLongPress()
                            if (
                                stylusPresenceTracker.stylusPresent &&
                                canvasInputOwnership.activeOwner() == CanvasInputOwner.FastScroll
                            ) {
                                finishFastScrollInteraction(reason = "fast_scroll_stylus_hover_interrupt")
                            }
                        } finally {
                            PalmInputDiagnostics.finish(
                                trace = palmTrace,
                                navigationStateAfter = touchNavigationController.navigationState(),
                            )
                        }
                    },
                    onLowLatencyTouchDeclined = stylusPresenceTracker::onStreamDeclined,
                    onLowLatencyTouchEvent = lowLatencyTouch@ { inkView, rawEvent ->
                        // Touching the page closes an open tool panel and still draws: the panel does not take
                        // focus, so this down reaches the canvas. Close it here, synchronously, without consuming
                        // the event or changing the tool; deferring it to an effect could reset the stroke it starts.
                        if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                            toolbarRouteBindings.dismissPanelsOnPaperTouch(workspaceSidebarState)
                        }
                        if (!documentMutationBlocked && shouldDirectDispatchActiveStylusMove(
                                activeStylusStroke = inputRouteState.activeStylusStroke,
                                isMove = rawEvent.actionMasked == MotionEvent.ACTION_MOVE,
                                diagnosticsEnabled = LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED,
                            )
                        ) {
                            return@lowLatencyTouch lowLatencyTouchDispatcher.onTouch(inkView, rawEvent)
                        }
                        // Keep one stable full-screen input target for every tool. The ink host
                        // receives the stream first and dispatches it to lasso or ink below.
                        // Switching Android input targets here used to lose the first physical
                        // S Pen stream after leaving lasso even when all Kotlin state was reset.
                        stylusPresenceTracker.onMotionEvent(rawEvent)
                        penHandStream.onEvent(
                            rawEvent,
                            besideAnotherPage = besideAnotherPageState.value,
                            ofPen = StylusInputPolicy.isStylusLike(rawEvent, rawEvent.actionIndex, ::isSamsungSpenLike),
                        )
                        val palmTrace = PalmInputDiagnostics.begin(
                            event = rawEvent,
                            stylusPresent = stylusPresenceTracker.stylusPresent,
                            navigationStateBefore = touchNavigationController.navigationState(),
                            isSamsungSpenLike = ::isSamsungSpenLike,
                        )
                        try {
                        lowLatencyTouchDispatcher.onStylusPresenceChanged()
                        dispatchCanvasLongPressEvent(rawEvent)
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                            Log.d(
                                LONG_NOTE_INK_EXPERIMENT_TAG,
                                "workspaceInput: stage=canvasRoute phase=enter note=$noteId " +
                                    "chromeIdentity=$workspaceChromeIdentity paneBounds=$workspacePaneBounds " +
                                    "tool=${selectedToolTypeState.value} palmRejection=${palmRejectionEnabledState.value} " +
                                    "modal=$modalUiVisible mutationBlocked=$documentMutationBlocked " +
                                    WorkspaceInputTrace.eventSummary(rawEvent),
                            )
                        }
                        if (documentMutationBlocked) {
                            if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                                Log.d("CanvasInput", "route=document-blocked note=$noteId loading=$noteLoading pdfImport=${pdfImport.inFlight}")
                                if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                                    Log.d(
                                        LONG_NOTE_INK_EXPERIMENT_TAG,
                                        "workspaceInput: stage=canvasRoute decision=document-blocked handled=true " +
                                            WorkspaceInputTrace.eventSummary(rawEvent),
                                    )
                                }
                            }
                            true
                        } else {
                        val motionAction = when {
                            rawEvent.isCanceledTermination() -> CanvasPointerAction.Cancel
                            else -> when (rawEvent.actionMasked) {
                            MotionEvent.ACTION_DOWN -> CanvasPointerAction.Down
                            MotionEvent.ACTION_MOVE -> CanvasPointerAction.Move
                            MotionEvent.ACTION_UP,
                            MotionEvent.ACTION_POINTER_UP -> CanvasPointerAction.Up
                            else -> CanvasPointerAction.Other
                            }
                        }
                        val pointerIndex = rawEvent.actionIndex
                        val isStylusOrEraser = pointerIndex >= 0 && (
                            rawEvent.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS ||
                                rawEvent.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_ERASER ||
                                rawEvent.isFromSource(android.view.InputDevice.SOURCE_STYLUS) ||
                                isSamsungSpenLike(rawEvent)
                        )
                        val isTouchPointer = pointerIndex >= 0 &&
                            rawEvent.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_FINGER
                        val fastScrollAccepted = canvasInputOwnership.activeOwner() == CanvasInputOwner.FastScroll &&
                            canvasFastScrollInteraction.admission() == FastScrollAdmission.Accepted
                        val fastScrollContactRejected = !isStylusOrEraser && palmRejectionEnabledState.value &&
                            (motionAction == CanvasPointerAction.Down || canvasInputOwnership.activeOwner() == CanvasInputOwner.FastScroll) &&
                            fastScrollContactRequiresPalmVeto(
                                action = motionAction,
                                contactAccepted = fastScrollAccepted,
                                palmIntentRejected = !fastScrollAccepted && fastScrollPalmIntent.observe(rawEvent, isSamsungSpenLike = ::isSamsungSpenLike),
                                multiContact = canvasInputOwnership.activeOwner() == CanvasInputOwner.FastScroll && rawEvent.pointerCount > 1,
                            )
                        val navigationPalmLikeTouch = palmRejectionEnabledState.value && when {
                            fastScrollAccepted -> false
                            !touchNavigationController.hasAcceptedContact() ->
                                accidentalTouchConfiguration.palmInputConfiguration?.let {
                                    PalmInputPolicy.eventHasPalmTouch(rawEvent, ::isSamsungSpenLike, it)
                                } == true
                            rawEvent.actionMasked == MotionEvent.ACTION_POINTER_DOWN ->
                                accidentalTouchConfiguration.palmInputConfiguration?.let {
                                    PalmInputPolicy.isPalmLike(rawEvent, rawEvent.actionIndex, ::isSamsungSpenLike, it)
                                } == true
                            else -> false
                        }
                        val isPalmLikeTouch = fastScrollContactRejected ||
                            navigationPalmLikeTouch
                        if (isPalmLikeTouch) cancelCanvasLongPress()
                        // The pen may be on the page beside this one, where the tracker of this canvas does not see it.
                        val contactMeant = isStylusOrEraser || !isPalmLikeTouch && !WindowStylusSignals.pen.ownsFinger(rawEvent.eventTime)
                        val fingersSuppressed = stylusPresenceTracker.stylusPresent || penHandStream.active
                        // Also a later contact: the pen can come down in the stream of a hand that lies there already.
                        val contactAccepted = (isStylusOrEraser || contactMeant && !fingersSuppressed) &&
                            (rawEvent.actionMasked == MotionEvent.ACTION_DOWN || rawEvent.actionMasked == MotionEvent.ACTION_POINTER_DOWN)
                        imageCropSession.draft?.let { draft ->
                            cancelCanvasLongPress()
                            if (contactAccepted) onDocumentInteractionStart()
                            val pageRect = viewportController.currentPageLayout()?.pageRect(draft.before.pageIndex)
                            return@lowLatencyTouch imageCropInput.onTouch(
                                event = rawEvent,
                                screenToPage = { point ->
                                    viewportTransform.screenToDocument(point) - Offset(pageRect?.left ?: 0f, pageRect?.top ?: 0f)
                                },
                                touchRadiusOnPage = selectionHandleTouchRadiusPx / currentCanvasScale(),
                                inputAllowed = !isPalmLikeTouch && (isStylusOrEraser || !fingersSuppressed),
                                navigate = { event -> lowLatencyTouchDispatcher.onTouch(inkView, event) },
                                stylusInput = isStylusOrEraser,
                            )
                        }
                        if (selectedToolTypeState.value == ToolType.LASSO && isStylusOrEraser) {
                            if (contactAccepted) onDocumentInteractionStart()
                            val handled = selectionOverlayController.handleTouchEvent(
                                CanvasSelectionOverlayTouchInput(
                                    event = rawEvent,
                                    selectedToolIsLasso = true,
                                    palmRejectionEnabled = palmRejectionEnabledState.value,
                                    isSamsungSpenLike = ::isSamsungSpenLike,
                                    currentScale = currentCanvasScale(),
                                    screenToDocument = { point -> viewportTransform.screenToDocument(point) },
                                    selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                                    isPalmLikeTouch = isPalmLikeTouch,
                                ),
                            )
                            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                                Log.d(
                                    LONG_NOTE_INK_EXPERIMENT_TAG,
                                    "workspaceInput: stage=canvasRoute decision=lasso handled=$handled " +
                                        WorkspaceInputTrace.eventSummary(rawEvent),
                                )
                            }
                            return@lowLatencyTouch handled
                        }
                        val action = if (
                            rawEvent.actionMasked == MotionEvent.ACTION_POINTER_DOWN && isStylusOrEraser
                        ) {
                            CanvasPointerAction.Down
                        } else {
                            motionAction
                        }
                        if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) viewportController.cancelFling()
                        val fastScrollGutterHit = action == CanvasPointerAction.Down &&
                            !twoFingerScrollOnlyEnabledState.value &&
                            !fingersSuppressed &&
                            fastScrollState.interactive &&
                            isTouchPointer &&
                            !isPalmLikeTouch &&
                            fastScrollTrack.containsThumb(Offset(rawEvent.x, rawEvent.y), scrollProgress)
                        if (
                            rawEvent.actionMasked == MotionEvent.ACTION_POINTER_DOWN &&
                                isStylusOrEraser &&
                                canvasInputOwnership.activeOwner() == CanvasInputOwner.FastScroll
                        ) {
                            finishFastScrollInteraction(reason = "fast_scroll_stylus_interrupt")
                        }
                        val previousInputOwner = canvasInputOwnership.activeOwner()
                        val inputOwner = canvasInputOwnership.route(
                            action = action,
                            pointerId = rawEvent.getPointerId(pointerIndex),
                            isStylusOrEraser = isStylusOrEraser,
                            isFastScrollGutterHit = fastScrollGutterHit,
                            fastScrollInteractive = fastScrollState.interactive && !twoFingerScrollOnlyEnabledState.value,
                            mathOwnsDown = false,
                            isPalmLikeTouch = isPalmLikeTouch,
                        )
                        if (BuildConfig.DEBUG && action == CanvasPointerAction.Down) {
                            com.lavacrafter.notes.canvas.ui.CanvasFastScrollDebugDiagnostics.publishDown(
                                com.lavacrafter.notes.canvas.ui.CanvasFastScrollDownDebugSnapshot(
                                    noteId = noteId, x = rawEvent.x, y = rawEvent.y,
                                    thumbHit = fastScrollTrack.containsThumb(Offset(rawEvent.x, rawEvent.y), scrollProgress),
                                    interactive = fastScrollState.interactive,
                                    twoFingerOnly = twoFingerScrollOnlyEnabledState.value,
                                    stylus = isStylusOrEraser, palm = isPalmLikeTouch,
                                    owner = inputOwner.name, observedUptimeMs = SystemClock.elapsedRealtime(),
                                )
                            )
                        }
                        if (ProfileCanvasAutomationBridge.enabled) profileLastInputObservation.set(mapOf(
                            "rawX" to rawEvent.x, "rawY" to rawEvent.y, "action" to action.name,
                            "fastScrollGutterHit" to fastScrollGutterHit, "owner" to inputOwner.name,
                        ))
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                            Log.d(
                                LONG_NOTE_INK_EXPERIMENT_TAG,
                                "workspaceInput: stage=canvasOwner previous=$previousInputOwner owner=$inputOwner " +
                                    "stylus=$isStylusOrEraser palm=$isPalmLikeTouch fastScrollHit=$fastScrollGutterHit " +
                                    WorkspaceInputTrace.eventSummary(rawEvent),
                            )
                        }
                        if (inputOwner == CanvasInputOwner.Palm && previousInputOwner == CanvasInputOwner.FastScroll) {
                            finishFastScrollInteraction(reason = "fast_scroll_palm_ownership_change")
                            // Keep rejection latched even if the scrollbar's primary pointer
                            // lifts before the rest of the hand.
                            touchNavigationController.cancelTouchNavigation(suppressUntilAllPointersUp = true)
                        }
                        if (inputOwner == CanvasInputOwner.FastScroll) {
                            val track = fastScrollTrack
                            val updateFastScrollProgress: (Float) -> Unit = { progress ->
                                fastScrollState.applyProgress(
                                    progress = progress,
                                    currentScale = currentScale,
                                    viewportWidth = maxWidth,
                                    viewportHeight = maxHeight,
                                    toolbarHeightPx = toolbarHeightPx,
                                    canvasTopGapPx = canvasTopGapPx,
                                    viewportController = viewportController,
                                    applyViewportPosition = { position -> canvasUiState.updateViewport(position) },
                                )
                            }
                            when (action) {
                                CanvasPointerAction.Down -> {
                                    canvasFastScrollInteraction.start(
                                        pointerId = rawEvent.getPointerId(pointerIndex),
                                        position = Offset(rawEvent.x, rawEvent.y),
                                        track = track,
                                        currentProgress = scrollProgress,
                                    )?.let {
                                        if (canvasFastScrollInteraction.admission() == FastScrollAdmission.Accepted) {
                                            persistentLayerHostRef.value?.dispatchFastScrollInteractionStarted()
                                        }
                                        cancelCanvasLongPress()
                                        Log.d("CanvasInput", "route=fast-scroll note=$noteId")
                                        Unit
                                    }
                                }

                                CanvasPointerAction.Move -> {
                                    canvasFastScrollInteraction.activePointerId()?.let { activePointerId ->
                                        val activePointerIndex = rawEvent.findPointerIndex(activePointerId)
                                        if (activePointerIndex >= 0) {
                                            val admissionBeforeMove = canvasFastScrollInteraction.admission()
                                            canvasFastScrollInteraction.move(
                                                pointerId = activePointerId,
                                                position = Offset(rawEvent.getX(activePointerIndex), rawEvent.getY(activePointerIndex)),
                                                track = track,
                                                eventTime = rawEvent.eventTime,
                                                contactConfirmed = !palmRejectionEnabledState.value ||
                                                    fastScrollPalmIntent.canNavigate(rawEvent.eventTime),
                                            )?.let { progress ->
                                                if (!fastScrollState.dragging) {
                                                    if (admissionBeforeMove != FastScrollAdmission.Accepted) {
                                                        persistentLayerHostRef.value?.dispatchFastScrollInteractionStarted()
                                                    }
                                                    viewportController.markUserViewportInteraction()
                                                    fastScrollState.onDragStateChange(
                                                        dragging = true,
                                                        cancelViewportFling = viewportController::cancelFling,
                                                        setHistoryCanvasInteracting = ::setHistoryCanvasInteracting,
                                                    )
                                                    historyCanvasViewRef.value?.setHistoryFastScrollContactActive(true)
                                                }
                                                updateFastScrollProgress(progress)
                                            }
                                        }
                                    }
                                }

                                CanvasPointerAction.Up,
                                CanvasPointerAction.Cancel -> {
                                    val pointerId = if (action == CanvasPointerAction.Cancel) null else rawEvent.getPointerId(pointerIndex)
                                    // Apply the accepted owner's final position before publishing stop.
                                    // A pending/rejected contact cannot gain admission on release.
                                    if (canvasFastScrollInteraction.admission() == FastScrollAdmission.Accepted &&
                                        (pointerId == null || pointerId == canvasFastScrollInteraction.activePointerId())) {
                                        canvasFastScrollInteraction.activePointerId()?.let { id ->
                                            val index = rawEvent.findPointerIndex(id)
                                            // Compose can synthesize a coordinate-less CANCEL (unknown
                                            // tool/source at 0,0). It ends the accepted stream, but is
                                            // not a new thumb position; retain its last real MOVE.
                                            if (index >= 0 && rawEvent.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER) canvasFastScrollInteraction.move(
                                                id, Offset(rawEvent.getX(index), rawEvent.getY(index)), fastScrollTrack,
                                                rawEvent.eventTime,
                                            )?.let(updateFastScrollProgress)
                                        }
                                    }
                                    finishFastScrollInteraction(
                                        pointerId = pointerId,
                                        reason = if (action == CanvasPointerAction.Up) {
                                            "fast_scroll_release"
                                        } else {
                                            "fast_scroll_cancel"
                                        },
                                    )
                                }

                                CanvasPointerAction.Other -> Unit
                            }
                            true
                        } else if (inputOwner == CanvasInputOwner.Palm) {
                            // Deliver vetoes to an existing navigation transaction. A rejected
                            // scrollbar stream must not start navigating on a later pointer down.
                            if (touchNavigationController.hasTouchNavigationStream() ||
                                rawEvent.actionMasked == MotionEvent.ACTION_DOWN
                            ) lowLatencyTouchDispatcher.onTouch(inkView, rawEvent)
                            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                                Log.d(
                                    LONG_NOTE_INK_EXPERIMENT_TAG,
                                    "workspaceInput: stage=canvasRoute decision=palm handled=true " +
                                        WorkspaceInputTrace.eventSummary(rawEvent),
                                )
                            }
                            true
                        } else {
                            val handled = lowLatencyTouchDispatcher.onTouch(inkView, rawEvent)
                            if (contactAccepted) onDocumentInteractionStart()
                            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(rawEvent)) {
                                Log.d(
                                    LONG_NOTE_INK_EXPERIMENT_TAG,
                                    "workspaceInput: stage=canvasRoute decision=dispatcher handled=$handled " +
                                        WorkspaceInputTrace.eventSummary(rawEvent),
                                )
                            }
                            handled
                        }
                        }
                        } finally {
                            penHandStream.afterEvent(rawEvent)
                            PalmInputDiagnostics.finish(
                                trace = palmTrace,
                                navigationStateAfter = touchNavigationController.navigationState(),
                            )
                        }
                    },
                    onFinishedInkStrokes = { inkView, strokes ->
                        strokeSession.commitAndDrainFinishedSdkStrokes(inkView, strokes)
                    },
                    onDrainFinishedInkCleanupQueue = ::drainFinishedInkCleanupQueue,
                    onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
                    selectionOverlayLongPressDetectorFactory = { ctx ->
                        null
                    },
                    onSelectionOverlayTouchEvent = { event ->
                        if (selectedToolTypeState.value == ToolType.LASSO) {
                            dispatchCanvasLongPressEvent(event)
                        }
                        val stylusLike = event.isFromSource(InputDevice.SOURCE_STYLUS) ||
                            isSamsungSpenLike(event) ||
                            (0 until event.pointerCount).any { pointerIndex ->
                                event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS ||
                                    event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_ERASER
                            }
                        if (stylusLike) {
                            selectionOverlayController.handleTouchEvent(
                                CanvasSelectionOverlayTouchInput(
                                    event = event,
                                    selectedToolIsLasso = selectedToolTypeState.value == ToolType.LASSO,
                                    palmRejectionEnabled = palmRejectionEnabledState.value,
                                    isSamsungSpenLike = ::isSamsungSpenLike,
                                    currentScale = currentCanvasScale(),
                                    screenToDocument = { point -> viewportTransform.screenToDocument(point) },
                                    selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                                    isPalmLikeTouch = accidentalTouchConfiguration.palmInputConfiguration?.let {
                                        PalmInputPolicy.eventHasPalmTouch(event, ::isSamsungSpenLike, it)
                                    } == true,
                                ),
                            )
                        } else {
                            inProgressViewRef.value?.let { inkView ->
                                lowLatencyTouchDispatcher.onTouch(inkView, event)
                            } ?: true
                        }
                    },
                    onSelectionOverlayLongPressDetectorCreated = { detector ->
                        selectionOverlayController.setSelectionOverlayLongPressDetector(detector)
                    },
                    onSelectionOverlayViewCreated = { selectionOverlayViewRef.value = it },
                ),
            )
            com.lavacrafter.notes.performance.MeasurementTrace.end()
        },
        overlayLayer = {
            com.lavacrafter.notes.performance.MeasurementTrace.begin("p9b:cs-overlay")
            UnreadablePagePlaceholders(
                failedPageIds = documentState.failedPageIds,
                pageLayout = pageLayout,
                viewportTransform = viewportTransform,
                // Slides with the reading page during a swipe or page turn, like the surface.
                offsetXPx = { readingSwipeOffsetPx },
            )
            CanvasOverlayLayer(
                state = CanvasRouteLayerStateFactory.overlay(
                    pageLayout = pageLayout,
                    pageCount = pageCount,
                    bottomEdgePageCreationProgress = bottomEdgePageCreationProgress(),
                    viewportTransform = viewportTransform,
                    viewportScale = viewportScale,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    inputRouteState = inputRouteState,
                    eraserSize = toolbarRouteBindings.eraserSize,
                    selectionMenuVisible = selectionMenuVisible,
                    selectionMenuAnchor = selectionMenuAnchor,
                    selectedImageObjectId = selectedImageObjectId,
                    fastScrollVisible = fastScrollState.visible && !twoFingerScrollOnlyEnabled,
                    scrollProgress = scrollProgress,
                    fastScrollDocumentHeightPx = fastScrollDocumentHeightPx,
                    fastScrollVisibleDocumentHeightPx = visibleDocumentHeightPx,
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    canvasPageGapPx = canvasPageGapPx,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    mathWidgets = mathController.currentMainNoteWidgets(),
                    mathRenderConfig = mathRenderConfig,
                    noteBranches = documentState.noteBranches.toList(),
                    activeNoteBranchId = documentState.activeNoteBranchId,
                    branchActionInFlight = branchActionInFlight,
                    pageActionInFlight = pageActions.inFlight,
                    pageDefaults = pageDefaultsState.defaults,
                    noteContentFileStore = noteContentFileStore,
                    loadedPageIds = documentState.materializedPageIds(),
                    isPageLoaded = documentState::isPageMaterialized,
                    pageReader = contentRepository,
                    mathRefreshToken = mathRefreshToken,
                ),
                tabsBoundsPx = tabsBounds,
                fastScrollTopPx = fastScrollTopPx,
                pasteMenuState = pasteMenuState,
                onPasteFromContextMenu = {
                    val request = pasteMenuState ?: return@CanvasOverlayLayer
                    pasteMenuState = null
                    pasteAt(
                        entry = "context_menu",
                        pageId = request.pageId,
                        anchorOnPage = Offset(request.centerXOnPage, request.centerYOnPage),
                        onImageImported = { imageObject ->
                            com.lavacrafter.notes.canvas.activateImportedImageInteraction(
                                imageObject = imageObject,
                                selectTool = ::selectCanvasTool,
                                selectImageObject = { selectionUiController.selectImageObject(it, showMenu = true) },
                            )
                            Toast.makeText(context, imagePastedMessage, Toast.LENGTH_SHORT).show()
                        },
                        onImageError = { errorMessage -> imageImport.errorMessage = errorMessage },
                    )
                },
                onDismissPasteMenu = { pasteMenuState = null },
                imageCropActive = imageCropDraft != null,
                onCropImage = selectedImageObjectId?.let {
                    {
                        pasteMenuState = null
                        cancelCanvasLongPress()
                        imageCropInput.reset()
                        selectionUiController.beginImageCrop()
                        Unit
                    }
                },
                onCompleteImageCrop = {
                    imageCropInput.reset()
                    selectionUiController.finishImageCrop(commit = true)
                },
                onCancelImageCrop = {
                    imageCropInput.reset()
                    selectionUiController.finishImageCrop(commit = false)
                },
                onCutSelection = {
                    if (imageCropSession.draft != null) return@CanvasOverlayLayer
                    val selectedImage = imageSelectionController.selectedImageObject(selectedImageObjectId)
                    if (selectedImage != null) {
                        launchImageCopy(selectedImage) { clipboardImage ->
                            retainImageClipboard(clipboardImage)
                            selectionUiController.deleteSelection(selectedImage.id, keepClipboard = true)
                        }
                    } else {
                        supersedeImageCopy()
                        if (selectionUiController.copySelection(selectedImageObjectId, inkBackend::toStrokeData)) {
                            markAppClipboardCopied()
                            selectionUiController.deleteSelection(selectedImageObjectId, keepClipboard = true)
                        }
                    }
                },
                onCopySelection = {
                    if (imageCropSession.draft != null) return@CanvasOverlayLayer
                    val selectedImage = imageSelectionController.selectedImageObject(selectedImageObjectId)
                    if (selectedImage != null) {
                        launchImageCopy(selectedImage) { clipboardImage ->
                            retainImageClipboard(clipboardImage)
                            selectionUiController.openSelectionMenu()
                        }
                    } else {
                        supersedeImageCopy()
                        if (selectionUiController.copySelection(selectedImageObjectId, inkBackend::toStrokeData)) markAppClipboardCopied()
                        selectionUiController.openSelectionMenu()
                    }
                },
                onPasteSelection = {
                    if (imageCropSession.draft != null) return@CanvasOverlayLayer
                    // Resolve the target now: a cut still writing will clear the selection before the paste runs.
                    val bounds = selectionController.selectionBounds ?: return@CanvasOverlayLayer
                    val anchorDocument = Offset(
                        bounds.centerX + with(density) { 24.dp.toPx() } / viewportTransform.safeScale,
                        bounds.centerY + with(density) { 24.dp.toPx() } / viewportTransform.safeScale,
                    )
                    val targetPage = pageLayout?.pageSpecForCanvasPoint(anchorDocument.x, anchorDocument.y)
                        ?: return@CanvasOverlayLayer
                    val targetRect = pageLayout.pageRect(targetPage)
                    pasteAt(
                        entry = "selection_menu",
                        pageId = targetPage.pageId,
                        anchorOnPage = Offset(anchorDocument.x - targetRect.left, anchorDocument.y - targetRect.top),
                        onImageImported = { image -> selectionUiController.selectImageObject(image, showMenu = true) },
                        onImageError = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
                    )
                },
                // A pending image copy counts as a candidate: the paste waits for it. Both
                // Paste buttons (selection menu and long-press menu) use this one value.
                pasteEnabled = pendingImageCopy != null || currentPasteCandidate() != null,
                onDeleteSelection = {
                    selectionUiController.deleteSelection(
                        selectedImageObjectId = selectedImageObjectId,
                        keepClipboard = false,
                    )
                },
                onOpenSelectedMathEmbedSource = selectedMathEmbedIdForMenu?.let { embedId ->
                    { openMathWorkspaceFromCanvas(editingEmbedId = embedId) }
                },
                onPageSelected = { index ->
                    if (imageCropSession.draft != null) {
                        selectionUiController.clearSelectionUi()
                        imageCropInput.reset()
                    }
                    viewportController.markUserViewportInteraction()
                    fastScrollState.applyPageSelection(
                        pageIndex = index,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                        viewportController = viewportController,
                        applyViewportPosition = { position -> canvasUiState.updateViewport(position) },
                    )
                },
                onInsertPageAfter = { _, pageIndex ->
                    pageActions.insertPageAfter(pageIndex)
                },
                onDuplicatePage = { pageId, pageIndex ->
                    pageActions.duplicatePage(pageId, pageIndex)
                },
                onDeletePage = { pageId ->
                    pageActions.deletePage(pageId)
                },
                onMovePage = pageActions::movePage,
                onUpdatePageDefaults = { defaults ->
                    pageActions.updatePageDefaults(defaults)
                },
                onSwitchNoteBranch = { branchId ->
                    launchBranchAction {
                        selectionUiController.clearSelectionUi()
                        resetLassoState()
                        val result = session.noteBranchController.switchTo(branchId)
                        if (result != null) {
                            selectionMenuVisible = false
                            selectedImageObjectId = null
                            clearFinishedStrokeHandoff()
                            loadVersion += 1
                        }
                    }
                },
                onRenameNoteBranch = { branchId, name ->
                    launchBranchAction {
                        session.noteBranchController.rename(branchId, name)
                        clearFinishedStrokeHandoff()
                        loadVersion += 1
                    }
                },
                onDuplicateNoteBranch = { branchId, name ->
                    launchBranchAction {
                        selectionUiController.clearSelectionUi()
                        resetLassoState()
                        session.noteBranchController.duplicate(branchId, name)
                        selectionMenuVisible = false
                        selectedImageObjectId = null
                        clearFinishedStrokeHandoff()
                        loadVersion += 1
                    }
                },
                onDeleteNoteBranch = { branchId ->
                    launchBranchAction {
                        val deletingActiveBranch = branchId == documentState.activeNoteBranchId
                        if (deletingActiveBranch) {
                            selectionUiController.clearSelectionUi()
                            resetLassoState()
                        }
                        val result = session.noteBranchController.delete(branchId)
                        if (result != null) {
                            if (deletingActiveBranch) {
                                selectionMenuVisible = false
                                selectedImageObjectId = null
                            }
                            clearFinishedStrokeHandoff()
                            loadVersion += 1
                        }
                    }
                },
                onCreateNoteBranchFromCurrent = { name ->
                    launchBranchAction {
                        selectionUiController.clearSelectionUi()
                        resetLassoState()
                        session.noteBranchController.createAndSwitchTo(name)
                        selectionMenuVisible = false
                        selectedImageObjectId = null
                        clearFinishedStrokeHandoff()
                        loadVersion += 1
                    }
                },
                onCreateEmptyNoteBranch = { name ->
                    launchBranchAction {
                        selectionUiController.clearSelectionUi()
                        resetLassoState()
                        session.noteBranchController.createEmptyAndSwitchTo(name)
                        selectionMenuVisible = false
                        selectedImageObjectId = null
                        clearFinishedStrokeHandoff()
                        loadVersion += 1
                    }
                },
                notesContent = notesSidebarContent,
                tasksContent = tasksSidebarContent,
                sidebarNote = sidebarNote,
                noteActions = com.lavacrafter.notes.canvas.ui.CanvasNoteActions(
                    onImportImage = importExportActions.onImportImage,
                    onOpenPdfImport = importExportActions.onOpenPdfImport,
                    onNavigateToMathPage = { openMathWorkspaceFromCanvas() },
                    onOpenPdfExport = importExportActions.onOpenPdfExport,
                    onEnterReading = ::enterReading,
                    onRename = onRenameNote,
                    imageImportInFlight = imageImport.inFlight,
                    pdfImportInFlight = pdfImport.inFlight,
                    pdfExportInFlight = pdfExport.inFlight,
                ),
                readingModeActive = readingMode,
                workspaceSidebarState = workspaceSidebarState,
                onWorkspaceSidebarContent = onWorkspaceSidebarContent,
            )
            if (readingMode) {
                val readingMinFlingVelocity = with(density) { READING_MIN_FLING_DP_PER_SECOND.dp.toPx() }
                val readingGestureCallbacks = object : ReadingGestureCallbacks {
                    override fun onInteraction() {
                        recordReadingInteraction()
                        completeReadingPageTurn()
                    }

                    override fun onTransform(centroid: Offset, pan: Offset, zoom: Float): Float {
                        if (!readingTransformContactActive) {
                            readingTransformContactActive = true
                            beginViewportTouchInteraction()
                        }
                        val layout = pageLayout ?: return 0f
                        val spec = layout.pageSpec(readingPageIndex) ?: return 0f
                        val rect = layout.pageRect(spec)
                        val transform = ReadingViewportPolicy.transform(
                            pageId = spec.pageId,
                            bounds = ReadingPageBounds(rect.left.toDouble(), rect.top.toDouble(), rect.right.toDouble(), rect.bottom.toDouble()),
                            currentScale = currentCanvasScale(),
                            currentOriginX = preciseScreenOriginDocumentX,
                            currentOriginY = preciseScreenOriginDocumentY,
                            viewportWidthPx = maxWidth,
                            viewportHeightPx = maxHeight,
                            centroidX = centroid.x,
                            centroidY = centroid.y,
                            panX = pan.x,
                            panY = pan.y,
                            zoomFactor = zoom,
                        )
                        val viewport = transform.viewport
                        val moved = viewport.scale != currentCanvasScale() ||
                            viewport.originX != preciseScreenOriginDocumentX ||
                            viewport.originY != preciseScreenOriginDocumentY
                        if (moved) {
                            readingViewports[spec.pageId] = viewport
                            onReadingViewportChanged(viewport)
                            canvasUiState.updateViewport(PreciseViewportPosition(viewport.scale, viewport.originX, viewport.originY))
                        }
                        return transform.unconsumedPanX
                    }

                    override fun onSwipe(rawOffsetPx: Float) {
                        readingSwipeOffsetPx = ReadingViewportPolicy.swipeOffset(
                            rawOffsetPx = rawOffsetPx,
                            hasPrevious = readingPageIndex > 0,
                            hasNext = readingPageIndex + 1 < pageCount,
                        )
                    }

                    override fun onSwipeEnd(rawOffsetPx: Float, velocityPxPerSecond: Float) {
                        turnReadingPage(
                            ReadingViewportPolicy.swipePageDelta(
                                offsetPx = rawOffsetPx,
                                velocityPxPerSecond = velocityPxPerSecond,
                                viewportWidthPx = maxWidth,
                                minFlingVelocityPxPerSecond = readingMinFlingVelocity,
                                hasPrevious = readingPageIndex > 0,
                                hasNext = readingPageIndex + 1 < pageCount,
                            )
                        )
                    }

                    override fun onSwipeCancel() = springBackReadingPage()

                    override fun onSideTap(zone: Int) {
                        val target = readingPageIndex + zone
                        if (target in 0 until pageCount) turnReadingPage(zone) else showReadingBoundaryToast(target)
                    }

                    override fun onCenterTap() {
                        readingControlsVisible = !readingControlsVisible
                    }

                    override fun onCenterDoubleTap() {
                        showReadingPage(readingPageIndex, forceFit = true)
                    }
                }
                val currentReadingGestureCallbacks = rememberUpdatedState(readingGestureCallbacks)
                val readingPagePosition = stringResource(R.string.canvas_reading_page_indicator, readingPageIndex + 1, pageCount)
                val readingControlsToggleLabel = stringResource(
                    if (readingControlsVisible) R.string.canvas_reading_hide_controls else R.string.canvas_reading_show_controls,
                )
                val readingPreviousPageLabel = stringResource(R.string.canvas_reading_previous_page)
                val readingNextPageLabel = stringResource(R.string.canvas_reading_next_page)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .automationTag(AutomationTags.readingSurface)
                        // The page indicator is hidden with the controls; the surface always tells the position.
                        // Taps and swipes are not discoverable to accessibility services, so the surface also
                        // offers the controls toggle and the page turns as semantics actions.
                        .semantics {
                            stateDescription = readingPagePosition
                            onClick(label = readingControlsToggleLabel) {
                                readingGestureCallbacks.onInteraction()
                                readingGestureCallbacks.onCenterTap()
                                true
                            }
                            customActions = buildList {
                                if (readingPageIndex > 0) {
                                    add(
                                        CustomAccessibilityAction(readingPreviousPageLabel) {
                                            readingGestureCallbacks.onInteraction()
                                            readingGestureCallbacks.onSideTap(-1)
                                            true
                                        },
                                    )
                                }
                                if (readingPageIndex + 1 < pageCount) {
                                    add(
                                        CustomAccessibilityAction(readingNextPageLabel) {
                                            readingGestureCallbacks.onInteraction()
                                            readingGestureCallbacks.onSideTap(1)
                                            true
                                        },
                                    )
                                }
                            }
                        }
                        .pointerInput(noteId) {
                            try {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Final)
                                    } while (event.changes.any { it.pressed })
                                    finishReadingViewportInteraction()
                                }
                            } finally {
                                finishReadingViewportInteraction()
                            }
                        }
                        .readingGestures(noteId) { currentReadingGestureCallbacks.value },
                ) {
                    // Covers everything but the reading page, so the pages above and below stay out of view.
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val layout = pageLayout
                        val spec = layout?.pageSpec(readingPageIndex)
                        if (layout == null || spec == null) {
                            drawRect(CANVAS_DESK_COLOR)
                            return@Canvas
                        }
                        val scale = routeViewportState.scale.toDouble()
                        val left = ((layout.pageLeft(spec).toDouble() - routeViewportState.preciseScreenOriginDocumentX) * scale)
                            .toFloat() + readingSwipeOffsetPx
                        val top = ((spec.topPx.toDouble() - routeViewportState.preciseScreenOriginDocumentY) * scale).toFloat()
                        clipRect(
                            left = left,
                            top = top,
                            right = left + (spec.widthPx * scale).toFloat(),
                            bottom = top + (spec.heightPx * scale).toFloat(),
                            clipOp = ClipOp.Difference,
                        ) {
                            drawRect(CANVAS_DESK_COLOR)
                        }
                    }
                    ReadingModeControls(
                        visible = readingControlsVisible,
                        pageIndex = readingPageIndex,
                        pageCount = pageCount,
                        screenOnStatus = readingScreenOnStatus,
                        onExit = {
                            recordReadingInteraction()
                            setReadingMode(false)
                        },
                        onFit = {
                            recordReadingInteraction()
                            showReadingPage(readingPageIndex, forceFit = true)
                        },
                        onJumpToPage = { index ->
                            recordReadingInteraction()
                            completeReadingPageTurn()
                            showReadingPage(index)
                        },
                        onInteraction = ::recordReadingInteraction,
                        onSliderHeldChanged = { readingSliderHeld = it },
                    )
                }
            }
            com.lavacrafter.notes.performance.MeasurementTrace.end()
        },
        chromeLayer = {
            com.lavacrafter.notes.performance.MeasurementTrace.begin("p9b:cs-chrome")
            if ((!showWorkspaceChrome && !hostWorkspaceChrome) || toolbarConfig == null) {
                // Every path after begin must end the section (MeasurementTrace.begin KDoc).
                com.lavacrafter.notes.performance.MeasurementTrace.end()
                return@CanvasRouteSlots
            }
            val toolbarActions = rememberCanvasToolbarActions(
                toolbarConfig = effectiveToolbarConfig,
                onToolbarConfigChange = { newConfig ->
                    scope.launch { appPreferences.setToolbarConfig(newConfig) }
                },
                onToolbarBoundsChange = { bounds ->
                    if (hostWorkspaceChrome) onWorkspaceToolbarBoundsChanged(bounds) else toolbarBoundsPx = bounds
                },
                routeBindings = toolbarRouteBindings,
                onBeforeSelectedToolTypeChange = toolChangeActions.onToolChanged,
                onUndo = historyActions::performUndo,
                onRedo = historyActions::performRedo,
                onAddPage = { addNextPage() },
                onToolPanelOpened = { workspaceSidebarState?.close(SidebarCloseReason.OtherPanel) },
                documentMutationBlocked = documentMutationBlocked,
                documentMutationBlockedMessage = documentMutationBlockedMessage,
                showToast = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
            )
            val mathActions = rememberCanvasMathActions(
                onNavigateToMathPage = { openMathWorkspaceFromCanvas() },
                onSelectedShapeModeChange = {
                    com.lavacrafter.notes.shape.ShapeDebugRecorder.log("mode_changed", "mode=$it")
                    selectedShapeMode = it
                },
                onRegularShapeEnabledChange = {
                    com.lavacrafter.notes.shape.ShapeDebugRecorder.log("regular_changed", "enabled=$it mode=$selectedShapeMode")
                    regularShapeEnabled = it
                },
                onFlushPendingShapeStrokesForModeChange = { strokeSession.flushPendingShapeStrokes("shape-mode-changed") },
            )
            val dialogActions = rememberCanvasDialogActions(
                onPdfImportInsertionPointChange = { pdfImport.insertionPoint = it },
                onDismissPdfImportDialog = { if (!pdfImport.inFlight) pdfImport.showDialog = false },
                onDismissPdfExportScreen = { if (!pdfExport.inFlight) pdfExport.showExportScreen = false },
                onDismissPdfImportError = { pdfImport.errorMessage = null },
                onDismissImageImportError = { imageImport.errorMessage = null },
                onDismissPdfExportError = { pdfExport.errorMessage = null },
            )
            val canvasController = rememberCanvasController(
                toolbarActions = toolbarActions,
                importExportActions = importExportActions,
                mathActions = mathActions,
                dialogActions = dialogActions,
            )
            val toolbarUiState = CanvasRouteLayerStateFactory.toolbar(
                toolbarConfig = effectiveToolbarConfig,
                toolbarDockPolicy = toolbarDockPolicy,
                routeBindings = toolbarRouteBindings,
                brushState = brushState,
                quickColorSettings = quickColorSettingsSnapshot,
                onQuickColorSelect = { family, index ->
                    quickColorSettingsState.select(family, index)
                },
                onQuickColorUpdate = { family, index, colorArgb ->
                    quickColorSettingsState.updateColor(family, index, colorArgb)
                },
                interactionKey = workspaceChromeIdentity,
                pdfImportInFlight = pdfImport.inFlight,
                imageImportInFlight = imageImport.inFlight,
                pdfExportInFlight = pdfExport.inFlight,
                sidebarVisible = effectiveSidebarVisible,
                onSidebarVisibleChange = ::setSidebarVisible,
                sidebarToggleEligible = workspaceSidebarState != null,
                twoFingerScrollOnlyEnabled = twoFingerScrollOnlyEnabled,
                onTwoFingerScrollOnlyChange = { enabled ->
                    if (enabled != twoFingerScrollOnlyEnabled) {
                        val hadNavigationStream = touchNavigationController.hasTouchNavigationStream()
                        val wasDragging = touchNavigationController.isDragging()
                        viewportController.rollbackSpeculativeViewportTransaction()
                        touchNavigationController.cancelTouchNavigation(
                            suppressUntilAllPointersUp = hadNavigationStream,
                        )
                        if (wasDragging || touchNavigationController.interactionCallbackActive) {
                            touchNavigationController.interactionCallbackActive = false
                            endViewportTouchInteraction()
                        }
                        val finishedFastScroll = finishFastScrollInteraction(reason = "two_finger_scroll_mode_change")
                        viewportController.cancelFling()
                        if (!finishedFastScroll && !viewportController.springBackIfNeeded()) {
                            publishSettledViewportMotion("two_finger_scroll_mode_change")
                        }
                        twoFingerScrollOnlyEnabled = enabled
                    }
                },
                activeStylusStroke = inputRouteState.activeStylusStroke,
                onSidebarToggleBoundsChanged = { sidebarToggleBoundsInRoot = it },
            ).copy(
                historyEditingEnabled = imageCropDraft == null,
                // Undo first commits the shapes still waiting for recognition, which are not in the history yet.
                canUndo = historyAvailability.canUndo || strokeSession.pendingShapeStrokes.isNotEmpty(),
                canRedo = historyAvailability.canRedo,
            )
            val dialogsUiState = dialogState.toCanvasDialogsUiState(
                noteId = noteId,
                pageLayout = pageLayout,
                drawingData = drawingData,
                canvasConfig = canvasConfig,
                pageContents = pageContents,
                imageObjects = imageObjects,
                mathWidgets = mathWidgets.toList(),
                noteContentFileStore = noteContentFileStore,
                mathRenderConfig = mathRenderConfig,
                mathState = mathState,
            )
            val toolbarChrome: @Composable BoxScope.() -> Unit = {
                if (!readingMode) {
                    key(toolbarUiState.interactionKey) {
                        CanvasToolbarChrome(canvasController, toolbarUiState)
                    }
                }
            }
            val overlayChrome: @Composable BoxScope.() -> Unit = {
                if (!readingMode) {
                    if (workspaceSidebarState != null && !isHorizontalToolbarDocked) {
                        CanvasSidebarToggle(
                            sidebarVisible = effectiveSidebarVisible,
                            onSidebarVisibleChange = ::setSidebarVisible,
                            activeStylusStroke = inputRouteState.activeStylusStroke,
                            onBoundsChanged = { sidebarToggleBoundsInRoot = it },
                            inUse = !(workspaceSidebarState.visible && workspaceSidebarState.holdsToggle),
                        )
                    }
                    CanvasDialogsChrome(canvasController, dialogsUiState)
                }
                when {
                    noteLoading -> CanvasBlockingStatusOverlay(stringResource(R.string.canvas_note_loading), Modifier.automationTag("canvas-note-loading"))
                    pdfImport.inFlight -> CanvasBlockingStatusOverlay(stringResource(R.string.canvas_pdf_importing))
                }
            }
            if (hostWorkspaceChrome) {
                val latestOverlayChrome by rememberUpdatedState(overlayChrome)
                val latestCanvasController by rememberUpdatedState(canvasController)
                val latestWorkspaceChromeContent by rememberUpdatedState(onWorkspaceChromeContent)
                val toolbarUiStateSnapshot = toolbarUiState
                val readingModeSnapshot = readingMode
                val pdfImportPreviewState by dialogsUiState.pdfImportPreview.state.collectAsState()
                val fillsEditor = !readingMode && (
                    dialogsUiState.showPdfExportScreen && pageLayout != null ||
                        pdfImportPreviewState != com.lavacrafter.notes.app.PdfImportPreviewUiState.Idle
                    )
                // Workspace retains this content outside the canvas composition. Render from an
                // immutable toolbar snapshot and re-publish whenever any toolbar visual input
                // changes; a gesture must never be required to refresh the hosted subtree.
                val hostedWorkspaceChrome = remember(
                    workspaceChromeIdentity,
                    toolbarUiStateSnapshot,
                    readingModeSnapshot,
                    fillsEditor,
                ) {
                    CanvasHostedChromeContent(
                        dockEdge = toolbarUiStateSnapshot.toolbarConfig.dockEdge,
                        dockedRegionThickness = com.lavacrafter.notes.ui.toolbar
                            .resolveToolbarMetrics(toolbarUiStateSnapshot.toolbarConfig)
                            .dockedRegionThickness,
                        toolbarContent = {
                            if (!readingModeSnapshot) {
                                key(toolbarUiStateSnapshot.interactionKey) {
                                    CanvasToolbarChrome(latestCanvasController, toolbarUiStateSnapshot)
                                }
                            }
                        },
                        overlayContent = { latestOverlayChrome() },
                        activeStylusStroke = toolbarUiStateSnapshot.activeStylusStroke,
                        fillsEditor = fillsEditor,
                    )
                }
                SideEffect {
                    latestWorkspaceChromeContent(hostedWorkspaceChrome)
                }
                DisposableEffect(workspaceChromeIdentity) {
                    onDispose { latestWorkspaceChromeContent(null) }
                }
            } else {
                if (showWorkspaceChrome) {
                    toolbarChrome()
                    overlayChrome()
                }
            }
            com.lavacrafter.notes.performance.MeasurementTrace.end()
        },
    )
}
}

@Composable
private fun BoxScope.CanvasBlockingStatusOverlay(message: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .matchParentSize()
            .background(ComposeColor.Black.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            tonalElevation = 6.dp,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator()
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun showChangeNotSaved(context: android.content.Context, failure: Throwable) {
    val message = if (failure is com.lavacrafter.notes.data.UnsavedStrokesException) R.string.canvas_change_waits_for_strokes
    else R.string.canvas_change_not_saved
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
