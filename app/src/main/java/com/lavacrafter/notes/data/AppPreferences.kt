// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.canvasConfigFromPreference
import com.lavacrafter.notes.model.toPreferenceValue
import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import com.lavacrafter.notes.math.DEFAULT_MATH_DECIMAL_PLACES
import com.lavacrafter.notes.math.MAX_MATH_DECIMAL_PLACES
import com.lavacrafter.notes.math.MIN_MATH_DECIMAL_PLACES

const val DEFAULT_READING_SCREEN_ON_TIMEOUT_MINUTES = 10
const val MIN_READING_SCREEN_ON_TIMEOUT_MINUTES = 1
const val MAX_READING_SCREEN_ON_TIMEOUT_MINUTES = 60

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class WorkspaceBackAction { CloseFocusedTab, CloseWorkspace }

/** Whether the app follows the system's dark theme or keeps light or dark regardless of it. */
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK;

    companion object {
        fun fromStored(value: String?): ThemeMode? = entries.firstOrNull { it.name == value }
    }
}

/** The app's color families. Each has a fixed light and dark color scheme. */
enum class ColorFamily {
    ORANGE,
    BLUE,
    PURPLE,
    GREEN;

    companion object {
        fun fromStored(value: String?): ColorFamily? = entries.firstOrNull { it.name == value }
    }
}

/**
 * Reads the theme mode, falling back to the dark-mode switch of earlier versions: whoever set that
 * switch keeps light or dark; nobody else had chosen, so they follow the system.
 */
internal fun resolveThemeMode(stored: String?, legacyDarkMode: Boolean?): ThemeMode =
    ThemeMode.fromStored(stored) ?: when (legacyDarkMode) {
        true -> ThemeMode.DARK
        false -> ThemeMode.LIGHT
        null -> ThemeMode.SYSTEM
    }

/**
 * Reads the color family, falling back to the accent color of earlier versions: every accent they
 * offered was a blue, so anyone who chose one keeps blue; everyone else gets the default orange.
 */
internal fun resolveColorFamily(stored: String?, legacyAccentColor: String?): ColorFamily =
    ColorFamily.fromStored(stored) ?: if (legacyAccentColor != null) ColorFamily.BLUE else ColorFamily.ORANGE

enum class UiShapeProfile {
    EXPRESSIVE,
    SQUARE;

    companion object {
        fun fromStored(value: String?): UiShapeProfile =
            entries.firstOrNull { it.name == value } ?: EXPRESSIVE
    }
}

enum class ToolbarDockPolicy {
    DISABLED,
    AUTO_EDGE;

    companion object {
        fun fromStored(value: String?): ToolbarDockPolicy =
            entries.firstOrNull { it.name == value } ?: DISABLED
    }
}

enum class HomeLanding {
    HOME_FOLDER,
    ALL_NOTES,
    RECENT_NOTES;

    companion object {
        fun fromStored(value: String?): HomeLanding =
            entries.firstOrNull { it.name == value } ?: HOME_FOLDER
    }
}

sealed interface LibraryLocationKey {
    val storageKey: String

    data object All : LibraryLocationKey {
        override val storageKey = "all"
    }

    data object Home : LibraryLocationKey {
        override val storageKey = "home"
    }

    data object Recent : LibraryLocationKey {
        override val storageKey = "recent"
    }

    data object Trash : LibraryLocationKey {
        override val storageKey = "trash"
    }

    data class Folder(val id: Long) : LibraryLocationKey {
        init {
            require(id >= 0L) { "Library folder ids must be non-negative." }
        }

        override val storageKey = "folder:$id"
    }

    companion object {
        fun fromStorageKey(value: String?): LibraryLocationKey? = when (value) {
            All.storageKey -> All
            Home.storageKey -> Home
            Recent.storageKey -> Recent
            Trash.storageKey -> Trash
            else -> value
                ?.takeIf { it.startsWith("folder:") }
                ?.removePrefix("folder:")
                ?.toLongOrNull()
                ?.takeIf { it >= 0L }
                ?.let(::Folder)
        }
    }
}

enum class LibraryContentMode {
    GRID,
    DETAILS;

    companion object {
        fun fromStored(value: String?): LibraryContentMode =
            entries.firstOrNull { it.name == value } ?: GRID
    }
}

/** [RECENTLY_OPENED] is the order notes were last opened in. */
enum class LibrarySort {
    NAME,
    CREATED,
    RECENTLY_OPENED;

    companion object {
        fun fromStored(value: String?): LibrarySort = entries.firstOrNull { it.name == value } ?: NAME
    }
}

enum class PaperStyle(val storageId: String, val displayName: String) {
    Blank("blank", "Blank"),
    Lined("lined", "Lined"),
    Grid("grid", "Grid"),
    Dots("dots", "Dots");

    companion object {
        fun fromStored(value: String?): PaperStyle = when (value?.trim()?.lowercase()) {
            "lined", "line" -> Lined
            "grid", "graph" -> Grid
            "dots", "dot" -> Dots
            else -> Blank
        }
    }
}

class AppPreferences(context: Context, private val preferencesStore: DataStore<Preferences> = context.dataStore) {

    internal fun saveBrushSettings(settings: BrushSettingsSnapshot, immediate: Boolean = false) = synchronized(brushSaveLock) {
        pendingBrushSave?.cancel()
        pendingBrushSave = brushSaveScope.launch {
            if (!immediate) delay(250)
            brushSaveMutex.withLock {
                // Replacing the debounce must not cancel a DataStore transaction already in progress.
                withContext(NonCancellable) { setBrushSettings(settings) }
            }
        }
    }

    internal suspend fun loadBrushSettings(): BrushSettingsSnapshot {
        while (true) {
            val pending = synchronized(brushSaveLock) { pendingBrushSave }
            pending?.join()
            if (synchronized(brushSaveLock) { pending === pendingBrushSave }) break
        }
        return brushSettings.first()
    }

    companion object {
        private val brushSaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val brushSaveMutex = Mutex()
        private val brushSaveLock = Any()
        private var pendingBrushSave: Job? = null

        val IS_STYLUS_ONLY = booleanPreferencesKey("is_stylus_only")
        // Read-only fallbacks for THEME_MODE and COLOR_FAMILY. Left unchanged so an older version
        // installed over this one still finds its own settings.
        private val IS_DARK_MODE = booleanPreferencesKey("is_dark_mode")
        private val ACCENT_COLOR = stringPreferencesKey("accent_color")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val COLOR_FAMILY = stringPreferencesKey("color_family")
        val GRID_TYPE = stringPreferencesKey("grid_type")
        val LINE_SPACING_PX = floatPreferencesKey("line_spacing_px")
        val DEFAULT_CANVAS_CONFIG = stringPreferencesKey("default_canvas_config")
        val BRUSH_SETTINGS = stringPreferencesKey("brush_settings")
        private val MIN_PRESSURE = floatPreferencesKey("advanced_min_pressure")
        private val MAX_PRESSURE = floatPreferencesKey("advanced_max_pressure")
        private val MIN_PRESSURE_WIDTH = floatPreferencesKey("advanced_min_pressure_width")
        private val MAX_PRESSURE_WIDTH = floatPreferencesKey("advanced_max_pressure_width")
        val QUICK_COLOR_SETTINGS = stringPreferencesKey("quick_color_settings")
        val TOOLBAR_CONFIG = stringPreferencesKey("toolbar_config")
        val WORKSPACE_BACK_ACTION = stringPreferencesKey("workspace_back_action")
        val POST_STROKE_CORRECTION_ENABLED = booleanPreferencesKey("post_stroke_correction_enabled")
        val STROKE_PREDICTION_ENABLED = booleanPreferencesKey("stroke_prediction_enabled")
        val UI_SHAPE_PROFILE = stringPreferencesKey("ui_shape_profile")
        val TOOLBAR_DOCK_POLICY = stringPreferencesKey("toolbar_dock_policy")
        val HOME_LANDING = stringPreferencesKey("home_landing")
        val SHOW_ALL_NOTES = booleanPreferencesKey("show_all_notes")
        val EXPANDED_FOLDERS = stringSetPreferencesKey("expanded_folders")
        val FOLDER_PANE_SHOWN = booleanPreferencesKey("folder_pane_shown")
        val TAB_BAR_COLLAPSED = booleanPreferencesKey("tab_bar_collapsed")
        private val RECENT_OPENED_NOTES = stringPreferencesKey("recent_opened_notes")
        val MATH_DECIMAL_PLACES = intPreferencesKey("math_decimal_places")
        val LAST_MATH_ELEMENT_COLOR = intPreferencesKey("last_math_element_color")
        val READING_KEEP_SCREEN_ON_ENABLED = booleanPreferencesKey("reading_keep_screen_on_enabled")
        val READING_SCREEN_ON_TIMEOUT_MINUTES = intPreferencesKey("reading_screen_on_timeout_minutes")
        val TASK_DUE_REMINDER_LEAD_MINUTES = intPreferencesKey("task_due_reminder_lead_minutes")
        private val LIBRARY_SORT = stringPreferencesKey("library_sort")
        private const val LIBRARY_VIEW_MODE_PREFIX = "library_view_mode:"
    }

    val recentOpenedNoteIds: Flow<List<Long>> = preferencesStore.data.map {
        it[RECENT_OPENED_NOTES].orEmpty().split(',').mapNotNull(String::toLongOrNull).distinct()
            .take(com.lavacrafter.notes.library.RECENT_OPENED_HISTORY_LIMIT)
    }

    suspend fun recordNoteOpened(noteId: Long) {
        preferencesStore.edit { preferences ->
            val ids = preferences[RECENT_OPENED_NOTES].orEmpty().split(',').mapNotNull(String::toLongOrNull)
            preferences[RECENT_OPENED_NOTES] = com.lavacrafter.notes.library.updatedRecentNoteIds(ids, noteId).joinToString(",")
        }
    }

    val isStylusOnly: Flow<Boolean> = preferencesStore.data
        .map { preferences ->
            preferences[IS_STYLUS_ONLY] ?: true
        }

    val themeMode: Flow<ThemeMode> = preferencesStore.data
        .map { preferences -> resolveThemeMode(preferences[THEME_MODE], preferences[IS_DARK_MODE]) }

    val gridType: Flow<String> = preferencesStore.data
        .map { preferences ->
            PaperStyle.fromStored(preferences[GRID_TYPE]).displayName
        }

    /** Between the lines, squares or dots of the pages of new notes. */
    val lineSpacingPx: Flow<Float> = preferencesStore.data.map { it[LINE_SPACING_PX] ?: DEFAULT_LINE_SPACING_PX }

    val defaultCanvasConfig: Flow<CanvasConfig> = preferencesStore.data
        .map { preferences ->
            canvasConfigFromPreference(preferences[DEFAULT_CANVAS_CONFIG])
        }

    val brushSettings: Flow<BrushSettingsSnapshot> = preferencesStore.data.map { preferences ->
        val snapshot = decodeBrushSettings(preferences[BRUSH_SETTINGS])
        if (snapshot.version >= 3) snapshot else {
            val legacyPressure = runCatching {
                AdvancedPressureSettings(
                    minPressure = preferences[MIN_PRESSURE] ?: 0f,
                    maxPressure = preferences[MAX_PRESSURE] ?: 1f,
                    minWidth = preferences[MIN_PRESSURE_WIDTH] ?: 0.68f,
                    maxWidth = preferences[MAX_PRESSURE_WIDTH] ?: 1f,
                )
            }.getOrDefault(AdvancedPressureSettings())
            snapshot.migratePressureSettings(legacyPressure)
        }
    }

    val quickColorSettings: Flow<QuickColorSettingsSnapshot> = preferencesStore.data
        .map { preferences ->
            decodeQuickColorSettings(preferences[QUICK_COLOR_SETTINGS])
        }

    val toolbarConfig: Flow<ToolbarLayoutConfig> = preferencesStore.data
        .map { preferences ->
            decodeToolbarConfig(preferences[TOOLBAR_CONFIG])
        }

    val colorFamily: Flow<ColorFamily> = preferencesStore.data
        .map { preferences -> resolveColorFamily(preferences[COLOR_FAMILY], preferences[ACCENT_COLOR]) }

    val workspaceBackAction: Flow<WorkspaceBackAction?> = preferencesStore.data.map { preferences ->
        preferences[WORKSPACE_BACK_ACTION]?.let { stored ->
            WorkspaceBackAction.entries.firstOrNull { it.name == stored }
        }
    }

    val postStrokeCorrectionEnabled: Flow<Boolean> = preferencesStore.data
        .map { preferences -> preferences[POST_STROKE_CORRECTION_ENABLED] ?: false }

    val strokePredictionEnabled: Flow<Boolean> = preferencesStore.data
        .map { preferences -> preferences[STROKE_PREDICTION_ENABLED] ?: true }

    val uiShapeProfile: Flow<UiShapeProfile> = preferencesStore.data
        .map { preferences -> UiShapeProfile.fromStored(preferences[UI_SHAPE_PROFILE]) }

    val toolbarDockPolicy: Flow<ToolbarDockPolicy> = preferencesStore.data
        .map { preferences -> ToolbarDockPolicy.fromStored(preferences[TOOLBAR_DOCK_POLICY]) }

    val homeLanding: Flow<HomeLanding> = preferencesStore.data
        .map { preferences -> HomeLanding.fromStored(preferences[HOME_LANDING]) }

    /** Whether the folder pane lists All Notes; off unless the user turns it on. */
    val showAllNotes: Flow<Boolean> = preferencesStore.data
        .map { preferences -> preferences[SHOW_ALL_NOTES] ?: false }

    /** The folders whose subfolders the folder tree lists, by uuid: a folder keeps it across a restored backup. */
    val expandedFolderUuids: Flow<Set<String>> = preferencesStore.data
        .map { preferences -> preferences[EXPANDED_FOLDERS].orEmpty() }

    /** Whether a wide window shows the folder pane beside the library. */
    val folderPaneShown: Flow<Boolean> = preferencesStore.data
        .map { preferences -> preferences[FOLDER_PANE_SHOWN] ?: true }

    /** Whether the bar with the tabs of all workspaces is collapsed to a button. */
    val tabBarCollapsed: Flow<Boolean> = preferencesStore.data
        .map { preferences -> preferences[TAB_BAR_COLLAPSED] ?: false }
        // The bar must not go back to what is stored when another setting changes.
        .distinctUntilChanged()

    val mathDecimalPlaces: Flow<Int> = preferencesStore.data.map { preferences ->
        (preferences[MATH_DECIMAL_PLACES] ?: DEFAULT_MATH_DECIMAL_PLACES)
            .coerceIn(MIN_MATH_DECIMAL_PLACES, MAX_MATH_DECIMAL_PLACES)
    }

    val lastMathElementColor: Flow<Int> = preferencesStore.data.map { preferences ->
        (preferences[LAST_MATH_ELEMENT_COLOR] ?: QuickColorSettingsSnapshot.DefaultPenColors.first()) or 0xFF000000.toInt()
    }

    val readingKeepScreenOnEnabled: Flow<Boolean> = preferencesStore.data
        .map { preferences -> preferences[READING_KEEP_SCREEN_ON_ENABLED] ?: true }

    val readingScreenOnTimeoutMinutes: Flow<Int> = preferencesStore.data.map { preferences ->
        (preferences[READING_SCREEN_ON_TIMEOUT_MINUTES] ?: DEFAULT_READING_SCREEN_ON_TIMEOUT_MINUTES)
            .coerceIn(MIN_READING_SCREEN_ON_TIMEOUT_MINUTES, MAX_READING_SCREEN_ON_TIMEOUT_MINUTES)
    }

    /** The due reminder lead of tasks that follow the setting, in minutes; [DueReminder.OFF] turns due reminders off. */
    val taskDueReminderLeadMinutes: Flow<Int> = preferencesStore.data.map { preferences ->
        preferences[TASK_DUE_REMINDER_LEAD_MINUTES]?.takeIf { it == DueReminder.OFF || DueReminder.isValidLead(it) }
            ?: DueReminder.DEFAULT_APP_LEAD_MINUTES
    }

    fun libraryContentMode(location: LibraryLocationKey): Flow<LibraryContentMode> = preferencesStore.data
        .map { preferences ->
            LibraryContentMode.fromStored(preferences[libraryViewModeKey(location)])
        }

    /** The order of every place on home. Recent has its own, which is not stored. */
    val librarySort: Flow<LibrarySort> = preferencesStore.data
        .map { preferences -> LibrarySort.fromStored(preferences[LIBRARY_SORT]) }

    suspend fun setLibrarySort(sort: LibrarySort) {
        preferencesStore.edit { preferences ->
            preferences[LIBRARY_SORT] = sort.name
        }
    }

    suspend fun setStylusOnly(enabled: Boolean) {
        preferencesStore.edit { preferences ->
            preferences[IS_STYLUS_ONLY] = enabled
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        preferencesStore.edit { preferences ->
            preferences[THEME_MODE] = mode.name
        }
    }

    suspend fun setGridType(type: String) {
        preferencesStore.edit { preferences ->
            preferences[GRID_TYPE] = PaperStyle.fromStored(type).storageId
        }
    }

    suspend fun setLineSpacingPx(spacing: Float) {
        preferencesStore.edit { preferences -> preferences[LINE_SPACING_PX] = spacing }
    }

    /** The paper of new notes, all of it at once. */
    suspend fun setDefaultPaper(style: PaperStyle, config: CanvasConfig, spacing: Float) {
        preferencesStore.edit { preferences ->
            preferences[GRID_TYPE] = style.storageId
            preferences[DEFAULT_CANVAS_CONFIG] = config.toPreferenceValue()
            preferences[LINE_SPACING_PX] = spacing
        }
    }

    suspend fun setDefaultCanvasConfig(config: CanvasConfig) {
        preferencesStore.edit { preferences ->
            preferences[DEFAULT_CANVAS_CONFIG] = config.toPreferenceValue()
        }
    }

    suspend fun setBrushSettings(settings: BrushSettingsSnapshot) {
        preferencesStore.edit { preferences ->
            preferences[BRUSH_SETTINGS] = encodeBrushSettings(settings)
            if (settings.version >= 3) {
                preferences.remove(MIN_PRESSURE)
                preferences.remove(MAX_PRESSURE)
                preferences.remove(MIN_PRESSURE_WIDTH)
                preferences.remove(MAX_PRESSURE_WIDTH)
            }
        }
    }

    suspend fun setQuickColorSettings(settings: QuickColorSettingsSnapshot) {
        preferencesStore.edit { preferences ->
            preferences[QUICK_COLOR_SETTINGS] = encodeQuickColorSettings(settings.sanitized())
        }
    }

    suspend fun setToolbarConfig(config: ToolbarLayoutConfig) {
        preferencesStore.edit { preferences ->
            preferences[TOOLBAR_CONFIG] = encodeToolbarConfig(config)
        }
    }

    suspend fun setColorFamily(family: ColorFamily) {
        preferencesStore.edit { preferences ->
            preferences[COLOR_FAMILY] = family.name
        }
    }

    suspend fun setWorkspaceBackAction(action: WorkspaceBackAction?) {
        preferencesStore.edit { preferences ->
            if (action == null) preferences.remove(WORKSPACE_BACK_ACTION)
            else preferences[WORKSPACE_BACK_ACTION] = action.name
        }
    }

    suspend fun setPostStrokeCorrectionEnabled(enabled: Boolean) {
        preferencesStore.edit { preferences ->
            preferences[POST_STROKE_CORRECTION_ENABLED] = enabled
        }
    }

    suspend fun setStrokePredictionEnabled(enabled: Boolean) {
        preferencesStore.edit { preferences ->
            preferences[STROKE_PREDICTION_ENABLED] = enabled
        }
    }

    suspend fun setMathDecimalPlaces(decimalPlaces: Int) {
        preferencesStore.edit { preferences ->
            preferences[MATH_DECIMAL_PLACES] = decimalPlaces.coerceIn(MIN_MATH_DECIMAL_PLACES, MAX_MATH_DECIMAL_PLACES)
        }
    }

    suspend fun setLastMathElementColor(colorArgb: Int) {
        preferencesStore.edit { preferences ->
            preferences[LAST_MATH_ELEMENT_COLOR] = colorArgb or 0xFF000000.toInt()
        }
    }

    suspend fun setReadingKeepScreenOnEnabled(enabled: Boolean) {
        preferencesStore.edit { preferences -> preferences[READING_KEEP_SCREEN_ON_ENABLED] = enabled }
    }

    suspend fun setReadingScreenOnTimeoutMinutes(minutes: Int) {
        preferencesStore.edit { preferences ->
            preferences[READING_SCREEN_ON_TIMEOUT_MINUTES] = minutes.coerceIn(
                MIN_READING_SCREEN_ON_TIMEOUT_MINUTES,
                MAX_READING_SCREEN_ON_TIMEOUT_MINUTES,
            )
        }
    }

    suspend fun setTaskDueReminderLeadMinutes(minutes: Int) {
        require(minutes == DueReminder.OFF || DueReminder.isValidLead(minutes)) { "Invalid due reminder lead" }
        preferencesStore.edit { preferences -> preferences[TASK_DUE_REMINDER_LEAD_MINUTES] = minutes }
    }

    suspend fun setUiShapeProfile(profile: UiShapeProfile) {
        preferencesStore.edit { preferences ->
            preferences[UI_SHAPE_PROFILE] = profile.name
        }
    }

    suspend fun setToolbarDockPolicy(policy: ToolbarDockPolicy) {
        preferencesStore.edit { preferences ->
            preferences[TOOLBAR_DOCK_POLICY] = policy.name
        }
    }

    suspend fun setHomeLanding(landing: HomeLanding) {
        preferencesStore.edit { preferences ->
            preferences[HOME_LANDING] = landing.name
        }
    }

    suspend fun setShowAllNotes(show: Boolean) {
        preferencesStore.edit { preferences ->
            preferences[SHOW_ALL_NOTES] = show
        }
    }

    suspend fun updateExpandedFolderUuids(transform: (Set<String>) -> Set<String>) {
        preferencesStore.edit { preferences ->
            preferences[EXPANDED_FOLDERS] = transform(preferences[EXPANDED_FOLDERS].orEmpty())
        }
    }

    suspend fun setFolderPaneShown(shown: Boolean) {
        preferencesStore.edit { preferences ->
            preferences[FOLDER_PANE_SHOWN] = shown
        }
    }

    suspend fun setTabBarCollapsed(collapsed: Boolean) {
        preferencesStore.edit { preferences ->
            preferences[TAB_BAR_COLLAPSED] = collapsed
        }
    }

    suspend fun setLibraryContentMode(location: LibraryLocationKey, mode: LibraryContentMode) {
        preferencesStore.edit { preferences ->
            preferences[libraryViewModeKey(location)] = mode.name
        }
    }

    private fun libraryViewModeKey(location: LibraryLocationKey) =
        stringPreferencesKey("$LIBRARY_VIEW_MODE_PREFIX${location.storageKey}")

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeBrushSettings(settings: BrushSettingsSnapshot): String {
        val bytes = ProtoBuf.encodeToByteArray(BrushSettingsSnapshot.serializer(), settings)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun decodeBrushSettings(encoded: String?): BrushSettingsSnapshot {
        if (encoded.isNullOrBlank()) {
            return BrushSettingsSnapshot()
        }
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            ProtoBuf.decodeFromByteArray(BrushSettingsSnapshot.serializer(), bytes)
        }.getOrDefault(BrushSettingsSnapshot())
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeQuickColorSettings(settings: QuickColorSettingsSnapshot): String {
        val bytes = ProtoBuf.encodeToByteArray(QuickColorSettingsSnapshot.serializer(), settings.sanitized())
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun decodeQuickColorSettings(encoded: String?): QuickColorSettingsSnapshot {
        if (encoded.isNullOrBlank()) return QuickColorSettingsSnapshot()
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            ProtoBuf.decodeFromByteArray(QuickColorSettingsSnapshot.serializer(), bytes).sanitized()
        }.getOrDefault(QuickColorSettingsSnapshot())
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeToolbarConfig(config: ToolbarLayoutConfig): String {
        val bytes = ProtoBuf.encodeToByteArray(ToolbarLayoutConfig.serializer(), config.sanitized())
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeToolbarConfig(encoded: String?): ToolbarLayoutConfig {
        if (encoded.isNullOrBlank()) {
            return ToolbarLayoutConfig()
        }
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            ProtoBuf.decodeFromByteArray(ToolbarLayoutConfig.serializer(), bytes)
        }.getOrDefault(ToolbarLayoutConfig()).sanitized()
    }
}
