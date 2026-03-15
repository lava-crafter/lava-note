package com.lavacrafter.lavanote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.lavanote.data.AppPreferences
import com.lavacrafter.lavanote.model.CanvasConfig
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val isStylusOnly: Boolean = false,
    val isDarkMode: Boolean = false,
    val gridType: String = "Graph",
    val defaultCanvasConfig: CanvasConfig = CanvasConfig()
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val appPreferences = AppPreferences(application)

    val uiState: StateFlow<SettingsUiState> = combine(
        appPreferences.isStylusOnly,
        appPreferences.isDarkMode,
        appPreferences.gridType,
        appPreferences.defaultCanvasConfig
    ) { stylus, darkTheme, grid, canvasConfig ->
        SettingsUiState(
            isStylusOnly = stylus,
            isDarkMode = darkTheme,
            gridType = grid,
            defaultCanvasConfig = canvasConfig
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
}
