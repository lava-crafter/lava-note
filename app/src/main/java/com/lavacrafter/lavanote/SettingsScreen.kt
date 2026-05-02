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


import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DoNotTouch
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    var showPaperDialog by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }
    var canvasDropdownExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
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
        ) {
            item {
                SettingsGroup(title = "Input") {
                    SettingsSwitchItem(
                        title = "Stylus Only Mode",
                        description = "Prevent finger drawing on canvas",
                        icon = Icons.Default.DoNotTouch,
                        checked = uiState.isStylusOnly,
                        onCheckedChange = { viewModel.toggleStylusOnly(it) }
                    )
                }
            }

            item {
                SettingsGroup(title = "Display") {
                    SettingsSwitchItem(
                        title = "Dark Mode",
                        description = "Use dark theme across the app",
                        icon = Icons.Default.DarkMode,
                        checked = uiState.isDarkMode,
                        onCheckedChange = { viewModel.toggleDarkMode(it) }
                    )

                    SettingsClickableItem(
                        title = "Paper Style",
                        description = "Current: ${uiState.gridType}",
                        icon = Icons.Default.GridOn,
                        onClick = { showPaperDialog = true }
                    )

                    SettingsClickableItem(
                        title = "Accent Color",
                        description = "Current: ${uiState.accentColor}",
                        icon = Icons.Default.Edit,
                        onClick = { showColorPicker = true }
                    )

                    SettingsCanvasDropdownItem(
                        title = "Default Canvas",
                        icon = Icons.Default.AspectRatio,
                        selectedConfig = uiState.defaultCanvasConfig,
                        expanded = canvasDropdownExpanded,
                        onExpandedChange = { canvasDropdownExpanded = it },
                        onSelect = {
                            viewModel.setDefaultCanvasConfig(it)
                            canvasDropdownExpanded = false
                        }
                    )
                }
            }

            item {
                SettingsGroup(title = "Toolbar") {
                    SettingsToolbarOrientationItem(
                        orientation = uiState.toolbarConfig.orientation,
                        onOrientationChange = { viewModel.setToolbarOrientation(it) }
                    )

                    SettingsToolbarActionsEditor(
                        config = uiState.toolbarConfig,
                        onToggle = { action, visible -> viewModel.setToolbarActionVisible(action, visible) },
                        onMoveUp = { action -> viewModel.moveToolbarActionUp(action) },
                        onMoveDown = { action -> viewModel.moveToolbarActionDown(action) },
                        onReset = { viewModel.resetToolbarConfig() }
                    )
                }
            }
        }
    }

    if (showPaperDialog) {
        PaperStyleDialog(
            currentType = uiState.gridType,
            onDismiss = { showPaperDialog = false },
            onSelect = {
                viewModel.setGridType(it)
                showPaperDialog = false
            }
        )
    }

    if (showColorPicker) {
        AccentColorPickerDialog(
            currentColor = uiState.accentColor,
            onDismiss = { showColorPicker = false },
            onSelect = {
                viewModel.setAccentColor(it)
                showColorPicker = false
            }
        )
    }
}

private val defaultCanvasOptions = listOf(
    "Infinite" to CanvasConfig(),
    "A4 (Portrait)" to CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    "A4 (Landscape)" to CanvasConfig(CanvasFormat.A4, CanvasOrientation.LANDSCAPE),
    "US Letter (Portrait)" to CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.PORTRAIT),
    "US Letter (Landscape)" to CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.LANDSCAPE),
    "US Legal (Portrait)" to CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.PORTRAIT),
    "US Legal (Landscape)" to CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.LANDSCAPE)
)

private fun canvasConfigLabel(config: CanvasConfig): String =
    defaultCanvasOptions.firstOrNull { it.second == config }?.first ?: "Infinite"

@Composable
fun SettingsGroup(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            fontWeight = FontWeight.Bold
        )
        content()
        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@Composable
fun SettingsSwitchItem(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange
            )
        },
        modifier = Modifier.clickable { onCheckedChange(!checked) }
    )
}

@Composable
fun SettingsClickableItem(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
fun PaperStyleDialog(
    currentType: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Paper Style") },
        text = {
            Column {
                listOf("Blank", "Line", "Graph").forEach { type ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(type) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = (type == currentType),
                            onClick = { onSelect(type) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = type)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun AccentColorPickerDialog(
    currentColor: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val colors = listOf(
        "#6200EE" to "Purple",
        "#03DAC5" to "Teal",
        "#FF0000" to "Red",
        "#00FF00" to "Green",
        "#0000FF" to "Blue",
        "#FFA500" to "Orange",
        "#FFFF00" to "Yellow"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Accent Color") },
        text = {
            Column {
                colors.forEach { (hex, name) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(hex) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                 .size(24.dp)
                                 .background(androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(hex)))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        RadioButton(
                            selected = (hex == currentColor),
                            onClick = { onSelect(hex) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = name)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsCanvasDropdownItem(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selectedConfig: CanvasConfig,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (CanvasConfig) -> Unit
) {
    ListItem(
        leadingContent = { Icon(icon, contentDescription = null) },
        headlineContent = { Text(title) },
        supportingContent = {
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = onExpandedChange
            ) {
                OutlinedTextField(
                    value = canvasConfigLabel(selectedConfig),
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                    }
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { onExpandedChange(false) }
                ) {
                    defaultCanvasOptions.forEach { (label, config) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = { onSelect(config) }
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun SettingsToolbarOrientationItem(
    orientation: ToolbarOrientation,
    onOrientationChange: (ToolbarOrientation) -> Unit
) {
    ListItem(
        leadingContent = { Icon(Icons.Default.Tune, contentDescription = null) },
        headlineContent = { Text("Toolbar Orientation") },
        supportingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = orientation == ToolbarOrientation.HORIZONTAL,
                    onClick = { onOrientationChange(ToolbarOrientation.HORIZONTAL) },
                    label = { Text("Horizontal") }
                )
                FilterChip(
                    selected = orientation == ToolbarOrientation.VERTICAL,
                    onClick = { onOrientationChange(ToolbarOrientation.VERTICAL) },
                    label = { Text("Vertical") }
                )
            }
        }
    )
}

@Composable
private fun SettingsToolbarActionsEditor(
    config: ToolbarLayoutConfig,
    onToggle: (ToolbarAction, Boolean) -> Unit,
    onMoveUp: (ToolbarAction) -> Unit,
    onMoveDown: (ToolbarAction) -> Unit,
    onReset: () -> Unit
) {
    val essentials = ToolbarLayoutConfig.essentialActions
    val allActions = ToolbarAction.entries

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Visible Buttons", style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = onReset) {
                Text("Reset")
            }
        }

        config.visibleActions.forEachIndexed { index, action ->
            ListItem(
                headlineContent = { Text(toolbarActionLabel(action)) },
                supportingContent = {
                    Text(if (action in essentials) "Essential button" else "Optional")
                },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            enabled = index > 0,
                            onClick = { onMoveUp(action) }
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up")
                        }
                        IconButton(
                            enabled = index < config.visibleActions.lastIndex,
                            onClick = { onMoveDown(action) }
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down")
                        }
                        Switch(
                            checked = true,
                            onCheckedChange = { checked ->
                                if (action !in essentials) {
                                    onToggle(action, checked)
                                }
                            },
                            enabled = action !in essentials
                        )
                    }
                }
            )
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        allActions
            .filterNot { it in config.visibleActions }
            .forEach { action ->
                ListItem(
                    headlineContent = { Text(toolbarActionLabel(action)) },
                    supportingContent = { Text("Hidden") },
                    trailingContent = {
                        Switch(
                            checked = false,
                            onCheckedChange = { checked -> onToggle(action, checked) }
                        )
                    }
                )
            }
    }
}

private fun toolbarActionLabel(action: ToolbarAction): String {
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
