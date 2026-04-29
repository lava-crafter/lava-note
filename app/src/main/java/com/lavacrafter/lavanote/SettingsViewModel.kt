package com.lavacrafter.notes

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.model.CanvasConfig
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
    val gridType: String = "Graph",
    val defaultCanvasConfig: CanvasConfig = CanvasConfig(),
    val toolbarConfig: ToolbarLayoutConfig = ToolbarLayoutConfig(),
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val appPreferences = AppPreferences(application)

    val uiState: StateFlow<SettingsUiState> = combine(
        appPreferences.isStylusOnly,
        appPreferences.isDarkMode,
        appPreferences.gridType,
        appPreferences.defaultCanvasConfig,
        appPreferences.toolbarConfig,
    ) { stylus, darkTheme, grid, canvasConfig, toolbarConfig ->
        SettingsUiState(
            isStylusOnly = stylus,
            isDarkMode = darkTheme,
            gridType = grid,
            defaultCanvasConfig = canvasConfig,
            toolbarConfig = toolbarConfig,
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

    fun setToolbarOrientation(orientation: ToolbarOrientation) {
        val current = uiState.value.toolbarConfig
        persistToolbarConfig(current.copy(orientation = orientation))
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

    private fun persistToolbarConfig(config: ToolbarLayoutConfig) {
        viewModelScope.launch {
            appPreferences.setToolbarConfig(config.sanitized())
        }
    }
}
