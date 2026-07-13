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


import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val isStylusOnly: Boolean = false,
    val isDarkMode: Boolean = false,
    val gridType: String = "Graph",
    val defaultCanvasConfig: CanvasConfig = CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    val toolbarConfig: ToolbarLayoutConfig = ToolbarLayoutConfig(),
    val accentColor: String = "#1976D2",
    val isBackupBusy: Boolean = false,
    val backupStatusMessage: String? = null,
)

private data class BackupUiState(
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val appPreferences = AppPreferences(application)
    private val backupService = NoteLibraryBackupService(application)
    private val backupUiState = MutableStateFlow(BackupUiState())

    val uiState: StateFlow<SettingsUiState> = combine(
        appPreferences.isStylusOnly,
        appPreferences.isDarkMode,
        appPreferences.gridType,
        appPreferences.defaultCanvasConfig,
        appPreferences.toolbarConfig,
        appPreferences.accentColor,
        backupUiState,
    ) { args ->
        SettingsUiState(
            isStylusOnly = args[0] as Boolean,
            isDarkMode = args[1] as Boolean,
            gridType = args[2] as String,
            defaultCanvasConfig = args[3] as CanvasConfig,
            toolbarConfig = args[4] as ToolbarLayoutConfig,
            accentColor = args[5] as String,
            isBackupBusy = (args[6] as BackupUiState).isBusy,
            backupStatusMessage = (args[6] as BackupUiState).statusMessage,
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

    fun setToolbarPosition(x: Float, y: Float) {
        val current = uiState.value.toolbarConfig
        persistToolbarConfig(current.copy(position = com.lavacrafter.notes.ui.toolbar.ToolbarPosition(x, y)))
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

    fun setAccentColor(color: String) {
        viewModelScope.launch {
            appPreferences.setAccentColor(color)
        }
    }

    fun suggestedBackupFileName(): String = backupService.suggestedFileName()

    fun exportNoteLibrary(uri: Uri?) {
        if (uri == null) {
            backupUiState.value = backupUiState.value.copy(statusMessage = "Export canceled.")
            return
        }
        runBackupOperation(actionLabel = "Export") {
            val result = backupService.exportTo(uri)
            "Exported ${result.noteCount} notes and ${result.folderCount} folders."
        }
    }

    fun importNoteLibrary(uri: Uri?) {
        if (uri == null) {
            backupUiState.value = backupUiState.value.copy(statusMessage = "Import canceled.")
            return
        }
        runBackupOperation(actionLabel = "Import") {
            val result = backupService.importFrom(uri)
            "Imported ${result.noteCount} notes and ${result.folderCount} folders."
        }
    }

    private fun persistToolbarConfig(config: ToolbarLayoutConfig) {
        viewModelScope.launch {
            appPreferences.setToolbarConfig(config.sanitized())
        }
    }

    private fun runBackupOperation(
        actionLabel: String,
        block: suspend () -> String,
    ) {
        if (backupUiState.value.isBusy) {
            return
        }
        viewModelScope.launch {
            backupUiState.value = BackupUiState(
                isBusy = true,
                statusMessage = "$actionLabel in progress...",
            )
            backupUiState.value = try {
                BackupUiState(isBusy = false, statusMessage = block())
            } catch (throwable: Throwable) {
                BackupUiState(
                    isBusy = false,
                    statusMessage = "$actionLabel failed: ${throwable.message ?: "Unknown error"}",
                )
            }
        }
    }
}
