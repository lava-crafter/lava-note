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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.lavacrafter.notes.R
import com.lavacrafter.notes.PdfImportInsertionPoint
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
import com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbar
import com.lavacrafter.notes.ui.toolbar.getToolbarActionIcon
import com.lavacrafter.notes.ui.toolbar.MaterialLassoSelect
import com.lavacrafter.notes.ui.toolbar.MaterialInkEraser
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.QuickColorPresentation
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation
import com.lavacrafter.notes.ui.toolbar.resolveQuickColorIndices
import com.lavacrafter.notes.ui.toolbar.glyphSize
import com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics
import com.lavacrafter.notes.ui.toolbar.resolveToolbarPresentation
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip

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

private fun toolbarActionLabelResource(action: ToolbarAction): Int = when (action) {
    ToolbarAction.PEN -> R.string.toolbar_action_pen
    ToolbarAction.HIGHLIGHTER -> R.string.toolbar_action_highlighter
    ToolbarAction.ERASER -> R.string.toolbar_action_eraser
    ToolbarAction.LASSO -> R.string.toolbar_action_lasso
    ToolbarAction.ADD_PAGE -> R.string.toolbar_action_add_page
    ToolbarAction.PDF_IMPORT -> R.string.toolbar_action_pdf_import
    ToolbarAction.MATH_PAGE -> R.string.toolbar_action_math_page
    ToolbarAction.MATH_EDITOR -> R.string.toolbar_action_math_editor
    ToolbarAction.SHAPES -> R.string.toolbar_action_shapes
    ToolbarAction.UNDO -> R.string.toolbar_action_undo
    ToolbarAction.REDO -> R.string.toolbar_action_redo
    ToolbarAction.TWO_FINGER_SCROLL -> R.string.toolbar_action_two_finger_scroll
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
    onMovePenPreset: (BrushPresetId, Int) -> Unit = { _, _ -> },
    historyEditingEnabled: Boolean = true,
    canUndo: Boolean = true,
    canRedo: Boolean = true,
    toolBeforeLasso: ToolType = ToolType.PEN,
) {
    val undoEnabled = historyEditingEnabled && canUndo
    val redoEnabled = historyEditingEnabled && canRedo
    var colorEditTarget by remember { mutableStateOf<ColorEditTarget?>(null) }
    LaunchedEffect(activeMenuTool) {
        if (activeMenuTool == null) colorEditTarget = null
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
    @Composable
    fun BrushOrColorPanel(tool: ToolType) {
        val target = colorEditTarget
        if (target == null) {
            BrushSettingsPanel(
                toolType = tool,
                selectedPenPresetId = selectedPenPresetId,
                onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
                selectedHighlighterPresetId = selectedHighlighterPresetId,
                onSelectedHighlighterPresetIdChange = onSelectedHighlighterPresetIdChange,
                penPresets = penPresets,
                highlighterPresets = highlighterPresets,
                onOpenColor = { colorEditTarget = ColorEditTarget.Brush(it) },
                onAddPenPreset = onAddPenPreset,
                onPenPresetEdited = onPenPresetEdited,
                onDeletePenPreset = onDeletePenPreset,
                onMovePenPreset = onMovePenPreset,
                onClose = { onActiveMenuToolChange(null) },
            )
        } else {
            val targetColor = when (target) {
                is ColorEditTarget.Brush -> (penPresets + highlighterPresets)
                    .firstOrNull { it.id == target.presetId }?.color ?: ComposeColor.Black
                is ColorEditTarget.QuickColor -> ComposeColor(
                    quickColorSettings.colors(target.family).getOrElse(target.index) { 0xFF000000.toInt() },
                )
            }
            ColorSettingsPanel(
                target = target,
                color = targetColor,
                onColorChange = { color ->
                    when (target) {
                        is ColorEditTarget.Brush -> {
                            (penPresets + highlighterPresets).firstOrNull { it.id == target.presetId }?.color = color
                            onPenPresetEdited(target.presetId)
                            val family = if (penPresets.any { it.id == target.presetId }) {
                                QuickColorFamily.PEN
                            } else {
                                QuickColorFamily.HIGHLIGHTER
                            }
                            onQuickColorSelect(family, null)
                        }
                        is ColorEditTarget.QuickColor -> {
                            onQuickColorUpdate(target.family, target.index, color.toArgb())
                            val preset = when (target.family) {
                                QuickColorFamily.PEN -> penPresets.firstOrNull { it.id == selectedPenPresetId }
                                QuickColorFamily.HIGHLIGHTER -> highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }
                            }
                            preset?.color = color
                            if (target.family == QuickColorFamily.PEN && preset != null) onPenPresetEdited(preset.id)
                        }
                    }
                },
                onBack = (target as? ColorEditTarget.Brush)?.let { { colorEditTarget = null } },
                onClose = { onActiveMenuToolChange(null) },
            )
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

    @Composable
    fun buildOverflowActions(actions: List<ToolbarAction>): List<LavaContextAction> = actions.map { action ->
        val label = stringResource(toolbarActionLabelResource(action))
        LavaContextAction(
            id = "toolbar-overflow-${action.name.lowercase()}",
            label = label,
            contentDescription = label,
            enabled = !activeStylusStroke && when (action) {
                ToolbarAction.PDF_IMPORT -> !pdfImportInFlight
                ToolbarAction.UNDO -> undoEnabled
                ToolbarAction.REDO -> redoEnabled
                else -> true
            },
            onClick = { performToolbarAction(action) },
            leadingIcon = {
                if (action == ToolbarAction.PDF_IMPORT && pdfImportInFlight) {
                    CircularProgressIndicator(Modifier.size(toolbarMetrics.glyphSize()), strokeWidth = 2.dp)
                } else {
                    Icon(getToolbarActionIcon(action), contentDescription = null)
                }
            },
        )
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
        val presentation = resolveToolbarPresentation(
            configuredActions = config.visibleActions,
            selectedToolType = selectedToolType,
            availableMainAxis = availableMainAxis,
            slotSize = metrics.actionSlotSize,
            selectedQuickColorIndex = selectedQuickColorIndex,
            lastQuickColorIndex = savedQuickColorIndex,
        )
        val inlineWritingActionIndex = presentation.inlineActions.indexOfLast {
            it == ToolbarAction.PEN || it == ToolbarAction.HIGHLIGHTER
        }
        val showQuickColors =
            inlineWritingActionIndex >= 0 && presentation.quickColorPresentation != QuickColorPresentation.HIDDEN
        val quickColorIndices = if (showQuickColors) {
            resolveQuickColorIndices(
                presentation = presentation.quickColorPresentation,
                colorCount = quickColorValues.size,
                selectedIndex = selectedQuickColorIndex,
                lastIndex = savedQuickColorIndex,
            )
        } else {
            emptyList()
        }
        val scrollState = rememberScrollState()
        val mainAxisModifier = if (presentation.requiresScrollFallback) {
            if (orientation == ToolbarOrientation.HORIZONTAL) {
                Modifier.horizontalScroll(scrollState)
            } else {
                Modifier.verticalScroll(scrollState)
            }
        } else {
            Modifier
        }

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
                    QuickColorFamily.HIGHLIGHTER -> highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }?.color = color
                }
                onQuickColorSelect(quickColorFamily, colorIndex)
                onSelectedToolTypeChange(displayedWritingToolType)
            }
        }

        @Composable
        fun QuickColors() {
            if (showQuickColors) {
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
                    icon = ImageVector.vectorResource(com.lavacrafter.notes.R.drawable.ic_stylus_fountain_pen),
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
                        quickColorHostAction = presentation.inlineActions.getOrNull(inlineWritingActionIndex),
                    ),
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    menuFocusable = colorEditTarget != null,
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
                    icon = Icons.Default.Brush,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_highlighter),
                    automationTag = AutomationTags.canvasActionHighlighter,
                    isSelected = selectedToolType == ToolType.HIGHLIGHTER,
                    onClick = { performToolbarAction(ToolbarAction.HIGHLIGHTER) },
                    showMenu = shouldShowToolMenu(
                        tool = ToolType.HIGHLIGHTER,
                        action = ToolbarAction.HIGHLIGHTER,
                        quickColorHostAction = presentation.inlineActions.getOrNull(inlineWritingActionIndex),
                    ),
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    menuFocusable = colorEditTarget != null,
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
                    icon = MaterialInkEraser,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_eraser),
                    automationTag = AutomationTags.canvasActionEraser,
                    isSelected = selectedToolType == ToolType.ERASER,
                    onClick = { performToolbarAction(ToolbarAction.ERASER) },
                    showMenu = activeMenuTool == ToolType.ERASER && selectedToolType == ToolType.ERASER,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    buttonSize = metrics.actionSlotSize,
                    iconSize = metrics.glyphSize(),
                    visualInset = metrics.selectionVisualInset,
                ) {
                    EraserSettingsPanel(eraserSize = eraserSize, onEraserSizeChange = onEraserSizeChange)
                }
            }

            ToolbarAction.ADD_PAGE -> {
                ToolbarActionIconButton(
                    icon = Icons.Default.Add,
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
                        icon = Icons.Filled.PictureAsPdf,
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
                    icon = MaterialLassoSelect,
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
                    icon = Icons.Default.Functions,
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
                    icon = Icons.Default.Hexagon,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_shapes),
                    automationTag = AutomationTags.canvasActionShapes,
                    isSelected = selectedToolType == ToolType.SHAPES,
                    onClick = { performToolbarAction(ToolbarAction.SHAPES) },
                    showMenu = activeMenuTool == ToolType.SHAPES && selectedToolType == ToolType.SHAPES,
                    onDismissMenu = { onActiveMenuToolChange(null) },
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
                        onClose = { onActiveMenuToolChange(null) }
                    )
                }
            }

            ToolbarAction.UNDO -> {
                ToolbarActionIconButton(
                    icon = Icons.AutoMirrored.Filled.Undo,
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
                    icon = Icons.AutoMirrored.Filled.Redo,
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
                    icon = Icons.Default.PanTool,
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

        if (orientation == ToolbarOrientation.HORIZONTAL) {
            @Composable
            fun Actions() {
                presentation.inlineActions.forEachIndexed { index, action ->
                    ToolbarActionContent(action)
                    if (showQuickColors && index == inlineWritingActionIndex) {
                        QuickColors()
                    }
                }
                if (presentation.overflowActions.isNotEmpty()) {
                    ToolbarOverflowButton(
                        actions = buildOverflowActions(presentation.overflowActions),
                        onOpen = { onActiveMenuToolChange(null) },
                        activeStylusStroke = activeStylusStroke,
                        buttonSize = metrics.actionSlotSize,
                        iconSize = metrics.glyphSize(),
                    )
                }
            }

            Row(
                modifier = mainAxisModifier,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Actions() }
        } else {
            Column(
                modifier = mainAxisModifier,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(0.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                presentation.inlineActions.forEachIndexed { index, action ->
                    ToolbarActionContent(action)
                    if (showQuickColors && index == inlineWritingActionIndex) {
                        QuickColors()
                    }
                }
                if (presentation.overflowActions.isNotEmpty()) {
                    ToolbarOverflowButton(
                        actions = buildOverflowActions(presentation.overflowActions),
                        onOpen = { onActiveMenuToolChange(null) },
                        activeStylusStroke = activeStylusStroke,
                        buttonSize = metrics.actionSlotSize,
                        iconSize = metrics.glyphSize(),
                    )
                }
            }
        }
    }

}

@Composable
private fun ToolbarOverflowButton(
    actions: List<LavaContextAction>,
    onOpen: () -> Unit,
    activeStylusStroke: Boolean,
    buttonSize: androidx.compose.ui.unit.Dp,
    iconSize: androidx.compose.ui.unit.Dp,
) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.canvas_more_options)
    LaunchedEffect(activeStylusStroke) {
        if (activeStylusStroke) expanded = false
    }
    Box {
        LavaTooltip(text = description) {
            LavaIconButton(
                onClick = {
                    if (!activeStylusStroke) {
                        onOpen()
                        expanded = true
                    }
                },
                contentDescription = description,
                minimumSize = buttonSize,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .automationTag("canvas-toolbar-action-overflow")
                    .gateCanvasFingerInteraction(activeStylusStroke),
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = null, modifier = Modifier.size(iconSize))
            }
        }
        LavaMenu(
            expanded = expanded && !activeStylusStroke,
            onDismissRequest = { expanded = false },
            actions = actions,
            modifier = Modifier.gateCanvasFingerInteraction(activeStylusStroke),
        )
    }
}

@Composable
internal fun BoxScope.CanvasMoreMenuLayer(
    interactionKey: Any?,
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
) {
    var showMoreMenu by remember { mutableStateOf(false) }
    val latestOnBoundsChanged = rememberUpdatedState(onBoundsChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnBoundsChanged.value(null) }
    }
    LaunchedEffect(interactionKey, activeStylusStroke) {
        showMoreMenu = false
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
                onClick = { if (!activeStylusStroke) showMoreMenu = true },
                contentDescription = moreDescription,
                containerColor = if (embedded) {
                    androidx.compose.ui.graphics.Color.Transparent
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier
                    .size(48.dp)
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

@Composable
private fun EraserSettingsPanel(
    eraserSize: Float,
    onEraserSizeChange: (Float) -> Unit,
) {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val menuWidth = (configuration.screenWidthDp.dp - 32.dp).coerceIn(220.dp, 320.dp)
    val maxMenuHeight = (configuration.screenHeightDp.dp * 0.7f).coerceAtLeast(220.dp)
    Column(
        modifier = Modifier
            .widthIn(max = menuWidth)
            .heightIn(max = maxMenuHeight)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            stringResource(com.lavacrafter.notes.R.string.canvas_eraser_settings),
            style = MaterialTheme.typography.titleSmall,
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        Text(
            stringResource(com.lavacrafter.notes.R.string.canvas_eraser_size, eraserSize.toInt()),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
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
                contentColor = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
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
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = onDismissMenu,
            offset = DpOffset(0.dp, 10.dp),
            properties = PopupProperties(
                focusable = menuFocusable,
                dismissOnBackPress = menuFocusable,
                dismissOnClickOutside = menuFocusable,
            )
        ) {
            menuContent()
        }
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
                contentColor = MaterialTheme.colorScheme.onSurface,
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
                contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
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
