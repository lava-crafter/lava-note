package com.lavacrafter.notes.ui.toolbar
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import com.lavacrafter.notes.ui.design.component.LavaTooltip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingToolbarSettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel,
) {
    val uiState by viewModel.uiState.collectAsState()
    val config = uiState.toolbarConfig
    var showResetConfirmation by remember { mutableStateOf(false) }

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
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Preview Area
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.toolbar_preview),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                
                ToolbarPreview(config)
            }

            // Editor Area
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                item {
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = stringResource(R.string.toolbar_configuration),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                item {
                    ToolbarOrientationSection(
                        orientation = config.orientation,
                        onOrientationChange = { viewModel.setToolbarOrientation(it) },
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = stringResource(R.string.toolbar_active_buttons),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                itemsIndexed(config.visibleActions) { index, action ->
                    ToolbarActionItem(
                        action = action,
                        isEssential = action in ToolbarLayoutConfig.essentialActions,
                        onToggle = { visible -> viewModel.setToolbarActionVisible(action, visible) },
                        onMoveUp = { viewModel.moveToolbarActionUp(action) },
                        onMoveDown = { viewModel.moveToolbarActionDown(action) },
                        canMoveUp = index > 0,
                        canMoveDown = index < config.visibleActions.lastIndex
                    )
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
                    Text(
                        text = stringResource(R.string.toolbar_available_buttons),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        maxItemsInEachRow = 6
                    ) {
                        ToolbarAction.entries.filterNot { it in config.visibleActions }.forEach { action ->
                            Box(
                                modifier = Modifier
                                    .padding(2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                LavaTooltip(text = toolbarActionLabel(action)) {
                                    LavaSelectableIconButton(
                                        selected = false,
                                        onClick = { viewModel.setToolbarActionVisible(action, true) },
                                        contentDescription = toolbarActionLabel(action),
                                    ) {
                                        Icon(
                                            imageVector = getToolbarActionIcon(action),
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
                    Text(
                        text = stringResource(R.string.toolbar_default_position),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                    
                    PositionSlider(
                        label = stringResource(R.string.toolbar_horizontal_x),
                        value = config.position.x,
                        onValueChange = { viewModel.setToolbarPosition(it, config.position.y) }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    PositionSlider(
                        label = stringResource(R.string.toolbar_vertical_y),
                        value = config.position.y,
                        onValueChange = { viewModel.setToolbarPosition(config.position.x, it) }
                    )
                    
                    Spacer(modifier = Modifier.height(48.dp))
                    Button(
                        onClick = { showResetConfirmation = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .automationTag(AutomationTags.settingsToolbarReset),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.toolbar_reset_defaults))
                    }
                    Spacer(modifier = Modifier.height(32.dp))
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
                TextButton(onClick = { showResetConfirmation = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.resetToolbarConfig()
                        showResetConfirmation = false
                    },
                ) {
                    Text(stringResource(R.string.toolbar_reset_confirm))
                }
            },
        )
    }
}

@Composable
fun ToolbarOrientationSection(
    orientation: ToolbarOrientation,
    onOrientationChange: (ToolbarOrientation) -> Unit
) {
    LavaSegmentedSelector(
        options = listOf(
            LavaSegment(
                value = ToolbarOrientation.HORIZONTAL,
                label = stringResource(R.string.toolbar_horizontal),
            ),
            LavaSegment(
                value = ToolbarOrientation.VERTICAL,
                label = stringResource(R.string.toolbar_vertical),
            ),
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
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isHidden: Boolean = false
) {
    ListItem(
        headlineContent = { 
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = getToolbarActionIcon(action),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp).padding(end = 8.dp)
                )
                Text(toolbarActionLabel(action))
            }
        },
        supportingContent = {
            Text(
                stringResource(
                    when {
                        isEssential -> R.string.toolbar_essential
                        isHidden -> R.string.toolbar_hidden
                        else -> R.string.toolbar_active
                    }
                )
            )
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                if (!isHidden) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LavaTooltip(text = stringResource(R.string.toolbar_move_up)) {
                            LavaIconButton(
                                enabled = canMoveUp,
                                onClick = onMoveUp,
                                contentDescription = stringResource(R.string.toolbar_move_up),
                            ) {
                                Icon(
                                    Icons.Default.KeyboardArrowUp,
                                    contentDescription = null,
                                )
                            }
                        }
                        LavaTooltip(text = stringResource(R.string.toolbar_move_down)) {
                            LavaIconButton(
                                enabled = canMoveDown,
                                onClick = onMoveDown,
                                contentDescription = stringResource(R.string.toolbar_move_down),
                            ) {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                )
                            }
                        }
                    }
                }
                Switch(
                    checked = !isHidden,
                    onCheckedChange = { checked -> onToggle(checked) },
                    enabled = !isEssential,
                )
            }
        },
    )
}

@Composable
fun PositionSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.toolbar_percentage, (value * 100).toInt()),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f
        )
    }
}

@Composable
fun ToolbarPreview(config: ToolbarLayoutConfig) {
    val orientation = when (config.dockEdge) {
        ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> ToolbarOrientation.HORIZONTAL
        ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> ToolbarOrientation.VERTICAL
        ToolbarDockEdge.NONE -> config.orientation
    }
    val docked = config.dockEdge != ToolbarDockEdge.NONE
    Box(
        modifier = Modifier
            .size(width = 176.dp, height = 112.dp)
            .background(MaterialTheme.colorScheme.surface),
    ) {
        val edgeModifier = when (config.dockEdge) {
            ToolbarDockEdge.TOP -> Modifier.align(Alignment.TopCenter).fillMaxWidth()
            ToolbarDockEdge.BOTTOM -> Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            ToolbarDockEdge.LEFT -> Modifier.align(Alignment.CenterStart).fillMaxHeight()
            ToolbarDockEdge.RIGHT -> Modifier.align(Alignment.CenterEnd).fillMaxHeight()
            ToolbarDockEdge.NONE -> Modifier.align(Alignment.Center)
        }
        Surface(
            modifier = edgeModifier.padding(
                horizontal = 4.dp * ToolbarScale,
                vertical = 2.dp * ToolbarScale,
            ),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            if (orientation == ToolbarOrientation.HORIZONTAL) {
                Row(
                    modifier = if (docked) Modifier.fillMaxWidth() else Modifier,
                    horizontalArrangement = Arrangement.spacedBy(4.dp * ToolbarScale),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    config.visibleActions.forEach { action ->
                        Icon(
                            imageVector = getToolbarActionIcon(action),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp * ToolbarScale)
                        )
                    }
                }
            } else {
                Column(
                    modifier = if (docked) Modifier.fillMaxHeight() else Modifier,
                    verticalArrangement = Arrangement.spacedBy(4.dp * ToolbarScale),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    config.visibleActions.forEach { action ->
                        Icon(
                            imageVector = getToolbarActionIcon(action),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp * ToolbarScale)
                        )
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
    }
)
