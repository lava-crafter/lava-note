package com.lavacrafter.notes

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DoNotTouch
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Home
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
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.PaperStyle
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaCard
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import com.lavacrafter.notes.ui.adaptive.LavaSettingsLayout
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsMainScreen(
    onNavigateBack: () -> Unit,
    onNavigateToToolbarCustomization: () -> Unit,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    windowClass: LavaWindowClass = LavaWindowClass.Compact,
    onNavigateToAdvancedPressure: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val backupUiState by backupViewModel.uiState.collectAsState()
    var selectedCategory by remember { mutableStateOf(SettingsCategory.INPUT) }

    Scaffold(
        modifier = Modifier.automationTag(AutomationTags.settingsRoot),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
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
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val useTwoPane = windowClass.settingsLayout(maxWidth) == LavaSettingsLayout.TWO_PANE

            if (useTwoPane) {
                SettingsTwoPane(
                    selectedCategory = selectedCategory,
                    onCategorySelected = { selectedCategory = it },
                    uiState = uiState,
                    backupUiState = backupUiState,
                    viewModel = viewModel,
                    backupViewModel = backupViewModel,
                    onNavigateToToolbarCustomization = onNavigateToToolbarCustomization,
                    onNavigateToAdvancedPressure = onNavigateToAdvancedPressure,
                )
            } else {
                SettingsCompactContent(
                    uiState = uiState,
                    backupUiState = backupUiState,
                    viewModel = viewModel,
                    backupViewModel = backupViewModel,
                    onNavigateToToolbarCustomization = onNavigateToToolbarCustomization,
                    onNavigateToAdvancedPressure = onNavigateToAdvancedPressure,
                )
            }
        }
    }
}

private enum class SettingsCategory(
    @get:StringRes val titleResource: Int,
    val icon: ImageVector,
) {
    INPUT(R.string.settings_input, Icons.Default.DoNotTouch),
    DISPLAY(R.string.settings_display, Icons.Default.Palette),
    CANVAS(R.string.settings_canvas, Icons.Default.AspectRatio),
    TOOLBAR(R.string.settings_toolbar, Icons.Default.Tune),
    BACKUP(R.string.settings_backup, Icons.Default.Download),
}

@Composable
private fun SettingsCompactContent(
    uiState: SettingsUiState,
    backupUiState: BackupUiState,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    onNavigateToToolbarCustomization: () -> Unit,
    onNavigateToAdvancedPressure: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
    ) {
        SettingsCategory.entries.forEach { category ->
            item(key = category.name) {
                SettingsCategorySection(
                    category = category,
                    uiState = uiState,
                    backupUiState = backupUiState,
                    viewModel = viewModel,
                    backupViewModel = backupViewModel,
                    onNavigateToToolbarCustomization = onNavigateToToolbarCustomization,
                    onNavigateToAdvancedPressure = onNavigateToAdvancedPressure,
                )
            }
        }
    }
}

@Composable
private fun SettingsTwoPane(
    selectedCategory: SettingsCategory,
    onCategorySelected: (SettingsCategory) -> Unit,
    uiState: SettingsUiState,
    backupUiState: BackupUiState,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    onNavigateToToolbarCustomization: () -> Unit,
    onNavigateToAdvancedPressure: () -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier
                .width(224.dp)
                .fillMaxHeight(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_categories),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                SettingsCategory.entries.forEach { category ->
                    SettingsCategoryItem(
                        category = category,
                        selected = category == selectedCategory,
                        onClick = { onCategorySelected(category) },
                    )
                }
            }
        }
        VerticalDivider()
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            val bodyWidth = minOf(maxWidth, 760.dp)
            LazyColumn(
                modifier = Modifier
                    .width(bodyWidth)
                    .fillMaxHeight()
                    .align(Alignment.TopCenter)
                    .testTag("settings-content-body"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 16.dp,
                    vertical = 8.dp,
                ),
            ) {
                item {
                    SettingsCategorySection(
                        category = selectedCategory,
                        uiState = uiState,
                        backupUiState = backupUiState,
                        viewModel = viewModel,
                        backupViewModel = backupViewModel,
                        onNavigateToToolbarCustomization = onNavigateToToolbarCustomization,
                        onNavigateToAdvancedPressure = onNavigateToAdvancedPressure,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryItem(
    category: SettingsCategory,
    selected: Boolean,
    onClick: () -> Unit,
) {
    LavaCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .automationTag(settingsCategoryTag(category)),
        onClick = onClick,
        selected = selected,
        contentDescription = stringResource(category.titleResource),
        content = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Icon(category.icon, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(category.titleResource),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
    )
}

private fun settingsCategoryTag(category: SettingsCategory): String? = when (category) {
    SettingsCategory.INPUT -> AutomationTags.settingsCategoryInput
    SettingsCategory.DISPLAY -> AutomationTags.settingsCategoryDisplay
    SettingsCategory.CANVAS -> AutomationTags.settingsCategoryCanvas
    SettingsCategory.TOOLBAR -> AutomationTags.settingsCategoryToolbar
    SettingsCategory.BACKUP -> AutomationTags.settingsCategoryBackup
}

@Composable
private fun SettingsCategorySection(
    category: SettingsCategory,
    uiState: SettingsUiState,
    backupUiState: BackupUiState,
    viewModel: SettingsViewModel,
    backupViewModel: BackupViewModel,
    onNavigateToToolbarCustomization: () -> Unit,
    onNavigateToAdvancedPressure: () -> Unit,
) {
    when (category) {
        SettingsCategory.INPUT -> InputSettingsSection(uiState, viewModel, onNavigateToAdvancedPressure)
        SettingsCategory.DISPLAY -> DisplaySettingsSection(uiState, viewModel)
        SettingsCategory.CANVAS -> CanvasSettingsSection(uiState, viewModel)
        SettingsCategory.TOOLBAR -> ToolbarSettingsSection(uiState, viewModel, onNavigateToToolbarCustomization)
        SettingsCategory.BACKUP -> BackupSettingsGroup(
            uiState = backupUiState,
            suggestedFileName = backupViewModel::suggestedBackupFileName,
            onExport = backupViewModel::exportNoteLibrary,
            onImport = backupViewModel::importNoteLibrary,
        )
    }
}

@Composable
private fun InputSettingsSection(uiState: SettingsUiState, viewModel: SettingsViewModel, onAdvancedPressure: () -> Unit) {
    SettingsGroup(stringResource(R.string.settings_input)) {
        SettingsClickableItem(
            title = stringResource(R.string.settings_advanced_pressure),
            description = stringResource(R.string.settings_advanced_pressure_description),
            icon = Icons.Default.Tune,
            onClick = onAdvancedPressure,
            tag = "settings-advanced-pressure",
        )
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

@Composable
private fun DisplaySettingsSection(uiState: SettingsUiState, viewModel: SettingsViewModel) {
    var mathDecimalPlacesSlider by remember(uiState.mathDecimalPlaces) {
        mutableFloatStateOf(uiState.mathDecimalPlaces.toFloat())
    }
    val pendingMathDecimalPlaces = mathDecimalPlacesSlider.roundToInt()
    var readingTimeoutSlider by remember(uiState.readingScreenOnTimeoutMinutes) {
        mutableFloatStateOf(uiState.readingScreenOnTimeoutMinutes.toFloat())
    }
    val pendingReadingTimeout = readingTimeoutSlider.roundToInt()
    SettingsGroup(stringResource(R.string.settings_display)) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_dark_mode),
            description = stringResource(R.string.settings_dark_mode_description),
            icon = Icons.Default.DarkMode,
            tag = AutomationTags.settingsDarkMode,
            checked = uiState.isDarkMode,
            onCheckedChange = viewModel::toggleDarkMode,
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_reading_keep_screen_on),
            description = stringResource(R.string.settings_reading_keep_screen_on_description),
            icon = Icons.Default.AspectRatio,
            checked = uiState.readingKeepScreenOnEnabled,
            onCheckedChange = viewModel::setReadingKeepScreenOnEnabled,
        )
        if (uiState.readingKeepScreenOnEnabled) {
            SettingsChoiceItem(
                title = stringResource(R.string.settings_reading_screen_timeout),
                description = stringResource(R.string.settings_reading_screen_timeout_description, pendingReadingTimeout),
                icon = Icons.Default.Tune,
            ) {
                Slider(
                    value = readingTimeoutSlider,
                    onValueChange = { readingTimeoutSlider = it },
                    onValueChangeFinished = {
                        if (pendingReadingTimeout != uiState.readingScreenOnTimeoutMinutes) {
                            viewModel.setReadingScreenOnTimeoutMinutes(pendingReadingTimeout)
                        }
                    },
                    valueRange = com.lavacrafter.notes.data.MIN_READING_SCREEN_ON_TIMEOUT_MINUTES.toFloat()..
                        com.lavacrafter.notes.data.MAX_READING_SCREEN_ON_TIMEOUT_MINUTES.toFloat(),
                    steps = com.lavacrafter.notes.data.MAX_READING_SCREEN_ON_TIMEOUT_MINUTES -
                        com.lavacrafter.notes.data.MIN_READING_SCREEN_ON_TIMEOUT_MINUTES - 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        SettingsChoiceItem(
            title = stringResource(R.string.settings_math_decimal_places),
            description = stringResource(
                R.string.settings_math_decimal_places_description,
                pendingMathDecimalPlaces,
                com.lavacrafter.notes.math.MathNumberFormatter.format(1.23456789, pendingMathDecimalPlaces),
            ),
            icon = Icons.Default.Functions,
        ) {
            Slider(
                value = mathDecimalPlacesSlider,
                onValueChange = { mathDecimalPlacesSlider = it },
                onValueChangeFinished = {
                    if (pendingMathDecimalPlaces != uiState.mathDecimalPlaces) {
                        viewModel.setMathDecimalPlaces(pendingMathDecimalPlaces)
                    }
                },
                valueRange = 0f..10f,
                steps = 9,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SettingsChoiceItem(
            title = stringResource(R.string.settings_default_home),
            description = stringResource(R.string.settings_default_home_description),
            icon = Icons.Default.Home,
        ) {
            LavaSegmentedSelector(
                options = listOf(
                    LavaSegment(
                        value = HomeLanding.HOME_FOLDER,
                        label = stringResource(R.string.settings_default_home_folder),
                    ),
                    LavaSegment(
                        value = HomeLanding.ALL_NOTES,
                        label = stringResource(R.string.settings_default_home_all_notes),
                    ),
                    LavaSegment(
                        value = HomeLanding.RECENT_NOTES,
                        label = stringResource(R.string.settings_default_home_recent_notes),
                    ),
                ),
                selected = uiState.homeLanding,
                onSelectionChange = viewModel::setHomeLanding,
                modifier = Modifier.fillMaxWidth(),
                optionModifier = { option ->
                    Modifier.automationTag(
                        if (option == uiState.homeLanding) AutomationTags.settingsHomeLanding else null,
                    )
                },
            )
        }
        SettingsChoiceItem(
            title = stringResource(R.string.settings_interface_shape),
            description = stringResource(R.string.settings_interface_shape_description),
            icon = Icons.Default.Palette,
        ) {
            LavaSegmentedSelector(
                options = listOf(
                    LavaSegment(
                        value = UiShapeProfile.EXPRESSIVE,
                        label = stringResource(R.string.settings_shape_expressive),
                    ),
                    LavaSegment(
                        value = UiShapeProfile.SQUARE,
                        label = stringResource(R.string.settings_shape_square),
                    ),
                ),
                selected = uiState.uiShapeProfile,
                onSelectionChange = viewModel::setUiShapeProfile,
                modifier = Modifier.fillMaxWidth(),
                optionModifier = { option ->
                    Modifier.automationTag(
                        if (option == uiState.uiShapeProfile) AutomationTags.settingsUiShape else null,
                    )
                },
            )
        }
        SettingsChoiceItem(
            title = stringResource(R.string.settings_language),
            description = stringResource(R.string.settings_language_description),
            icon = Icons.Default.Language,
        ) {
            val selectedLanguage = currentLanguageTag()
            LavaSegmentedSelector(
                options = listOf(
                    LavaSegment(
                        value = "en",
                        label = stringResource(R.string.settings_language_english),
                    ),
                    LavaSegment(
                        value = "zh-Hans",
                        label = stringResource(R.string.settings_language_chinese),
                    ),
                ),
                selected = selectedLanguage,
                onSelectionChange = { languageTag ->
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(languageTag))
                },
                modifier = Modifier.fillMaxWidth(),
                optionModifier = { option ->
                    Modifier.automationTag(
                        if (option == selectedLanguage) AutomationTags.settingsLanguage else null,
                    )
                },
            )
        }
        AccentColorSettingsItem(
            currentColor = uiState.accentColor,
            onColorSelected = viewModel::setAccentColor,
        )
    }
}

@Composable
private fun CanvasSettingsSection(uiState: SettingsUiState, viewModel: SettingsViewModel) {
    SettingsGroup(stringResource(R.string.settings_canvas)) {
        PaperStyleSettingsItem(
            currentStyle = PaperStyle.fromStored(uiState.gridType),
            onStyleSelected = { viewModel.setGridType(it.storageId) },
        )
        CanvasFormatSettingsItem(
            selectedConfig = uiState.defaultCanvasConfig,
            onConfigSelected = viewModel::setDefaultCanvasConfig,
        )
    }
}

@Composable
private fun ToolbarSettingsSection(
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    onNavigateToToolbarCustomization: () -> Unit,
) {
    SettingsGroup(stringResource(R.string.settings_toolbar)) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_toolbar_docking),
            description = stringResource(
                R.string.settings_toolbar_docking_description,
                stringResource(
                    if (uiState.toolbarDockPolicy == ToolbarDockPolicy.AUTO_EDGE) {
                        R.string.settings_toolbar_docking_on
                    } else {
                        R.string.settings_toolbar_docking_off
                    },
                ),
            ),
            icon = Icons.Default.Tune,
            tag = AutomationTags.settingsToolbarDocking,
            checked = uiState.toolbarDockPolicy == ToolbarDockPolicy.AUTO_EDGE,
            onCheckedChange = { enabled ->
                viewModel.setToolbarDockPolicy(
                    if (enabled) ToolbarDockPolicy.AUTO_EDGE else ToolbarDockPolicy.DISABLED,
                )
            },
        )
        SettingsClickableItem(
            title = stringResource(R.string.settings_customize_toolbar),
            description = stringResource(R.string.settings_customize_toolbar_description),
            icon = Icons.Default.Tune,
            tag = AutomationTags.settingsCustomizeToolbar,
            onClick = onNavigateToToolbarCustomization,
        )
    }
}

@Composable
private fun SettingsChoiceItem(
    title: String,
    description: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.size(12.dp))
        Box(Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun PaperStyleSettingsItem(
    currentStyle: PaperStyle,
    onStyleSelected: (PaperStyle) -> Unit,
) {
    SettingsChoiceItem(
        title = stringResource(R.string.settings_paper_style),
        description = stringResource(R.string.settings_paper_style_description),
        icon = Icons.Default.GridOn,
    ) {
        LavaSegmentedSelector(
            options = PaperStyle.entries.map { style ->
                LavaSegment(
                    value = style,
                    label = stringResource(paperStyleLabelResource(style)),
                )
            },
            selected = currentStyle,
            onSelectionChange = onStyleSelected,
            modifier = Modifier.fillMaxWidth(),
            optionModifier = { option ->
                Modifier.automationTag(
                    if (option == currentStyle) AutomationTags.settingsPaperStyle else null,
                )
            },
        )
    }
}

private data class AccentColorOption(
    val value: String,
    @get:StringRes val labelResource: Int,
)

private val accentColorOptions = listOf(
    AccentColorOption("#1976D2", R.string.settings_color_blue),
    AccentColorOption("#42A5F5", R.string.settings_color_light_blue),
    AccentColorOption("#3F51B5", R.string.settings_color_indigo_blue),
    AccentColorOption("#0097A7", R.string.settings_color_cyan_blue),
    AccentColorOption("#0D47A1", R.string.settings_color_deep_blue),
)

@Composable
private fun AccentColorSettingsItem(
    currentColor: String,
    onColorSelected: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val useCompactOptions = maxWidth < 480.dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Palette, contentDescription = null)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(stringResource(R.string.settings_accent_color), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.settings_accent_color_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (useCompactOptions) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    accentColorOptions.forEach { option ->
                        val label = stringResource(option.labelResource)
                        val selected = option.value.equals(currentColor, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .automationTag(if (selected) AutomationTags.settingsAccentColor else null)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { onColorSelected(option.value) },
                                )
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .border(
                                        width = if (selected) 2.dp else 0.dp,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.Transparent
                                        },
                                        shape = MaterialTheme.shapes.small,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(
                                            Color(android.graphics.Color.parseColor(option.value)),
                                            MaterialTheme.shapes.small,
                                        )
                                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small),
                                )
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    accentColorOptions.forEach { option ->
                        val label = stringResource(option.labelResource)
                        LavaCard(
                            modifier = Modifier
                                .weight(1f)
                                .automationTag(
                                    if (option.value.equals(currentColor, ignoreCase = true)) {
                                        AutomationTags.settingsAccentColor
                                    } else {
                                        null
                                    },
                                ),
                            onClick = { onColorSelected(option.value) },
                            selected = option.value.equals(currentColor, ignoreCase = true),
                            contentDescription = label,
                            content = {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(Color(android.graphics.Color.parseColor(option.value)), MaterialTheme.shapes.small)
                                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small),
                                )
                                Spacer(Modifier.size(4.dp))
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CanvasFormatSettingsItem(
    selectedConfig: CanvasConfig,
    onConfigSelected: (CanvasConfig) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AspectRatio, contentDescription = null)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(stringResource(R.string.settings_default_canvas), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_default_canvas_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(
            modifier = Modifier.padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            defaultCanvasOptions.chunked(2).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowOptions.forEach { option ->
                        val label = stringResource(option.labelResource)
                        LavaCard(
                            modifier = Modifier
                                .weight(1f)
                                .automationTag(
                                    if (option.config == selectedConfig) {
                                        AutomationTags.settingsDefaultCanvas
                                    } else {
                                        null
                                    },
                                ),
                            onClick = { onConfigSelected(option.config) },
                            selected = option.config == selectedConfig,
                            contentDescription = label,
                            content = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CanvasFormatPreview(option.config)
                                    Spacer(Modifier.width(8.dp))
                                    Text(label, style = MaterialTheme.typography.labelLarge)
                                }
                            },
                        )
                    }
                    if (rowOptions.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CanvasFormatPreview(config: CanvasConfig) {
    val isPortrait = config.orientation == CanvasOrientation.PORTRAIT
    val previewWidth = if (config.format == CanvasFormat.INFINITE) 40.dp else if (isPortrait) 28.dp else 40.dp
    val previewHeight = if (config.format == CanvasFormat.INFINITE) 28.dp else if (isPortrait) 40.dp else 28.dp
    Box(
        modifier = Modifier
            .size(previewWidth, previewHeight)
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.extraSmall)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.extraSmall),
    )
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
                            .lavaFocusIndicator()
                            .selectable(
                                selected = languageTag == currentLanguageTag,
                                role = Role.RadioButton,
                                onClick = { onSelect(languageTag) },
                            )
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
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        modifier = Modifier
            .automationTag(tag)
            .lavaFocusIndicator()
            .semantics {
                contentDescription = title
            }
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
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
            .lavaFocusIndicator(enabled = enabled)
            .semantics {
                contentDescription = title
                role = Role.Button
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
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
                        Modifier
                            .fillMaxWidth()
                            .lavaFocusIndicator()
                            .selectable(
                                selected = type == currentType,
                                role = Role.RadioButton,
                                onClick = { onSelect(type) },
                            )
                            .padding(vertical = 12.dp),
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
                        Modifier
                            .fillMaxWidth()
                            .lavaFocusIndicator()
                            .selectable(
                                selected = hex == currentColor,
                                role = Role.RadioButton,
                                onClick = { onSelect(hex) },
                            )
                            .padding(vertical = 12.dp),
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
