// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.DEFAULT_LINE_SPACING_PX
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val isStylusOnly: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val gridType: String = "Blank",
    val defaultCanvasConfig: CanvasConfig = CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    val lineSpacingPx: Float = DEFAULT_LINE_SPACING_PX,
    val toolbarConfig: ToolbarLayoutConfig = ToolbarLayoutConfig(),
    val colorFamily: ColorFamily = ColorFamily.ORANGE,
    val postStrokeCorrectionEnabled: Boolean = false,
    val strokePredictionEnabled: Boolean = true,
    val uiShapeProfile: UiShapeProfile = UiShapeProfile.EXPRESSIVE,
    val toolbarDockPolicy: ToolbarDockPolicy = ToolbarDockPolicy.DISABLED,
    val homeLanding: HomeLanding = HomeLanding.HOME_FOLDER,
    val mathDecimalPlaces: Int = com.lavacrafter.notes.math.DEFAULT_MATH_DECIMAL_PLACES,
    val readingKeepScreenOnEnabled: Boolean = true,
    val readingScreenOnTimeoutMinutes: Int = com.lavacrafter.notes.data.DEFAULT_READING_SCREEN_ON_TIMEOUT_MINUTES,
    val taskDueReminderLeadMinutes: Int = com.lavacrafter.notes.tasks.domain.DueReminder.DEFAULT_APP_LEAD_MINUTES,
    val showAllNotes: Boolean = false,
)

class SettingsViewModel(
    private val appPreferences: AppPreferences,
) : ViewModel() {
    val uiState: StateFlow<SettingsUiState> = combine(
        appPreferences.isStylusOnly,
        appPreferences.themeMode,
        appPreferences.gridType,
        appPreferences.defaultCanvasConfig,
        appPreferences.toolbarConfig,
        appPreferences.colorFamily,
        appPreferences.postStrokeCorrectionEnabled,
        appPreferences.strokePredictionEnabled,
        appPreferences.uiShapeProfile,
        appPreferences.toolbarDockPolicy,
        appPreferences.homeLanding,
        appPreferences.mathDecimalPlaces,
        appPreferences.readingKeepScreenOnEnabled,
        appPreferences.readingScreenOnTimeoutMinutes,
        appPreferences.taskDueReminderLeadMinutes,
        appPreferences.showAllNotes,
        appPreferences.lineSpacingPx,
    ) { args ->
        SettingsUiState(
            isStylusOnly = args[0] as Boolean,
            themeMode = args[1] as ThemeMode,
            gridType = args[2] as String,
            defaultCanvasConfig = args[3] as CanvasConfig,
            toolbarConfig = args[4] as ToolbarLayoutConfig,
            colorFamily = args[5] as ColorFamily,
            postStrokeCorrectionEnabled = args[6] as Boolean,
            strokePredictionEnabled = args[7] as Boolean,
            uiShapeProfile = args[8] as UiShapeProfile,
            toolbarDockPolicy = args[9] as ToolbarDockPolicy,
            homeLanding = args[10] as HomeLanding,
            mathDecimalPlaces = args[11] as Int,
            readingKeepScreenOnEnabled = args[12] as Boolean,
            readingScreenOnTimeoutMinutes = args[13] as Int,
            taskDueReminderLeadMinutes = args[14] as Int,
            showAllNotes = args[15] as Boolean,
            lineSpacingPx = args[16] as Float,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SettingsUiState()
    )

    fun toggleStylusOnly(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setStylusOnly(enabled)
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            appPreferences.setThemeMode(mode)
        }
    }

    fun setGridType(gridType: String) {
        viewModelScope.launch {
            appPreferences.setGridType(gridType)
        }
    }

    fun setLineSpacing(spacingPx: Float) {
        viewModelScope.launch { appPreferences.setLineSpacingPx(spacingPx) }
    }

    fun setDefaultCanvasConfig(config: CanvasConfig) {
        viewModelScope.launch {
            appPreferences.setDefaultCanvasConfig(config)
        }
    }

    fun setToolbarPosition(x: Float, y: Float) {
        val current = uiState.value.toolbarConfig
        persistToolbarConfig(current.copy(position = com.lavacrafter.notes.ui.toolbar.ToolbarPosition(x, y)))
    }

    fun setToolbarOrientation(orientation: ToolbarOrientation) {
        val current = uiState.value.toolbarConfig
        persistToolbarConfig(current.copy(orientation = orientation))
    }

    fun setToolbarScale(scale: Float) {
        persistToolbarConfig(uiState.value.toolbarConfig.copy(toolbarScale = scale))
    }

    fun setToolbarIconScale(scale: Float) {
        persistToolbarConfig(uiState.value.toolbarConfig.copy(iconScale = scale))
    }

    fun setToolbarActionVisible(action: ToolbarAction, visible: Boolean) {
        val current = uiState.value.toolbarConfig
        val updatedActions = if (visible) {
            (current.visibleActions + action).distinct()
        } else {
            current.visibleActions.filterNot { it == action }
        }
        persistToolbarConfig(current.copy(visibleActions = updatedActions))
    }

    fun moveToolbarActionUp(action: ToolbarAction) {
        val current = uiState.value.toolbarConfig
        val actions = current.visibleActions.toMutableList()
        val index = actions.indexOf(action)
        if (index > 0) {
            val previous = actions[index - 1]
            actions[index - 1] = action
            actions[index] = previous
            persistToolbarConfig(current.copy(visibleActions = actions))
        }
    }

    fun moveToolbarActionDown(action: ToolbarAction) {
        val current = uiState.value.toolbarConfig
        val actions = current.visibleActions.toMutableList()
        val index = actions.indexOf(action)
        if (index != -1 && index < actions.lastIndex) {
            val next = actions[index + 1]
            actions[index + 1] = action
            actions[index] = next
            persistToolbarConfig(current.copy(visibleActions = actions))
        }
    }

    fun resetToolbarConfig() {
        persistToolbarConfig(ToolbarLayoutConfig())
    }

    fun setColorFamily(family: ColorFamily) {
        viewModelScope.launch {
            appPreferences.setColorFamily(family)
        }
    }

    fun setPostStrokeCorrectionEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setPostStrokeCorrectionEnabled(enabled)
        }
    }

    fun setStrokePredictionEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setStrokePredictionEnabled(enabled)
        }
    }

    fun setMathDecimalPlaces(decimalPlaces: Int) {
        viewModelScope.launch {
            appPreferences.setMathDecimalPlaces(decimalPlaces)
        }
    }

    fun setReadingKeepScreenOnEnabled(enabled: Boolean) {
        viewModelScope.launch { appPreferences.setReadingKeepScreenOnEnabled(enabled) }
    }

    fun setReadingScreenOnTimeoutMinutes(minutes: Int) {
        viewModelScope.launch { appPreferences.setReadingScreenOnTimeoutMinutes(minutes) }
    }

    fun setTaskDueReminderLeadMinutes(minutes: Int) {
        viewModelScope.launch { appPreferences.setTaskDueReminderLeadMinutes(minutes) }
    }

    fun setUiShapeProfile(profile: UiShapeProfile) {
        viewModelScope.launch {
            appPreferences.setUiShapeProfile(profile)
        }
    }

    fun setToolbarDockPolicy(policy: ToolbarDockPolicy) {
        viewModelScope.launch {
            if (policy == ToolbarDockPolicy.DISABLED) {
                appPreferences.setToolbarConfig(uiState.value.toolbarConfig.undocked().sanitized())
            }
            appPreferences.setToolbarDockPolicy(policy)
        }
    }

    fun setHomeLanding(landing: HomeLanding) {
        viewModelScope.launch {
            appPreferences.setHomeLanding(landing)
        }
    }

    fun setShowAllNotes(show: Boolean) {
        viewModelScope.launch {
            appPreferences.setShowAllNotes(show)
        }
    }

    private fun persistToolbarConfig(config: ToolbarLayoutConfig) {
        viewModelScope.launch {
            appPreferences.setToolbarConfig(config.sanitized())
        }
    }

}
