// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.ui.adaptive.LavaSettingsLayout
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import com.lavacrafter.notes.ui.design.component.LavaTooltip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingToolbarSettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel,
    windowClass: LavaWindowClass = LavaWindowClass.Compact,
) {
    val uiState by viewModel.uiState.collectAsState()
    val config = uiState.toolbarConfig
    var showResetConfirmation by remember { mutableStateOf(false) }
    var toolbarScaleDraft by remember { mutableStateOf(config.toolbarScale) }
    var iconScaleDraft by remember { mutableStateOf(config.iconScale) }
    LaunchedEffect(config.toolbarScale) { toolbarScaleDraft = config.toolbarScale }
    LaunchedEffect(config.iconScale) { iconScaleDraft = config.iconScale }
    val previewConfig = config.copy(toolbarScale = toolbarScaleDraft, iconScale = iconScaleDraft).sanitized()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.toolbar_customize_title)) },
                navigationIcon = {
                    LavaTooltip(text = stringResource(R.string.common_back)) {
                        LavaIconButton(
                            onClick = onNavigateBack,
                            contentDescription = stringResource(R.string.common_back),
                            modifier = Modifier.automationTag(AutomationTags.settingsBack),
                        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
                    }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val editor: @Composable ColumnScope.() -> Unit = {
                ToolbarEditor(
                    config = config,
                    toolbarScaleDraft = toolbarScaleDraft,
                    iconScaleDraft = iconScaleDraft,
                    onToolbarScaleDraftChange = { toolbarScaleDraft = it },
                    onToolbarScaleCommitted = { viewModel.setToolbarScale(toolbarScaleDraft) },
                    onIconScaleDraftChange = { iconScaleDraft = it },
                    onIconScaleCommitted = { viewModel.setToolbarIconScale(iconScaleDraft) },
                    onOrientationChange = viewModel::setToolbarOrientation,
                    onRemove = { viewModel.setToolbarActionVisible(it, false) },
                    onMoveUp = viewModel::moveToolbarActionUp,
                    onMoveDown = viewModel::moveToolbarActionDown,
                    onAdd = { viewModel.setToolbarActionVisible(it, true) },
                    onPositionChange = viewModel::setToolbarPosition,
                    onReset = { showResetConfirmation = true },
                )
            }
            if (windowClass.settingsLayout(maxWidth) == LavaSettingsLayout.TWO_PANE) {
                Row(Modifier.fillMaxSize()) {
                    ToolbarPreviewPane(
                        config = previewConfig,
                        modifier = Modifier
                            .width(296.dp)
                            .fillMaxHeight(),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp),
                    ) {
                        Column(Modifier.widthIn(max = 680.dp).fillMaxWidth(), content = editor)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    ToolbarPreviewPane(config = previewConfig, modifier = Modifier.fillMaxWidth())
                    Column(Modifier.padding(horizontal = 16.dp), content = editor)
                }
            }
        }
    }

    if (showResetConfirmation) {
        AlertDialog(
            onDismissRequest = { showResetConfirmation = false },
            title = { Text(stringResource(R.string.toolbar_reset_title)) },
            text = { Text(stringResource(R.string.toolbar_reset_message)) },
            dismissButton = {
                TextButton(onClick = { showResetConfirmation = false }) { Text(stringResource(R.string.common_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.resetToolbarConfig()
                    showResetConfirmation = false
                }) { Text(stringResource(R.string.toolbar_reset_confirm)) }
            },
        )
    }
}

@Composable
private fun ToolbarPreviewPane(config: ToolbarLayoutConfig, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(16.dp)
            .automationTag(AutomationTags.settingsToolbarPreview),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.toolbar_preview),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 144.dp),
                contentAlignment = Alignment.Center,
            ) {
                ToolbarPreview(config)
            }
        }
    }
}

@Composable
private fun ColumnScope.ToolbarEditor(
    config: ToolbarLayoutConfig,
    toolbarScaleDraft: Float,
    iconScaleDraft: Float,
    onToolbarScaleDraftChange: (Float) -> Unit,
    onToolbarScaleCommitted: () -> Unit,
    onIconScaleDraftChange: (Float) -> Unit,
    onIconScaleCommitted: () -> Unit,
    onOrientationChange: (ToolbarOrientation) -> Unit,
    onRemove: (ToolbarAction) -> Unit,
    onMoveUp: (ToolbarAction) -> Unit,
    onMoveDown: (ToolbarAction) -> Unit,
    onAdd: (ToolbarAction) -> Unit,
    onPositionChange: (Float, Float) -> Unit,
    onReset: () -> Unit,
) {
    Spacer(Modifier.size(12.dp))
    ToolbarSection(title = stringResource(R.string.toolbar_appearance)) {
        SizeSlider(
            label = stringResource(R.string.toolbar_size),
            value = toolbarScaleDraft,
            valueRange = MIN_TOOLBAR_SCALE..MAX_TOOLBAR_SCALE,
            steps = 6,
            tag = AutomationTags.settingsToolbarSize,
            onValueChange = onToolbarScaleDraftChange,
            onValueChangeFinished = onToolbarScaleCommitted,
        )
        Spacer(Modifier.size(12.dp))
        SizeSlider(
            label = stringResource(R.string.toolbar_icon_size),
            supportingText = stringResource(R.string.toolbar_icon_size_description),
            value = iconScaleDraft,
            valueRange = MIN_TOOLBAR_ICON_SCALE..MAX_TOOLBAR_ICON_SCALE,
            steps = 8,
            tag = AutomationTags.settingsToolbarIconSize,
            onValueChange = onIconScaleDraftChange,
            onValueChangeFinished = onIconScaleCommitted,
        )
    }
    Spacer(Modifier.size(20.dp))
    ToolbarSection(title = stringResource(R.string.toolbar_layout)) {
        ToolbarOrientationSection(config.orientation, onOrientationChange)
    }
    Spacer(Modifier.size(20.dp))
    ToolbarSection(title = stringResource(R.string.toolbar_tools)) {
        Text(stringResource(R.string.toolbar_active_buttons), style = MaterialTheme.typography.labelLarge)
        config.visibleActions.forEachIndexed { index, action ->
            ToolbarActionItem(
                action = action,
                isEssential = action in ToolbarLayoutConfig.essentialActions,
                onRemove = { onRemove(action) },
                onMoveUp = { onMoveUp(action) },
                onMoveDown = { onMoveDown(action) },
                canMoveUp = index > 0,
                canMoveDown = index < config.visibleActions.lastIndex,
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text(stringResource(R.string.toolbar_available_buttons), style = MaterialTheme.typography.labelLarge)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .automationTag(AutomationTags.settingsToolbarAvailableTools),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolbarAction.entries
                .filterNot { it in config.visibleActions || it in ToolbarLayoutConfig.essentialActions || it in ToolbarLayoutConfig.retiredActions }
                .forEach { action ->
                    AssistChip(
                        onClick = { onAdd(action) },
                        label = { Text(toolbarActionLabel(action)) },
                        leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) },
                        colors = AssistChipDefaults.assistChipColors(),
                    )
                }
        }
    }
    Spacer(Modifier.size(20.dp))
    ToolbarSection(title = stringResource(R.string.toolbar_default_position)) {
        Text(
            stringResource(R.string.toolbar_default_position_description),
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.size(8.dp))
        PositionSlider(
            label = stringResource(R.string.toolbar_horizontal_x),
            value = config.position.x,
            onValueChange = { onPositionChange(it, config.position.y) },
        )
        PositionSlider(
            label = stringResource(R.string.toolbar_vertical_y),
            value = config.position.y,
            onValueChange = { onPositionChange(config.position.x, it) },
        )
    }
    Spacer(Modifier.size(20.dp))
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
        TextButton(
            onClick = onReset,
            modifier = Modifier
                .fillMaxWidth()
                .automationTag(AutomationTags.settingsToolbarReset),
        ) {
            Icon(Icons.Default.Refresh, null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.toolbar_reset_defaults))
        }
    }
    Spacer(Modifier.size(32.dp))
}

@Composable
private fun ToolbarSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun SizeSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    tag: String?,
    supportingText: String? = null,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            supportingText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Text(stringResource(R.string.toolbar_percentage, (value * 100).toInt()))
    }
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        steps = steps,
        modifier = Modifier
            .fillMaxWidth()
            .automationTag(tag),
    )
}

@Composable
fun ToolbarOrientationSection(
    orientation: ToolbarOrientation,
    onOrientationChange: (ToolbarOrientation) -> Unit,
) {
    LavaSegmentedSelector(
        options = listOf(
            LavaSegment(ToolbarOrientation.HORIZONTAL, stringResource(R.string.toolbar_horizontal)),
            LavaSegment(ToolbarOrientation.VERTICAL, stringResource(R.string.toolbar_vertical)),
        ),
        selected = orientation,
        onSelectionChange = onOrientationChange,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun ToolbarActionItem(
    action: ToolbarAction,
    isEssential: Boolean,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
) {
    ListItem(
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(getToolbarActionIcon(action), null, Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text(toolbarActionLabel(action))
            }
        },
        supportingContent = {
            Text(stringResource(if (isEssential) R.string.toolbar_required else R.string.toolbar_active))
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LavaIconButton(
                    enabled = canMoveUp,
                    onClick = onMoveUp,
                    contentDescription = stringResource(R.string.toolbar_move_up),
                ) { Icon(Icons.Default.KeyboardArrowUp, null) }
                LavaIconButton(
                    enabled = canMoveDown,
                    onClick = onMoveDown,
                    contentDescription = stringResource(R.string.toolbar_move_down),
                ) { Icon(Icons.Default.KeyboardArrowDown, null) }
                if (!isEssential) {
                    LavaIconButton(
                        onClick = onRemove,
                        contentDescription = stringResource(R.string.toolbar_remove),
                    ) { Icon(Icons.Default.Delete, null) }
                }
            }
        },
        modifier = Modifier.automationTag(AutomationTags.settingsToolbarActiveTools),
    )
}

@Composable
fun PositionSlider(label: String, value: Float, onValueChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.toolbar_percentage, (value * 100).toInt()))
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = 0f..1f)
    }
}

/** Preview shares metrics and presentation capacity with the real toolbar, but no canvas behavior. */
@Composable
fun ToolbarPreview(config: ToolbarLayoutConfig) {
    val metrics = resolveToolbarMetrics(config)
    val orientation = config.resolvedOrientation()
    BoxWithConstraints(
        modifier = Modifier
            .widthIn(max = 280.dp)
            .heightIn(max = 176.dp),
        contentAlignment = Alignment.Center,
    ) {
        val availableAxis = if (orientation == ToolbarOrientation.HORIZONTAL) maxWidth else maxHeight
        val plan = resolveToolbarPresentation(
            configuredActions = config.visibleActions,
            selectedToolType = ToolType.PEN,
            availableMainAxis = availableAxis,
            slotSize = metrics.actionSlotSize,
        )
        val quickColorCount = resolveQuickColorIndices(
            presentation = plan.quickColorPresentation,
            colorCount = 5,
            selectedIndex = 0,
        ).size
        val lastWritingActionIndex = plan.inlineActions.indexOfLast {
            it == ToolbarAction.PEN || it == ToolbarAction.HIGHLIGHTER
        }
        val containerModifier = when (orientation) {
            ToolbarOrientation.HORIZONTAL -> Modifier.widthIn(max = maxWidth)
            ToolbarOrientation.VERTICAL -> Modifier.heightIn(max = maxHeight)
        }
        Surface(
            modifier = containerModifier,
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            val slot: @Composable (ToolbarAction, Int) -> Unit = { action, index ->
                Box(
                    modifier = Modifier
                        .size(metrics.actionSlotSize)
                        .automationTag("settings-toolbar-preview-slot:$index"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (action == ToolbarAction.PEN) {
                        Box(
                            Modifier
                                .size(metrics.actionVisualSize)
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                        )
                    }
                    Icon(
                        getToolbarActionIcon(action),
                        contentDescription = null,
                        modifier = Modifier
                            .size(metrics.glyphSize())
                            .automationTag("settings-toolbar-preview-glyph:$index"),
                        tint = if (action == ToolbarAction.PEN) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface,
                    )
                    if (action == ToolbarAction.PEN) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = metrics.statusIndicatorBottomInset)
                                .size(
                                    width = metrics.statusIndicatorWidth,
                                    height = metrics.statusIndicatorMinThickness,
                                )
                                // On its container, since primary and its container can be one color.
                                .background(MaterialTheme.colorScheme.onPrimaryContainer),
                        )
                    }
                }
            }
            val quickColorSlot: @Composable (Int) -> Unit = { index ->
                Box(Modifier.size(metrics.quickColorHitSize), contentAlignment = Alignment.Center) {
                    if (index == 0) {
                        Box(
                            Modifier
                                .size(metrics.quickColorSelectedRingSize)
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.onSurface),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .size(metrics.quickColorSelectedDotSize)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    } else {
                        Box(
                            Modifier
                                .size(metrics.quickColorDotSize)
                                .clip(MaterialTheme.shapes.small)
                                // Secondary repeats primary, so the other colors are shown in grey.
                                .background(MaterialTheme.colorScheme.outline),
                        )
                    }
                }
            }
            if (orientation == ToolbarOrientation.HORIZONTAL) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    plan.inlineActions.forEachIndexed { index, action ->
                        slot(action, index)
                        if (index == lastWritingActionIndex) {
                            repeat(quickColorCount) { quickColorSlot(it) }
                        }
                    }
                    if (plan.overflowActions.isNotEmpty()) {
                        Icon(Icons.Default.MoreHoriz, null, Modifier.size(metrics.glyphSize()))
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    plan.inlineActions.forEachIndexed { index, action ->
                        slot(action, index)
                        if (index == lastWritingActionIndex) {
                            repeat(quickColorCount) { quickColorSlot(it) }
                        }
                    }
                    if (plan.overflowActions.isNotEmpty()) {
                        Icon(Icons.Default.MoreHoriz, null, Modifier.size(metrics.glyphSize()))
                    }
                }
            }
        }
    }
}

@Composable
private fun toolbarActionLabel(action: ToolbarAction): String = stringResource(
    when (action) {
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
    },
)
