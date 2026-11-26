package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.HorizontalRule
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathCircleDefinitionMode
import com.lavacrafter.notes.math.MathCircleSettingsDialog
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.math.MathEditorDialog
import com.lavacrafter.notes.math.MathEditorDraft
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.firstFunctionGraphOrNull
import com.lavacrafter.notes.canvas.input.MathInputHandler
import com.lavacrafter.notes.math.MathFunctionSettingsDialog
import com.lavacrafter.notes.math.MathLineSettingsDialog
import com.lavacrafter.notes.math.MathLineDefinitionMode
import com.lavacrafter.notes.math.MathOverlayView
import com.lavacrafter.notes.math.MathPointSettingsDialog
import com.lavacrafter.notes.math.MathTouchRouter
import com.lavacrafter.notes.math.MathPointDefinitionMode
import com.lavacrafter.notes.math.MathWidgetPickTarget
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.MathToolbarButton
import com.lavacrafter.notes.math.MAX_MATH_WORKSPACE_SCALE
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_PAGE_ID
import com.lavacrafter.notes.math.applyCanvasSelection
import com.lavacrafter.notes.math.asPreview
import com.lavacrafter.notes.math.defaultMathEditorRequest
import com.lavacrafter.notes.math.buildMathWidgetsFromDependency
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.createMathCircleWidget
import com.lavacrafter.notes.math.createMathLineWidget
import com.lavacrafter.notes.math.createMathPointWidget
import com.lavacrafter.notes.math.createMathPointWidgetAt
import com.lavacrafter.notes.math.createMathFunctionWidget
import com.lavacrafter.notes.math.isPlotted
import com.lavacrafter.notes.math.unresolvedMathWidgets
import com.lavacrafter.notes.math.isWorkspaceWidgetForMathPage
import com.lavacrafter.notes.math.normalizeMathEmbedSelectionRect
import com.lavacrafter.notes.math.requiresCanvasSelection
import com.lavacrafter.notes.math.selectionChangedComparedTo
import com.lavacrafter.notes.math.chooseAdaptiveGridSpacing
import com.lavacrafter.notes.math.distance
import com.lavacrafter.notes.math.northSouthAngleDegrees
import com.lavacrafter.notes.math.resolveAngleLengthLineEnd
import com.lavacrafter.notes.math.shortestAngleDelta
import com.lavacrafter.notes.math.snapIntegerPointForStylus
import com.lavacrafter.notes.math.widgetIndexOrNull
import com.lavacrafter.notes.math.toMathEditorRequest
import com.lavacrafter.notes.math.drawMathWorkspaceGrid
import com.lavacrafter.notes.math.fitViewportToTargetRect
import com.lavacrafter.notes.math.initialMathWorkspaceScale
import com.lavacrafter.notes.math.mathAxisScaleOptions
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import com.lavacrafter.notes.math.primarySearchOrientation
import com.lavacrafter.notes.math.primaryColor
import com.lavacrafter.notes.math.rebuildMathWorkspaceDependentWidgets
import com.lavacrafter.notes.math.MathSolveOutcome
import com.lavacrafter.notes.math.MathSolveProblem
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.ui.system.WindowExperienceController
import com.lavacrafter.notes.workspace.MathPaneDraftState
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.lavacrafter.notes.math.MathPageStateSnapshot
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MATH_SAVE_IDLE_DEBOUNCE_MS = 750L
// Same coalescing window as live function geometry; drags only solve once they pause.
private const val MATH_CONSTRUCTION_SOLVE_DEBOUNCE_MS = 120L
// Exact values are labels and caches, not interaction: compute them once edits settle.
private const val MATH_EXACT_GEOMETRY_DEBOUNCE_MS = 300L

@OptIn(ExperimentalComposeUiApi::class, kotlinx.coroutines.FlowPreview::class)
@Composable
internal fun MathPaperEditor(
    noteId: Long,
    workspaceId: Long,
    workspacePageId: Long,
    contentRepository: DocumentSource,
    pageStateStore: com.lavacrafter.notes.data.MathPageStateStore,
    appPreferences: AppPreferences,
    returnTarget: MathEmbedReturnTarget?,
    onConfirmEmbedSelection: (MathEmbedInsertPayload) -> Unit,
    onNavigateBack: () -> Unit,
    onPreviewPathUpdated: (NotePreviewGenerationResult) -> Unit,
    sharedSession: com.lavacrafter.notes.math.MathWorkspaceEditorSession? = null,
    retainedViewportState: com.lavacrafter.notes.math.MathPaneViewportState? = null,
    retainedMathDraftState: MathPaneDraftState? = null,
    focused: Boolean = true,
    manageWindowExperience: Boolean = true,
    initialViewport: MathPageViewportSnapshot? = null,
    onViewportChanged: suspend (MathPageViewportSnapshot) -> Unit = {},
    navigationActions: MathPaperNavigationActions,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val mathSaveFailedMessage = stringResource(R.string.math_save_failed)
    val mathLoadFailedMessage = stringResource(R.string.math_load_failed)
    val activity = context as? ComponentActivity
    val persistenceScope = (context as? ComponentActivity)?.lifecycleScope ?: scope
    val constructionSolver = remember(context) { MathConstructionSolver.from(context) }
    val exactGeometry = remember(context) { com.lavacrafter.notes.math.compute.MathExactGeometrySolver.from(context) }
    val pendingDependentIds = remember(noteId, workspaceId, workspacePageId) { mutableSetOf<Long>() }
    val dependentSolveJob = remember(noteId, workspaceId, workspacePageId) { java.util.concurrent.atomic.AtomicReference<Job?>(null) }
    val density = LocalDensity.current
    val mathDecimalPlaces by appPreferences.mathDecimalPlaces.collectAsState(initial = com.lavacrafter.notes.math.DEFAULT_MATH_DECIMAL_PLACES)
    val mathRenderConfig = remember(mathDecimalPlaces) {
        com.lavacrafter.notes.math.MathRenderConfig.fromDecimalPlaces(mathDecimalPlaces)
    }
    val quickColorSettings by appPreferences.quickColorSettings.collectAsState(initial = com.lavacrafter.notes.data.QuickColorSettingsSnapshot())
    val lastMathElementColor by appPreferences.lastMathElementColor.collectAsState(initial = quickColorSettings.penColors.first())
    val mathHitRadiusPx = with(density) { 40.dp.toPx() }
    // The editor has one routed source page. pageIndex remains a local renderer convenience only.
    val mathPageIndex = 0
    val pageSession = sharedSession ?: remember(noteId, workspaceId, workspacePageId) {
        com.lavacrafter.notes.math.MathWorkspaceEditorSession()
    }
    val mathWidgets = pageSession.widgets
    val pageSaveSession = remember(pageSession, pageStateStore) {
        pageSession.pageSaveSession(pageStateStore, noteId, workspaceId, workspacePageId)
    }
    val mathDraftState = retainedMathDraftState ?: remember { MathPaneDraftState() }
    val mathOverlayViewRef = remember { mutableStateOf<MathOverlayView?>(null) }
    // P6-3: the latest prepared functions, for the function settings' conditions and holes.
    val latestPreparedFunctions = remember { mutableStateOf(com.lavacrafter.notes.math.MathPreparedFunctions.Empty) }
    var selectedWidgetIndex by mathDraftState::selectedWidgetIndex
    var mathSelectionPreviewWidgetIndex by remember(noteId, workspaceId, workspacePageId) { mutableStateOf<Int?>(null) }
    val rememberedViewportState = remember(noteId, workspaceId, workspacePageId) {
        com.lavacrafter.notes.math.MathPaneViewportState()
    }
    val viewportState = retainedViewportState ?: rememberedViewportState
    var scale by viewportState::scale
    var offsetX by viewportState::offsetX
    var offsetY by viewportState::offsetY
    var canvasSize by remember { mutableStateOf(Size.Zero) }
    fun viewportSnapshot(): MathPageViewportSnapshot? {
        if (scale <= 0f || canvasSize.width <= 0f || canvasSize.height <= 0f) return null
        return MathPageViewportSnapshot(
            workspacePageId, scale,
            ((canvasSize.width * 0.5 - offsetX) / scale),
            ((offsetY - canvasSize.height * 0.5) / scale),
            canvasSize.width, canvasSize.height,
        ).takeIf(MathPageViewportSnapshot::isValid)
    }
    val latestViewportWriter by rememberUpdatedState(onViewportChanged)
    var appliedReturnTargetFocus by remember(
        noteId,
        returnTarget?.editingEmbedId,
        returnTarget?.targetContentViewportLeft,
        returnTarget?.targetContentViewportTop,
        returnTarget?.targetContentViewportRight,
        returnTarget?.targetContentViewportBottom,
    ) {
        mutableStateOf(false)
    }
    val initialMathEditorDraft = mathDraftState.editorDraft ?: MathEditorDraft.fromRequest(
        mathDraftState.editorRequest
            ?: defaultMathEditorRequest(MathEditorOperation.FUNCTION, Offset.Zero, null, emptyList(), lastMathElementColor)
    )
    val initialMathEditorRequest = initialMathEditorDraft.request
    var mathEditorOperation by remember(mathDraftState, noteId, workspaceId, workspacePageId) {
        mutableStateOf(initialMathEditorRequest.operation)
    }
    var showMathEditor by mathDraftState::editorVisible
    var pointSettingsWidgetId by mathDraftState::pointSettingsWidgetId
    var pointSettingsWidgetIndex by mathDraftState::pointSettingsWidgetIndex
    var pointSettingsVisible by mathDraftState::pointSettingsVisible
    var pointSettingsDraft by mathDraftState::pointSettingsDraft
    var pointSettingsPreviewWidget by mathDraftState::pointSettingsPreviewWidget
    var lineSettingsWidgetId by mathDraftState::lineSettingsWidgetId
    var lineSettingsWidgetIndex by mathDraftState::lineSettingsWidgetIndex
    var lineSettingsVisible by mathDraftState::lineSettingsVisible
    var lineSettingsDraft by mathDraftState::lineSettingsDraft
    var lineSettingsPreviewWidget by mathDraftState::lineSettingsPreviewWidget
    var circleSettingsWidgetId by mathDraftState::circleSettingsWidgetId
    var circleSettingsWidgetIndex by mathDraftState::circleSettingsWidgetIndex
    var circleSettingsVisible by mathDraftState::circleSettingsVisible
    var circleSettingsDraft by mathDraftState::circleSettingsDraft
    var circleSettingsPreviewWidget by mathDraftState::circleSettingsPreviewWidget
    var functionSettingsWidgetId by mathDraftState::functionSettingsWidgetId
    var functionSettingsWidgetIndex by mathDraftState::functionSettingsWidgetIndex
    var functionSettingsVisible by mathDraftState::functionSettingsVisible
    var functionSettingsDraft by mathDraftState::functionSettingsDraft
    var functionSettingsPreviewWidget by mathDraftState::functionSettingsPreviewWidget
    var axisMenuExpanded by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(false) }
    var undefinedListVisible by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(false) }
    // P7-C2: why the last derivative could not be made (shown in the function settings).
    var derivativeMessage by remember(noteId, workspaceId, workspacePageId) { mutableStateOf<String?>(null) }
    var tangentMessage by remember(noteId, workspaceId, workspacePageId) { mutableStateOf<String?>(null) }
    // P7-B2: this page's coordinate system, reloaded when the note's math source changes (other panes).
    var pageCoordinates by remember(noteId, workspaceId, workspacePageId) { mutableStateOf<com.lavacrafter.notes.math.MathCoordinateSettings?>(null) }
    // Coordinate saves still running (main thread only). While any is, a reload would read the settings
    // they replace, so the grid would flip back until the save ends; the last one to end reloads instead.
    val coordinateSaves = remember(noteId, workspaceId, workspacePageId) { object { var inFlight = 0 } }
    suspend fun loadPageCoordinates() {
        if (coordinateSaves.inFlight > 0) return
        pageCoordinates = runCatching {
            contentRepository.loadMathWorkspacePages(noteId, workspaceId).firstOrNull { it.workspacePageId == workspacePageId }?.coordinates
        }.getOrElse { if (it is java.util.concurrent.CancellationException) throw it; pageCoordinates }
    }
    LaunchedEffect(noteId, workspaceId, workspacePageId) {
        loadPageCoordinates()
        pageStateStore.sourceChanges.collect { changed -> if (changed == noteId) loadPageCoordinates() }
    }
    var stylusPointPreviewPinned by mathDraftState::stylusPointPreviewPinned
    var circleRadiusPreviewPinned by mathDraftState::circleRadiusPreviewPinned
    var circleThirdPointPreviewPinned by mathDraftState::circleThirdPointPreviewPinned
    var angleLinePreviewPinned by mathDraftState::angleLinePreviewPinned
    var embedSelectionModeEnabled by mathDraftState::embedSelectionModeEnabled
    var embedSelectionStartMathPoint by mathDraftState::embedSelectionStartMathPoint
    var embedSelectionCurrentMathPoint by mathDraftState::embedSelectionCurrentMathPoint
    var mathEditorRequest by remember(mathDraftState, noteId, workspaceId, workspacePageId) {
        mutableStateOf(initialMathEditorRequest)
    }
    var gestureMode by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(MathGestureMode.NONE) }
    var activePanPointerId by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(MotionEvent.INVALID_POINTER_ID) }
    var lastPanPoint by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(Offset.Zero) }
    var lastTransformCentroid by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(Offset.Zero) }
    var lastTransformSpan by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(0f) }
    var mathWidgetsLoaded by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(false) }
    var mathWidgetsLoadFailed by remember(noteId, workspaceId, workspacePageId) { mutableStateOf(false) }
    var mathSaveDebounceJob by remember(noteId, workspaceId, workspacePageId) { mutableStateOf<Job?>(null) }
    var editorPreviewWidgets by remember(noteId, workspaceId, workspacePageId) {
        mutableStateOf<List<MathWidget>>(emptyList())
    }

    DisposableEffect(activity, manageWindowExperience) {
        if (activity == null || !manageWindowExperience) {
            onDispose { }
        } else {
            val immersiveSession = WindowExperienceController.enterImmersive(activity)
            onDispose {
                immersiveSession.restore()
            }
        }
    }

    val viewportTransform = remember(scale, offsetX, offsetY) {
        CanvasViewportTransform(
            scale = scale.coerceAtLeast(0.001f),
            offsetX = offsetX,
            offsetY = offsetY,
            invertYAxis = true
        )
    }
    val viewportTransformState = rememberUpdatedState(viewportTransform)

    fun currentEmbedSelectionRect(): RectF? {
        val start = embedSelectionStartMathPoint ?: return null
        val end = embedSelectionCurrentMathPoint ?: return null
        val rect = normalizeMathEmbedSelectionRect(start, end)
        return rect.takeIf { it.width() > 1e-3f && it.height() > 1e-3f }
    }

    fun setMathSelectionPreview(previewWidgetIndex: Int?) {
        if (mathSelectionPreviewWidgetIndex == previewWidgetIndex) {
            return
        }
        mathSelectionPreviewWidgetIndex = previewWidgetIndex
        mathOverlayViewRef.value?.previewWidgetIndex = previewWidgetIndex
    }

    fun resetEmbedSelectionState(keepMode: Boolean = false) {
        embedSelectionStartMathPoint = null
        embedSelectionCurrentMathPoint = null
        activePanPointerId = MotionEvent.INVALID_POINTER_ID
        if (!keepMode) {
            embedSelectionModeEnabled = false
        }
    }

    fun hideSettingsFloats() {
        pointSettingsVisible = false
        lineSettingsVisible = false
        circleSettingsVisible = false
        functionSettingsVisible = false
    }

    fun hideEditorAndSettingsFloats() {
        showMathEditor = false
        hideSettingsFloats()
        setMathSelectionPreview(null)
        activePanPointerId = MotionEvent.INVALID_POINTER_ID
        gestureMode = MathGestureMode.NONE
    }

    fun clearPinnedPreviews() {
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        angleLinePreviewPinned = false
    }

    fun hideMathFloat() {
        mathDraftState.hideFloatingUi()
        setMathSelectionPreview(null)
        activePanPointerId = MotionEvent.INVALID_POINTER_ID
        gestureMode = MathGestureMode.NONE
        axisMenuExpanded = false
    }

    fun setMathEditorRequest(request: MathEditorRequest) {
        val draft = MathEditorDraft.fromRequest(request)
        mathEditorRequest = draft.request
        mathDraftState.editorRequest = draft.request
        mathDraftState.editorDraft = draft
        mathDraftState.editorDraftKey?.let { key -> mathDraftState.editorDrafts[key] = draft }
    }

    fun setMathEditorDraft(draft: MathEditorDraft) {
        mathEditorRequest = draft.request
        mathEditorOperation = draft.request.operation
        mathDraftState.editorRequest = draft.request
        mathDraftState.editorDraft = draft
        mathDraftState.editorDraftKey?.let { key -> mathDraftState.editorDrafts[key] = draft }
    }

    fun clearEditorDraft() {
        showMathEditor = false
        mathDraftState.editorDraftKey?.let { key -> mathDraftState.editorDrafts.remove(key) }
        mathDraftState.editorDraftKey = null
        mathDraftState.editorRequest = null
        mathDraftState.editorDraft = null
        clearPinnedPreviews()
        setMathSelectionPreview(null)
    }

    fun clearPointSettingsDraft() {
        pointSettingsVisible = false
        pointSettingsWidgetId?.let { widgetId ->
            mathDraftState.pointSettingsDrafts.remove(widgetId)
            mathDraftState.pointSettingsPreviews.remove(widgetId)
        }
        pointSettingsWidgetId = null
        pointSettingsWidgetIndex = null
        pointSettingsDraft = null
        pointSettingsPreviewWidget = null
    }

    fun clearLineSettingsDraft() {
        lineSettingsVisible = false
        lineSettingsWidgetId?.let { widgetId ->
            mathDraftState.lineSettingsDrafts.remove(widgetId)
            mathDraftState.lineSettingsPreviews.remove(widgetId)
        }
        lineSettingsWidgetId = null
        lineSettingsWidgetIndex = null
        lineSettingsDraft = null
        lineSettingsPreviewWidget = null
    }

    fun clearCircleSettingsDraft() {
        circleSettingsVisible = false
        circleSettingsWidgetId?.let { widgetId ->
            mathDraftState.circleSettingsDrafts.remove(widgetId)
            mathDraftState.circleSettingsPreviews.remove(widgetId)
        }
        circleSettingsWidgetId = null
        circleSettingsWidgetIndex = null
        circleSettingsDraft = null
        circleSettingsPreviewWidget = null
    }

    /**
     * Review H6: a derivative or tangent is added only if, once the plugin has answered, its function is
     * still on the page unchanged, its settings are still open and the page is not returning to the canvas.
     */
    fun functionSettingsStillFor(source: MathWidget): Boolean = !mathDraftState.returnInFlight &&
        functionSettingsVisible && functionSettingsWidgetId == source.id && mathWidgets.firstOrNull { it.id == source.id } == source

    fun clearFunctionSettingsDraft() {
        functionSettingsVisible = false
        derivativeMessage = null
        tangentMessage = null
        functionSettingsWidgetId?.let { widgetId ->
            mathDraftState.functionSettingsDrafts.remove(widgetId)
            mathDraftState.functionSettingsPreviews.remove(widgetId)
        }
        functionSettingsWidgetId = null
        functionSettingsWidgetIndex = null
        functionSettingsDraft = null
        functionSettingsPreviewWidget = null
    }

    fun confirmedMathWidgetsSnapshot(): List<MathWidget> = mathWidgets.map { widget ->
        normalizeMathWorkspaceWidget(widget).copy(
            pageIndex = mathPageIndex,
            storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = workspaceId,
            workspacePageId = workspacePageId,
        )
    }

    fun captureMathPageState() = pageSaveSession.capture(confirmedMathWidgetsSnapshot(), viewportSnapshot())

    suspend fun persistMathPageState(snapshot: MathPageStateSnapshot) {
        if (pageStateStore.saveMathPageState(snapshot)) snapshot.viewport?.let { latestViewportWriter(it) }
    }

    LaunchedEffect(viewportState) {
        snapshotFlow { if (mathWidgetsLoaded) viewportSnapshot() else null }
            .distinctUntilChanged()
            .map { viewport -> viewport?.let { pageSaveSession.capture(confirmedMathWidgetsSnapshot(), it) } }
            .debounce(350L)
            .collect { snapshot ->
                if (snapshot != null) try {
                    persistMathPageState(snapshot)
                } catch (t: Throwable) {
                    if (t is java.util.concurrent.CancellationException) throw t
                    Log.e("MathPageScreen", "Cannot save viewport for page=$workspacePageId", t)
                    mathDraftState.saveErrorMessage = mathSaveFailedMessage
                }
            }
    }

    suspend fun refreshMathPreviewLatest() {
        try {
            val previewResult = pageSession.refreshPreviewLatest {
                contentRepository.refreshPreview(noteId)
            }
            onPreviewPathUpdated(previewResult)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) throw t
            // Content is already durable. Preview failure is intentionally non-transactional.
            android.util.Log.w("MathPageScreen", "refreshMathPreview failed noteId=$noteId", t)
        }
    }

    fun persistMathWidgets() {
        mathSaveDebounceJob?.cancel()
        mathSaveDebounceJob = null
        val snapshot = captureMathPageState()
        persistenceScope.launch {
            try {
                persistMathPageState(snapshot)
                mathDraftState.saveErrorMessage = null
                refreshMathPreviewLatest()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.e("MathPageScreen", "saveMathWidgets failed noteId=$noteId", t)
                mathDraftState.saveErrorMessage = mathSaveFailedMessage
            }
        }
    }

    fun scheduleMathWidgetsPersist() {
        mathSaveDebounceJob?.cancel()
        mathSaveDebounceJob = persistenceScope.launch {
            delay(MATH_SAVE_IDLE_DEBOUNCE_MS)
            val snapshot = captureMathPageState()
            try {
                persistMathPageState(snapshot)
                currentCoroutineContext().ensureActive()
                mathDraftState.saveErrorMessage = null
                refreshMathPreviewLatest()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) throw t
                android.util.Log.e("MathPageScreen", "debounced save failed noteId=$noteId", t)
                mathDraftState.saveErrorMessage = mathSaveFailedMessage
            }
        }
    }

    fun saveMathAndNavigate(onSaved: () -> Unit) {
        if (mathDraftState.returnInFlight) {
            return
        }
        if (!mathWidgetsLoaded) {
            return
        }
        mathDraftState.returnInFlight = true
        mathDraftState.saveErrorMessage = null
        mathSaveDebounceJob?.cancel()
        mathSaveDebounceJob = null
        val snapshot = captureMathPageState()
        persistenceScope.launch {
            try {
                persistMathPageState(snapshot)
                // Preview is a derivative; navigation waits for the saved page state.
                persistenceScope.launch { refreshMathPreviewLatest() }
                onSaved()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.e("MathPageScreen", "saveMathBeforeNavigation failed noteId=$noteId", t)
                mathDraftState.saveErrorMessage = mathSaveFailedMessage
            } finally {
                mathDraftState.returnInFlight = false
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(pageSession, lifecycleOwner) {
        fun flush() {
            if (!mathWidgetsLoaded) return
            mathSaveDebounceJob?.cancel()
            mathSaveDebounceJob = null
            val snapshot = captureMathPageState()
            persistenceScope.launch {
                try {
                    persistMathPageState(snapshot)
                } catch (t: Throwable) {
                    if (t is java.util.concurrent.CancellationException) throw t
                    Log.e("MathPageScreen", "Cannot flush math page=$workspacePageId", t)
                }
            }
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) flush() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flush()
        }
    }

    SideEffect {
        navigationActions.navigateAfterSave = ::saveMathAndNavigate
        navigationActions.ready = mathWidgetsLoaded && !mathDraftState.returnInFlight
    }

    fun handleMathBack() {
        val hasFloatingMathUi = showMathEditor ||
            pointSettingsVisible ||
            lineSettingsVisible ||
            circleSettingsVisible ||
            functionSettingsVisible ||
            embedSelectionModeEnabled ||
            axisMenuExpanded
        if (hasFloatingMathUi) {
            hideMathFloat()
            return
        }
        if (!mathWidgetsLoaded && mathWidgetsLoadFailed) {
            onNavigateBack()
            return
        }
        saveMathAndNavigate(onNavigateBack)
    }

    BackHandler(enabled = focused) {
        handleMathBack()
    }

    fun mathIntersectionGuessPreviewWidget(): MathWidget? {
        if (
            !showMathEditor ||
            mathEditorRequest.operation != MathEditorOperation.POINT ||
            mathEditorRequest.pointMode != MathPointDefinitionMode.INTERSECTION
        ) {
            return null
        }
        val guessPoint = mathEditorRequest.point ?: return null
        return createMathPointWidgetAt(
            point = guessPoint,
            pageIndex = mathPageIndex
        ).copy(
            geoObjects = listOf(
                GeoObject.Point(
                    x = guessPoint.x,
                    y = guessPoint.y,
                    radius = 12f,
                    color = Color.rgb(245, 124, 0)
                )
            )
        ).asPreview(alphaScale = 0.45f)
    }

    fun settingsPreviewOrNull(visible: Boolean, previewWidget: MathWidget?): MathWidget? =
        previewWidget.takeIf { visible }

    fun refreshOverlay() {
        val pointSettingsPreview = settingsPreviewOrNull(pointSettingsVisible, pointSettingsPreviewWidget)
        val lineSettingsPreview = settingsPreviewOrNull(lineSettingsVisible, lineSettingsPreviewWidget)
        val circleSettingsPreview = settingsPreviewOrNull(circleSettingsVisible, circleSettingsPreviewWidget)
        val functionSettingsPreview = settingsPreviewOrNull(functionSettingsVisible, functionSettingsPreviewWidget)
        mathOverlayViewRef.value?.mathWidgets = mathWidgets.toList()
        mathOverlayViewRef.value?.previewWidgets = buildList {
            if (showMathEditor) {
                mathIntersectionGuessPreviewWidget()?.let { add(it) }
                addAll(editorPreviewWidgets)
            }
            pointSettingsPreview?.let { add(it) }
            lineSettingsPreview?.let { add(it) }
            circleSettingsPreview?.let { add(it) }
            functionSettingsPreview?.let { add(it) }
        }
        val hiddenIds = mutableSetOf<Long>()
        if (pointSettingsPreview != null) {
            pointSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        if (lineSettingsPreview != null) {
            lineSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        if (circleSettingsPreview != null) {
            circleSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        if (functionSettingsPreview != null) {
            functionSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        mathOverlayViewRef.value?.hiddenWidgetIds = hiddenIds
        mathOverlayViewRef.value?.selectedWidgetIndex = selectedWidgetIndex
        mathOverlayViewRef.value?.previewWidgetIndex = mathSelectionPreviewWidgetIndex
        mathOverlayViewRef.value?.showWidgetChrome = false
        mathOverlayViewRef.value?.refresh()
    }

    fun commitMathSelection(updatedRequest: MathEditorRequest) {
        setMathEditorRequest(updatedRequest)
        mathEditorOperation = updatedRequest.operation
        selectedWidgetIndex = updatedRequest.selectedWidgetIndex
        setMathSelectionPreview(null)
        refreshOverlay()
    }

    fun addMathWidget(widget: MathWidget) {
        mathWidgets.add(normalizeMathWorkspaceWidget(widget).copy(
            pageIndex = mathPageIndex,
            workspaceId = workspaceId,
            workspacePageId = workspacePageId,
        ))
        selectedWidgetIndex = mathWidgets.lastIndex
        refreshOverlay()
        persistMathWidgets()
    }

    fun updateMathWidget(index: Int, updater: (MathWidget) -> MathWidget) {
        if (index !in mathWidgets.indices) {
            return
        }
        mathWidgets[index] = normalizeMathWorkspaceWidget(updater(mathWidgets[index])).copy(
            pageIndex = mathPageIndex,
            workspaceId = workspaceId,
            workspacePageId = workspacePageId,
        )
        selectedWidgetIndex = index
        refreshOverlay()
        persistMathWidgets()
    }

    fun openMathEditor(operation: MathEditorOperation) {
        if (mathDraftState.returnInFlight) return
        val draftKey = "operation:$operation"
        val savedDraft = mathDraftState.editorDrafts[draftKey]
        hideEditorAndSettingsFloats()
        embedSelectionModeEnabled = false
        val draft = if (savedDraft != null) {
            savedDraft
        } else {
            clearPinnedPreviews()
            MathEditorDraft.fromRequest(
                defaultMathEditorRequest(operation, Offset.Zero, selectedWidgetIndex, mathWidgets.toList(), lastMathElementColor)
            )
        }
        mathDraftState.editorDraftKey = draftKey
        setMathEditorDraft(draft)
        setMathSelectionPreview(null)
        showMathEditor = true
    }

    fun openPointSettings(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val widget = mathWidgets.getOrNull(widgetIndex) ?: return
        if (!widget.isPointWidget()) {
            return
        }
        hideEditorAndSettingsFloats()
        embedSelectionModeEnabled = false
        clearPinnedPreviews()
        selectedWidgetIndex = widgetIndex
        pointSettingsWidgetId = widget.id
        pointSettingsWidgetIndex = widgetIndex
        pointSettingsDraft = mathDraftState.pointSettingsDrafts[widget.id]
        pointSettingsPreviewWidget = mathDraftState.pointSettingsPreviews[widget.id]
        pointSettingsVisible = true
        refreshOverlay()
    }

    fun openLineSettings(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val widget = mathWidgets.getOrNull(widgetIndex) ?: return
        if (!widget.isLineWidget()) {
            return
        }
        hideEditorAndSettingsFloats()
        embedSelectionModeEnabled = false
        clearPinnedPreviews()
        selectedWidgetIndex = widgetIndex
        lineSettingsWidgetId = widget.id
        lineSettingsWidgetIndex = widgetIndex
        lineSettingsDraft = mathDraftState.lineSettingsDrafts[widget.id]
        lineSettingsPreviewWidget = mathDraftState.lineSettingsPreviews[widget.id]
        lineSettingsVisible = true
        refreshOverlay()
    }

    fun openCircleSettings(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val widget = mathWidgets.getOrNull(widgetIndex) ?: return
        if (!widget.isCircleWidget()) {
            return
        }
        hideEditorAndSettingsFloats()
        embedSelectionModeEnabled = false
        clearPinnedPreviews()
        selectedWidgetIndex = widgetIndex
        circleSettingsWidgetId = widget.id
        circleSettingsWidgetIndex = widgetIndex
        circleSettingsDraft = mathDraftState.circleSettingsDrafts[widget.id]
        circleSettingsPreviewWidget = mathDraftState.circleSettingsPreviews[widget.id]
        circleSettingsVisible = true
        refreshOverlay()
    }

    fun openFunctionSettings(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val widget = mathWidgets.getOrNull(widgetIndex) ?: return
        if (!widget.isFunctionWidget()) {
            return
        }
        hideEditorAndSettingsFloats()
        embedSelectionModeEnabled = false
        clearPinnedPreviews()
        selectedWidgetIndex = widgetIndex
        functionSettingsWidgetId = widget.id
        functionSettingsWidgetIndex = widgetIndex
        functionSettingsDraft = mathDraftState.functionSettingsDrafts[widget.id]
        functionSettingsPreviewWidget = mathDraftState.functionSettingsPreviews[widget.id]
        functionSettingsVisible = true
        refreshOverlay()
    }

    // Dependent constructions on functions (zeros, extrema, crossings) are solved by the math plugin.
    // A rebuild that still needs an answer keeps those dependents as they were; this computes the
    // answers off the main thread and rebuilds the same sources again once a drag or edit pauses.
    fun rebuildDependents(changedIds: Set<Long>) {
        val result = rebuildMathWorkspaceDependentWidgets(mathWidgets, changedIds, constructionSolver.cache)
        if (result.pending.isEmpty() && result.optional.isEmpty()) return
        pendingDependentIds += changedIds
        dependentSolveJob.getAndSet(null)?.cancel()
        dependentSolveJob.set(scope.launch {
            delay(MATH_CONSTRUCTION_SOLVE_DEBOUNCE_MS)
            var transient = emptyMap<MathSolveProblem, MathSolveOutcome>()
            val attempted = mutableSetOf<Long>()
            repeat(4) {
                val ids = pendingDependentIds.toSet()
                attempted += ids
                val attempt = rebuildMathWorkspaceDependentWidgets(mathWidgets, ids, constructionSolver.cache, transient)
                // Exact solution sets (optional) are fetched after the numerical rebuild, then rebuilt once more.
                val wanted = attempt.pending + attempt.optional.filter { it !in transient }
                if (wanted.isEmpty()) {
                    pendingDependentIds.removeAll(ids)
                    refreshOverlay()
                    scheduleMathWidgetsPersist()
                    return@launch
                }
                if (attempt.rebuilt) refreshOverlay()
                transient = transient + constructionSolver.resolve(wanted)
            }
            // Still unsolved after every round: kept as they are, and asked again when their sources change,
            // not on every later edit of something else (each could wait out the plugin's timeout).
            pendingDependentIds.removeAll(attempted)
            refreshOverlay()
            scheduleMathWidgetsPersist()
        })
    }

    fun deletePointWidget(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        clearPointSettingsDraft()
        hideSettingsFloats()
        rebuildDependents(setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun deleteLineWidget(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        clearLineSettingsDraft()
        hideSettingsFloats()
        rebuildDependents(setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun deleteCircleWidget(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        clearCircleSettingsDraft()
        hideSettingsFloats()
        rebuildDependents(setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun deleteFunctionWidget(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        clearFunctionSettingsDraft()
        rebuildDependents(setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun openMathEditorForWidget(widgetIndex: Int) {
        if (mathDraftState.returnInFlight) return
        val widget = mathWidgets.getOrNull(widgetIndex) ?: return
        if (widget.geoObjects.isEmpty()) {
            return
        }
        val draftKey = "widget:${widget.id}"
        val draft = mathDraftState.editorDrafts[draftKey] ?: MathEditorDraft.fromRequest(
            widget.toMathEditorRequest(widgetIndex, mathWidgets.toList())
        )
        hideEditorAndSettingsFloats()
        embedSelectionModeEnabled = false
        mathDraftState.editorDraftKey = draftKey
        setMathEditorDraft(draft)
        selectedWidgetIndex = widgetIndex
        clearPinnedPreviews()
        setMathSelectionPreview(null)
        showMathEditor = true
    }

    val mathInputHandler = remember(noteId, workspaceId, workspacePageId, mathHitRadiusPx) {
        MathInputHandler(
            MathTouchRouter(
                widgetsProvider = { mathWidgets.filter { it.pageIndex == mathPageIndex } },
                updateWidget = { pageLocalIndex, updater ->
                    val pageIndices = mathWidgets.indices.filter { mathWidgets[it].pageIndex == mathPageIndex }
                    val targetIndex = pageIndices.getOrNull(pageLocalIndex)
                    if (targetIndex != null) {
                        mathWidgets[targetIndex] = updater(mathWidgets[targetIndex]).copy(
                            pageIndex = mathPageIndex,
                            storageRole = MathWidgetStorageRole.WORKSPACE,
                            workspaceId = workspaceId,
                            workspacePageId = workspacePageId,
                        )
                    }
                },
                screenToDocument = { x, y -> viewportTransformState.value.screenToDocument(Offset(x, y)) },
                hitRadiusPx = mathHitRadiusPx,
                displayScaleProvider = { viewportTransformState.value.safeScale },
                interactionReadyProvider = { mathWidgetsLoaded },
                functionGeometryProvider = { mathOverlayViewRef.value?.preparedFunctions },
                onWidgetsChanged = { changedWidgetIds ->
                    rebuildDependents(changedWidgetIds)
                    changedWidgetIds.firstOrNull()?.let { changedWidgetId ->
                        selectedWidgetIndex = mathWidgets.indexOfFirst { it.id == changedWidgetId && it.pageIndex == mathPageIndex }.takeIf { it >= 0 }
                    }
                    refreshOverlay()
                    // MOVE remains memory-only; one idle/latest snapshot is queued instead.
                    scheduleMathWidgetsPersist()
                },
                onDragFinished = {
                    refreshOverlay()
                    persistMathWidgets()
                },
                onFocusedWidgetChanged = { focusedWidgetId ->
                    selectedWidgetIndex = focusedWidgetId?.let { id -> mathWidgets.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                },
                onWidgetTapped = { widgetId, toolType ->
                    val widgetIndex = mathWidgets.indexOfFirst { it.id == widgetId }
                    if (widgetIndex < 0) return@MathTouchRouter
                    val tappedWidget = mathWidgets.getOrNull(widgetIndex)
                    if (tappedWidget.isPointWidget()) {
                        openPointSettings(widgetIndex)
                    } else if (tappedWidget.isLineWidget()) {
                        openLineSettings(widgetIndex)
                    } else if (tappedWidget.isCircleWidget()) {
                        openCircleSettings(widgetIndex)
                    } else if (tappedWidget.isFunctionWidget()) {
                        openFunctionSettings(widgetIndex)
                    } else if (!showMathEditor || !mathEditorRequest.requiresCanvasSelection()) {
                        openMathEditorForWidget(widgetIndex)
                    }
                }
            )
        ).also {
            it.allowStylusDirectInteraction = true
            it.allowRotationHandleInteraction = false
        }
    }

    DisposableEffect(mathInputHandler) {
        onDispose { mathInputHandler.cancelInteraction() }
    }

    val previewSourceWidgets = mathWidgets.toList()
    val constructionLabels = androidx.compose.ui.platform.LocalContext.current.let { remember(it) { com.lavacrafter.notes.math.MathConstructionLabels.of(it) } }
    LaunchedEffect(showMathEditor, mathEditorRequest, previewSourceWidgets) {
        editorPreviewWidgets = if (!showMathEditor || !mathEditorRequest.numericInputsReady) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                constructionSolver.build(debounceMillis = MATH_CONSTRUCTION_SOLVE_DEBOUNCE_MS) { solver ->
                    buildMathWidgetsFromRequest(mathEditorRequest, previewSourceWidgets, solver = solver, labels = constructionLabels)
                }.map { it.asPreview() }
            }
        }
        refreshOverlay()
    }

    // Exact coordinates and measurements for typed and constructed objects, computed by the math
    // plugin off the main thread. Geometry is never changed; only matching objects receive values.
    LaunchedEffect(previewSourceWidgets, mathWidgetsLoaded) {
        if (!mathWidgetsLoaded) return@LaunchedEffect
        delay(MATH_EXACT_GEOMETRY_DEBOUNCE_MS)
        val enriched = withContext(Dispatchers.Default) { exactGeometry.enrich(previewSourceWidgets) }
        val changes = com.lavacrafter.notes.math.mergeExactValues(mathWidgets.toList(), enriched)
        if (changes.isEmpty()) return@LaunchedEffect
        changes.forEach { (index, widget) -> if (index < mathWidgets.size && mathWidgets[index].id == widget.id) mathWidgets[index] = widget }
        refreshOverlay()
        scheduleMathWidgetsPersist()
    }

    LaunchedEffect(focused, mathWidgetsLoaded) {
        if (!focused && mathWidgetsLoaded) {
            mathSaveDebounceJob?.cancel()
            mathSaveDebounceJob = null
            try {
                persistMathPageState(captureMathPageState())
                mathDraftState.saveErrorMessage = null
                refreshMathPreviewLatest()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) throw t
                mathDraftState.saveErrorMessage = mathSaveFailedMessage
            }
        }
    }

    LaunchedEffect(showMathEditor) {
        mathInputHandler.bubblePreviewEnabled = showMathEditor
        refreshOverlay()
    }

    LaunchedEffect(showMathEditor, mathEditorRequest.operation, mathEditorRequest.pointMode) {
        val supportsPinnedPointHover =
            mathEditorRequest.operation == MathEditorOperation.POINT &&
                mathEditorRequest.pointMode in setOf(
                    MathPointDefinitionMode.COORDINATE,
                    MathPointDefinitionMode.INTEGER,
                    MathPointDefinitionMode.INTERSECTION
                )
        if (!showMathEditor || !supportsPinnedPointHover) {
            stylusPointPreviewPinned = false
        }
    }

    LaunchedEffect(showMathEditor, mathEditorRequest.operation, mathEditorRequest.circleMode, mathEditorRequest.circlePoint2) {
        val supportsCircleThirdPointHover =
            mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                mathEditorRequest.circleMode == MathCircleDefinitionMode.THREE_POINT &&
                mathEditorRequest.circlePoint2 != null
        if (!showMathEditor || !supportsCircleThirdPointHover) {
            circleThirdPointPreviewPinned = false
        }
    }

    LaunchedEffect(showMathEditor, mathEditorRequest.operation, mathEditorRequest.circleMode, mathEditorRequest.circleCenter) {
        val supportsCircleRadiusHover =
            mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                mathEditorRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                mathEditorRequest.circleCenter != null
        if (!showMathEditor || !supportsCircleRadiusHover) {
            circleRadiusPreviewPinned = false
        }
    }

    LaunchedEffect(noteId, workspaceId, workspacePageId) {
        mathWidgetsLoaded = false
        mathWidgetsLoadFailed = false
        mathInputHandler.cancelInteraction()
        mathSelectionPreviewWidgetIndex = null
        selectedWidgetIndex = null
        val result = try {
            if (workspaceId == DEFAULT_MATH_WORKSPACE_ID && workspacePageId == DEFAULT_MATH_WORKSPACE_PAGE_ID) {
                contentRepository.ensureDefaultMathWorkspacePage(noteId)
            }
            val loader: suspend () -> List<MathWidget> = {
                contentRepository.loadMathWorkspaceWidgets(noteId, workspaceId, workspacePageId)
            }
            pageSession.loadOnce(loader)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.e("MathPageScreen", "loadNote failed noteId=$noteId", t)
            mathWidgetsLoadFailed = true
            emptyList()
        }

        val workspaceWidgets = result
            .map {
                normalizeMathWorkspaceWidget(it).copy(
                    pageIndex = mathPageIndex,
                    storageRole = MathWidgetStorageRole.WORKSPACE,
                    workspaceId = workspaceId,
                    workspacePageId = workspacePageId,
                )
            }
        if (mathWidgets != workspaceWidgets) {
            mathWidgets.clear()
            mathWidgets.addAll(workspaceWidgets)
        }
        selectedWidgetIndex = workspaceWidgets.lastIndex.takeIf { workspaceWidgets.isNotEmpty() }
        mathWidgetsLoaded = !mathWidgetsLoadFailed
        if (mathWidgetsLoadFailed) {
            mathDraftState.saveErrorMessage = mathLoadFailedMessage
        }
        refreshOverlay()
    }

    // In a split workspace this pane may sit low on the screen, where the keyboard covers part of
    // it; editor panels are kept to the uncovered part so their fields and buttons stay reachable.
    val imeDensity = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(imeDensity)
    val windowHeight = androidx.compose.ui.platform.LocalView.current.rootView.height
    var paneBottomInWindow by remember { mutableIntStateOf(0) }
    val mathKeypad = remember { com.lavacrafter.notes.math.input.MathKeypadController() }
    var mathKeypadHeight by remember { mutableIntStateOf(0) }
    val keyboardOverlap = with(imeDensity) {
        val ime = if (imeBottom == 0) 0.dp else (paneBottomInWindow - (windowHeight - imeBottom)).coerceAtLeast(0).toDp()
        if (mathKeypad.visible) maxOf(ime, mathKeypadHeight.toDp()) else ime
    }
    androidx.compose.runtime.CompositionLocalProvider(com.lavacrafter.notes.math.input.LocalMathKeypad provides mathKeypad) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { paneBottomInWindow = it.boundsInWindow().bottom.roundToInt() }
            .background(ComposeColor(0xFFF5F2EA))
    ) {
        val viewportWidth = canvasSize.width.coerceAtLeast(1f)
        val viewportHeight = canvasSize.height.coerceAtLeast(1f)
        val contentTopInset = 0f

        fun setWorkspaceScale(targetScale: Float) {
            val currentTransform = viewportTransformState.value
            val anchorPoint = Offset(viewportWidth * 0.5f, (viewportHeight + contentTopInset) * 0.5f)
            val anchorDocumentPoint = currentTransform.screenToDocument(anchorPoint)
            val clampedScale = targetScale.coerceIn(0.25f, MAX_MATH_WORKSPACE_SCALE)
            scale = clampedScale
            offsetX = anchorPoint.x - anchorDocumentPoint.x * clampedScale
            offsetY = anchorPoint.y + anchorDocumentPoint.y * clampedScale
        }

        LaunchedEffect(
            viewportWidth,
            viewportHeight,
            scale,
            returnTarget?.editingEmbedId,
            returnTarget?.targetContentViewportLeft,
            returnTarget?.targetContentViewportTop,
            returnTarget?.targetContentViewportRight,
            returnTarget?.targetContentViewportBottom,
            appliedReturnTargetFocus,
        ) {
            if (appliedReturnTargetFocus || scale <= 0f || viewportWidth <= 1f || viewportHeight <= 1f) {
                return@LaunchedEffect
            }
            val targetViewport = returnTarget?.targetContentViewport() ?: run {
                appliedReturnTargetFocus = true
                return@LaunchedEffect
            }
            val (fittedScale, fittedOffsetX, fittedOffsetY) = fitViewportToTargetRect(
                targetRect = targetViewport,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
            )
            scale = fittedScale
            offsetX = fittedOffsetX
            offsetY = fittedOffsetY
            appliedReturnTargetFocus = true
        }

        val viewportRect = remember(scale, offsetX, offsetY, viewportWidth, viewportHeight) {
            val corners = listOf(
                viewportTransform.screenToDocument(Offset(0f, 0f)),
                viewportTransform.screenToDocument(Offset(viewportWidth, 0f)),
                viewportTransform.screenToDocument(Offset(0f, viewportHeight)),
                viewportTransform.screenToDocument(Offset(viewportWidth, viewportHeight))
            )
            val minX = corners.minOf { it.x }
            val maxX = corners.maxOf { it.x }
            val minY = corners.minOf { it.y }
            val maxY = corners.maxOf { it.y }
            RectF(minX, minY, maxX, maxY)
        }

        fun handleMathTouch(event: MotionEvent): Boolean {
            if (mathDraftState.returnInFlight) {
                return true
            }
            if (!mathWidgetsLoaded) {
                return false
            }
            val pointerCount = event.pointerCount
            if (pointerCount == 0) {
                return false
            }
            val actionIndex = event.actionIndex.coerceIn(0, pointerCount - 1)
            val toolType = if (actionIndex in 0 until pointerCount) event.getToolType(actionIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
            val isStylusTool = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
            val isMouseTool = toolType == MotionEvent.TOOL_TYPE_MOUSE
            val isFingerTool = toolType == MotionEvent.TOOL_TYPE_FINGER
            val isDirectMathTool = isFingerTool || isStylusTool || isMouseTool
            val isHoverEvent = event.actionMasked == MotionEvent.ACTION_HOVER_ENTER || event.actionMasked == MotionEvent.ACTION_HOVER_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_EXIT
            val isPlacementSelection = showMathEditor && mathEditorRequest.requiresCanvasSelection()
            if (embedSelectionModeEnabled) {
                if (!isDirectMathTool || event.pointerCount != 1 || isHoverEvent) {
                    return true
                }
                val screenPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
                val documentPoint = viewportTransformState.value.screenToDocument(screenPoint)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        gestureMode = MathGestureMode.NONE
                        activePanPointerId = event.getPointerId(actionIndex)
                        embedSelectionStartMathPoint = documentPoint
                        embedSelectionCurrentMathPoint = documentPoint
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val pointerIndex = event.findPointerIndex(activePanPointerId).takeIf { it != -1 } ?: actionIndex
                        if (pointerIndex != -1) {
                            embedSelectionCurrentMathPoint = viewportTransformState.value.screenToDocument(
                                Offset(event.getX(pointerIndex), event.getY(pointerIndex)),
                            )
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                        embedSelectionCurrentMathPoint = documentPoint
                        activePanPointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        activePanPointerId = MotionEvent.INVALID_POINTER_ID
                        resetEmbedSelectionState(keepMode = true)
                        return true
                    }
                }
            }
            if (
                !showMathEditor &&
                !pointSettingsVisible &&
                !lineSettingsVisible &&
                !circleSettingsVisible &&
                !functionSettingsVisible &&
                isHoverEvent &&
                (isStylusTool || isMouseTool)
            ) {
                if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
                    setMathSelectionPreview(null)
                    mathOverlayViewRef.value?.hoveredHole = null
                    return true
                }
                val screenPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
                // P6-3: a pen over a removable hole previews its exact coordinates.
                mathOverlayViewRef.value?.let { overlay -> overlay.hoveredHole = overlay.holeNear(screenPoint, with(density) { 24.dp.toPx() }) }
                val documentPoint = viewportTransformState.value.screenToDocument(screenPoint)
                val targetIndex = mathInputHandler.pickTargetAt(documentPoint).widgetIndexOrNull(mathWidgets)
                setMathSelectionPreview(targetIndex?.takeIf {
                        mathWidgets.getOrNull(it).isPointWidget() ||
                        mathWidgets.getOrNull(it).isLineWidget() ||
                        mathWidgets.getOrNull(it).isCircleWidget() ||
                        mathWidgets.getOrNull(it).isFunctionWidget()
                })
                return targetIndex != null
            }
            if (isPlacementSelection && isStylusTool) {
                val screenPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
                val documentPoint = viewportTransformState.value.screenToDocument(screenPoint)
                val shouldSnapIntegerPoint =
                    mathEditorRequest.operation == MathEditorOperation.POINT &&
                        mathEditorRequest.pointMode == MathPointDefinitionMode.INTEGER &&
                        toolType == MotionEvent.TOOL_TYPE_STYLUS &&
                        (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)
                val selectionPoint = if (shouldSnapIntegerPoint) {
                    snapIntegerPointForStylus(
                        documentPoint = documentPoint,
                        screenPoint = screenPoint,
                        viewportTransform = viewportTransformState.value,
                        maxScreenDistancePx = with(density) { 18.dp.toPx() }
                    )
                } else {
                    documentPoint
                }
                val supportsPinnedPointHover =
                    mathEditorRequest.operation == MathEditorOperation.POINT &&
                        mathEditorRequest.pointMode in setOf(MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER)
                val supportsPointIntersectionHover =
                    mathEditorRequest.operation == MathEditorOperation.POINT &&
                        mathEditorRequest.pointMode == MathPointDefinitionMode.INTERSECTION
                val supportsAngleLineHover =
                    mathEditorRequest.operation == MathEditorOperation.LINE &&
                        mathEditorRequest.lineMode == MathLineDefinitionMode.ANGLE &&
                        mathEditorRequest.selectedWidgetIds.size == 1
                val isSearchOperation = mathEditorRequest.operation in setOf(
                    MathEditorOperation.INTERSECTION,
                    MathEditorOperation.ZERO,
                    MathEditorOperation.EXTREMUM_MIN,
                    MathEditorOperation.EXTREMUM_MAX
                )
                val target = if (isSearchOperation && mathEditorRequest.selectedWidgetIds.isEmpty()) {
                    mathInputHandler.pickSearchTargetAt(documentPoint)
                } else {
                    mathInputHandler.pickTargetAt(documentPoint)
                }
                if (isHoverEvent) {
                    val previewRequest = when {
                        supportsPinnedPointHover && !stylusPointPreviewPinned -> {
                            val isIntegerPoint = mathEditorRequest.pointMode == MathPointDefinitionMode.INTEGER
                            val hoverPoint = if (target is MathWidgetPickTarget.PointOnLine) {
                                target.projectedPoint
                            } else if (isIntegerPoint) {
                                com.lavacrafter.notes.math.MathPoint(
                                    selectionPoint.x.roundToInt().toDouble(),
                                    selectionPoint.y.roundToInt().toDouble(),
                                )
                            } else {
                                com.lavacrafter.notes.math.MathPoint.from(selectionPoint)
                            }
                            mathEditorRequest.copy(
                                point = hoverPoint,
                                pointConstraintWidgetId = if (target is MathWidgetPickTarget.PointOnLine) target.widgetId else null,
                                pointConstraintLineIndex = if (target is MathWidgetPickTarget.PointOnLine) target.lineIndex else null
                            )
                        }

                        supportsPointIntersectionHover && !stylusPointPreviewPinned -> {
                            mathEditorRequest.copy(
                                point = null,
                                guess = com.lavacrafter.notes.math.MathPoint.from(selectionPoint),
                                pointConstraintWidgetId = null,
                                pointConstraintLineIndex = null,
                                selectedWidgetIds = emptyList()
                            )
                        }

                        supportsAngleLineHover -> {
                            val startPoint = mathWidgets
                                .firstOrNull { it.id == mathEditorRequest.selectedWidgetIds.firstOrNull() }
                                .firstPointDocumentOrNull()
                            startPoint?.takeUnless { angleLinePreviewPinned }?.let { start ->
                                val end = resolveAngleLengthLineEnd(
                                    start = com.lavacrafter.notes.math.MathPoint.from(start),
                                    candidate = com.lavacrafter.notes.math.MathPoint.from(selectionPoint),
                                    lockedAngleDegrees = mathEditorRequest.lineAngleDegrees,
                                    lockedLength = mathEditorRequest.lineLength,
                                )
                                mathEditorRequest.copy(
                                    lineStart = com.lavacrafter.notes.math.MathPoint.from(start),
                                    lineEnd = end,
                                )
                            }
                        }

                        isSearchOperation -> {
                            val hasSelectedSearchWidget = mathEditorRequest.selectedWidgetIds.isNotEmpty()
                            if (!hasSelectedSearchWidget) {
                                null
                            } else {
                            val searchOrientation = mathEditorRequest.primarySearchOrientation(mathWidgets.toList())
                            val hoverAxisValue = when (searchOrientation) {
                                GraphOrientation.Y_OF_X -> selectionPoint.x
                                GraphOrientation.X_OF_Y -> selectionPoint.y
                            }
                            when (mathEditorRequest.searchSelectionMode) {
                                com.lavacrafter.notes.math.MathSearchSelectionMode.START_BOUNDARY -> mathEditorRequest.copy(searchStartValue = hoverAxisValue.toDouble())
                                com.lavacrafter.notes.math.MathSearchSelectionMode.END_BOUNDARY -> {
                                    val startValue = mathEditorRequest.searchStartValue
                                    if (startValue != null && hoverAxisValue > startValue) {
                                        mathEditorRequest.copy(searchEndValue = hoverAxisValue.toDouble())
                                    } else {
                                        null
                                    }
                                }
                                com.lavacrafter.notes.math.MathSearchSelectionMode.GUESS -> mathEditorRequest.copy(
                                    guess = com.lavacrafter.notes.math.MathPoint.from(selectionPoint),
                                )
                            }
                            }
                        }

                        mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                            mathEditorRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                            mathEditorRequest.circleCenter != null &&
                            !circleRadiusPreviewPinned &&
                            (mathEditorRequest.circleRadius == null || mathEditorRequest.circleRadiusPoint != null) -> {
                            val circleCenter = mathEditorRequest.circleCenter!!
                            val radiusPoint = com.lavacrafter.notes.math.MathPoint.from(selectionPoint)
                            mathEditorRequest.copy(
                                circleRadiusPoint = radiusPoint,
                                circleRadius = circleCenter.distanceTo(radiusPoint),
                            )
                        }

                        mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                            mathEditorRequest.circleMode == MathCircleDefinitionMode.THREE_POINT &&
                            mathEditorRequest.circlePoint1 != null &&
                            mathEditorRequest.circlePoint2 != null &&
                            !circleThirdPointPreviewPinned -> {
                            mathEditorRequest.copy(
                                circlePoint3 = com.lavacrafter.notes.math.MathPoint.from(selectionPoint),
                            )
                        }

                        else -> null
                    }
                    if (previewRequest != null && previewRequest != mathEditorRequest) {
                        setMathEditorRequest(previewRequest)
                        refreshOverlay()
                    }
                    setMathSelectionPreview(
                        when (event.actionMasked) {
                            MotionEvent.ACTION_HOVER_EXIT -> null
                            else -> target.widgetIndexOrNull(mathWidgets)?.takeIf { index ->
                                when {
                                    mathEditorRequest.operation == MathEditorOperation.LINE -> mathWidgets.getOrNull(index).isPointWidget()
                                    mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                                        mathEditorRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                                        mathEditorRequest.circleCenter == null -> mathWidgets.getOrNull(index).isPointWidget()
                                    isSearchOperation && mathEditorRequest.selectedWidgetIds.isEmpty() ->
                                        mathWidgets.getOrNull(index).isSearchTargetWidget()
                                    else -> true
                                }
                            }
                        }
                    )
                    return true
                }
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                    val updatedRequest = mathEditorRequest.applyCanvasSelection(
                        target = target,
                        documentPoint = selectionPoint,
                        widgets = mathWidgets.toList()
                    )
                    if (supportsPinnedPointHover || supportsPointIntersectionHover) {
                        stylusPointPreviewPinned = true
                    }
                    if (
                        mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                        mathEditorRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                        mathEditorRequest.circleCenter != null &&
                        updatedRequest.circleRadiusPoint != null
                    ) {
                        circleRadiusPreviewPinned = true
                    }
                    if (
                        mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                        mathEditorRequest.circleMode == MathCircleDefinitionMode.THREE_POINT &&
                        mathEditorRequest.circlePoint1 != null &&
                        mathEditorRequest.circlePoint2 != null &&
                        updatedRequest.circlePoint3 != null
                    ) {
                        circleThirdPointPreviewPinned = true
                    }
                    if (
                        mathEditorRequest.operation == MathEditorOperation.LINE &&
                        mathEditorRequest.lineMode == MathLineDefinitionMode.ANGLE &&
                        updatedRequest.lineEnd != null
                    ) {
                        angleLinePreviewPinned = true
                    }
                    if (updatedRequest != mathEditorRequest) {
                        commitMathSelection(updatedRequest)
                    } else {
                        setMathSelectionPreview(null)
                    }
                    return true
                }
                return true
            }
            if (gestureMode == MathGestureMode.ROUTER && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                // A second finger: the gesture is a pinch or pan, not a drag of what the first finger
                // touched (else the page could not be zoomed with a finger starting on an object).
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                try { mathInputHandler.onTouchEvent(cancel) } finally { cancel.recycle() }
                gestureMode = MathGestureMode.TRANSFORM
                lastTransformCentroid = event.centroid()
                lastTransformSpan = event.averageSpan().coerceAtLeast(1f)
                activePanPointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }
            if (gestureMode == MathGestureMode.ROUTER) {
                mathInputHandler.onTouchEvent(event)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    gestureMode = MathGestureMode.NONE
                    activePanPointerId = MotionEvent.INVALID_POINTER_ID
                }
                return true
            }

            if (isDirectMathTool && event.pointerCount == 1 && event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (!isPlacementSelection && mathInputHandler.onTouchEvent(event)) {
                    gestureMode = MathGestureMode.ROUTER
                    return true
                }
                if (!isFingerTool) {
                    return false
                }
                gestureMode = MathGestureMode.PAN
                activePanPointerId = event.getPointerId(actionIndex)
                lastPanPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
                return true
            }

            if (event.pointerCount >= 2) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                        gestureMode = MathGestureMode.TRANSFORM
                        lastTransformCentroid = event.centroid()
                        lastTransformSpan = event.averageSpan().coerceAtLeast(1f)
                        activePanPointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (gestureMode != MathGestureMode.TRANSFORM) {
                            gestureMode = MathGestureMode.TRANSFORM
                            lastTransformCentroid = event.centroid()
                            lastTransformSpan = event.averageSpan().coerceAtLeast(1f)
                        }

                        val currentCentroid = event.centroid()
                        val currentSpan = event.averageSpan().coerceAtLeast(1f)
                        val previousScale = scale.coerceAtLeast(0.001f)
                        scale = (scale * (currentSpan / lastTransformSpan.coerceAtLeast(1f))).coerceIn(0.25f, MAX_MATH_WORKSPACE_SCALE)
                        val scaleRatio = scale / previousScale
                        val pan = currentCentroid - lastTransformCentroid
                        val adjustedOffsetX = (offsetX + pan.x - currentCentroid.x) * scaleRatio + currentCentroid.x
                        val adjustedOffsetY = (offsetY + pan.y - currentCentroid.y) * scaleRatio + currentCentroid.y
                        offsetX = adjustedOffsetX
                        offsetY = adjustedOffsetY
                        lastTransformCentroid = currentCentroid
                        lastTransformSpan = currentSpan
                        return true
                    }

                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        gestureMode = MathGestureMode.NONE
                        activePanPointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }
                }
            }

            if (gestureMode == MathGestureMode.PAN) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val pointerIndex = event.findPointerIndex(activePanPointerId).takeIf { it != -1 } ?: actionIndex
                        if (pointerIndex != -1) {
                            val currentPoint = Offset(event.getX(pointerIndex), event.getY(pointerIndex))
                            val delta = currentPoint - lastPanPoint
                            offsetX += delta.x
                            offsetY += delta.y
                            lastPanPoint = currentPoint
                            return true
                        }
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        gestureMode = MathGestureMode.NONE
                        activePanPointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }
                }
            }

            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                gestureMode = MathGestureMode.NONE
                activePanPointerId = MotionEvent.INVALID_POINTER_ID
            }

            return false
        }

        @Composable
        fun mathToolbarAction(
            label: String,
            icon: androidx.compose.ui.graphics.vector.ImageVector,
            onClick: () -> Unit
        ) {
            MathToolbarButton(
                label = label,
                icon = icon,
                onClick = { if (!mathDraftState.returnInFlight) onClick() },
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = ComposeColor(0xFF262A31),
                tonalElevation = 4.dp,
                shadowElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(2f)
            ) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = ::handleMathBack,
                        enabled = !mathDraftState.returnInFlight,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.math_back),
                            tint = ComposeColor.White
                        )
                    }
                    mathDraftState.saveErrorMessage?.let { message ->
                        Text(message, color = ComposeColor(0xFFFFB4AB))
                    }
                    // P7-C1: constructions the page does not show (undefined) or shows faded (outdated),
                    // first in the bar so it is seen.
                    // Review H2: with them, functions the plugin could not prepare (not drawn, so not tappable).
                    val notPrepared = latestPreparedFunctions.value.let { prepared -> mathWidgets.filter(prepared::notPrepared) }
                    val unresolved = mathWidgets.unresolvedMathWidgets().let { undefined -> undefined + notPrepared.filterNot { it in undefined } }
                    if (unresolved.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { if (!mathDraftState.returnInFlight) undefinedListVisible = true },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.heightIn(min = 44.dp).testTag("math_undefined_chip")
                        ) {
                            Text(stringResource(R.string.math_undefined_chip, unresolved.size))
                        }
                    }


                    mathToolbarAction(stringResource(R.string.math_toolbar_point), Icons.Default.FiberManualRecord) { openMathEditor(MathEditorOperation.POINT) }
                    mathToolbarAction(stringResource(R.string.math_toolbar_line), Icons.Default.HorizontalRule) { openMathEditor(MathEditorOperation.LINE) }
                    mathToolbarAction(stringResource(R.string.math_toolbar_circle), Icons.Default.Circle) { openMathEditor(MathEditorOperation.CIRCLE) }
                    mathToolbarAction(stringResource(R.string.math_toolbar_function), Icons.Default.Functions) { openMathEditor(MathEditorOperation.FUNCTION) }
                    FilledTonalButton(
                        onClick = {
                            if (!mathDraftState.returnInFlight) {
                                hideEditorAndSettingsFloats()
                                clearPinnedPreviews()
                                embedSelectionModeEnabled = true
                                activePanPointerId = MotionEvent.INVALID_POINTER_ID
                                gestureMode = MathGestureMode.NONE
                            }
                        },
                        enabled = returnTarget != null && !mathDraftState.returnInFlight,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Icon(imageVector = Icons.Default.ZoomIn, contentDescription = stringResource(R.string.math_toolbar_embed), modifier = Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.math_toolbar_embed))
                    }
                    FilledTonalButton(
                        onClick = { if (!mathDraftState.returnInFlight) axisMenuExpanded = true },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Icon(imageVector = Icons.Default.GridOn, contentDescription = stringResource(R.string.math_toolbar_coordinates), modifier = Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.math_toolbar_coordinates))
                    }
                    if (undefinedListVisible && unresolved.isNotEmpty()) {
                        com.lavacrafter.notes.math.MathUndefinedObjectsDialog(
                            widgets = unresolved,
                            notPrepared = notPrepared.mapTo(mutableSetOf()) { it.id },
                            onDelete = { widget ->
                                val index = mathWidgets.indexOfFirst { it.id == widget.id }
                                if (index >= 0 && !mathDraftState.returnInFlight) {
                                    mathWidgets.removeAt(index)
                                    selectedWidgetIndex = null
                                    rebuildDependents(setOf(widget.id))
                                    refreshOverlay()
                                    persistMathWidgets()
                                }
                            },
                            onDismiss = { undefinedListVisible = false },
                        )
                    }
                    if (axisMenuExpanded) {
                        val coordinateContext = androidx.compose.ui.platform.LocalContext.current
                        val saveFailed = stringResource(R.string.math_coordinates_save_failed)
                        com.lavacrafter.notes.math.MathCoordinateSettingsDialog(
                            initial = pageCoordinates,
                            scale = scale,
                            onScale = ::setWorkspaceScale,
                            evaluate = { raw ->
                                val client = (coordinateContext.applicationContext as? com.lavacrafter.notes.LavaNoteApplication)
                                    ?.appContainer?.mathInputClient ?: com.lavacrafter.notes.math.compute.MathInputClient(coordinateContext)
                                client.evaluate(listOf(raw), 0).single()
                            },
                            onApply = { settings ->
                                axisMenuExpanded = false
                                pageCoordinates = settings
                                coordinateSaves.inFlight++
                                // As widget saves: outlives the screen, so leaving right after Apply still saves.
                                persistenceScope.launch {
                                    val failure = try {
                                        contentRepository.saveMathPageCoordinates(noteId, workspaceId, workspacePageId, settings)
                                        null
                                    } catch (t: Throwable) {
                                        if (t is java.util.concurrent.CancellationException) throw t
                                        t
                                    } finally { coordinateSaves.inFlight-- }
                                    if (failure == null) {
                                        pageStateStore.notifySourceChanged(noteId)
                                        refreshMathPreviewLatest()
                                    } else {
                                        Log.e("MathPageScreen", "Cannot save coordinates for page=$workspacePageId", failure)
                                        // Not rolled back to the settings before this Apply: a later Apply may have
                                        // saved since. What storage holds is shown once no save is running.
                                        loadPageCoordinates()
                                        mathDraftState.saveErrorMessage = saveFailed
                                    }
                                }
                            },
                            onDismiss = { axisMenuExpanded = false },
                        )
                    }
                    mathToolbarAction(stringResource(R.string.math_toolbar_transform), Icons.Default.Transform) {
                        openMathEditor(MathEditorOperation.ROTATE)
                    }
                    mathToolbarAction(stringResource(R.string.math_toolbar_clear), Icons.Default.DeleteSweep) {
                        if (!mathDraftState.returnInFlight) {
                            mathWidgets.clear()
                            selectedWidgetIndex = null
                            refreshOverlay()
                            persistMathWidgets()
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("math_paper_canvas")
                    .onSizeChanged {
                        val nextSize = Size(it.width.toFloat(), it.height.toFloat())
                        if (nextSize.width <= 0f || nextSize.height <= 0f) return@onSizeChanged
                        if (scale <= 0f) {
                            scale = initialViewport?.scale ?: initialMathWorkspaceScale(nextSize.width, nextSize.height)
                            offsetX = (nextSize.width * 0.5 - (initialViewport?.centerX ?: 0.0) * scale).toFloat()
                            offsetY = (nextSize.height * 0.5 + (initialViewport?.centerY ?: 0.0) * scale).toFloat()
                        } else {
                            if (canvasSize != Size.Zero) {
                                offsetX += (nextSize.width - canvasSize.width) * 0.5f
                                offsetY += (nextSize.height - canvasSize.height) * 0.5f
                            } else if (initialViewport != null) {
                                offsetX = (nextSize.width * 0.5 - initialViewport.centerX * scale).toFloat()
                                offsetY = (nextSize.height * 0.5 + initialViewport.centerY * scale).toFloat()
                            }
                        }
                        canvasSize = nextSize
                    }
                    .zIndex(0f)
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawMathWorkspaceGrid(
                        viewportTransform = viewportTransformState.value,
                        widthPx = size.width,
                        heightPx = size.height,
                        topInsetPx = contentTopInset,
                        settings = pageCoordinates,
                    )
                }

                val pointSettingsPreview = settingsPreviewOrNull(pointSettingsVisible, pointSettingsPreviewWidget)
                val lineSettingsPreview = settingsPreviewOrNull(lineSettingsVisible, lineSettingsPreviewWidget)
                val circleSettingsPreview = settingsPreviewOrNull(circleSettingsVisible, circleSettingsPreviewWidget)
                val functionSettingsPreview = settingsPreviewOrNull(functionSettingsVisible, functionSettingsPreviewWidget)
                val functionPreviewWidgets = buildList {
                    if (showMathEditor) { mathIntersectionGuessPreviewWidget()?.let { add(it) }; addAll(editorPreviewWidgets) }
                    pointSettingsPreview?.let { add(it) }; lineSettingsPreview?.let { add(it) }
                    circleSettingsPreview?.let { add(it) }; functionSettingsPreview?.let { add(it) }
                }
                val liveFunctions = com.lavacrafter.notes.math.compute.rememberMathPreparedFunctions(
                    mathWidgets.toList() + functionPreviewWidgets, viewportRect, viewportTransformState.value.safeScale)
                SideEffect { latestPreparedFunctions.value = liveFunctions.functions }
                val functionMessage = liveFunctions.message(androidx.compose.ui.platform.LocalContext.current)

                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        MathOverlayView(ctx).apply {
                            setBackgroundColor(Color.TRANSPARENT)
                            showWidgetChrome = false
                            mathOverlayViewRef.value = this
                        }
                    },
                    update = { view ->
                        view.preparedFunctions = liveFunctions.functions
                        view.functionsStale = liveFunctions.stale
                        view.functionStatusText = functionMessage
                        view.scaleX = 1f
                        view.scaleY = 1f
                        view.translationX = 0f
                        view.translationY = 0f
                        view.pivotX = 0f
                        view.pivotY = 0f
                        view.viewportTransform = viewportTransformState.value
                        view.renderConfig = mathRenderConfig
                        view.viewportRect = viewportRect
                        view.mathWidgets = mathWidgets.toList()
                        view.previewWidgets = functionPreviewWidgets
                        val hiddenIds = mutableSetOf<Long>()
                        if (pointSettingsPreview != null) {
                            pointSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        if (lineSettingsPreview != null) {
                            lineSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        if (circleSettingsPreview != null) {
                            circleSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        if (functionSettingsPreview != null) {
                            functionSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        view.hiddenWidgetIds = hiddenIds
                        view.selectedWidgetIndex = selectedWidgetIndex
                        view.previewWidgetIndex = mathSelectionPreviewWidgetIndex
                        view.showAnchors = false
                        view.showWidgetChrome = false
                        view.invalidate()
                    }
                )

                if (
                    showMathEditor && mathEditorOperation in setOf(
                        MathEditorOperation.INTERSECTION,
                        MathEditorOperation.ZERO,
                        MathEditorOperation.EXTREMUM_MIN,
                        MathEditorOperation.EXTREMUM_MAX
                    )
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawSearchBoundaryPreview(
                            viewportTransform = viewportTransformState.value,
                            request = mathEditorRequest,
                            widgets = mathWidgets.toList()
                        )
                    }
                }

                if (
                    showMathEditor &&
                    mathEditorRequest.operation == MathEditorOperation.LINE &&
                    mathEditorRequest.lineMode == MathLineDefinitionMode.ANGLE
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawAngleLengthLinePreview(
                            viewportTransform = viewportTransformState.value,
                            request = mathEditorRequest,
                            widgets = mathWidgets.toList(),
                            renderConfig = mathRenderConfig,
                        )
                    }
                }

                if (embedSelectionModeEnabled) {
                    Canvas(modifier = Modifier.fillMaxSize().zIndex(1f)) {
                        currentEmbedSelectionRect()?.let { selectionRect ->
                            val topLeft = viewportTransformState.value.documentToScreen(Offset(selectionRect.left, selectionRect.top))
                            val bottomRight = viewportTransformState.value.documentToScreen(Offset(selectionRect.right, selectionRect.bottom))
                            drawRect(
                                color = ComposeColor(0x3342A5F5),
                                topLeft = Offset(min(topLeft.x, bottomRight.x), min(topLeft.y, bottomRight.y)),
                                size = Size(abs(bottomRight.x - topLeft.x), abs(bottomRight.y - topLeft.y)),
                            )
                            drawRect(
                                color = ComposeColor(0xFF1E88E5),
                                topLeft = Offset(min(topLeft.x, bottomRight.x), min(topLeft.y, bottomRight.y)),
                                size = Size(abs(bottomRight.x - topLeft.x), abs(bottomRight.y - topLeft.y)),
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp)
                            .zIndex(2f),
                        tonalElevation = 6.dp,
                        shadowElevation = 2.dp,
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    val selectionRect = currentEmbedSelectionRect()
                                    val target = returnTarget
                                    if (selectionRect != null && target != null) {
                                        val payload = MathEmbedInsertPayload(
                                            returnTarget = target,
                                            selectedRectLeft = selectionRect.left,
                                            selectedRectTop = selectionRect.top,
                                            selectedRectRight = selectionRect.right,
                                            selectedRectBottom = selectionRect.bottom,
                                        )
                                        saveMathAndNavigate {
                                            onConfirmEmbedSelection(payload)
                                            resetEmbedSelectionState()
                                        }
                                    }
                                },
                                enabled = currentEmbedSelectionRect() != null && returnTarget != null && !mathDraftState.returnInFlight,
                            ) {
                                Text(stringResource(R.string.math_confirm))
                            }
                            FilledTonalButton(
                                onClick = { resetEmbedSelectionState(keepMode = true) },
                                enabled = !mathDraftState.returnInFlight,
                            ) {
                                Text(stringResource(R.string.math_reselect))
                            }
                            FilledTonalButton(
                                onClick = { resetEmbedSelectionState() },
                                enabled = !mathDraftState.returnInFlight,
                            ) {
                                Text(stringResource(R.string.math_cancel))
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInteropFilter { event -> handleMathTouch(event) }
                )
            }
        }

        if (showMathEditor) {
            MathEditorDialog(
                modifier = Modifier.align(Alignment.TopStart).padding(bottom = keyboardOverlap),
                visible = showMathEditor,
                request = mathEditorRequest,
                widgets = mathWidgets.toList(),
                pageIndex = mathPageIndex,
                retainedDraft = mathDraftState.editorDraft,
                colorPresets = quickColorSettings.penColors,
                onColorSelected = { color -> scope.launch { appPreferences.setLastMathElementColor(color) } },
                onDismiss = ::clearEditorDraft,
                onDraftChange = { draft ->
                    if (draft == null) clearEditorDraft() else setMathEditorDraft(draft)
                },
                onRequestChange = { newRequest ->
                    val selectionChanged = newRequest.selectionChangedComparedTo(mathEditorRequest)
                    val updatedSelectedWidgetIndex = newRequest.selectedWidgetIndex
                    val supportsPinnedPointHover =
                        newRequest.operation == MathEditorOperation.POINT &&
                            newRequest.pointMode in setOf(
                                MathPointDefinitionMode.COORDINATE,
                                MathPointDefinitionMode.INTEGER,
                                MathPointDefinitionMode.INTERSECTION
                            )
                    if (!supportsPinnedPointHover) {
                        stylusPointPreviewPinned = false
                    }
                    val supportsCircleRadiusHover =
                        newRequest.operation == MathEditorOperation.CIRCLE &&
                            newRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                            newRequest.circleCenter != null
                    if (!supportsCircleRadiusHover || newRequest.circleRadiusPoint == null) {
                        circleRadiusPreviewPinned = false
                    }
                    val supportsCircleThirdPointHover =
                        newRequest.operation == MathEditorOperation.CIRCLE &&
                            newRequest.circleMode == MathCircleDefinitionMode.THREE_POINT &&
                            newRequest.circlePoint2 != null
                    if (!supportsCircleThirdPointHover || newRequest.circlePoint3 == null) {
                        circleThirdPointPreviewPinned = false
                    }
                    val supportsAngleLinePinnedPreview =
                        newRequest.operation == MathEditorOperation.LINE &&
                            newRequest.lineMode == MathLineDefinitionMode.ANGLE &&
                            newRequest.selectedWidgetIds.size == 1
                    if (!supportsAngleLinePinnedPreview || newRequest.lineEnd == null) {
                        angleLinePreviewPinned = false
                    }
                    setMathEditorRequest(newRequest)
                    mathEditorOperation = newRequest.operation
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                    if (selectionChanged) {
                        setMathSelectionPreview(null)
                    }
                    refreshOverlay()
                },
                onCreateWidgets = { newWidgets ->
                    if (newWidgets.isNotEmpty()) {
                        val normalizedWidgets = newWidgets.map { widget ->
                            normalizeMathWorkspaceWidget(widget).copy(
                                workspaceId = workspaceId,
                                workspacePageId = workspacePageId,
                            )
                        }
                        mathWidgets.addAll(normalizedWidgets)
                        selectedWidgetIndex = mathWidgets.lastIndex
                        setMathSelectionPreview(null)
                        refreshOverlay()
                        persistMathWidgets()
                        clearEditorDraft()
                    }
                }
            )
        }

        MathPointSettingsDialog(
            visible = pointSettingsVisible,
            widget = pointSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            retainedDraft = pointSettingsDraft,
            colorPresets = quickColorSettings.penColors,
            onPreviewChange = { preview ->
                if (pointSettingsVisible) {
                    pointSettingsPreviewWidget = preview
                    pointSettingsWidgetId?.let { widgetId ->
                        if (preview == null) mathDraftState.pointSettingsPreviews.remove(widgetId)
                        else mathDraftState.pointSettingsPreviews[widgetId] = preview
                    }
                }
                refreshOverlay()
            },
            onDraftStateChange = { draft ->
                pointSettingsDraft = draft
                pointSettingsWidgetId?.let { widgetId ->
                    if (draft == null) mathDraftState.pointSettingsDrafts.remove(widgetId)
                    else mathDraftState.pointSettingsDrafts[widgetId] = draft
                }
            },
            onDismiss = ::clearPointSettingsDraft,
            onDelete = {
                pointSettingsWidgetIndex?.let { deletePointWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = pointSettingsWidgetIndex ?: return@MathPointSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    scope.launch { appPreferences.setLastMathElementColor(updatedWidget.geoObjects.first().primaryColor()) }
                    selectedWidgetIndex = index
                    clearPointSettingsDraft()
                    rebuildDependents(setOf(updatedWidget.id))
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart).padding(bottom = keyboardOverlap)
        )

        MathLineSettingsDialog(
            visible = lineSettingsVisible,
            widget = lineSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            retainedDraft = lineSettingsDraft,
            colorPresets = quickColorSettings.penColors,
            onPreviewChange = { preview ->
                if (lineSettingsVisible) {
                    lineSettingsPreviewWidget = preview
                    lineSettingsWidgetId?.let { widgetId ->
                        if (preview == null) mathDraftState.lineSettingsPreviews.remove(widgetId)
                        else mathDraftState.lineSettingsPreviews[widgetId] = preview
                    }
                }
                refreshOverlay()
            },
            onDraftStateChange = { draft ->
                lineSettingsDraft = draft
                lineSettingsWidgetId?.let { widgetId ->
                    if (draft == null) mathDraftState.lineSettingsDrafts.remove(widgetId)
                    else mathDraftState.lineSettingsDrafts[widgetId] = draft
                }
            },
            onDismiss = ::clearLineSettingsDraft,
            onDelete = {
                lineSettingsWidgetIndex?.let { deleteLineWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = lineSettingsWidgetIndex ?: return@MathLineSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    scope.launch { appPreferences.setLastMathElementColor(updatedWidget.geoObjects.first().primaryColor()) }
                    selectedWidgetIndex = index
                    clearLineSettingsDraft()
                    rebuildDependents(setOf(updatedWidget.id))
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart).padding(bottom = keyboardOverlap)
        )

        MathCircleSettingsDialog(
            visible = circleSettingsVisible,
            widget = circleSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            retainedDraft = circleSettingsDraft,
            colorPresets = quickColorSettings.penColors,
            onPreviewChange = { preview ->
                if (circleSettingsVisible) {
                    circleSettingsPreviewWidget = preview
                    circleSettingsWidgetId?.let { widgetId ->
                        if (preview == null) mathDraftState.circleSettingsPreviews.remove(widgetId)
                        else mathDraftState.circleSettingsPreviews[widgetId] = preview
                    }
                }
                refreshOverlay()
            },
            onDraftStateChange = { draft ->
                circleSettingsDraft = draft
                circleSettingsWidgetId?.let { widgetId ->
                    if (draft == null) mathDraftState.circleSettingsDrafts.remove(widgetId)
                    else mathDraftState.circleSettingsDrafts[widgetId] = draft
                }
            },
            onDismiss = ::clearCircleSettingsDraft,
            onDelete = {
                circleSettingsWidgetIndex?.let { deleteCircleWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = circleSettingsWidgetIndex ?: return@MathCircleSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    scope.launch { appPreferences.setLastMathElementColor(updatedWidget.geoObjects.first().primaryColor()) }
                    selectedWidgetIndex = index
                    clearCircleSettingsDraft()
                    rebuildDependents(setOf(updatedWidget.id))
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart).padding(bottom = keyboardOverlap)
        )

        val tangentFailedText = androidx.compose.ui.res.stringResource(R.string.math_tangent_failed)
        val derivativeUnavailableText = androidx.compose.ui.res.stringResource(R.string.math_derivative_unavailable)
        val derivativeFailedText = androidx.compose.ui.res.stringResource(R.string.math_derivative_failed)
        MathFunctionSettingsDialog(
            visible = functionSettingsVisible,
            widget = functionSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            analysis = functionSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) }?.let { widget ->
                widget.geoObjects.firstNotNullOfOrNull { it as? GeoObject.FunctionGraph }?.let { latestPreparedFunctions.value.analysisFor(widget, it) }
            },
            retainedDraft = functionSettingsDraft,
            colorPresets = quickColorSettings.penColors,
            onPreviewChange = { preview ->
                if (functionSettingsVisible) {
                    functionSettingsPreviewWidget = preview
                    functionSettingsWidgetId?.let { widgetId ->
                        if (preview == null) mathDraftState.functionSettingsPreviews.remove(widgetId)
                        else mathDraftState.functionSettingsPreviews[widgetId] = preview
                    }
                }
                refreshOverlay()
            },
            onDraftStateChange = { draft ->
                functionSettingsDraft = draft
                functionSettingsWidgetId?.let { widgetId ->
                    if (draft == null) mathDraftState.functionSettingsDrafts.remove(widgetId)
                    else mathDraftState.functionSettingsDrafts[widgetId] = draft
                }
            },
            onDismiss = ::clearFunctionSettingsDraft,
            onDelete = {
                functionSettingsWidgetIndex?.let { deleteFunctionWidget(it) }
            },
            derivativeMessage = derivativeMessage,
            derivativeOf = functionSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) }?.dependency
                ?.takeIf { it.operation == MathEditorOperation.DERIVATIVE }?.sourceWidgetIds?.firstOrNull()
                ?.let { sourceId -> mathWidgets.firstOrNull { it.id == sourceId } }
                ?.let { source -> source.firstFunctionGraphOrNull()?.label ?: source.label },
            tangentMessage = tangentMessage,
            onTangent = onTangent@{ at ->
                // P7-C2: the tangent at the typed position, a line that follows its function.
                if (mathDraftState.returnInFlight) return@onTangent
                val source = functionSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) } ?: return@onTangent
                val graph = source.firstFunctionGraphOrNull() ?: return@onTangent
                val sideways = graph.orientation == com.lavacrafter.notes.math.GraphOrientation.X_OF_Y
                val request = MathEditorRequest(MathEditorOperation.TANGENT, MathPoint(0.0, 0.0), selectedWidgetIds = listOf(source.id),
                    guess = if (sideways) MathPoint(0.0, at.projection) else MathPoint(at.projection, 0.0),
                    scalarInputs = mapOf((if (sideways) "guessY" else "guessX") to at),
                    colorArgb = lastMathElementColor, measurementDisplayMode = com.lavacrafter.notes.math.MathMeasurementDisplayMode.ALWAYS_ON)
                val sources = mathWidgets.toList()
                val failed = tangentFailedText
                scope.launch {
                    val built = withContext(Dispatchers.Default) {
                        constructionSolver.build { solver -> buildMathWidgetsFromRequest(request, sources, solver = solver, labels = constructionLabels) }
                    }
                    if (!functionSettingsStillFor(source)) return@launch
                    if (built.isEmpty()) { tangentMessage = failed; return@launch }
                    clearFunctionSettingsDraft()
                    mathWidgets.addAll(built.map { widget ->
                        normalizeMathWorkspaceWidget(widget).copy(pageIndex = mathPageIndex, workspaceId = workspaceId, workspacePageId = workspacePageId)
                    })
                    selectedWidgetIndex = mathWidgets.lastIndex
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            onDerivative = onDerivative@{
                // P7-C2: the derivative of the saved function, as a new function that follows it.
                if (mathDraftState.returnInFlight) return@onDerivative
                val source = functionSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) } ?: return@onDerivative
                val graph = source.firstFunctionGraphOrNull() ?: return@onDerivative
                // A colour that looks different from its function's (a preset "black" is not quite 0xFF000000).
                fun distance(a: Int, b: Int) = kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) +
                    kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) +
                    kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b))
                val color = quickColorSettings.penColors.firstOrNull { distance(it, graph.color) > 150 } ?: android.graphics.Color.rgb(25, 118, 210)
                val request = MathEditorRequest(MathEditorOperation.DERIVATIVE, MathPoint(0.0, 0.0), selectedWidgetIds = listOf(source.id),
                    colorArgb = color, measurementDisplayMode = source.measurementDisplayMode)
                val sources = mathWidgets.toList()
                val unavailable = derivativeUnavailableText
                val failed = derivativeFailedText
                scope.launch {
                    val built = withContext(Dispatchers.Default) {
                        constructionSolver.build { solver -> buildMathWidgetsFromRequest(request, sources, solver = solver, labels = constructionLabels) }
                    }
                    if (!functionSettingsStillFor(source)) return@launch
                    if (built.isEmpty()) {
                        derivativeMessage = if (constructionSolver.derivativesUnavailable) unavailable else failed
                        return@launch
                    }
                    clearFunctionSettingsDraft()
                    mathWidgets.addAll(built.map { widget ->
                        normalizeMathWorkspaceWidget(widget).copy(pageIndex = mathPageIndex, workspaceId = workspaceId, workspacePageId = workspacePageId)
                    })
                    selectedWidgetIndex = mathWidgets.lastIndex
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            onConfirm = { updatedWidget ->
                val index = functionSettingsWidgetIndex ?: return@MathFunctionSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    scope.launch { appPreferences.setLastMathElementColor(updatedWidget.geoObjects.first().primaryColor()) }
                    selectedWidgetIndex = index
                    clearFunctionSettingsDraft()
                    rebuildDependents(setOf(updatedWidget.id))
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart).padding(bottom = keyboardOverlap)
        )
        // P7-D2: the math keypad of the focused math field, docked under the panels (they shrink above it).
        if (mathKeypad.visible) {
            com.lavacrafter.notes.math.input.MathKeypad(mathKeypad, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onSizeChanged { mathKeypadHeight = it.height })
        }
    }
    }
}

private enum class MathGestureMode {
    NONE,
    ROUTER,
    PAN,
    TRANSFORM
}

private fun MotionEvent.centroid(): Offset {
    if (pointerCount == 0) {
        return Offset.Zero
    }
    var sumX = 0f
    var sumY = 0f
    for (index in 0 until pointerCount) {
        sumX += getX(index)
        sumY += getY(index)
    }
    return Offset(sumX / pointerCount.toFloat(), sumY / pointerCount.toFloat())
}

private fun MotionEvent.averageSpan(): Float {
    if (pointerCount < 2) {
        return 0f
    }
    val centroid = centroid()
    var total = 0f
    for (index in 0 until pointerCount) {
        total += distanceTo(Offset(getX(index), getY(index)), centroid)
    }
    return total / pointerCount.toFloat()
}

private fun distanceTo(first: Offset, second: Offset): Float {
    return kotlin.math.hypot(first.x - second.x, first.y - second.y)
}

private fun DrawScope.drawSearchBoundaryPreview(
    viewportTransform: CanvasViewportTransform,
    request: MathEditorRequest,
    widgets: List<MathWidget>
) {
    val orientation = request.primarySearchOrientation(widgets)
    val previewAlpha = 0.14f
    val lineAlpha = 0.85f

    val startValue = request.searchStartValue
    val endValue = request.searchEndValue
    val guessPoint = request.guess

    when (orientation) {
        GraphOrientation.Y_OF_X -> {
            val startX = startValue?.let { viewportTransform.documentToScreen(Offset(it.toFloat(), 0f)).x }
            val endX = endValue?.let { viewportTransform.documentToScreen(Offset(it.toFloat(), 0f)).x }
            if (startX != null) {
                drawRect(
                    color = ComposeColor(0xFF1E88E5).copy(alpha = previewAlpha),
                    topLeft = Offset(0f, 0f),
                    size = androidx.compose.ui.geometry.Size(startX.coerceAtLeast(0f), size.height)
                )
                drawLine(
                    color = ComposeColor(0xFF1E88E5).copy(alpha = lineAlpha),
                    start = Offset(startX, 0f),
                    end = Offset(startX, size.height),
                    strokeWidth = 4f
                )
            }
            if (endX != null) {
                drawRect(
                    color = ComposeColor(0xFFE53935).copy(alpha = previewAlpha),
                    topLeft = Offset(endX.coerceAtMost(size.width), 0f),
                    size = androidx.compose.ui.geometry.Size((size.width - endX).coerceAtLeast(0f), size.height)
                )
                drawLine(
                    color = ComposeColor(0xFFE53935).copy(alpha = lineAlpha),
                    start = Offset(endX, 0f),
                    end = Offset(endX, size.height),
                    strokeWidth = 4f
                )
            }
        }

        GraphOrientation.X_OF_Y -> {
            val startY = startValue?.let { viewportTransform.documentToScreen(Offset(0f, it.toFloat())).y }
            val endY = endValue?.let { viewportTransform.documentToScreen(Offset(0f, it.toFloat())).y }
            if (startY != null) {
                drawRect(
                    color = ComposeColor(0xFF1E88E5).copy(alpha = previewAlpha),
                    topLeft = Offset(0f, 0f),
                    size = androidx.compose.ui.geometry.Size(size.width, startY.coerceAtLeast(0f))
                )
                drawLine(
                    color = ComposeColor(0xFF1E88E5).copy(alpha = lineAlpha),
                    start = Offset(0f, startY),
                    end = Offset(size.width, startY),
                    strokeWidth = 4f
                )
            }
            if (endY != null) {
                drawRect(
                    color = ComposeColor(0xFFE53935).copy(alpha = previewAlpha),
                    topLeft = Offset(0f, endY.coerceAtMost(size.height)),
                    size = androidx.compose.ui.geometry.Size(size.width, (size.height - endY).coerceAtLeast(0f))
                )
                drawLine(
                    color = ComposeColor(0xFFE53935).copy(alpha = lineAlpha),
                    start = Offset(0f, endY),
                    end = Offset(size.width, endY),
                    strokeWidth = 4f
                )
            }
        }
    }

    if (guessPoint != null) {
        val screenGuess = viewportTransform.documentToScreen(guessPoint.toOffset())
        drawCircle(
            color = ComposeColor(0xFFFFA000),
            radius = 10f,
            center = screenGuess
        )
        drawCircle(
            color = ComposeColor.White,
            radius = 4f,
            center = screenGuess
        )
    }
}

private fun DrawScope.drawAngleLengthLinePreview(
    viewportTransform: CanvasViewportTransform,
    request: MathEditorRequest,
    widgets: List<MathWidget>,
    renderConfig: com.lavacrafter.notes.math.MathRenderConfig,
) {
    val start = request.lineStart ?: request.selectedWidgetIds.firstOrNull()?.let { widgetId ->
        widgets.firstOrNull { it.id == widgetId }.firstPointDocumentOrNull()?.let(com.lavacrafter.notes.math.MathPoint::from)
    } ?: return
    val end = request.lineEnd ?: return
    val screenStart = viewportTransform.documentToScreen(start.toOffset())
    val screenEnd = viewportTransform.documentToScreen(end.toOffset())
    val dx = screenEnd.x - screenStart.x
    val dy = screenEnd.y - screenStart.y
    val screenLength = hypot(dx, dy)
    if (screenLength <= 1f) {
        return
    }

    val arcRadius = min(88f, max(40f, screenLength * 0.38f))
    val vectorAngle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    val northDelta = shortestAngleDelta(-90f, vectorAngle)
    val southDelta = shortestAngleDelta(90f, vectorAngle)
    val baseAngle = if (abs(northDelta) <= abs(southDelta)) -90f else 90f
    val sweep = shortestAngleDelta(baseAngle, vectorAngle)
    val angle = northSouthAngleDegrees(start.toOffset(), end.toOffset())
    val color = ComposeColor.Black

    drawArc(
        color = color,
        startAngle = baseAngle,
        sweepAngle = sweep,
        useCenter = false,
        topLeft = Offset(screenStart.x - arcRadius, screenStart.y - arcRadius),
        size = Size(arcRadius * 2f, arcRadius * 2f),
        style = Stroke(width = 4.5f)
    )

    val midAngle = Math.toRadians((baseAngle + sweep * 0.5f).toDouble())
    val labelPoint = Offset(
        x = screenStart.x + kotlin.math.cos(midAngle).toFloat() * (arcRadius + 18f),
        y = screenStart.y + kotlin.math.sin(midAngle).toFloat() * (arcRadius + 18f)
    )
    val label = "${com.lavacrafter.notes.math.MathNumberFormatter.format(angle.toDouble(), renderConfig.decimalPlaces)}°"
    drawIntoCanvas { canvas ->
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = android.graphics.Color.BLACK
            textSize = 44f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        canvas.nativeCanvas.drawText(label, labelPoint.x, labelPoint.y, paint)
    }
}

private fun MathWidget?.firstPointDocumentOrNull(): Offset? {
    val point = this?.geoObjects?.firstOrNull { it is GeoObject.Point } as? GeoObject.Point ?: return null
    return contentToDocument(com.lavacrafter.notes.math.MathPoint(point.x, point.y).toOffset())
}

private fun MathWidget?.isPointWidget(): Boolean {
    return this?.geoObjects?.any { it is GeoObject.Point } == true
}

private fun MathWidget?.isLineWidget(): Boolean {
    return this?.geoObjects?.any { it is GeoObject.LineSegment } == true
}

private fun MathWidget?.isCircleWidget(): Boolean {
    return this?.geoObjects?.any { it is GeoObject.Circle } == true
}

/** A function graph or, P7-B4, a curve: both open the function settings. */
private fun MathWidget?.isFunctionWidget(): Boolean {
    return this?.geoObjects?.any { it.isPlotted() } == true
}

private fun MathWidget?.isSearchTargetWidget(): Boolean {
    return this?.geoObjects?.any {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    } == true
}
