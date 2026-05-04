package com.lavacrafter.notes.ui.toolbar

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.ui.toolbar.getToolbarActionIcon


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingToolbarSettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel
) {
    val uiState by viewModel.uiState.collectAsState()
    val toolbarConfig = uiState.toolbarConfig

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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Orientation",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ToolbarOrientation.values().forEach { orientation ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { viewModel.setToolbarOrientation(orientation) }
                        ) {
                            RadioButton(
                                selected = (toolbarConfig.orientation == orientation),
                                onClick = { viewModel.setToolbarOrientation(orientation) }
                            )
                            Text(text = orientation.name, modifier = Modifier.padding(end = 16.dp))
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }

            item {
                Text(
                    text = "Actions",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    ToolbarPreview(toolbarConfig)
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            item {
                Text(
                    text = "Toolbar Configuration",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                
                // Active Actions Area
                Text(
                    text = "Active Actions (Click to remove)",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (toolbarConfig.visibleActions.isEmpty()) {
                            Text("No actions selected", style = MaterialTheme.typography.bodySmall)
                        } else {
                            toolbarConfig.visibleActions.forEach { action ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .padding(4.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primaryContainer)
                                            .clickable { 
                                                val newList = toolbarConfig.visibleActions.filterNot { it == action }
                                                viewModel.setToolbarActions(newList)
                                            }
                                            .padding(8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = getToolbarActionIcon(action),
                                            contentDescription = action.name,
                                            modifier = Modifier.size(24.dp),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        IconButton(
                                            onClick = { viewModel.moveToolbarActionUp(action) },
                                            modifier = Modifier.size(24.dp).padding(0.dp)
                                        ) {
                                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = null, modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = { viewModel.moveToolbarActionDown(action) },
                                            modifier = Modifier.size(24.dp).padding(0.dp)
                                        ) {
                                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                        }
                    }
                }
                
                Spacer(modifier = Modifier.height(24.dp))
                
                // Available Actions Pool
                Text(
                    text = "Available Actions (Click to add)",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = 6
                ) {
                    ToolbarAction.values().filterNot { it in toolbarConfig.visibleActions }.forEach { action ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable { 
                                    val newList = toolbarConfig.visibleActions + action
                                    viewModel.setToolbarActions(newList)
                                }
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = getToolbarActionIcon(action),
                                contentDescription = action.name,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }


            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "Position",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                
                Text("X: ${"%.2f".format(toolbarConfig.position.x)}")
                Slider(
                    value = toolbarConfig.position.x,
                    onValueChange = { viewModel.setToolbarPosition(it, toolbarConfig.position.y) }
                )
                
                Text("Y: ${"%.2f".format(toolbarConfig.position.y)}")
                Slider(
                    value = toolbarConfig.position.y,
                    onValueChange = { viewModel.setToolbarPosition(toolbarConfig.position.x, it) }
                )
                
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                
                Button(
                    onClick = { viewModel.resetToolbarConfig() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Reset to Default")
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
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
