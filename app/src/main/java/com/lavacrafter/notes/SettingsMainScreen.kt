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
import androidx.compose.material.icons.filled.Language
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.lavacrafter.notes.data.PaperStyle
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag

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
    var showLanguageDialog by remember { mutableStateOf(false) }
    var canvasDropdownExpanded by remember { mutableStateOf(false) }
    Scaffold(
        modifier = Modifier.automationTag(AutomationTags.settingsRoot),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.automationTag(AutomationTags.settingsBack),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                SettingsGroup(stringResource(R.string.settings_input)) {
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_stylus_only_mode),
                        description = stringResource(R.string.settings_stylus_only_description),
                        icon = Icons.Default.DoNotTouch,
                        tag = AutomationTags.settingsStylusOnly,
                        checked = uiState.isStylusOnly,
                        onCheckedChange = viewModel::toggleStylusOnly,
                    )
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_post_stroke_correction),
                        description = stringResource(R.string.settings_post_stroke_description),
                        icon = Icons.Default.Tune,
                        tag = AutomationTags.settingsPostStrokeCorrection,
                        checked = uiState.postStrokeCorrectionEnabled,
                        onCheckedChange = viewModel::setPostStrokeCorrectionEnabled,
                    )
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_stroke_prediction),
                        description = stringResource(R.string.settings_stroke_prediction_description),
                        icon = Icons.Default.Tune,
                        tag = AutomationTags.settingsStrokePrediction,
                        checked = uiState.strokePredictionEnabled,
                        onCheckedChange = viewModel::setStrokePredictionEnabled,
                    )
                }
            }
            item {
                SettingsGroup(stringResource(R.string.settings_display)) {
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_dark_mode),
                        description = stringResource(R.string.settings_dark_mode_description),
                        icon = Icons.Default.DarkMode,
                        tag = AutomationTags.settingsDarkMode,
                        checked = uiState.isDarkMode,
                        onCheckedChange = viewModel::toggleDarkMode,
                    )
                    SettingsClickableItem(
                        stringResource(R.string.settings_language),
                        stringResource(
                            R.string.settings_current_value,
                            stringResource(languageLabelResource(currentLanguageTag())),
                        ),
                        Icons.Default.Language,
                        tag = AutomationTags.settingsLanguage,
                        onClick = { showLanguageDialog = true },
                    )
                    val paperStyle = PaperStyle.fromStored(uiState.gridType)
                    SettingsClickableItem(
                        stringResource(R.string.settings_paper_style),
                        stringResource(
                            R.string.settings_current_value,
                            stringResource(paperStyleLabelResource(paperStyle)),
                        ),
                        Icons.Default.GridOn,
                        tag = AutomationTags.settingsPaperStyle,
                        onClick = { showPaperDialog = true },
                    )
                    SettingsClickableItem(
                        stringResource(R.string.settings_accent_color),
                        stringResource(R.string.settings_current_value, uiState.accentColor),
                        Icons.Default.Palette,
                        tag = AutomationTags.settingsAccentColor,
                        onClick = { showColorPicker = true },
                    )
                    SettingsCanvasDropdownItem(
                        title = stringResource(R.string.settings_default_canvas),
                        icon = Icons.Default.AspectRatio,
                        tag = AutomationTags.settingsDefaultCanvas,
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
                SettingsGroup(stringResource(R.string.settings_toolbar)) {
                    SettingsClickableItem(
                        stringResource(R.string.settings_customize_toolbar),
                        stringResource(R.string.settings_customize_toolbar_description),
                        Icons.Default.Tune,
                        tag = AutomationTags.settingsCustomizeToolbar,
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
        PaperStyleDialog(PaperStyle.fromStored(uiState.gridType), { showPaperDialog = false }) {
            viewModel.setGridType(it.storageId)
            showPaperDialog = false
        }
    }
    if (showColorPicker) {
        AccentColorPickerDialog(uiState.accentColor, { showColorPicker = false }) {
            viewModel.setAccentColor(it)
            showColorPicker = false
        }
    }
    if (showLanguageDialog) {
        LanguageDialog(
            currentLanguageTag = currentLanguageTag(),
            onDismiss = { showLanguageDialog = false },
            onSelect = { languageTag ->
                showLanguageDialog = false
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(languageTag))
            },
        )
    }
}

private fun currentLanguageTag(): String {
    val applicationTags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
    return when {
        applicationTags.startsWith("zh", ignoreCase = true) -> "zh-Hans"
        applicationTags.isNotBlank() -> "en"
        java.util.Locale.getDefault().language.equals("zh", ignoreCase = true) -> "zh-Hans"
        else -> "en"
    }
}

private fun languageLabelResource(languageTag: String): Int = when (languageTag) {
    "zh-Hans" -> R.string.settings_language_chinese
    else -> R.string.settings_language_english
}

@Composable
private fun LanguageDialog(
    currentLanguageTag: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val options = listOf(
        "en" to R.string.settings_language_english,
        "zh-Hans" to R.string.settings_language_chinese,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_select_language)) },
        text = {
            Column {
                options.forEach { (languageTag, labelResource) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(languageTag) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = languageTag == currentLanguageTag,
                            onClick = { onSelect(languageTag) },
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(labelResource))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

private data class DefaultCanvasOption(
    val config: CanvasConfig,
    val labelResource: Int,
)

private val defaultCanvasOptions = listOf(
    DefaultCanvasOption(CanvasConfig(CanvasFormat.INFINITE, CanvasOrientation.PORTRAIT), R.string.settings_canvas_infinite),
    DefaultCanvasOption(CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT), R.string.settings_canvas_a4_portrait),
    DefaultCanvasOption(CanvasConfig(CanvasFormat.A4, CanvasOrientation.LANDSCAPE), R.string.settings_canvas_a4_landscape),
    DefaultCanvasOption(CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.PORTRAIT), R.string.settings_canvas_us_letter_portrait),
    DefaultCanvasOption(CanvasConfig(CanvasFormat.US_LETTER, CanvasOrientation.LANDSCAPE), R.string.settings_canvas_us_letter_landscape),
    DefaultCanvasOption(CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.PORTRAIT), R.string.settings_canvas_us_legal_portrait),
    DefaultCanvasOption(CanvasConfig(CanvasFormat.US_LEGAL, CanvasOrientation.LANDSCAPE), R.string.settings_canvas_us_legal_landscape),
)

private fun paperStyleLabelResource(style: PaperStyle): Int = when (style) {
    PaperStyle.Blank -> R.string.settings_paper_blank
    PaperStyle.Lined -> R.string.settings_paper_lined
    PaperStyle.Grid -> R.string.settings_paper_grid
    PaperStyle.Dots -> R.string.settings_paper_dots
}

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
    tag: String? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Switch(checked, onCheckedChange) },
        modifier = Modifier
            .automationTag(tag)
            .clickable { onCheckedChange(!checked) },
    )
}

@Composable
fun SettingsClickableItem(
    title: String,
    description: String,
    icon: ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
    tag: String? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, null) },
        modifier = Modifier
            .automationTag(tag)
            .clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
fun PaperStyleDialog(currentType: PaperStyle, onDismiss: () -> Unit, onSelect: (PaperStyle) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_select_paper_style)) },
        text = {
            Column {
                PaperStyle.entries.forEach { type ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(type) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = type == currentType, onClick = { onSelect(type) })
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(paperStyleLabelResource(type)))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun AccentColorPickerDialog(currentColor: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    val colors = listOf(
        "#1976D2" to R.string.settings_color_blue,
        "#42A5F5" to R.string.settings_color_light_blue,
        "#3F51B5" to R.string.settings_color_indigo_blue,
        "#0097A7" to R.string.settings_color_cyan_blue,
        "#0D47A1" to R.string.settings_color_deep_blue,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_select_accent_color)) },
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
                        Text(stringResource(name))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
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
    tag: String? = null,
) {
    ListItem(
        leadingContent = { Icon(icon, null) },
        headlineContent = { Text(title) },
        supportingContent = {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = onExpandedChange) {
                OutlinedTextField(
                    value = defaultCanvasOptions
                        .firstOrNull { it.config == selectedConfig }
                        ?.let { stringResource(it.labelResource) }
                        ?: stringResource(R.string.settings_canvas_infinite),
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth()
                        .automationTag(tag),
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                )
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { onExpandedChange(false) },
                ) {
                    defaultCanvasOptions.forEach { option ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(option.labelResource)) },
                            onClick = { onSelect(option.config) },
                        )
                    }
                }
            }
        },
    )
}
