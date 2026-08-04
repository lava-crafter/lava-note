package com.lavacrafter.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DoNotTouch
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsMainScreen(
    onNavigateBack: () -> Unit,
    onNavigateToToolbarCustomization: () -> Unit,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
) {
    val uiState by viewModel.uiState.collectAsState()
    val backupUiState by backupViewModel.uiState.collectAsState()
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
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                SettingsGroup("Input") {
                    SettingsSwitchItem(
                        title = "Stylus Only Mode",
                        description = "Prevent finger drawing on canvas",
                        icon = Icons.Default.DoNotTouch,
                        checked = uiState.isStylusOnly,
                        onCheckedChange = viewModel::toggleStylusOnly,
                    )
                    SettingsSwitchItem(
                        title = "Post-stroke correction",
                        description = "Use pressure smoothing and speed-based width correction",
                        icon = Icons.Default.Tune,
                        checked = uiState.postStrokeCorrectionEnabled,
                        onCheckedChange = viewModel::setPostStrokeCorrectionEnabled,
                    )
                    SettingsSwitchItem(
                        title = "Stroke prediction",
                        description = "Reduce stylus latency with predicted input samples",
                        icon = Icons.Default.Tune,
                        checked = uiState.strokePredictionEnabled,
                        onCheckedChange = viewModel::setStrokePredictionEnabled,
                    )
                }
            }
            item {
                SettingsGroup("Display") {
                    SettingsSwitchItem(
                        title = "Dark Mode",
                        description = "Use dark theme across the app",
                        icon = Icons.Default.DarkMode,
                        checked = uiState.isDarkMode,
                        onCheckedChange = viewModel::toggleDarkMode,
                    )
                    SettingsClickableItem("Paper Style", "Current: ${uiState.gridType}", Icons.Default.GridOn) {
                        showPaperDialog = true
                    }
                    SettingsClickableItem("Accent Color", "Current: ${uiState.accentColor}", Icons.Default.Palette) {
                        showColorPicker = true
                    }
                    SettingsCanvasDropdownItem(
                        title = "Default Canvas",
                        icon = Icons.Default.AspectRatio,
                        selectedConfig = uiState.defaultCanvasConfig,
                        expanded = canvasDropdownExpanded,
                        onExpandedChange = { canvasDropdownExpanded = it },
                        onSelect = {
                            viewModel.setDefaultCanvasConfig(it)
                            canvasDropdownExpanded = false
                        },
                    )
                }
            }
            item {
                SettingsGroup("Toolbar") {
                    SettingsClickableItem(
                        "Customize Floating Toolbar",
                        "Rearrange buttons and adjust position",
                        Icons.Default.Tune,
                        onClick = onNavigateToToolbarCustomization,
                    )
                }
            }
            item {
                BackupSettingsGroup(
                    uiState = backupUiState,
                    suggestedFileName = backupViewModel::suggestedBackupFileName,
                    onExport = backupViewModel::exportNoteLibrary,
                    onImport = backupViewModel::importNoteLibrary,
                )
            }
        }
    }
    if (showPaperDialog) {
        PaperStyleDialog(uiState.gridType, { showPaperDialog = false }) {
            viewModel.setGridType(it)
            showPaperDialog = false
        }
    }
    if (showColorPicker) {
        AccentColorPickerDialog(uiState.accentColor, { showColorPicker = false }) {
            viewModel.setAccentColor(it)
            showColorPicker = false
        }
    }
}

private val defaultCanvasOptions = listOf(
    "Infinite" to CanvasConfig(CanvasFormat.INFINITE, CanvasOrientation.PORTRAIT),
    "A4 (Portrait)" to CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    "A4 (Landscape)" to CanvasConfig(CanvasFormat.A4, CanvasOrientation.LANDSCAPE),
    "US Letter (Portrait)" to CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.PORTRAIT),
    "US Letter (Landscape)" to CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.LANDSCAPE),
    "US Legal (Portrait)" to CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.PORTRAIT),
    "US Legal (Landscape)" to CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.LANDSCAPE),
)

@Composable
fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            fontWeight = FontWeight.Bold,
        )
        content()
        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
fun SettingsSwitchItem(
    title: String,
    description: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Switch(checked, onCheckedChange) },
        modifier = Modifier.clickable { onCheckedChange(!checked) },
    )
}

@Composable
fun SettingsClickableItem(
    title: String,
    description: String,
    icon: ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
fun PaperStyleDialog(currentType: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Paper Style") },
        text = {
            Column {
                listOf("Blank", "Lined", "Grid", "Dots").forEach { type ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(type) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = type == currentType, onClick = { onSelect(type) })
                        Spacer(Modifier.width(8.dp))
                        Text(type)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun AccentColorPickerDialog(currentColor: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    val colors = listOf(
        "#1976D2" to "Blue",
        "#42A5F5" to "Light Blue",
        "#3F51B5" to "Indigo Blue",
        "#0097A7" to "Cyan Blue",
        "#0D47A1" to "Deep Blue",
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Accent Color") },
        text = {
            Column {
                colors.forEach { (hex, name) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(hex) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(24.dp).background(Color(android.graphics.Color.parseColor(hex))))
                        Spacer(Modifier.width(8.dp))
                        RadioButton(selected = hex == currentColor, onClick = { onSelect(hex) })
                        Spacer(Modifier.width(8.dp))
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsCanvasDropdownItem(
    title: String,
    icon: ImageVector,
    selectedConfig: CanvasConfig,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (CanvasConfig) -> Unit,
) {
    ListItem(
        leadingContent = { Icon(icon, null) },
        headlineContent = { Text(title) },
        supportingContent = {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = onExpandedChange) {
                OutlinedTextField(
                    value = defaultCanvasOptions.firstOrNull { it.second == selectedConfig }?.first ?: "Infinite",
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                )
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { onExpandedChange(false) },
                ) {
                    defaultCanvasOptions.forEach { (label, config) ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(label) },
                            onClick = { onSelect(config) },
                        )
                    }
                }
            }
        },
    )
}
