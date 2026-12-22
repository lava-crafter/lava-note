// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.app.PdfImportPageChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Runs the PDF imports started on a library screen. They belong to the screen's place in the
 * navigation, not to what is on display: showing another top-level destination leaves them running,
 * and the outcome waits here until the screen is back. Removing the screen's entry cancels them.
 */
internal class LibraryPdfImportViewModel(private val coordinator: LibraryPdfImportCoordinator) : ViewModel() {
    /** The counts add up until [takeOutcome]. */
    data class State(
        val running: Int = 0,
        val imported: Int = 0,
        val failed: Int = 0,
    )

    data class Outcome(val imported: Int, val failed: Int)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Imports the chosen pages as one new note in the choice's folder, and closes the choice's preview. */
    fun import(choice: PdfImportPageChoice) {
        _state.update { it.copy(running = it.running + 1) }
        viewModelScope.launch {
            try {
                val summary = coordinator.importPreviewedPdf(
                    targetFolderId = choice.targetFolderId,
                    preview = choice.preview,
                    sourcePageIndexes = choice.sourcePageIndexes,
                )
                _state.update { it.copy(imported = it.imported + summary.importedCount, failed = it.failed + summary.failedCount) }
            } finally {
                _state.update { it.copy(running = it.running - 1) }
            }
        }
    }

    /** Counts a file that could not be read, so never became an import. */
    fun countUnreadable() = _state.update { it.copy(failed = it.failed + 1) }

    /** What finished since the last call, once; null while an import runs or when there is nothing to report. */
    fun takeOutcome(): Outcome? {
        val current = _state.value
        if (current.running > 0 || current.imported + current.failed == 0) return null
        _state.update { it.copy(imported = 0, failed = 0) }
        return Outcome(current.imported, current.failed)
    }

    companion object {
        fun factory(coordinator: LibraryPdfImportCoordinator): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = LibraryPdfImportViewModel(coordinator) as T
            }
    }
}
