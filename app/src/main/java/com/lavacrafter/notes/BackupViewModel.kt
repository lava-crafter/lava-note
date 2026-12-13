// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class BackupUiState(
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
)

class BackupViewModel(
    private val backupService: NoteLibraryBackupService,
) : ViewModel() {
    private val _uiState = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()

    fun suggestedBackupFileName(): String = backupService.suggestedFileName()

    fun exportNoteLibrary(uri: Uri?) {
        if (uri == null) {
            _uiState.value = _uiState.value.copy(statusMessage = "Export canceled.")
            return
        }
        runBackupOperation("Export") {
            val result = backupService.exportTo(uri)
            "Exported ${result.noteCount} notes, ${result.folderCount} folders (${result.trashedFolderCount} in trash), and ${result.taskCount} tasks (including trash)." +
                if (result.incompleteNoteCount == 0) "" else " INCOMPLETE: strokes of ${result.incompleteNoteCount} notes are not saved yet and not in this backup."
        }
    }

    fun importNoteLibrary(uri: Uri?) {
        if (uri == null) {
            _uiState.value = _uiState.value.copy(statusMessage = "Import canceled.")
            return
        }
        runBackupOperation("Import") {
            val result = backupService.importFrom(uri)
            "Imported ${result.noteCount} notes, ${result.folderCount} folders (${result.trashedFolderCount} in trash), and ${result.taskCount} tasks (including trash)." +
                if (result.notesWithoutFiles == 0) "" else " ${result.notesWithoutFiles} notes have no content in this backup and were restored empty."
        }
    }

    private fun runBackupOperation(actionLabel: String, block: suspend () -> String) {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.value = BackupUiState(isBusy = true, statusMessage = "$actionLabel in progress...")
            _uiState.value = try {
                BackupUiState(statusMessage = block())
            } catch (throwable: Throwable) {
                BackupUiState(statusMessage = "$actionLabel failed: ${throwable.message ?: "Unknown error"}")
            }
        }
    }
}
