// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.PdfImportPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the PDF import page-selection screen shows. [fileIndex] counts from 1. */
sealed interface PdfImportPreviewUiState {
    data object Idle : PdfImportPreviewUiState

    data class Loading(val fileIndex: Int, val fileCount: Int) : PdfImportPreviewUiState

    data class Ready(
        val preview: PdfImportPreview,
        val selected: Set<Int>,
        val fileIndex: Int,
        val fileCount: Int,
    ) : PdfImportPreviewUiState {
        val pageCount: Int get() = preview.pageCount
        val allSelected: Boolean get() = selected.size == pageCount

        /** The selected source pages in PDF order, the order they are imported in. */
        val selectedInOrder: List<Int> get() = selected.sorted()
    }

    data class Failed(val uri: Uri, val fileIndex: Int, val fileCount: Int) : PdfImportPreviewUiState
}

/**
 * A preview handed over by [PdfImportPreviewViewModel.take]; the receiver closes [preview].
 * [targetFolderId] is the folder the files were picked for, null for the top level.
 */
data class PdfImportPageChoice(
    val preview: PdfImportPreview,
    val sourcePageIndexes: List<Int>,
    val targetFolderId: Long? = null,
)

/**
 * Holds the PDFs the user is choosing pages from, one at a time, across activity recreation.
 * [open] queues the picked files; each is copied by [stage] and starts with every page selected.
 * [take] hands the current one over for import, [skip] drops it; either moves to the next file.
 * Copies not handed over are closed (deleted) when dropped or when the ViewModel is cleared.
 */
class PdfImportPreviewViewModel(
    private val stage: suspend (Uri) -> PdfImportPreview?,
) : ViewModel() {
    private val _state = MutableStateFlow<PdfImportPreviewUiState>(PdfImportPreviewUiState.Idle)
    val state: StateFlow<PdfImportPreviewUiState> = _state.asStateFlow()

    private val queue = ArrayDeque<Uri>()
    private var fileIndex = 0
    private var fileCount = 0
    private var targetFolderId: Long? = null
    private var stagingJob: Job? = null

    /**
     * Replaces whatever is open with [uris], shown in order. Nothing happens for an empty list.
     * [targetFolderId] stays with them: the library may show another folder by the time they are taken.
     */
    fun open(uris: List<Uri>, targetFolderId: Long? = null) {
        if (uris.isEmpty()) return
        cancelAll()
        queue.addAll(uris)
        fileIndex = 0
        fileCount = uris.size
        this.targetFolderId = targetFolderId
        showNext()
    }

    fun toggle(pageIndex: Int) = updateSelection { selected ->
        if (pageIndex in selected) selected - pageIndex else selected + pageIndex
    }

    fun selectAll() = updateSelection { _ -> allPages() }

    fun selectNone() = updateSelection { _ -> emptySet() }

    /**
     * The current PDF and its selected pages, handed over to be imported; then the next file. Null,
     * changing nothing, when no PDF is ready or no page is selected.
     */
    fun take(): PdfImportPageChoice? {
        val ready = _state.value as? PdfImportPreviewUiState.Ready ?: return null
        if (ready.selected.isEmpty()) return null
        showNext()
        return PdfImportPageChoice(ready.preview, ready.selectedInOrder, targetFolderId)
    }

    /** Drops the current file, loaded or not, and shows the next one. */
    fun skip() {
        closeCurrent()
        showNext()
    }

    /** Drops the current file and every queued one. */
    fun cancelAll() {
        queue.clear()
        closeCurrent()
        _state.value = PdfImportPreviewUiState.Idle
    }

    override fun onCleared() {
        cancelAll()
    }

    private fun closeCurrent() {
        stagingJob?.cancel()
        stagingJob = null
        (_state.value as? PdfImportPreviewUiState.Ready)?.preview?.close()
    }

    private fun showNext() {
        stagingJob = null
        val uri = queue.removeFirstOrNull()
        if (uri == null) {
            _state.value = PdfImportPreviewUiState.Idle
            return
        }
        fileIndex += 1
        val index = fileIndex
        val count = fileCount
        _state.value = PdfImportPreviewUiState.Loading(index, count)
        stagingJob = viewModelScope.launch {
            val preview = try {
                stage(uri)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.w(TAG, "cannot stage pdf preview", failure)
                null
            }
            _state.value = if (preview == null) {
                PdfImportPreviewUiState.Failed(uri, index, count)
            } else {
                PdfImportPreviewUiState.Ready(preview, preview.pageSizes.indices.toSet(), index, count)
            }
        }
    }

    private fun allPages(): Set<Int> =
        (_state.value as? PdfImportPreviewUiState.Ready)?.preview?.pageSizes?.indices?.toSet().orEmpty()

    private fun updateSelection(change: (Set<Int>) -> Set<Int>) {
        val ready = _state.value as? PdfImportPreviewUiState.Ready ?: return
        _state.value = ready.copy(selected = change(ready.selected).filterTo(mutableSetOf()) { it in 0 until ready.pageCount })
    }

    companion object {
        private const val TAG = "PdfImportPreview"

        fun factory(stage: suspend (Uri) -> PdfImportPreview?): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = PdfImportPreviewViewModel(stage) as T
            }
    }
}
