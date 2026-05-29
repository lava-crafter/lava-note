package com.lavacrafter.notes.canvas.branch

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

import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.history.CanvasHistoryRedrawBridge
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.InkBranchMeta
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class InkBranchSwitchResult(
    val branches: List<InkBranchMeta>,
    val activeBranchId: String,
    val pendingOperationCount: Int,
)

internal class InkBranchController(
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyRedrawBridge: CanvasHistoryRedrawBridge,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val persistenceController: CanvasPersistenceController,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
) {
    private val switchMutex = Mutex()

    suspend fun createAndSwitchTo(name: String): InkBranchSwitchResult {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val created = contentRepository.createInkBranch(noteId, name)
            loadAndApply(created.branchId)
        }
    }

    suspend fun createEmptyAndSwitchTo(name: String): InkBranchSwitchResult {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val created = contentRepository.createEmptyInkBranch(noteId, name)
            loadAndApply(created.branchId)
        }
    }

    suspend fun switchTo(branchId: String): InkBranchSwitchResult? {
        return switchMutex.withLock {
            if (branchId == documentState.activeInkBranchId) {
                return@withLock null
            }
            persistenceController.flushForBranchMutation()
            loadAndApply(branchId)
        }
    }

    suspend fun rename(branchId: String, name: String): InkBranchSwitchResult? {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val currentBranches = documentState.inkBranches.toList()
            val updatedBranches = contentRepository.renameInkBranch(noteId, branchId, name)
            if (updatedBranches == currentBranches) {
                return@withLock null
            }
            documentState.applyInkBranches(updatedBranches)
            InkBranchSwitchResult(
                branches = updatedBranches,
                activeBranchId = documentState.activeInkBranchId,
                pendingOperationCount = persistenceController.pendingOperationCount.get(),
            )
        }
    }

    suspend fun duplicate(branchId: String, name: String): InkBranchSwitchResult {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val created = contentRepository.duplicateInkBranch(noteId, branchId, name)
            loadAndApply(created.branchId)
        }
    }

    suspend fun delete(branchId: String): InkBranchSwitchResult? {
        return switchMutex.withLock {
            val currentBranches = documentState.inkBranches.toList()
            if (currentBranches.size <= 1) {
                return@withLock null
            }
            val deletingActive = branchId == documentState.activeInkBranchId
            persistenceController.flushForBranchMutation()
            val updatedBranches = contentRepository.deleteInkBranch(noteId, branchId)
            if (updatedBranches.size == currentBranches.size) {
                return@withLock null
            }
            if (!deletingActive) {
                documentState.applyInkBranches(updatedBranches)
                return@withLock InkBranchSwitchResult(
                    branches = updatedBranches,
                    activeBranchId = documentState.activeInkBranchId,
                    pendingOperationCount = persistenceController.pendingOperationCount.get(),
                )
            }
            val fallbackActiveBranchId = updatedBranches.firstOrNull { it.active }?.branchId ?: return@withLock null
            val content = contentRepository.loadInkBranchContent(noteId, fallbackActiveBranchId)
            documentState.applyInkBranchContent(content, updatedBranches)
            persistenceController.setPendingOperationCount(content.pendingOperationCount)
            clearTransientEditState()
            InkBranchSwitchResult(
                branches = updatedBranches,
                activeBranchId = content.branchId,
                pendingOperationCount = content.pendingOperationCount,
            )
        }
    }

    private suspend fun loadAndApply(branchId: String): InkBranchSwitchResult {
        val updatedBranches = contentRepository.setActiveInkBranch(noteId, branchId)
        val activeBranchId = updatedBranches.firstOrNull { it.active }?.branchId ?: branchId
        val content = contentRepository.loadInkBranchContent(noteId, activeBranchId)
        documentState.applyInkBranchContent(content, updatedBranches)
        persistenceController.setPendingOperationCount(content.pendingOperationCount)
        clearTransientEditState()
        return InkBranchSwitchResult(
            branches = updatedBranches,
            activeBranchId = content.branchId,
            pendingOperationCount = content.pendingOperationCount,
        )
    }

    private fun clearTransientEditState() {
        historyController.clearHistory()
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        historyCanvasViewProvider()?.hiddenStrokeIds = emptySet()
        historyRedrawBridge.requestRedraw(reason = "ink-branch-switch", immediate = true)
    }
}
