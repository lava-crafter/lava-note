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
import androidx.activity.ComponentActivity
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathCircleDefinitionMode
import com.lavacrafter.notes.math.MathCircleSettingsDialog
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.math.MathEditorDialog
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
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
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_PAGE_ID
import com.lavacrafter.notes.math.applyCanvasSelection
import com.lavacrafter.notes.math.asPreview
import com.lavacrafter.notes.math.defaultMathEditorRequest
import com.lavacrafter.notes.math.buildMathWidgetsFromDependency
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.createMathCircleWidget
import com.lavacrafter.notes.math.createMathLineWidget
import com.lavacrafter.notes.math.createMathPageWidget
import com.lavacrafter.notes.math.createMathPointWidget
import com.lavacrafter.notes.math.createMathPointWidgetAt
import com.lavacrafter.notes.math.createMathFunctionWidget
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
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.ui.system.WindowExperienceController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun rebuildDependentMathWidgets(
    widgets: MutableList<MathWidget>,
    changedWidgetIds: Set<Long>
): Boolean {
    if (changedWidgetIds.isEmpty()) {
        return false
    }

    var dirtySourceIds = changedWidgetIds.toMutableSet()
    var didRebuild = false
    repeat(16) {
        if (dirtySourceIds.isEmpty()) {
            return didRebuild
        }

        val snapshot = widgets.toList()
        val dependencyGroups = snapshot.withIndex()
            .mapNotNull { indexedWidget ->
                indexedWidget.value.dependency?.let { dependency -> indexedWidget.index to dependency }
            }
            .groupBy({ it.second.groupId }, { it.first to it.second })
            .values
            .map { group -> group.sortedBy { it.first } }
            .filter { group ->
                group.any { (_, dependency) -> dependency.sourceWidgetIds.any { sourceWidgetId -> sourceWidgetId in dirtySourceIds } }
            }
            .sortedByDescending { group -> group.first().first }

        if (dependencyGroups.isEmpty()) {
            return didRebuild
        }

        val nextDirtyIds = mutableSetOf<Long>()
        dependencyGroups.forEach { group ->
            val oldIndices = group.map { it.first }
            val oldWidgets = oldIndices.map { snapshot[it] }
            val dependency = oldWidgets.firstOrNull()?.dependency ?: return@forEach
            val rebuiltWidgets = buildMathWidgetsFromDependency(dependency, snapshot)

            oldIndices.sortedDescending().forEach { index ->
                widgets.removeAt(index)
            }

            if (rebuiltWidgets.isEmpty()) {
                nextDirtyIds.addAll(oldWidgets.map { it.id })
                didRebuild = true
                return@forEach
            }

            val preservedWidgets = rebuiltWidgets.mapIndexed { index, widget ->
                if (index < oldWidgets.size) {
                    normalizeMathWorkspaceWidget(
                        widget.copy(
                            id = oldWidgets[index].id,
                            measurementDisplayMode = oldWidgets[index].measurementDisplayMode,
                            pageIndex = oldWidgets[index].pageIndex,
                            workspaceId = oldWidgets[index].workspaceId,
                            workspacePageId = oldWidgets[index].workspacePageId,
                        )
                    )
                } else {
                    normalizeMathWorkspaceWidget(widget)
                }
            }
            widgets.addAll(oldIndices.first(), preservedWidgets)
            nextDirtyIds.addAll(preservedWidgets.map { it.id })
            if (oldWidgets.size > preservedWidgets.size) {
                nextDirtyIds.addAll(oldWidgets.drop(preservedWidgets.size).map { it.id })
            }
            didRebuild = true
        }

        dirtySourceIds = nextDirtyIds
    }

    return didRebuild
}

private fun normalizeMathWorkspaceWidget(widget: MathWidget): MathWidget {
    return widget.copy(
        backgroundColor = Color.TRANSPARENT,
        gridVisible = false,
        axisVisible = false,
        storageRole = MathWidgetStorageRole.WORKSPACE,
    )
}

private val mathAxisScaleOptions = listOf(
    "1x" to 1f,
    "2x" to 2f,
    "4x" to 4f,
    "8x" to 8f,
    "16x" to 16f,
    "32x" to 32f,
    "64x" to 64f,
    "128x" to 128f,
    "256x" to 256f,
    "512x" to 512f,
    "1024x" to 1024f
)

private const val DEFAULT_MATH_WORKSPACE_SCALE = 32f
private const val MAX_MATH_WORKSPACE_SCALE = 1024f

private fun initialMathWorkspaceScale(viewportWidth: Float, viewportHeight: Float): Float {
    val targetVisibleUnits = 10f
    val targetScale = min(viewportWidth, viewportHeight) / targetVisibleUnits
    return targetScale.coerceIn(DEFAULT_MATH_WORKSPACE_SCALE, MAX_MATH_WORKSPACE_SCALE)
}

private fun fitViewportToTargetRect(
    targetRect: RectF,
    viewportWidth: Float,
    viewportHeight: Float,
    paddingFactor: Float = 1.18f,
): Triple<Float, Float, Float> {
    val paddedWidth = (targetRect.width() * paddingFactor).coerceAtLeast(1f)
    val paddedHeight = (targetRect.height() * paddingFactor).coerceAtLeast(1f)
    val fittedScale = min(viewportWidth / paddedWidth, viewportHeight / paddedHeight)
        .coerceIn(0.25f, MAX_MATH_WORKSPACE_SCALE)
    val centerX = targetRect.centerX()
    val centerY = targetRect.centerY()
    val fittedOffsetX = viewportWidth * 0.5f - centerX * fittedScale
    val fittedOffsetY = viewportHeight * 0.5f + centerY * fittedScale
    return Triple(fittedScale, fittedOffsetX, fittedOffsetY)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MathPageScreen(
    noteId: Long,
    workspaceId: Long,
    workspacePageId: Long,
    contentRepository: DocumentSource,
    returnTarget: MathEmbedReturnTarget?,
    onConfirmEmbedSelection: (MathEmbedInsertPayload) -> Unit,
    onNavigateBack: () -> Unit,
    onPreviewPathUpdated: (String?) -> Unit,
    sharedSession: com.lavacrafter.notes.math.MathWorkspacePageSession? = null,
    retainedViewportState: com.lavacrafter.notes.math.MathPaneViewportState? = null,
    manageWindowExperience: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val persistenceScope = (context as? ComponentActivity)?.lifecycleScope ?: scope
    val density = LocalDensity.current
    val mathHitRadiusPx = with(density) { 40.dp.toPx() }
    // The editor has one routed source page. pageIndex remains a local renderer convenience only.
    val mathPageIndex = 0
    val rememberedMathWidgets = remember(noteId, workspaceId, workspacePageId) { mutableStateListOf<MathWidget>() }
    val mathWidgets = sharedSession?.widgets ?: rememberedMathWidgets
    val mathOverlayViewRef = remember { mutableStateOf<MathOverlayView?>(null) }
    var selectedWidgetIndex by remember(noteId) { mutableStateOf<Int?>(null) }
    var mathSelectionPreviewWidgetIndex by remember(noteId) { mutableStateOf<Int?>(null) }
    val rememberedViewportState = remember(noteId, workspaceId, workspacePageId) {
        com.lavacrafter.notes.math.MathPaneViewportState()
    }
    val viewportState = retainedViewportState ?: rememberedViewportState
    var scale by viewportState::scale
    var offsetX by viewportState::offsetX
    var offsetY by viewportState::offsetY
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
    var mathEditorOperation by remember(noteId) { mutableStateOf(MathEditorOperation.FUNCTION) }
    var showMathEditor by remember(noteId) { mutableStateOf(false) }
    var pointSettingsWidgetIndex by remember(noteId) { mutableStateOf<Int?>(null) }
    var pointSettingsPreviewWidget by remember(noteId) { mutableStateOf<MathWidget?>(null) }
    var lineSettingsWidgetIndex by remember(noteId) { mutableStateOf<Int?>(null) }
    var lineSettingsPreviewWidget by remember(noteId) { mutableStateOf<MathWidget?>(null) }
    var circleSettingsWidgetIndex by remember(noteId) { mutableStateOf<Int?>(null) }
    var circleSettingsPreviewWidget by remember(noteId) { mutableStateOf<MathWidget?>(null) }
    var functionSettingsWidgetIndex by remember(noteId) { mutableStateOf<Int?>(null) }
    var functionSettingsPreviewWidget by remember(noteId) { mutableStateOf<MathWidget?>(null) }
    var axisMenuExpanded by remember(noteId) { mutableStateOf(false) }
    var stylusPointPreviewPinned by remember(noteId) { mutableStateOf(false) }
    var circleRadiusPreviewPinned by remember(noteId) { mutableStateOf(false) }
    var circleThirdPointPreviewPinned by remember(noteId) { mutableStateOf(false) }
    var angleLinePreviewPinned by remember(noteId) { mutableStateOf(false) }
    var embedSelectionModeEnabled by remember(noteId) { mutableStateOf(false) }
    var embedSelectionStartMathPoint by remember(noteId) { mutableStateOf<Offset?>(null) }
    var embedSelectionCurrentMathPoint by remember(noteId) { mutableStateOf<Offset?>(null) }
    var mathEditorRequest by remember(noteId) {
        mutableStateOf(defaultMathEditorRequest(MathEditorOperation.FUNCTION, Offset.Zero, null, emptyList()))
    }
    var gestureMode by remember(noteId) { mutableStateOf(MathGestureMode.NONE) }
    var activePanPointerId by remember(noteId) { mutableStateOf(MotionEvent.INVALID_POINTER_ID) }
    var lastPanPoint by remember(noteId) { mutableStateOf(Offset.Zero) }
    var lastTransformCentroid by remember(noteId) { mutableStateOf(Offset.Zero) }
    var lastTransformSpan by remember(noteId) { mutableStateOf(0f) }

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

    fun resetEmbedSelectionState(keepMode: Boolean = false) {
        embedSelectionStartMathPoint = null
        embedSelectionCurrentMathPoint = null
        activePanPointerId = MotionEvent.INVALID_POINTER_ID
        if (!keepMode) {
            embedSelectionModeEnabled = false
        }
    }

    fun persistMathWidgets() {
        val workspaceWidgets = mathWidgets.map { widget ->
            normalizeMathWorkspaceWidget(widget).copy(
                pageIndex = mathPageIndex,
                storageRole = MathWidgetStorageRole.WORKSPACE,
                workspaceId = workspaceId,
                workspacePageId = workspacePageId,
            )
        }
        persistenceScope.launch {
            try {
                val save: suspend (List<MathWidget>) -> String? = { widgets ->
                    contentRepository.saveMathWorkspaceWidgets(
                        noteId = noteId,
                        workspaceId = workspaceId,
                        workspacePageId = workspacePageId,
                        widgets = widgets,
                    )
                }
                val previewPath = sharedSession?.persist(workspaceWidgets, save) ?: save(workspaceWidgets)
                onPreviewPathUpdated(previewPath)
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.e("MathPageScreen", "saveMathWidgets failed noteId=$noteId", t)
            }
        }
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

    fun refreshOverlay() {
        mathOverlayViewRef.value?.mathWidgets = mathWidgets.toList()
        mathOverlayViewRef.value?.previewWidgets = buildList {
            if (showMathEditor) {
                mathIntersectionGuessPreviewWidget()?.let { add(it) }
                addAll(buildMathWidgetsFromRequest(mathEditorRequest, mathWidgets.toList()).map { it.asPreview() })
            }
            pointSettingsPreviewWidget?.let { add(it) }
            lineSettingsPreviewWidget?.let { add(it) }
            circleSettingsPreviewWidget?.let { add(it) }
            functionSettingsPreviewWidget?.let { add(it) }
        }
        val hiddenIds = mutableSetOf<Long>()
        pointSettingsPreviewWidget?.let {
            pointSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        lineSettingsPreviewWidget?.let {
            lineSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        circleSettingsPreviewWidget?.let {
            circleSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        functionSettingsPreviewWidget?.let {
            functionSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
        }
        mathOverlayViewRef.value?.hiddenWidgetIds = hiddenIds
        mathOverlayViewRef.value?.selectedWidgetIndex = selectedWidgetIndex
        mathOverlayViewRef.value?.previewWidgetIndex = mathSelectionPreviewWidgetIndex
        mathOverlayViewRef.value?.showWidgetChrome = false
        mathOverlayViewRef.value?.refresh()
    }

    fun setMathSelectionPreview(previewWidgetIndex: Int?) {
        if (mathSelectionPreviewWidgetIndex == previewWidgetIndex) {
            return
        }
        mathSelectionPreviewWidgetIndex = previewWidgetIndex
        mathOverlayViewRef.value?.previewWidgetIndex = previewWidgetIndex
    }

    fun commitMathSelection(updatedRequest: MathEditorRequest) {
        mathEditorRequest = updatedRequest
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
        resetEmbedSelectionState()
        mathEditorOperation = operation
        mathEditorRequest = defaultMathEditorRequest(operation, Offset.Zero, selectedWidgetIndex, mathWidgets.toList())
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        angleLinePreviewPinned = false
        setMathSelectionPreview(null)
        pointSettingsWidgetIndex = null
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        showMathEditor = true
    }

    fun openPointSettings(widgetIndex: Int) {
        resetEmbedSelectionState()
        if (!mathWidgets.getOrNull(widgetIndex).isPointWidget()) {
            return
        }
        showMathEditor = false
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        angleLinePreviewPinned = false
        setMathSelectionPreview(null)
        selectedWidgetIndex = widgetIndex
        pointSettingsWidgetIndex = widgetIndex
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        refreshOverlay()
    }

    fun openLineSettings(widgetIndex: Int) {
        resetEmbedSelectionState()
        if (!mathWidgets.getOrNull(widgetIndex).isLineWidget()) {
            return
        }
        showMathEditor = false
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        angleLinePreviewPinned = false
        setMathSelectionPreview(null)
        selectedWidgetIndex = widgetIndex
        pointSettingsWidgetIndex = null
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = widgetIndex
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        refreshOverlay()
    }

    fun openCircleSettings(widgetIndex: Int) {
        resetEmbedSelectionState()
        if (!mathWidgets.getOrNull(widgetIndex).isCircleWidget()) {
            return
        }
        showMathEditor = false
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        angleLinePreviewPinned = false
        setMathSelectionPreview(null)
        selectedWidgetIndex = widgetIndex
        pointSettingsWidgetIndex = null
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = widgetIndex
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        refreshOverlay()
    }

    fun openFunctionSettings(widgetIndex: Int) {
        resetEmbedSelectionState()
        if (!mathWidgets.getOrNull(widgetIndex).isFunctionWidget()) {
            return
        }
        showMathEditor = false
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        angleLinePreviewPinned = false
        setMathSelectionPreview(null)
        selectedWidgetIndex = widgetIndex
        pointSettingsWidgetIndex = null
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = widgetIndex
        functionSettingsPreviewWidget = null
        refreshOverlay()
    }

    fun deletePointWidget(widgetIndex: Int) {
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        pointSettingsWidgetIndex = null
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        rebuildDependentMathWidgets(mathWidgets, setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun deleteLineWidget(widgetIndex: Int) {
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        rebuildDependentMathWidgets(mathWidgets, setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun deleteCircleWidget(widgetIndex: Int) {
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        rebuildDependentMathWidgets(mathWidgets, setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun deleteFunctionWidget(widgetIndex: Int) {
        val removed = mathWidgets.getOrNull(widgetIndex) ?: return
        mathWidgets.removeAt(widgetIndex)
        selectedWidgetIndex = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        rebuildDependentMathWidgets(mathWidgets, setOf(removed.id))
        refreshOverlay()
        persistMathWidgets()
    }

    fun openMathEditorForWidget(widgetIndex: Int) {
        resetEmbedSelectionState()
        val widget = mathWidgets.getOrNull(widgetIndex) ?: return
        if (widget.geoObjects.isEmpty()) {
            return
        }
        val request = widget.toMathEditorRequest(widgetIndex, mathWidgets.toList())
        mathEditorOperation = request.operation
        mathEditorRequest = request
        selectedWidgetIndex = widgetIndex
        stylusPointPreviewPinned = false
        circleRadiusPreviewPinned = false
        circleThirdPointPreviewPinned = false
        setMathSelectionPreview(null)
        pointSettingsWidgetIndex = null
        pointSettingsPreviewWidget = null
        lineSettingsWidgetIndex = null
        lineSettingsPreviewWidget = null
        circleSettingsWidgetIndex = null
        circleSettingsPreviewWidget = null
        functionSettingsWidgetIndex = null
        functionSettingsPreviewWidget = null
        showMathEditor = true
    }

    val mathInputHandler = remember(noteId, mathHitRadiusPx) {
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
                onWidgetsChanged = { changedWidgetIds ->
                    val didRebuild = rebuildDependentMathWidgets(mathWidgets, changedWidgetIds)
                    changedWidgetIds.firstOrNull()?.let { changedWidgetId ->
                        selectedWidgetIndex = mathWidgets.indexOfFirst { it.id == changedWidgetId && it.pageIndex == mathPageIndex }.takeIf { it >= 0 }
                    }
                    refreshOverlay()
                    if (didRebuild) {
                        persistMathWidgets()
                    }
                },
                onDragFinished = {
                    refreshOverlay()
                    persistMathWidgets()
                },
                onFocusedWidgetChanged = { focusedIndex -> selectedWidgetIndex = focusedIndex },
                onWidgetTapped = { widgetIndex, toolType ->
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
        val result = try {
            if (workspaceId == DEFAULT_MATH_WORKSPACE_ID && workspacePageId == DEFAULT_MATH_WORKSPACE_PAGE_ID) {
                contentRepository.ensureDefaultMathWorkspacePage(noteId)
            }
            val loader: suspend () -> List<MathWidget> = {
                contentRepository.loadMathWorkspaceWidgets(noteId, workspaceId, workspacePageId)
            }
            sharedSession?.loadOnce(loader) ?: loader()
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.e("MathPageScreen", "loadNote failed noteId=$noteId", t)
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
        if (sharedSession == null) {
            mathWidgets.clear()
            mathWidgets.addAll(workspaceWidgets)
        } else if (mathWidgets != workspaceWidgets) {
            mathWidgets.clear()
            mathWidgets.addAll(workspaceWidgets)
        }
        selectedWidgetIndex = workspaceWidgets.lastIndex.takeIf { workspaceWidgets.isNotEmpty() }
        refreshOverlay()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFFF5F2EA))
    ) {
        val viewportWidth = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportHeight = constraints.maxHeight.toFloat().coerceAtLeast(1f)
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

        LaunchedEffect(viewportWidth, viewportHeight) {
            if (scale < 0f) {
                scale = initialMathWorkspaceScale(viewportWidth, viewportHeight)
                offsetX = viewportWidth * 0.5f
                offsetY = viewportHeight * 0.5f
            }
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
            if (appliedReturnTargetFocus || scale < 0f) {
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
                pointSettingsWidgetIndex == null &&
                lineSettingsWidgetIndex == null &&
                circleSettingsWidgetIndex == null &&
                functionSettingsWidgetIndex == null &&
                isHoverEvent &&
                (isStylusTool || isMouseTool)
            ) {
                if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
                    setMathSelectionPreview(null)
                    return true
                }
                val screenPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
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
                                Offset(selectionPoint.x.roundToInt().toFloat(), selectionPoint.y.roundToInt().toFloat())
                            } else {
                                selectionPoint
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
                                guess = selectionPoint,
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
                                mathEditorRequest.copy(
                                    lineStart = start,
                                    lineEnd = resolveAngleLengthLineEnd(
                                        start = start,
                                        candidate = selectionPoint,
                                        lockedAngleDegrees = mathEditorRequest.lineAngleDegrees,
                                        lockedLength = mathEditorRequest.lineLength
                                    )
                                )
                            }
                        }

                        isSearchOperation -> {
                            val hasSelectedSearchWidget = mathEditorRequest.selectedWidgetIds.isNotEmpty()
                            if (!hasSelectedSearchWidget) {
                                null
                            } else {
                            val searchOrientation = primarySearchOrientation(mathEditorRequest, mathWidgets.toList())
                            val hoverAxisValue = when (searchOrientation) {
                                GraphOrientation.Y_OF_X -> selectionPoint.x
                                GraphOrientation.X_OF_Y -> selectionPoint.y
                            }
                            when (mathEditorRequest.searchSelectionMode) {
                                com.lavacrafter.notes.math.MathSearchSelectionMode.START_BOUNDARY -> mathEditorRequest.copy(searchStartValue = hoverAxisValue)
                                com.lavacrafter.notes.math.MathSearchSelectionMode.END_BOUNDARY -> {
                                    val startValue = mathEditorRequest.searchStartValue
                                    if (startValue != null && hoverAxisValue > startValue) {
                                        mathEditorRequest.copy(searchEndValue = hoverAxisValue)
                                    } else {
                                        null
                                    }
                                }
                                com.lavacrafter.notes.math.MathSearchSelectionMode.GUESS -> mathEditorRequest.copy(guess = selectionPoint)
                            }
                            }
                        }

                        mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                            mathEditorRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                            mathEditorRequest.circleCenter != null &&
                            !circleRadiusPreviewPinned &&
                            (mathEditorRequest.circleRadius == null || mathEditorRequest.circleRadiusPoint != null) -> {
                            val circleCenter = mathEditorRequest.circleCenter!!
                            mathEditorRequest.copy(
                                circleRadiusPoint = selectionPoint,
                                circleRadius = distance(circleCenter, selectionPoint)
                            )
                        }

                        mathEditorRequest.operation == MathEditorOperation.CIRCLE &&
                            mathEditorRequest.circleMode == MathCircleDefinitionMode.THREE_POINT &&
                            mathEditorRequest.circlePoint1 != null &&
                            mathEditorRequest.circlePoint2 != null &&
                            !circleThirdPointPreviewPinned -> {
                            mathEditorRequest.copy(circlePoint3 = selectionPoint)
                        }

                        else -> null
                    }
                    if (previewRequest != null && previewRequest != mathEditorRequest) {
                        mathEditorRequest = previewRequest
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
            MathToolbarButton(label = label, icon = icon, onClick = onClick)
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
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = ComposeColor.White
                        )
                    }

                    mathToolbarAction("新页", Icons.Default.Add) { openMathEditor(MathEditorOperation.NEW_PAGE) }
                    mathToolbarAction("点", Icons.Default.FiberManualRecord) { openMathEditor(MathEditorOperation.POINT) }
                    mathToolbarAction("线段", Icons.Default.HorizontalRule) { openMathEditor(MathEditorOperation.LINE) }
                    mathToolbarAction("圆", Icons.Default.Circle) { openMathEditor(MathEditorOperation.CIRCLE) }
                    mathToolbarAction("函数", Icons.Default.Functions) { openMathEditor(MathEditorOperation.FUNCTION) }
                    FilledTonalButton(
                        onClick = {
                            showMathEditor = false
                            stylusPointPreviewPinned = false
                            circleRadiusPreviewPinned = false
                            circleThirdPointPreviewPinned = false
                            angleLinePreviewPinned = false
                            setMathSelectionPreview(null)
                            pointSettingsWidgetIndex = null
                            pointSettingsPreviewWidget = null
                            lineSettingsWidgetIndex = null
                            lineSettingsPreviewWidget = null
                            circleSettingsWidgetIndex = null
                            circleSettingsPreviewWidget = null
                            functionSettingsWidgetIndex = null
                            functionSettingsPreviewWidget = null
                            embedSelectionModeEnabled = true
                            resetEmbedSelectionState(keepMode = true)
                        },
                        enabled = returnTarget != null,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Icon(imageVector = Icons.Default.ZoomIn, contentDescription = "嵌入", modifier = Modifier.padding(end = 8.dp))
                        Text("嵌入")
                    }
                    Box {
                        FilledTonalButton(
                            onClick = { axisMenuExpanded = true },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.heightIn(min = 44.dp)
                        ) {
                            Icon(imageVector = Icons.Default.GridOn, contentDescription = "坐标轴", modifier = Modifier.padding(end = 8.dp))
                            Text("坐标轴")
                        }
                        DropdownMenu(
                            expanded = axisMenuExpanded,
                            onDismissRequest = { axisMenuExpanded = false }
                        ) {
                            mathAxisScaleOptions.forEach { (label, presetScale) ->
                                DropdownMenuItem(
                                    text = { Text(if (abs(presetScale - scale) <= 0.01f) "✓ $label" else label) },
                                    onClick = {
                                        setWorkspaceScale(presetScale)
                                        axisMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                    mathToolbarAction("变换", Icons.Default.Transform) {
                        openMathEditor(MathEditorOperation.ROTATE)
                    }
                    mathToolbarAction("清空", Icons.Default.DeleteSweep) {
                        mathWidgets.clear()
                        selectedWidgetIndex = null
                        refreshOverlay()
                        persistMathWidgets()
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0f)
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawMathWorkspaceGrid(
                        viewportTransform = viewportTransformState.value,
                        widthPx = size.width,
                        heightPx = size.height,
                        topInsetPx = contentTopInset
                    )
                }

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
                        view.scaleX = 1f
                        view.scaleY = 1f
                        view.translationX = 0f
                        view.translationY = 0f
                        view.pivotX = 0f
                        view.pivotY = 0f
                        view.viewportTransform = viewportTransformState.value
                        view.viewportRect = viewportRect
                        view.mathWidgets = mathWidgets.toList()
                        view.previewWidgets = buildList {
                            if (showMathEditor) {
                                mathIntersectionGuessPreviewWidget()?.let { add(it) }
                                addAll(buildMathWidgetsFromRequest(mathEditorRequest, mathWidgets.toList()).map { it.asPreview() })
                            }
                            pointSettingsPreviewWidget?.let { add(it) }
                            lineSettingsPreviewWidget?.let { add(it) }
                            circleSettingsPreviewWidget?.let { add(it) }
                            functionSettingsPreviewWidget?.let { add(it) }
                        }
                        val hiddenIds = mutableSetOf<Long>()
                        pointSettingsPreviewWidget?.let {
                            pointSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        lineSettingsPreviewWidget?.let {
                            lineSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        circleSettingsPreviewWidget?.let {
                            circleSettingsWidgetIndex?.let { index -> mathWidgets.getOrNull(index)?.id }?.let { hiddenIds.add(it) }
                        }
                        functionSettingsPreviewWidget?.let {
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
                            widgets = mathWidgets.toList()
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
                                        onConfirmEmbedSelection(
                                            MathEmbedInsertPayload(
                                                returnTarget = target,
                                                selectedRectLeft = selectionRect.left,
                                                selectedRectTop = selectionRect.top,
                                                selectedRectRight = selectionRect.right,
                                                selectedRectBottom = selectionRect.bottom,
                                            ),
                                        )
                                        resetEmbedSelectionState()
                                    }
                                },
                                enabled = currentEmbedSelectionRect() != null && returnTarget != null,
                            ) {
                                Text("确认")
                            }
                            FilledTonalButton(onClick = { resetEmbedSelectionState(keepMode = true) }) {
                                Text("重选")
                            }
                            FilledTonalButton(onClick = { resetEmbedSelectionState() }) {
                                Text("取消")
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
                visible = showMathEditor,
                request = mathEditorRequest,
                widgets = mathWidgets.toList(),
                pageIndex = mathPageIndex,
                onDismiss = {
                    showMathEditor = false
                    stylusPointPreviewPinned = false
                    circleRadiusPreviewPinned = false
                    circleThirdPointPreviewPinned = false
                    angleLinePreviewPinned = false
                    setMathSelectionPreview(null)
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
                    if (
                        newRequest.measurementDisplayMode != mathEditorRequest.measurementDisplayMode &&
                        updatedSelectedWidgetIndex != null &&
                        updatedSelectedWidgetIndex in mathWidgets.indices &&
                        mathWidgets[updatedSelectedWidgetIndex].matchesEditorOperation(newRequest.operation)
                    ) {
                        updateMathWidget(updatedSelectedWidgetIndex) { widget ->
                            widget.copy(measurementDisplayMode = newRequest.measurementDisplayMode)
                        }
                    }
                    mathEditorRequest = newRequest
                    mathEditorOperation = newRequest.operation
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                    if (selectionChanged) {
                        setMathSelectionPreview(null)
                    }
                    refreshOverlay()
                },
                onCreateWidgets = { newWidgets ->
                    if (newWidgets.isNotEmpty()) {
                        val normalizedWidgets = if (mathEditorOperation == MathEditorOperation.NEW_PAGE) {
                            newWidgets.map { it.copy(storageRole = MathWidgetStorageRole.WORKSPACE) }
                        } else {
                            newWidgets.map { widget ->
                                widget.copy(
                                    backgroundColor = Color.TRANSPARENT,
                                    gridVisible = false,
                                    axisVisible = false,
                                    storageRole = MathWidgetStorageRole.WORKSPACE,
                                )
                            }
                        }
                        mathWidgets.addAll(normalizedWidgets)
                        selectedWidgetIndex = mathWidgets.lastIndex
                        setMathSelectionPreview(null)
                        refreshOverlay()
                        persistMathWidgets()
                    }
                }
            )
        }

        MathPointSettingsDialog(
            visible = pointSettingsWidgetIndex != null,
            widget = pointSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            onPreviewChange = { preview ->
                pointSettingsPreviewWidget = preview
                refreshOverlay()
            },
            onDismiss = {
                pointSettingsWidgetIndex = null
                pointSettingsPreviewWidget = null
                refreshOverlay()
            },
            onDelete = {
                pointSettingsWidgetIndex?.let { deletePointWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = pointSettingsWidgetIndex ?: return@MathPointSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    selectedWidgetIndex = index
                    pointSettingsWidgetIndex = null
                    pointSettingsPreviewWidget = null
                    rebuildDependentMathWidgets(mathWidgets, setOf(updatedWidget.id))
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart)
        )

        MathLineSettingsDialog(
            visible = lineSettingsWidgetIndex != null,
            widget = lineSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            onPreviewChange = { preview ->
                lineSettingsPreviewWidget = preview
                refreshOverlay()
            },
            onDismiss = {
                lineSettingsWidgetIndex = null
                lineSettingsPreviewWidget = null
                refreshOverlay()
            },
            onDelete = {
                lineSettingsWidgetIndex?.let { deleteLineWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = lineSettingsWidgetIndex ?: return@MathLineSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    selectedWidgetIndex = index
                    lineSettingsWidgetIndex = null
                    lineSettingsPreviewWidget = null
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart)
        )

        MathCircleSettingsDialog(
            visible = circleSettingsWidgetIndex != null,
            widget = circleSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            onPreviewChange = { preview ->
                circleSettingsPreviewWidget = preview
                refreshOverlay()
            },
            onDismiss = {
                circleSettingsWidgetIndex = null
                circleSettingsPreviewWidget = null
                refreshOverlay()
            },
            onDelete = {
                circleSettingsWidgetIndex?.let { deleteCircleWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = circleSettingsWidgetIndex ?: return@MathCircleSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    selectedWidgetIndex = index
                    circleSettingsWidgetIndex = null
                    circleSettingsPreviewWidget = null
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart)
        )

        MathFunctionSettingsDialog(
            visible = functionSettingsWidgetIndex != null,
            widget = functionSettingsWidgetIndex?.let { mathWidgets.getOrNull(it) },
            onPreviewChange = { preview ->
                functionSettingsPreviewWidget = preview
                refreshOverlay()
            },
            onDismiss = {
                functionSettingsWidgetIndex = null
                functionSettingsPreviewWidget = null
                refreshOverlay()
            },
            onDelete = {
                functionSettingsWidgetIndex?.let { deleteFunctionWidget(it) }
            },
            onConfirm = { updatedWidget ->
                val index = functionSettingsWidgetIndex ?: return@MathFunctionSettingsDialog
                if (index in mathWidgets.indices) {
                    mathWidgets[index] = updatedWidget
                    selectedWidgetIndex = index
                    functionSettingsWidgetIndex = null
                    functionSettingsPreviewWidget = null
                    rebuildDependentMathWidgets(mathWidgets, setOf(updatedWidget.id))
                    refreshOverlay()
                    persistMathWidgets()
                }
            },
            modifier = Modifier.align(Alignment.TopStart)
        )
    }
}

@Composable
private fun MathToolbarButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = Modifier.heightIn(min = 44.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, modifier = Modifier.padding(end = 8.dp))
        Text(label)
    }
}

private fun DrawScope.drawMathWorkspaceGrid(
    viewportTransform: CanvasViewportTransform,
    widthPx: Float,
    heightPx: Float,
    topInsetPx: Float,
) {
    val topLeft = viewportTransform.screenToDocument(Offset(0f, 0f))
    val bottomRight = viewportTransform.screenToDocument(Offset(widthPx, heightPx))
    val left = min(topLeft.x, bottomRight.x)
    val right = max(topLeft.x, bottomRight.x)
    val top = min(topLeft.y, bottomRight.y)
    val bottom = max(topLeft.y, bottomRight.y)

    val safeScale = viewportTransform.safeScale.coerceAtLeast(0.001f)
    val majorSpacing = chooseAdaptiveGridSpacing(64f, safeScale, minScreenSpacing = 72f, maxScreenSpacing = 144f)
    val minorSpacing = chooseAdaptiveGridSpacing(majorSpacing / 4f, safeScale, minScreenSpacing = 18f, maxScreenSpacing = 36f)
    val minorStrokeWidth = 0.8f
    val majorStrokeWidth = 1.4f
    val axisStrokeWidth = 2.2f
    val startX = floor(left / minorSpacing) * minorSpacing
    val startY = floor(top / minorSpacing) * minorSpacing
    val contentTop = topInsetPx.coerceIn(0f, size.height)
    val minorColor = ComposeColor(0xFFDFE4EA)
    val majorColor = ComposeColor(0xFFBAC5D1)
    val axisColor = ComposeColor(0xFF5A6472)

    var x = startX
    while (x <= right + minorSpacing) {
        val screenX = viewportTransform.documentToScreen(Offset(x, 0f)).x
        val isMajor = abs(x / majorSpacing - kotlin.math.round(x / majorSpacing)) <= 0.01f
        drawLine(
            color = if (isMajor) majorColor else minorColor.copy(alpha = 0.72f),
            start = Offset(screenX, contentTop),
            end = Offset(screenX, size.height),
            strokeWidth = if (isMajor) majorStrokeWidth else minorStrokeWidth
        )
        x += minorSpacing
    }

    var y = startY
    while (y <= bottom + minorSpacing) {
        val screenY = viewportTransform.documentToScreen(Offset(0f, y)).y
        val isMajor = abs(y / majorSpacing - kotlin.math.round(y / majorSpacing)) <= 0.01f
        val clampedY = screenY.coerceIn(contentTop, size.height)
        drawLine(
            color = if (isMajor) majorColor else minorColor.copy(alpha = 0.72f),
            start = Offset(0f, clampedY),
            end = Offset(size.width, clampedY),
            strokeWidth = if (isMajor) majorStrokeWidth else minorStrokeWidth
        )
        y += minorSpacing
    }

    val originScreen = viewportTransform.documentToScreen(Offset(0f, 0f))
    // Keep axes visible even when the true origin is outside the current viewport.
    val axisScreenX = originScreen.x.coerceIn(0f, size.width)
    val axisScreenY = originScreen.y.coerceIn(contentTop, size.height)
    drawLine(
        color = axisColor,
        start = Offset(axisScreenX, contentTop),
        end = Offset(axisScreenX, size.height),
        strokeWidth = axisStrokeWidth
    )
    drawLine(
        color = axisColor,
        start = Offset(0f, axisScreenY),
        end = Offset(size.width, axisScreenY),
        strokeWidth = axisStrokeWidth
    )

    val majorTickStep = majorSpacing
    val minorTickStep = (majorSpacing * 0.5f).coerceAtLeast(1f)
    val majorTickLength = 9f
    val minorTickLength = 5f

    fun isMajorTick(value: Float): Boolean {
        val normalized = value / majorTickStep
        return abs(normalized - kotlin.math.round(normalized)) <= 0.02f
    }

    var tickX = floor(left / minorTickStep) * minorTickStep
    while (tickX <= right + minorTickStep) {
        val screenX = viewportTransform.documentToScreen(Offset(tickX, 0f)).x
        if (screenX in -1f..(size.width + 1f)) {
            val half = if (isMajorTick(tickX)) majorTickLength else minorTickLength
            drawLine(
                color = axisColor,
                start = Offset(screenX, (axisScreenY - half).coerceAtLeast(contentTop)),
                end = Offset(screenX, (axisScreenY + half).coerceAtMost(size.height)),
                strokeWidth = if (isMajorTick(tickX)) 1.6f else 1.2f
            )
        }
        tickX += minorTickStep
    }

    var tickY = floor(top / minorTickStep) * minorTickStep
    while (tickY <= bottom + minorTickStep) {
        val screenY = viewportTransform.documentToScreen(Offset(0f, tickY)).y
        if (screenY in (contentTop - 1f)..(size.height + 1f)) {
            val half = if (isMajorTick(tickY)) majorTickLength else minorTickLength
            drawLine(
                color = axisColor,
                start = Offset((axisScreenX - half).coerceAtLeast(0f), screenY),
                end = Offset((axisScreenX + half).coerceAtMost(size.width), screenY),
                strokeWidth = if (isMajorTick(tickY)) 1.6f else 1.2f
            )
        }
        tickY += minorTickStep
    }

    if (topInsetPx > 0f) {
        drawRect(
            color = ComposeColor(0x0A000000),
            topLeft = Offset(0f, 0f),
            size = androidx.compose.ui.geometry.Size(size.width, topInsetPx)
        )
    }
}

private enum class MathGestureMode {
    NONE,
    ROUTER,
    PAN,
    TRANSFORM
}

private fun MathWidget.matchesEditorOperation(operation: MathEditorOperation): Boolean {
    return geoObjects.any { geoObject ->
        when (operation) {
            MathEditorOperation.POINT -> geoObject is GeoObject.Point
            MathEditorOperation.LINE -> geoObject is GeoObject.LineSegment
            MathEditorOperation.CIRCLE -> geoObject is GeoObject.Circle
            MathEditorOperation.FUNCTION -> geoObject is GeoObject.FunctionGraph
            else -> false
        }
    }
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
    val orientation = primarySearchOrientation(request, widgets)
    val previewAlpha = 0.14f
    val lineAlpha = 0.85f

    val startValue = request.searchStartValue
    val endValue = request.searchEndValue
    val guessPoint = request.guess

    when (orientation) {
        GraphOrientation.Y_OF_X -> {
            val startX = startValue?.let { viewportTransform.documentToScreen(Offset(it, 0f)).x }
            val endX = endValue?.let { viewportTransform.documentToScreen(Offset(it, 0f)).x }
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
            val startY = startValue?.let { viewportTransform.documentToScreen(Offset(0f, it)).y }
            val endY = endValue?.let { viewportTransform.documentToScreen(Offset(0f, it)).y }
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
        val screenGuess = viewportTransform.documentToScreen(guessPoint)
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
    widgets: List<MathWidget>
) {
    val start = request.lineStart ?: request.selectedWidgetIds.firstOrNull()?.let { widgetId ->
        widgets.firstOrNull { it.id == widgetId }.firstPointDocumentOrNull()
    } ?: return
    val end = request.lineEnd ?: return
    val screenStart = viewportTransform.documentToScreen(start)
    val screenEnd = viewportTransform.documentToScreen(end)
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
    val angle = northSouthAngleDegrees(start, end)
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
    val label = "${"%.1f".format(angle)}°"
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
    return contentToDocument(Offset(point.x, point.y))
}

private fun primarySearchOrientation(request: MathEditorRequest, widgets: List<MathWidget>): GraphOrientation {
    fun widgetOrientation(widget: MathWidget): GraphOrientation? {
        return widget.geoObjects.firstOrNull { it is GeoObject.FunctionGraph }?.let { graph ->
            (graph as GeoObject.FunctionGraph).orientation
        }
    }

    request.selectedWidgetIndex?.let { index ->
        widgets.getOrNull(index)?.let { widget ->
            widgetOrientation(widget)?.let { return it }
        }
    }

    request.selectedWidgetIds.asSequence()
        .mapNotNull { widgetId -> widgets.firstOrNull { it.id == widgetId } }
        .mapNotNull { widget -> widgetOrientation(widget) }
        .firstOrNull()
        ?.let { return it }

    widgets.asSequence()
        .mapNotNull { widget -> widgetOrientation(widget) }
        .firstOrNull()
        ?.let { return it }

    return GraphOrientation.Y_OF_X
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

private fun MathWidget?.isFunctionWidget(): Boolean {
    return this?.geoObjects?.any { it is GeoObject.FunctionGraph } == true
}

private fun MathWidget?.isSearchTargetWidget(): Boolean {
    return this?.geoObjects?.any {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    } == true
}
