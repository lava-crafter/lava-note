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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.SettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingToolbarSettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val config = uiState.toolbarConfig

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Customize Toolbar") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
                    text = "Preview",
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
                        text = "Configuration",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                item {
                    ToolbarOrientationSection(
                        orientation = config.orientation,
                        onOrientationChange = { viewModel.setToolbarOrientation(it) }
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = "Active Buttons",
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
                        text = "Available Buttons",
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
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                    .clickable { viewModel.setToolbarActionVisible(action, true) }
                                    .padding(8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = getToolbarActionIcon(action),
                                    contentDescription = getToolbarActionLabel(action),
                                    modifier = Modifier.size(24.dp),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
                    Text(
                        text = "Default Position",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                    
                    PositionSlider(
                        label = "Horizontal (X)",
                        value = config.position.x,
                        onValueChange = { viewModel.setToolbarPosition(it, config.position.y) }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    PositionSlider(
                        label = "Vertical (Y)",
                        value = config.position.y,
                        onValueChange = { viewModel.setToolbarPosition(config.position.x, it) }
                    )
                    
                    Spacer(modifier = Modifier.height(48.dp))
                    Button(
                        onClick = { viewModel.resetToolbarConfig() },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Reset to Defaults")
                    }
                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }
    }
}

@Composable
fun ToolbarOrientationSection(
    orientation: ToolbarOrientation,
    onOrientationChange: (ToolbarOrientation) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = orientation == ToolbarOrientation.HORIZONTAL,
            onClick = { onOrientationChange(ToolbarOrientation.HORIZONTAL) },
            label = { Text("Horizontal") },
            modifier = Modifier.weight(1f)
        )
        FilterChip(
            selected = orientation == ToolbarOrientation.VERTICAL,
            onClick = { onOrientationChange(ToolbarOrientation.VERTICAL) },
            label = { Text("Vertical") },
            modifier = Modifier.weight(1f)
        )
    }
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
                Text(getToolbarActionLabel(action))
            }
        },
        supportingContent = {
            Text(if (isEssential) "Essential" else if (isHidden) "Hidden" else "Active")
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                if (!isHidden) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(enabled = canMoveUp, onClick = onMoveUp) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up")
                        }
                        IconButton(enabled = canMoveDown, onClick = onMoveDown) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down")
                        }
                    }
                }
                Switch(
                    checked = !isHidden,
                    onCheckedChange = { checked -> onToggle(checked) },
                    enabled = !isEssential
                )
            }
        }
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
            Text("${(value * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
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
    Surface(
        modifier = Modifier
            .background(Color(0xD9303030), RoundedCornerShape(16.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        color = Color.Transparent,
        contentColor = Color.White,
    ) {
        if (config.orientation == ToolbarOrientation.HORIZONTAL) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                config.visibleActions.forEach { action ->
                    Icon(
                        imageVector = getToolbarActionIcon(action),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                config.visibleActions.forEach { action ->
                    Icon(
                        imageVector = getToolbarActionIcon(action),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}
