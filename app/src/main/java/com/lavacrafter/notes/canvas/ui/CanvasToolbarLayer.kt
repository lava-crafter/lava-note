// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import com.lavacrafter.notes.data.BrushKind
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.formatRgbHex
import com.lavacrafter.notes.canvas.tools.fountainPenStatusStrokeWidth
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.data.QuickColorFamily
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbar
import com.lavacrafter.notes.ui.toolbar.toolbarGroupGapsBefore
import com.lavacrafter.notes.ui.toolbar.ToolbarColors
import com.lavacrafter.notes.ui.toolbar.getToolbarActionIcon
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.resolvedOrientation
import com.lavacrafter.notes.ui.toolbar.toolbarBandColor
import com.lavacrafter.notes.ui.toolbar.TOOLBAR_QUICK_COLOR_LIMIT
import com.lavacrafter.notes.ui.toolbar.quickColorAnchorIndex
import com.lavacrafter.notes.ui.toolbar.ToolbarActionSlot
import com.lavacrafter.notes.ui.toolbar.toolType
import com.lavacrafter.notes.ui.toolbar.toolbarScrollFade
import com.lavacrafter.notes.ui.toolbar.glyphSize
import com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanel
import com.lavacrafter.notes.ui.design.component.LavaPanelSide
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import com.lavacrafter.notes.ui.design.LocalLavaMotion

internal enum class ToolTapResult {
    SelectOnly,
    OpenSettings,
}

internal fun resolveToolTap(
    selected: ToolType,
    tapped: ToolType,
): ToolTapResult = if (selected == tapped) {
    ToolTapResult.OpenSettings
} else {
    ToolTapResult.SelectOnly
}

internal fun quickColorToolType(
    selectedToolType: ToolType,
    lastWritingToolType: ToolType,
): ToolType = when (selectedToolType) {
    ToolType.PEN, ToolType.HIGHLIGHTER -> selectedToolType
    else -> lastWritingToolType
}

internal fun ToolType.quickColorFamily(): QuickColorFamily = when (this) {
    ToolType.PEN -> QuickColorFamily.PEN
    ToolType.HIGHLIGHTER -> QuickColorFamily.HIGHLIGHTER
    else -> error("Quick colors require a writing tool")
}

internal fun shouldGateCanvasFingerInteraction(
    activeStylusStroke: Boolean,
    pointerType: PointerType,
): Boolean = activeStylusStroke && pointerType == PointerType.Touch

/** Gates only newly-started finger gestures; stylus and hover streams remain untouched. */
internal fun Modifier.gateCanvasFingerInteraction(activeStylusStroke: Boolean): Modifier {
    if (!activeStylusStroke) return this
    return pointerInput(activeStylusStroke) {
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            if (shouldGateCanvasFingerInteraction(activeStylusStroke, down.type)) {
                val gatedPointerIds = mutableSetOf<PointerId>(down.id)
                down.consume()
                while (gatedPointerIds.isNotEmpty()) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { change ->
                    if (change.changedToDownIgnoreConsumed() && shouldGateCanvasFingerInteraction(activeStylusStroke, change.type)) {
                        gatedPointerIds += change.id
                    }
                    if (change.id in gatedPointerIds) {
                        change.consume()
                        if (change.changedToUpIgnoreConsumed()) {
                            gatedPointerIds -= change.id
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
internal fun BoxScope.CanvasToolbarLayer(
    toolbarConfig: ToolbarLayoutConfig,
    toolbarDockPolicy: ToolbarDockPolicy,
    onToolbarConfigChanged: (ToolbarLayoutConfig) -> Unit,
    onToolbarBoundsChanged: (androidx.compose.ui.geometry.Rect?) -> Unit,
    selectedToolType: ToolType,
    lastWritingToolType: ToolType,
    activeMenuTool: ToolType?,
    onActiveMenuToolChange: (ToolType?) -> Unit,
    toolPanelClosedByPaperTouch: Boolean = false,
    onSelectedToolTypeChange: (ToolType) -> Unit,
    onShapesModeEnabled: () -> Unit,
    selectedPenPresetId: BrushPresetId,
    onSelectedPenPresetIdChange: (BrushPresetId) -> Unit,
    selectedHighlighterPresetId: BrushPresetId,
    onSelectedHighlighterPresetIdChange: (BrushPresetId) -> Unit,
    penPresets: List<BrushPresetState>,
    highlighterPresets: List<BrushPresetState>,
    quickColorSettings: QuickColorSettingsSnapshot,
    onQuickColorSelect: (QuickColorFamily, Int?) -> Unit,
    onQuickColorUpdate: (QuickColorFamily, Int, Int) -> Unit,
    eraserSize: Float,
    onEraserSizeChange: (Float) -> Unit,
    pdfImportInFlight: Boolean,
    onOpenPdfImport: () -> Unit,
    onNavigateToMathPage: () -> Unit,
    selectedShapeMode: ShapeToolMode,
    regularShapeEnabled: Boolean,
    onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    onRegularShapeEnabledChange: (Boolean) -> Unit,
    onFlushPendingShapeStrokesForModeChange: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onAddPage: () -> Unit,
    twoFingerScrollOnlyEnabled: Boolean = false,
    onTwoFingerScrollOnlyChange: (Boolean) -> Unit = {},
    activeStylusStroke: Boolean = false,
    horizontalDockLeadingInset: Dp = 0.dp,
    horizontalDockTrailingInset: Dp = 0.dp,
    onAddPenPreset: (BrushKind?) -> Unit = {},
    onPenPresetEdited: (BrushPresetId) -> Unit = {},
    onDeletePenPreset: (BrushPresetId) -> Unit = {},
    onChangePenKind: (BrushPresetId, BrushKind) -> BrushPresetId? = { id, _ -> id },
    onMovePenPreset: (BrushPresetId, Int) -> Unit = { _, _ -> },
    historyEditingEnabled: Boolean = true,
    canUndo: Boolean = true,
    canRedo: Boolean = true,
    toolBeforeLasso: ToolType = ToolType.PEN,
) {
    val undoEnabled = historyEditingEnabled && canUndo
    val redoEnabled = historyEditingEnabled && canRedo
    // The panel's second levels: a colour being edited, or one pen's own page.
    var colorEditTarget by remember { mutableStateOf<ColorEditTarget?>(null) }
    var penPageTarget by remember { mutableStateOf<BrushPresetId?>(null) }
    LaunchedEffect(activeMenuTool) {
        if (activeMenuTool == null) {
            colorEditTarget = null
            penPageTarget = null
        }
    }
    // The tool the user last selected with a tap on the bar itself, where the bar must not scroll away
    // under the finger. Leaving the lasso is not one: the tool it returns to can be out of view.
    var toolSelectedInPlace by remember { mutableStateOf<ToolType?>(null) }
    LaunchedEffect(selectedToolType) {
        if (toolSelectedInPlace != selectedToolType) toolSelectedInPlace = null
    }
    val displayedWritingToolType = quickColorToolType(selectedToolType, lastWritingToolType)
        .takeIf { it == ToolType.PEN || it == ToolType.HIGHLIGHTER }
        ?: ToolType.PEN
    val quickColorFamily = displayedWritingToolType.quickColorFamily()
    val quickColorValues = quickColorSettings.colors(quickColorFamily)
    val savedQuickColorIndex = when (quickColorFamily) {
        QuickColorFamily.PEN -> quickColorSettings.lastPenIndex
        QuickColorFamily.HIGHLIGHTER -> quickColorSettings.lastHighlighterIndex
    }
    val selectedQuickColorIndex = savedQuickColorIndex?.takeIf { index ->
        val brushColor = when (quickColorFamily) {
            QuickColorFamily.PEN -> penPresets.firstOrNull { it.id == selectedPenPresetId }?.color
            QuickColorFamily.HIGHLIGHTER -> highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }?.color
        }
        brushColor?.toArgb() == quickColorValues.getOrNull(index)
    }
    val toolbarMetrics = resolveToolbarMetrics(toolbarConfig)
    val panelSide = toolPanelSide(toolbarConfig)
    fun applyBrushColor(presetId: BrushPresetId, color: ComposeColor) {
        (penPresets + highlighterPresets).firstOrNull { it.id == presetId }?.color = color
        onPenPresetEdited(presetId)
        val family = if (penPresets.any { it.id == presetId }) QuickColorFamily.PEN else QuickColorFamily.HIGHLIGHTER
        onQuickColorSelect(family, null)
    }

    @Composable
    fun BrushOrColorPanel(tool: ToolType) {
        val motion = LocalLavaMotion.current
        val page: Any = colorEditTarget ?: penPageTarget ?: tool
        AnimatedContent(
            targetState = page,
            // A pen that changes kind becomes a new preset but stays on its page.
            contentKey = { if (it is BrushPresetId) "pen-page" else it },
            transitionSpec = {
                fadeIn(motion.fastEffects()) togetherWith fadeOut(motion.fastEffects()) using
                    SizeTransform(clip = false) { _, _ -> motion.defaultCalmSpatial() }
            },
            label = "tool-panel-level",
        ) { current ->
            when (current) {
                is ColorEditTarget -> {
                    val targetColor = when (current) {
                        is ColorEditTarget.Brush -> (penPresets + highlighterPresets)
                            .firstOrNull { it.id == current.presetId }?.color ?: ComposeColor.Black
                        is ColorEditTarget.QuickColor -> ComposeColor(
                            quickColorSettings.colors(current.family).getOrElse(current.index) { 0xFF000000.toInt() },
                        )
                    }
                    ColorSettingsPanel(
                        target = current,
                        color = targetColor,
                        onColorChange = { color ->
                            when (current) {
                                is ColorEditTarget.Brush -> applyBrushColor(current.presetId, color)
                                is ColorEditTarget.QuickColor -> {
                                    onQuickColorUpdate(current.family, current.index, color.toArgb())
                                    val preset = when (current.family) {
                                        QuickColorFamily.PEN -> penPresets.firstOrNull { it.id == selectedPenPresetId }
                                        QuickColorFamily.HIGHLIGHTER -> highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }
                                    }
                                    preset?.color = color
                                    if (preset != null) onPenPresetEdited(preset.id)
                                }
                            }
                        },
                        onBack = (current as? ColorEditTarget.Brush)?.let { { colorEditTarget = null } },
                    )
                }
                is BrushPresetId -> {
                    // A highlighter has a page too; it is counted among the highlighters.
                    val presets = if (penPresets.any { it.id == current }) penPresets else highlighterPresets
                    val index = presets.indexOfFirst { it.id == current }
                    val preset = presets.getOrNull(index)
                    if (preset != null) {
                        PenDetailsPanel(
                            preset = preset,
                            displayName = presetDisplayName(preset, index),
                            canDelete = presets.size > 1,
                            onBack = { penPageTarget = null },
                            onEdited = { onPenPresetEdited(preset.id) },
                            onDelete = {
                                penPageTarget = null
                                onDeletePenPreset(preset.id)
                            },
                            onKindChange = { kind ->
                                onChangePenKind(preset.id, kind)?.let {
                                    penPageTarget = it
                                    onPenPresetEdited(it)
                                }
                            },
                        )
                    }
                }
                else -> BrushSettingsPanel(
                    toolType = tool,
                    selectedPenPresetId = selectedPenPresetId,
                    onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
                    selectedHighlighterPresetId = selectedHighlighterPresetId,
                    onSelectedHighlighterPresetIdChange = onSelectedHighlighterPresetIdChange,
                    penPresets = penPresets,
                    highlighterPresets = highlighterPresets,
                    onOpenColor = { colorEditTarget = ColorEditTarget.Brush(it) },
                    onPickColor = ::applyBrushColor,
                    onOpenPen = { penPageTarget = it },
                    onAddPenPreset = onAddPenPreset,
                    onPenPresetEdited = onPenPresetEdited,
                    onMovePenPreset = onMovePenPreset,
                )
            }
        }
    }

    // The tool panels do not take focus (see ToolButtonWithMenu), so the back key reaches this handler.
    BackHandler(enabled = activeMenuTool != null) { onActiveMenuToolChange(null) }

    fun onConfigurableToolTap(tappedTool: ToolType) {
        if (activeMenuTool == tappedTool) {
            onActiveMenuToolChange(null)
            return
        }
        when (resolveToolTap(selectedToolType, tappedTool)) {
            ToolTapResult.SelectOnly -> {
                onActiveMenuToolChange(null)
                if (tappedTool == ToolType.SHAPES) onShapesModeEnabled()
                toolSelectedInPlace = tappedTool
                onSelectedToolTypeChange(tappedTool)
            }

            ToolTapResult.OpenSettings -> onActiveMenuToolChange(tappedTool)
        }
    }

    /** One dispatcher is shared by inline buttons and toolbar-overflow menu items. */
    fun performToolbarAction(action: ToolbarAction) {
        if (activeStylusStroke) return
        // An open tool panel no longer closes on an outside touch; any other toolbar action closes it.
        if (action != ToolbarAction.PEN && action != ToolbarAction.HIGHLIGHTER &&
            action != ToolbarAction.ERASER && action != ToolbarAction.SHAPES
        ) {
            onActiveMenuToolChange(null)
        }
        when (action) {
            ToolbarAction.PEN -> onConfigurableToolTap(ToolType.PEN)
            ToolbarAction.HIGHLIGHTER -> onConfigurableToolTap(ToolType.HIGHLIGHTER)
            ToolbarAction.ERASER -> onConfigurableToolTap(ToolType.ERASER)
            ToolbarAction.SHAPES -> onConfigurableToolTap(ToolType.SHAPES)
            ToolbarAction.LASSO -> if (selectedToolType == ToolType.LASSO) {
                val previous = toolBeforeLasso.takeIf { it != ToolType.LASSO } ?: ToolType.PEN
                if (previous == ToolType.SHAPES) onShapesModeEnabled()
                onSelectedToolTypeChange(previous)
            } else {
                toolSelectedInPlace = ToolType.LASSO
                onSelectedToolTypeChange(ToolType.LASSO)
            }
            ToolbarAction.ADD_PAGE -> onAddPage()
            ToolbarAction.PDF_IMPORT -> if (!pdfImportInFlight) onOpenPdfImport()
            ToolbarAction.MATH_PAGE -> onNavigateToMathPage()
            ToolbarAction.MATH_EDITOR -> Unit // retired; never in a sanitized layout
            ToolbarAction.UNDO -> onUndo()
            ToolbarAction.REDO -> onRedo()
            ToolbarAction.TWO_FINGER_SCROLL -> onTwoFingerScrollOnlyChange(!twoFingerScrollOnlyEnabled)
        }
    }

    fun shouldShowToolMenu(
        tool: ToolType,
        action: ToolbarAction,
        quickColorHostAction: ToolbarAction? = null,
    ): Boolean {
        if (activeStylusStroke) return false
        return when (colorEditTarget) {
            is ColorEditTarget.QuickColor ->
                activeMenuTool == selectedToolType && action == quickColorHostAction
            else -> activeMenuTool == tool && selectedToolType == tool
        }
    }

    FloatingNoteToolbar(
        config = toolbarConfig,
        metrics = toolbarMetrics,
        dockPolicy = toolbarDockPolicy,
        modifier = Modifier
            .automationTag(AutomationTags.canvasToolbar)
            .gateCanvasFingerInteraction(activeStylusStroke),
        onConfigChanged = onToolbarConfigChanged,
        moveToolbarContentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_toolbar_move),
        onDragStarted = { onActiveMenuToolChange(null) },
        onBoundsChanged = onToolbarBoundsChanged,
        horizontalDockLeadingInset = horizontalDockLeadingInset,
        horizontalDockTrailingInset = horizontalDockTrailingInset,
    ) {
        val actions = config.visibleActions
        val quickColorAnchor = quickColorAnchorIndex(actions)
        val quickColorIndices = if (quickColorAnchor >= 0) {
            quickColorValues.indices.take(TOOLBAR_QUICK_COLOR_LIMIT)
        } else {
            emptyList()
        }
        // Everything stays on the toolbar; when it does not fit, it scrolls along its main axis.
        // Moving the toolbar is a long-press drag on the whole bar, so scrolling stops while it
        // moves: otherwise the scroll would take the drag.
        val scrollState = rememberScrollState()
        val fadeLength = metrics.actionSlotSize / 2
        val mainAxisModifier = Modifier
            .toolbarScrollFade(scrollState, orientation, fadeLength)
            .then(
                if (orientation == ToolbarOrientation.HORIZONTAL) {
                    Modifier.horizontalScroll(scrollState, enabled = !isDragging)
                } else {
                    Modifier.verticalScroll(scrollState, enabled = !isDragging)
                },
            )

        fun onQuickColorClick(colorIndex: Int) {
            if (activeStylusStroke) return
            if (colorIndex !in quickColorValues.indices) return
            if (selectedToolType == displayedWritingToolType && selectedQuickColorIndex == colorIndex) {
                colorEditTarget = ColorEditTarget.QuickColor(quickColorFamily, colorIndex)
                onActiveMenuToolChange(selectedToolType)
            } else {
                val color = ComposeColor(quickColorValues[colorIndex])
                when (quickColorFamily) {
                    QuickColorFamily.PEN -> {
                        penPresets.firstOrNull { it.id == selectedPenPresetId }?.color = color
                        onPenPresetEdited(selectedPenPresetId)
                    }
                    QuickColorFamily.HIGHLIGHTER -> {
                        highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }?.color = color
                        onPenPresetEdited(selectedHighlighterPresetId)
                    }
                }
                onQuickColorSelect(quickColorFamily, colorIndex)
                toolSelectedInPlace = displayedWritingToolType
                onSelectedToolTypeChange(displayedWritingToolType)
            }
        }

        @Composable
        fun QuickColors() {
            if (quickColorIndices.isNotEmpty()) {
                QuickColorGroup(
                    colors = quickColorValues,
                    visibleIndices = quickColorIndices,
                    selectedIndex = selectedQuickColorIndex,
                    orientation = orientation,
                    metrics = metrics,
                    onColorClick = ::onQuickColorClick,
                )
            }
        }

        @Composable
        fun ToolbarActionContent(action: ToolbarAction) {
            when (action) {
            ToolbarAction.PEN -> {
                val selectedPenPreset = penPresets.firstOrNull { it.id == selectedPenPresetId } ?: penPresets.first()
                ToolButtonWithMenu(
                    icon = getToolbarActionIcon(ToolbarAction.PEN),
                    contentDescription = stringResource(
                        com.lavacrafter.notes.R.string.canvas_tool_fountain_pen_status,
                        formatRgbHex(selectedPenPreset.effectiveColor),
                        com.lavacrafter.notes.canvas.tools.formatBrushSize(selectedPenPreset.size),
                    ),
                    automationTag = AutomationTags.canvasActionPen,
                    isSelected = selectedToolType == ToolType.PEN,
                    onClick = { performToolbarAction(ToolbarAction.PEN) },
                    showMenu = shouldShowToolMenu(
                        tool = ToolType.PEN,
                        action = ToolbarAction.PEN,
                        quickColorHostAction = actions.getOrNull(quickColorAnchor),
                    ),
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    panelSide = panelSide,
                    closePanelWithoutAnimation = toolPanelClosedByPaperTouch,
                    menuFocusable = colorEditTarget != null || penPageTarget != null,
                    indicatorColor = selectedPenPreset.effectiveColor,
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                    indicatorWidth = metrics.statusIndicatorWidth,
                    indicatorThickness = fountainPenStatusStrokeWidth(selectedPenPreset.size).coerceIn(
                        metrics.statusIndicatorMinThickness,
                        metrics.statusIndicatorMaxThickness,
                    ),
                    indicatorBottomInset = metrics.statusIndicatorBottomInset,
                    indicatorBorderWidth = metrics.statusIndicatorBorderWidth,
                    indicatorAutomationTag = AutomationTags.canvasActionPenIndicator,
                ) {
                    BrushOrColorPanel(ToolType.PEN)
                }
            }

            ToolbarAction.HIGHLIGHTER -> {
                ToolButtonWithMenu(
                    icon = getToolbarActionIcon(ToolbarAction.HIGHLIGHTER),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_highlighter),
                    automationTag = AutomationTags.canvasActionHighlighter,
                    isSelected = selectedToolType == ToolType.HIGHLIGHTER,
                    onClick = { performToolbarAction(ToolbarAction.HIGHLIGHTER) },
                    showMenu = shouldShowToolMenu(
                        tool = ToolType.HIGHLIGHTER,
                        action = ToolbarAction.HIGHLIGHTER,
                        quickColorHostAction = actions.getOrNull(quickColorAnchor),
                    ),
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    panelSide = panelSide,
                    closePanelWithoutAnimation = toolPanelClosedByPaperTouch,
                    menuFocusable = colorEditTarget != null || penPageTarget != null,
                    indicatorColor = highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }
                        ?.effectiveColor ?: highlighterPresets.first().effectiveColor,
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                    indicatorWidth = metrics.statusIndicatorWidth,
                    indicatorThickness = metrics.statusIndicatorMinThickness,
                    indicatorBottomInset = metrics.statusIndicatorBottomInset,
                    indicatorBorderWidth = metrics.statusIndicatorBorderWidth,
                    indicatorAutomationTag = AutomationTags.canvasActionHighlighterIndicator,
                ) {
                    BrushOrColorPanel(ToolType.HIGHLIGHTER)
                }
            }

            ToolbarAction.ERASER -> {
                ToolButtonWithMenu(
                    icon = getToolbarActionIcon(ToolbarAction.ERASER),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_eraser),
                    automationTag = AutomationTags.canvasActionEraser,
                    isSelected = selectedToolType == ToolType.ERASER,
                    onClick = { performToolbarAction(ToolbarAction.ERASER) },
                    showMenu = activeMenuTool == ToolType.ERASER && selectedToolType == ToolType.ERASER,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    panelSide = panelSide,
                    closePanelWithoutAnimation = toolPanelClosedByPaperTouch,
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                ) {
                    EraserSettingsPanel(eraserSize = eraserSize, onEraserSizeChange = onEraserSizeChange)
                }
            }

            ToolbarAction.ADD_PAGE -> {
                ToolbarActionIconButton(
                    icon = getToolbarActionIcon(ToolbarAction.ADD_PAGE),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_add_next_page),
                    onClick = { performToolbarAction(ToolbarAction.ADD_PAGE) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionAddPage),
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                )
            }

            ToolbarAction.PDF_IMPORT -> {
                if (pdfImportInFlight) {
                    Box(Modifier.size(metrics.actionSlotSize), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(metrics.glyphSize()),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                } else {
                    ToolbarActionIconButton(
                        icon = getToolbarActionIcon(ToolbarAction.PDF_IMPORT),
                        contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_import_pdf),
                        onClick = { performToolbarAction(ToolbarAction.PDF_IMPORT) },
                        modifier = Modifier.automationTag(AutomationTags.canvasActionImportPdf),
                        buttonSize = metrics.actionSlotSize,
                        iconSize = metrics.glyphSize(),
                    )
                }
            }

            ToolbarAction.LASSO -> {
                ToolbarActionIconButton(
                    icon = getToolbarActionIcon(ToolbarAction.LASSO),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_lasso),
                    selected = selectedToolType == ToolType.LASSO,
                    onClick = { performToolbarAction(ToolbarAction.LASSO) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionLasso),
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                )
            }

            ToolbarAction.MATH_PAGE -> {
                ToolbarActionIconButton(
                    icon = getToolbarActionIcon(ToolbarAction.MATH_PAGE),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_math_page),
                    onClick = { performToolbarAction(ToolbarAction.MATH_PAGE) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionMathPage),
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                )
            }

            ToolbarAction.MATH_EDITOR -> Unit // retired: no math editor on the note page

            ToolbarAction.SHAPES -> {
                ToolButtonWithMenu(
                    icon = getToolbarActionIcon(ToolbarAction.SHAPES),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_shapes),
                    automationTag = AutomationTags.canvasActionShapes,
                    isSelected = selectedToolType == ToolType.SHAPES,
                    onClick = { performToolbarAction(ToolbarAction.SHAPES) },
                    showMenu = activeMenuTool == ToolType.SHAPES && selectedToolType == ToolType.SHAPES,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    panelSide = panelSide,
                    closePanelWithoutAnimation = toolPanelClosedByPaperTouch,
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                ) {
                    ShapeSettingsPanel(
                        selectedMode = selectedShapeMode,
                        regularShapeEnabled = regularShapeEnabled,
                        onModeSelected = {
                            onFlushPendingShapeStrokesForModeChange()
                            onSelectedShapeModeChange(it)
                        },
                        onRegularShapeEnabledChange = {
                            onFlushPendingShapeStrokesForModeChange()
                            onRegularShapeEnabledChange(it)
                        },
                    )
                }
            }

            ToolbarAction.UNDO -> {
                ToolbarActionIconButton(
                    icon = getToolbarActionIcon(ToolbarAction.UNDO),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_undo),
                    onClick = { performToolbarAction(ToolbarAction.UNDO) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionUndo),
                    enabled = undoEnabled,
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                )
            }

            ToolbarAction.REDO -> {
                ToolbarActionIconButton(
                    icon = getToolbarActionIcon(ToolbarAction.REDO),
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_redo),
                    onClick = { performToolbarAction(ToolbarAction.REDO) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionRedo),
                    enabled = redoEnabled,
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                )
            }

            ToolbarAction.TWO_FINGER_SCROLL -> {
                ToolbarActionIconButton(
                    icon = getToolbarActionIcon(ToolbarAction.TWO_FINGER_SCROLL),
                    contentDescription = stringResource(R.string.toolbar_action_two_finger_scroll),
                    selected = twoFingerScrollOnlyEnabled,
                    onClick = { performToolbarAction(ToolbarAction.TWO_FINGER_SCROLL) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionTwoFingerScroll),
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                )
            }
        }
        }

        val groupGapsBefore = toolbarGroupGapsBefore(actions)

        @Composable
        fun Actions() {
            actions.forEachIndexed { index, action ->
                if (groupGapsBefore[index]) Spacer(Modifier.size(metrics.groupGap))
                ToolbarActionSlot(
                    selected = action.toolType() == selectedToolType,
                    keepScrollPosition = toolSelectedInPlace == selectedToolType,
                    orientation = orientation,
                    slotSize = metrics.actionSlotSize,
                    fadeLength = fadeLength,
                ) {
                    ToolbarActionContent(action)
                }
                if (index == quickColorAnchor) QuickColors()
            }
        }

        if (orientation == ToolbarOrientation.HORIZONTAL) {
            Row(
                modifier = mainAxisModifier,
                verticalAlignment = Alignment.CenterVertically,
            ) { Actions() }
        } else {
            Column(
                modifier = mainAxisModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { Actions() }
        }
    }

}

@Composable
internal fun BoxScope.CanvasMoreMenuLayer(
    interactionKey: Any?,
    sidebarVisible: Boolean = false,
    onMenuOpened: () -> Unit = {},
    activeStylusStroke: Boolean = false,
    onBoundsChanged: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
    pdfImportInFlight: Boolean,
    onOpenPdfImport: () -> Unit,
    imageImportInFlight: Boolean,
    onImportImage: () -> Unit,
    pdfExportInFlight: Boolean,
    onOpenPdfExport: () -> Unit,
    onEnterReading: () -> Unit,
    onNavigateToMathPage: () -> Unit,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
    buttonSize: Dp = 48.dp,
) {
    var showMoreMenu by remember { mutableStateOf(false) }
    val latestOnBoundsChanged = rememberUpdatedState(onBoundsChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnBoundsChanged.value(null) }
    }
    LaunchedEffect(interactionKey, activeStylusStroke) {
        showMoreMenu = false
    }
    // One thing floats over the page at a time: the sidebar and this menu close each other.
    LaunchedEffect(sidebarVisible) {
        if (sidebarVisible) showMoreMenu = false
    }
    Box(
        modifier = modifier.then(
            if (embedded) {
                Modifier
            } else {
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
            },
        )
    ) {
        val moreDescription = stringResource(com.lavacrafter.notes.R.string.canvas_more_options)
        LavaTooltip(text = moreDescription) {
            LavaIconButton(
                onClick = {
                    if (!activeStylusStroke) {
                        showMoreMenu = true
                        onMenuOpened()
                    }
                },
                contentDescription = moreDescription,
                containerColor = if (embedded) ComposeColor.Transparent else ToolbarColors.container,
                minimumSize = buttonSize,
                modifier = Modifier
                    .size(buttonSize)
                    // Docked, the button sits on the band, without a background or an edge of its own.
                    .then(if (embedded) Modifier else Modifier.border(1.dp, ToolbarColors.outline, MaterialTheme.shapes.small))
                    .automationTag(AutomationTags.canvasActionMore)
                    .gateCanvasFingerInteraction(activeStylusStroke)
                    .onGloballyPositioned { latestOnBoundsChanged.value(it.boundsInRoot()) },
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = null,
                )
            }
        }

        LavaMenu(
            expanded = showMoreMenu && !activeStylusStroke,
            onDismissRequest = { showMoreMenu = false },
            modifier = Modifier.gateCanvasFingerInteraction(activeStylusStroke),
            actions = listOf(
                LavaContextAction(
                    id = "add",
                    label = stringResource(R.string.canvas_menu_add),
                    onClick = {},
                    leadingIcon = { Icon(Icons.Default.Add, null) },
                    children = listOf(
                        LavaContextAction(
                            id = "image",
                            label = stringResource(
                                if (imageImportInFlight) {
                                    R.string.canvas_menu_importing_image
                                } else {
                                    R.string.canvas_menu_add_image
                                },
                            ),
                            onClick = onImportImage,
                            enabled = !imageImportInFlight,
                            leadingIcon = {
                                if (imageImportInFlight) {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Default.Add, null)
                                }
                            },
                        ),
                        LavaContextAction(
                            id = "pdf",
                            label = stringResource(R.string.canvas_menu_add_pdf),
                            onClick = onOpenPdfImport,
                            enabled = !pdfImportInFlight,
                            leadingIcon = {
                                if (pdfImportInFlight) {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Default.PictureAsPdf, null)
                                }
                            },
                        ),
                    ),
                ),
                LavaContextAction(
                    id = "export-pdf",
                    label = stringResource(
                        if (pdfExportInFlight) R.string.canvas_menu_exporting_pdf else R.string.canvas_menu_export_pdf,
                    ),
                    onClick = onOpenPdfExport,
                    enabled = !pdfExportInFlight,
                    leadingIcon = {
                        if (pdfExportInFlight) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.PictureAsPdf, null)
                    },
                ),
                LavaContextAction(
                    id = "reading-mode",
                    label = stringResource(R.string.canvas_menu_reading),
                    onClick = onEnterReading,
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) },
                ),
                LavaContextAction(
                    id = "math-workspace",
                    label = stringResource(R.string.canvas_menu_math_workspace),
                    onClick = onNavigateToMathPage,
                    leadingIcon = { Icon(Icons.Default.Functions, null) },
                ),
            ),
        )
    }
}

/**
 * Which side of its toolbar button a tool panel opens on: away from the docked edge, beside a
 * vertical toolbar, below a floating horizontal one. The panel moves to the other side when only
 * that one has room.
 */
internal fun toolPanelSide(config: ToolbarLayoutConfig): LavaPanelSide = when (config.dockEdge) {
    ToolbarDockEdge.TOP -> LavaPanelSide.BELOW
    ToolbarDockEdge.BOTTOM -> LavaPanelSide.ABOVE
    ToolbarDockEdge.LEFT -> LavaPanelSide.RIGHT
    ToolbarDockEdge.RIGHT -> LavaPanelSide.LEFT
    ToolbarDockEdge.NONE -> when (config.resolvedOrientation()) {
        ToolbarOrientation.HORIZONTAL -> LavaPanelSide.BELOW
        ToolbarOrientation.VERTICAL -> LavaPanelSide.RIGHT
    }
}

@Composable
private fun EraserSettingsPanel(
    eraserSize: Float,
    onEraserSizeChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .automationTag(AutomationTags.canvasEraserPanel)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            stringResource(com.lavacrafter.notes.R.string.canvas_eraser_size, eraserSize.toInt()),
            fontSize = 12.sp,
        )
        Slider(value = eraserSize, onValueChange = onEraserSizeChange, valueRange = 10f..100f)
    }
}

@Composable
internal fun ToolButtonWithMenu(
    icon: ImageVector,
    contentDescription: String? = null,
    automationTag: String? = null,
    isSelected: Boolean,
    onClick: () -> Unit,
    showMenu: Boolean,
    onDismissMenu: () -> Unit,
    menuFocusable: Boolean = false,
    panelSide: LavaPanelSide = LavaPanelSide.BELOW,
    closePanelWithoutAnimation: Boolean = false,
    indicatorColor: ComposeColor? = null,
    indicatorAutomationTag: String? = null,
    indicatorThickness: androidx.compose.ui.unit.Dp = 3.dp,
    indicatorWidth: androidx.compose.ui.unit.Dp = 24.dp,
    indicatorBottomInset: androidx.compose.ui.unit.Dp = 3.dp,
    indicatorBorderWidth: androidx.compose.ui.unit.Dp = 0.75.dp,
    buttonSize: androidx.compose.ui.unit.Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).actionSlotSize,
    iconSize: androidx.compose.ui.unit.Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).glyphSize(),
    visualInset: androidx.compose.ui.unit.Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).selectionVisualInset,
    menuContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Box {
        val description = contentDescription.orEmpty()
        LavaTooltip(text = description) {
            LavaSelectableIconButton(
                selected = isSelected,
                onClick = onClick,
                contentDescription = description,
                contentColor = ToolbarColors.content,
                selectedContainerColor = ToolbarColors.selectedContainer,
                selectedBorderColor = ComposeColor.Transparent,
                minimumSize = buttonSize,
                visualInset = visualInset,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.automationTag(automationTag),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
        if (indicatorColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -indicatorBottomInset)
                    .size(width = indicatorWidth, height = indicatorThickness)
                    .background(indicatorColor, androidx.compose.foundation.shape.CircleShape)
                    .border(
                        width = indicatorBorderWidth,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f),
                        shape = androidx.compose.foundation.shape.CircleShape,
                    )
                    .automationTag(indicatorAutomationTag)
            )
        }
        // Not focusable, so a touch outside the panel is not modal: it reaches the canvas, which closes the panel
        // and draws the stroke (a focusable popup spends that touch on closing itself). It also does not close on
        // an outside click: that would close it on the down of a tap on its own button, and the tap would then
        // open it again. The toolbar and the canvas close it instead, and the toolbar handles the back key.
        // [menuFocusable] is for content that needs the keyboard, such as a text field.
        LavaFloatingPanel(
            expanded = showMenu,
            onDismissRequest = onDismissMenu,
            side = panelSide,
            focusable = menuFocusable,
            dismissOnClickOutside = menuFocusable,
            closeWithoutAnimation = closePanelWithoutAnimation,
            containerColor = toolbarBandColor(MaterialTheme.colorScheme),
            modifier = Modifier.automationTag(AutomationTags.canvasToolPanel),
            content = menuContent,
        )
    }
}


@Composable
private fun ToolbarActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    enabled: Boolean = true,
    buttonSize: androidx.compose.ui.unit.Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).actionSlotSize,
    iconSize: androidx.compose.ui.unit.Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).glyphSize(),
    visualInset: androidx.compose.ui.unit.Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).selectionVisualInset,
) {
    LavaTooltip(text = contentDescription) {
        if (selected == null) {
            LavaIconButton(
                onClick = onClick,
                contentDescription = contentDescription,
                enabled = enabled,
                contentColor = ToolbarColors.content,
                minimumSize = buttonSize,
                contentPadding = PaddingValues(0.dp),
                modifier = modifier,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                )
            }
        } else {
            LavaSelectableIconButton(
                selected = selected,
                onClick = onClick,
                contentDescription = contentDescription,
                enabled = enabled,
                contentColor = ToolbarColors.content,
                selectedContainerColor = ToolbarColors.selectedContainer,
                selectedBorderColor = ComposeColor.Transparent,
                minimumSize = buttonSize,
                visualInset = visualInset,
                contentPadding = PaddingValues(0.dp),
                modifier = modifier,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}
