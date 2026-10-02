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


import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.AdvancedPressureSettings
import com.lavacrafter.notes.data.HomeLanding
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
    val isDarkMode: Boolean = false,
    val gridType: String = "Blank",
    val defaultCanvasConfig: CanvasConfig = CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    val toolbarConfig: ToolbarLayoutConfig = ToolbarLayoutConfig(),
    val accentColor: String = "#1976D2",
    val postStrokeCorrectionEnabled: Boolean = false,
    val strokePredictionEnabled: Boolean = true,
    val uiShapeProfile: UiShapeProfile = UiShapeProfile.EXPRESSIVE,
    val toolbarDockPolicy: ToolbarDockPolicy = ToolbarDockPolicy.DISABLED,
    val homeLanding: HomeLanding = HomeLanding.HOME_FOLDER,
    val mathDecimalPlaces: Int = com.lavacrafter.notes.math.DEFAULT_MATH_DECIMAL_PLACES,
    val readingKeepScreenOnEnabled: Boolean = true,
    val readingScreenOnTimeoutMinutes: Int = com.lavacrafter.notes.data.DEFAULT_READING_SCREEN_ON_TIMEOUT_MINUTES,
    val advancedPressureSettings: AdvancedPressureSettings = AdvancedPressureSettings(),
)

class SettingsViewModel(
    private val appPreferences: AppPreferences,
) : ViewModel() {
    val uiState: StateFlow<SettingsUiState> = combine(
        appPreferences.isStylusOnly,
        appPreferences.isDarkMode,
        appPreferences.gridType,
        appPreferences.defaultCanvasConfig,
        appPreferences.toolbarConfig,
        appPreferences.accentColor,
        appPreferences.postStrokeCorrectionEnabled,
        appPreferences.strokePredictionEnabled,
        appPreferences.uiShapeProfile,
        appPreferences.toolbarDockPolicy,
        appPreferences.homeLanding,
        appPreferences.mathDecimalPlaces,
        appPreferences.readingKeepScreenOnEnabled,
        appPreferences.readingScreenOnTimeoutMinutes,
        appPreferences.advancedPressureSettings,
    ) { args ->
        SettingsUiState(
            isStylusOnly = args[0] as Boolean,
            isDarkMode = args[1] as Boolean,
            gridType = args[2] as String,
            defaultCanvasConfig = args[3] as CanvasConfig,
            toolbarConfig = args[4] as ToolbarLayoutConfig,
            accentColor = args[5] as String,
            postStrokeCorrectionEnabled = args[6] as Boolean,
            strokePredictionEnabled = args[7] as Boolean,
            uiShapeProfile = args[8] as UiShapeProfile,
            toolbarDockPolicy = args[9] as ToolbarDockPolicy,
            homeLanding = args[10] as HomeLanding,
            mathDecimalPlaces = args[11] as Int,
            readingKeepScreenOnEnabled = args[12] as Boolean,
            readingScreenOnTimeoutMinutes = args[13] as Int,
            advancedPressureSettings = args[14] as AdvancedPressureSettings,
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

    fun setAdvancedPressureSettings(settings: AdvancedPressureSettings) {
        viewModelScope.launch { appPreferences.setAdvancedPressureSettings(settings) }
    }

    fun toggleDarkMode(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setDarkMode(enabled)
        }
    }

    fun setGridType(gridType: String) {
        viewModelScope.launch {
            appPreferences.setGridType(gridType)
        }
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

    fun setAccentColor(color: String) {
        viewModelScope.launch {
            appPreferences.setAccentColor(color)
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

    private fun persistToolbarConfig(config: ToolbarLayoutConfig) {
        viewModelScope.launch {
            appPreferences.setToolbarConfig(config.sanitized())
        }
    }

}
