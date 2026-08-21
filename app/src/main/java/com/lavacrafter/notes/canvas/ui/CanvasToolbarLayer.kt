package com.lavacrafter.notes.canvas.ui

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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.lavacrafter.notes.R
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.fountainPenStatusStrokeWidth
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbar
import com.lavacrafter.notes.ui.toolbar.MaterialLassoSelect
import com.lavacrafter.notes.ui.toolbar.MaterialInkEraser
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarActionIconSize
import com.lavacrafter.notes.ui.toolbar.ToolbarActionMinSize
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarStatusIndicatorWidth
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaMenuSection
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip

@Composable
internal fun BoxScope.CanvasToolbarLayer(
    toolbarConfig: ToolbarLayoutConfig,
    toolbarDockPolicy: ToolbarDockPolicy,
    onToolbarConfigChanged: (ToolbarLayoutConfig) -> Unit,
    onToolbarBoundsChanged: (androidx.compose.ui.geometry.Rect?) -> Unit,
    selectedToolType: ToolType,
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
    onAddPenPreset: () -> Unit,
    onDeletePenPreset: (BrushPresetId) -> Unit,
    eraserSize: Float,
    onEraserSizeChange: (Float) -> Unit,
    pdfImportInFlight: Boolean,
    onOpenPdfImport: () -> Unit,
    onNavigateToMathPage: () -> Unit,
    onOpenMathEditor: (MathEditorOperation) -> Unit,
    selectedShapeMode: ShapeToolMode,
    regularShapeEnabled: Boolean,
    onSelectedShapeModeChange: (ShapeToolMode) -> Unit,
    onRegularShapeEnabledChange: (Boolean) -> Unit,
    onFlushPendingShapeStrokesForModeChange: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onAddPage: () -> Unit,
) {
    FloatingNoteToolbar(
        config = toolbarConfig,
        dockPolicy = toolbarDockPolicy,
        modifier = Modifier.automationTag(AutomationTags.canvasToolbar),
        onConfigChanged = onToolbarConfigChanged,
        moveToolbarContentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_toolbar_move),
        onDragStarted = { onActiveMenuToolChange(null) },
        onBoundsChanged = onToolbarBoundsChanged,
    ) { action ->
        when (action) {
            ToolbarAction.PEN -> {
                val selectedPenPreset = penPresets.firstOrNull { it.id == selectedPenPresetId } ?: penPresets.first()
                ToolButtonWithMenu(
                    icon = ImageVector.vectorResource(com.lavacrafter.notes.R.drawable.ic_stylus_fountain_pen),
                    contentDescription = stringResource(
                        com.lavacrafter.notes.R.string.canvas_tool_fountain_pen_status,
                        selectedPenPreset.effectiveColor.toHexString(),
                        selectedPenPreset.size.toInt(),
                    ),
                    automationTag = AutomationTags.canvasActionPen,
                    isSelected = selectedToolType == ToolType.PEN,
                    onClick = {
                        onSelectedToolTypeChange(ToolType.PEN)
                        onActiveMenuToolChange(ToolType.PEN)
                    },
                    showMenu = activeMenuTool == ToolType.PEN && selectedToolType == ToolType.PEN,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    indicatorColor = selectedPenPreset.effectiveColor,
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                    indicatorWidth = ToolbarStatusIndicatorWidth,
                    indicatorThickness = fountainPenStatusStrokeWidth(selectedPenPreset.size) * 0.75f,
                ) {
                    BrushSettingsPanel(
                        toolType = ToolType.PEN,
                        selectedPenPresetId = selectedPenPresetId,
                        onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
                        selectedHighlighterPresetId = selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = onSelectedHighlighterPresetIdChange,
                        penPresets = penPresets,
                        highlighterPresets = highlighterPresets,
                        onAddPenPreset = onAddPenPreset,
                        onDeletePenPreset = onDeletePenPreset,
                        onClose = { onActiveMenuToolChange(null) }
                    )
                }
            }

            ToolbarAction.HIGHLIGHTER -> {
                ToolButtonWithMenu(
                    icon = Icons.Default.Brush,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_highlighter),
                    automationTag = AutomationTags.canvasActionHighlighter,
                    isSelected = selectedToolType == ToolType.HIGHLIGHTER,
                    onClick = {
                        onSelectedToolTypeChange(ToolType.HIGHLIGHTER)
                        onActiveMenuToolChange(ToolType.HIGHLIGHTER)
                    },
                    showMenu = activeMenuTool == ToolType.HIGHLIGHTER && selectedToolType == ToolType.HIGHLIGHTER,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    indicatorColor = highlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId }
                        ?.effectiveColor ?: highlighterPresets.first().effectiveColor,
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                    indicatorWidth = ToolbarStatusIndicatorWidth,
                    indicatorThickness = 2.25.dp,
                ) {
                    BrushSettingsPanel(
                        toolType = ToolType.HIGHLIGHTER,
                        selectedPenPresetId = selectedPenPresetId,
                        onSelectedPenPresetIdChange = onSelectedPenPresetIdChange,
                        selectedHighlighterPresetId = selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = onSelectedHighlighterPresetIdChange,
                        penPresets = penPresets,
                        highlighterPresets = highlighterPresets,
                        onAddPenPreset = onAddPenPreset,
                        onDeletePenPreset = onDeletePenPreset,
                        onClose = { onActiveMenuToolChange(null) }
                    )
                }
            }

            ToolbarAction.ERASER -> {
                ToolButtonWithMenu(
                    icon = MaterialInkEraser,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_eraser),
                    automationTag = AutomationTags.canvasActionEraser,
                    isSelected = selectedToolType == ToolType.ERASER,
                    onClick = {
                        if (selectedToolType == ToolType.ERASER) onActiveMenuToolChange(ToolType.ERASER)
                        onSelectedToolTypeChange(ToolType.ERASER)
                    },
                    showMenu = activeMenuTool == ToolType.ERASER && selectedToolType == ToolType.ERASER,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                ) {
                    EraserSettingsPanel(eraserSize = eraserSize, onEraserSizeChange = onEraserSizeChange)
                }
            }

            ToolbarAction.ADD_PAGE -> {
                ToolbarActionIconButton(
                    icon = Icons.Default.Add,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_add_next_page),
                    onClick = onAddPage,
                    modifier = Modifier.automationTag(AutomationTags.canvasActionAddPage),
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                )
            }

            ToolbarAction.PDF_IMPORT -> {
                if (pdfImportInFlight) {
                    Box(Modifier.size(ToolbarActionMinSize), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(ToolbarActionIconSize),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                } else {
                    ToolbarActionIconButton(
                        icon = Icons.Filled.PictureAsPdf,
                        contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_import_pdf),
                        onClick = onOpenPdfImport,
                        modifier = Modifier.automationTag(AutomationTags.canvasActionImportPdf),
                        buttonSize = ToolbarActionMinSize,
                        iconSize = ToolbarActionIconSize,
                    )
                }
            }

            ToolbarAction.LASSO -> {
                ToolbarActionIconButton(
                    icon = MaterialLassoSelect,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_lasso),
                    selected = selectedToolType == ToolType.LASSO,
                    onClick = {
                        onSelectedToolTypeChange(if (selectedToolType == ToolType.LASSO) ToolType.PEN else ToolType.LASSO)
                    },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionLasso),
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                )
            }

            ToolbarAction.MATH_PAGE -> {
                ToolbarActionIconButton(
                    icon = Icons.Default.Functions,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_math_page),
                    onClick = onNavigateToMathPage,
                    modifier = Modifier.automationTag(AutomationTags.canvasActionMathPage),
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                )
            }

            ToolbarAction.MATH_EDITOR -> {
                ToolbarActionIconButton(
                    icon = Icons.Default.Calculate,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_math_editor),
                    onClick = { onOpenMathEditor(MathEditorOperation.FUNCTION) },
                    modifier = Modifier.automationTag(AutomationTags.canvasActionMathEditor),
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                )
            }

            ToolbarAction.SHAPES -> {
                ToolButtonWithMenu(
                    icon = Icons.Default.Hexagon,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_shapes),
                    automationTag = AutomationTags.canvasActionShapes,
                    isSelected = selectedToolType == ToolType.SHAPES,
                    onClick = {
                        if (selectedToolType == ToolType.SHAPES) onActiveMenuToolChange(ToolType.SHAPES)
                        onShapesModeEnabled()
                        onSelectedToolTypeChange(ToolType.SHAPES)
                    },
                    showMenu = activeMenuTool == ToolType.SHAPES && selectedToolType == ToolType.SHAPES,
                    onDismissMenu = { onActiveMenuToolChange(null) },
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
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
                    onClick = onUndo,
                    modifier = Modifier.automationTag(AutomationTags.canvasActionUndo),
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                )
            }

            ToolbarAction.REDO -> {
                ToolbarActionIconButton(
                    icon = Icons.AutoMirrored.Filled.Redo,
                    contentDescription = stringResource(com.lavacrafter.notes.R.string.canvas_tool_redo),
                    onClick = onRedo,
                    modifier = Modifier.automationTag(AutomationTags.canvasActionRedo),
                    buttonSize = ToolbarActionMinSize,
                    iconSize = ToolbarActionIconSize,
                )
            }
        }
    }

}

@Composable
internal fun BoxScope.CanvasMoreMenuLayer(
    interactionKey: Any?,
    onAddPage: () -> Unit,
    pdfImportInFlight: Boolean,
    onOpenPdfImport: () -> Unit,
    imageImportInFlight: Boolean,
    onImportImage: () -> Unit,
    pdfExportInFlight: Boolean,
    onOpenPdfExport: () -> Unit,
    onEnterReading: () -> Unit,
    onNavigateToMathPage: () -> Unit,
) {
    var showMoreMenu by remember { mutableStateOf(false) }
    LaunchedEffect(interactionKey) { showMoreMenu = false }
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(16.dp)
    ) {
        val moreDescription = stringResource(com.lavacrafter.notes.R.string.canvas_more_options)
        LavaTooltip(text = moreDescription) {
            LavaIconButton(
                onClick = { showMoreMenu = true },
                contentDescription = moreDescription,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                .size(48.dp)
                .automationTag(AutomationTags.canvasActionMore)
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = null,
                )
            }
        }

        LavaMenu(
            expanded = showMoreMenu,
            onDismissRequest = { showMoreMenu = false },
            sections = listOf(
                LavaMenuSection(
                    label = stringResource(com.lavacrafter.notes.R.string.canvas_menu_section_page),
                    actions = listOf(
                        LavaContextAction(
                            id = "add-page",
                            label = stringResource(com.lavacrafter.notes.R.string.canvas_tool_add_page),
                            onClick = onAddPage,
                            leadingIcon = { Icon(Icons.Default.Add, null) },
                        ),
                    ),
                ),
                LavaMenuSection(
                    label = stringResource(com.lavacrafter.notes.R.string.canvas_menu_section_import),
                    actions = listOf(
                        LavaContextAction(
                            id = "import-image",
                            label = stringResource(
                                if (imageImportInFlight) R.string.canvas_menu_importing_image else R.string.canvas_menu_import_image,
                            ),
                            onClick = onImportImage,
                            enabled = !imageImportInFlight,
                            leadingIcon = {
                                if (imageImportInFlight) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Default.Add, null)
                            },
                        ),
                        LavaContextAction(
                            id = "import-pdf",
                            label = stringResource(R.string.canvas_tool_import_pdf),
                            onClick = onOpenPdfImport,
                            leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) },
                        ),
                    ),
                ),
                LavaMenuSection(
                    label = stringResource(com.lavacrafter.notes.R.string.canvas_menu_section_export),
                    actions = listOf(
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
                    ),
                ),
                LavaMenuSection(
                    label = stringResource(com.lavacrafter.notes.R.string.canvas_menu_section_view),
                    actions = listOf(
                        LavaContextAction(
                            id = "reading-mode",
                            label = stringResource(R.string.canvas_menu_reading),
                            onClick = onEnterReading,
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) },
                            modifier = Modifier.automationTag(AutomationTags.readingEnter),
                        ),
                    ),
                ),
                LavaMenuSection(
                    label = stringResource(com.lavacrafter.notes.R.string.canvas_menu_section_tools),
                    actions = listOf(
                        LavaContextAction(
                            id = "math-page",
                            label = stringResource(R.string.canvas_tool_math_page),
                            onClick = onNavigateToMathPage,
                            leadingIcon = { Icon(Icons.Default.Functions, null) },
                        ),
                    ),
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
    indicatorColor: ComposeColor? = null,
    indicatorThickness: androidx.compose.ui.unit.Dp = 3.dp,
    indicatorWidth: androidx.compose.ui.unit.Dp = 24.dp,
    buttonSize: androidx.compose.ui.unit.Dp = 48.dp,
    iconSize: androidx.compose.ui.unit.Dp = 22.dp,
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
                    .size(width = indicatorWidth, height = indicatorThickness)
                    .background(indicatorColor, androidx.compose.foundation.shape.CircleShape)
            )
        }
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = onDismissMenu,
            offset = DpOffset(0.dp, 10.dp),
            properties = PopupProperties(
                focusable = true,
                dismissOnClickOutside = true,
            )
        ) {
            menuContent()
        }
    }
}

private fun ComposeColor.toHexString(): String = "#%06X".format(java.util.Locale.US, toArgb() and 0xFFFFFF)

@Composable
private fun ToolbarActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    enabled: Boolean = true,
    buttonSize: androidx.compose.ui.unit.Dp = 48.dp,
    iconSize: androidx.compose.ui.unit.Dp = 22.dp,
) {
    LavaTooltip(text = contentDescription) {
        if (selected == null) {
            LavaIconButton(
                onClick = onClick,
                contentDescription = contentDescription,
                enabled = enabled,
                contentColor = MaterialTheme.colorScheme.onSurface,
                minimumSize = buttonSize,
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
