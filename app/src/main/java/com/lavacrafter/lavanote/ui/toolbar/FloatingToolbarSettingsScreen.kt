package com.lavacrafter.notes.ui.toolbar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
                    .height(300.dp)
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
                
                FloatingNoteToolbar(
                    config = config,
                    onPositionChanged = { newPos ->
                        viewModel.setToolbarPosition(newPos.x, newPos.y)
                    },
                    content = { action ->
                        ToolbarActionButton(action)
                    }
                )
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
                        text = "Buttons",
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
                        text = "Hidden Buttons",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                items(ToolbarAction.entries.filterNot { it in config.visibleActions }) { action ->
                    ToolbarActionItem(
                        action = action,
                        isEssential = action in ToolbarLayoutConfig.essentialActions,
                        onToggle = { visible -> viewModel.setToolbarActionVisible(action, visible) },
                        onMoveUp = {},
                        onMoveDown = {},
                        canMoveUp = false,
                        canMoveDown = false,
                        isHidden = true
                    )
                }

                item {
                    Spacer(modifier = Modifier.height(24.dp))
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!isHidden) {
                    IconButton(enabled = canMoveUp, onClick = onMoveUp) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up")
                    }
                    IconButton(enabled = canMoveDown, onClick = onMoveDown) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down")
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
fun ToolbarActionButton(action: ToolbarAction) {
    Surface(
        modifier = Modifier
            .size(40.dp)
            .clickable { },
        shape = RoundedCornerShape(8.dp),
        color = Color.White.copy(alpha = 0.2f)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = getToolbarActionIcon(action),
                contentDescription = getToolbarActionLabel(action),
                tint = Color.White,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

private fun getToolbarActionIcon(action: ToolbarAction): ImageVector {
    return when (action) {
        ToolbarAction.PEN -> Icons.Default.Draw
        ToolbarAction.HIGHLIGHTER -> Icons.Default.Brush
        ToolbarAction.ERASER -> Icons.Default.CleaningServices
        ToolbarAction.LASSO -> Icons.Default.CropFree
        ToolbarAction.ADD_PAGE -> Icons.Default.Add
        ToolbarAction.PDF_IMPORT -> Icons.Default.PictureAsPdf
        ToolbarAction.MATH_PAGE -> Icons.Default.Functions
        ToolbarAction.MATH_EDITOR -> Icons.Default.Calculate
        ToolbarAction.SHAPES -> Icons.Default.Hexagon
        ToolbarAction.UNDO -> Icons.AutoMirrored.Filled.Undo
        ToolbarAction.REDO -> Icons.AutoMirrored.Filled.Redo
        ToolbarAction.SIDEBAR -> Icons.Default.GridView
    }
}

private fun getToolbarActionLabel(action: ToolbarAction): String {
    return when (action) {
        ToolbarAction.PEN -> "Pen"
        ToolbarAction.HIGHLIGHTER -> "Highlighter"
        ToolbarAction.ERASER -> "Eraser"
        ToolbarAction.LASSO -> "Lasso"
        ToolbarAction.ADD_PAGE -> "Add Page"
        ToolbarAction.PDF_IMPORT -> "PDF Import"
        ToolbarAction.MATH_PAGE -> "Math Page"
        ToolbarAction.MATH_EDITOR -> "Math Editor"
        ToolbarAction.SHAPES -> "Shapes"
        ToolbarAction.UNDO -> "Undo"
        ToolbarAction.REDO -> "Redo"
        ToolbarAction.SIDEBAR -> "Sidebar"
    }
}
