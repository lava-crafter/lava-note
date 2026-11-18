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
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentPagePinReason
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.data.NoteBranchMeta
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class NoteBranchSwitchResult(
    val branches: List<NoteBranchMeta>,
    val activeBranchId: String,
    val pendingOperationCount: Int,
)

internal class NoteBranchController(
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val documentState: CanvasDocumentState,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val persistenceController: CanvasPersistenceController,
    private val historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
    private val branchDocumentStateProvider: (String) -> CanvasDocumentState = { documentState },
    private val branchDocumentSessionProvider: (String) -> DocumentSession? = { null },
    private val documentDemandOwnerId: String = "branch-switch-$noteId",
    private val onBranchActivated: (String) -> Unit = {},
    private val onBranchDeleted: (deletedBranchId: String, fallbackBranchId: String) -> Unit = { _, _ -> },
    private val onBranchMetadataChanged: (List<NoteBranchMeta>) -> Unit = {},
    private val refreshPreview: suspend (branchId: String, reason: String) -> Unit =
        persistenceController::refreshPreviewForBranch,
) {
    private val switchMutex = Mutex()

    suspend fun createAndSwitchTo(name: String): NoteBranchSwitchResult {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val created = contentRepository.createNoteBranch(noteId, name)
            loadAndApply(created.branchId)
        }
    }

    suspend fun createEmptyAndSwitchTo(name: String): NoteBranchSwitchResult {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val created = contentRepository.createEmptyNoteBranch(noteId, name)
            loadAndApply(created.branchId)
        }
    }

    suspend fun switchTo(branchId: String): NoteBranchSwitchResult? {
        return switchMutex.withLock {
            if (branchId == documentState.activeNoteBranchId) {
                return@withLock null
            }
            persistenceController.flushForBranchMutation()
            loadAndApply(branchId)
        }
    }

    suspend fun rename(branchId: String, name: String): NoteBranchSwitchResult? {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val currentBranches = documentState.noteBranches.toList()
            val updatedBranches = contentRepository.renameNoteBranch(noteId, branchId, name)
            if (updatedBranches == currentBranches) {
                return@withLock null
            }
            documentState.updateNoteBranches(updatedBranches)
            onBranchMetadataChanged(updatedBranches)
            NoteBranchSwitchResult(
                branches = updatedBranches,
                activeBranchId = documentState.activeNoteBranchId,
                pendingOperationCount = persistenceController.pendingOperationCount.get(),
            )
        }
    }

    suspend fun duplicate(branchId: String, name: String): NoteBranchSwitchResult {
        return switchMutex.withLock {
            persistenceController.flushForBranchMutation()
            val created = contentRepository.duplicateNoteBranch(noteId, branchId, name)
            loadAndApply(created.branchId)
        }
    }

    suspend fun delete(branchId: String): NoteBranchSwitchResult? {
        return switchMutex.withLock {
            val currentBranches = documentState.noteBranches.toList()
            if (currentBranches.size <= 1) {
                return@withLock null
            }
            val deletingActive = branchId == documentState.activeNoteBranchId
            persistenceController.flushForBranchMutation()
            val updatedBranches = contentRepository.deleteNoteBranch(noteId, branchId)
            if (updatedBranches.size == currentBranches.size) {
                return@withLock null
            }
            val fallbackBranchId = updatedBranches.firstOrNull { it.isActive }?.branchId
                ?: updatedBranches.firstOrNull()?.branchId
                ?: return@withLock null
            onBranchDeleted(branchId, fallbackBranchId)
            if (!deletingActive) {
                documentState.updateNoteBranches(updatedBranches)
                onBranchMetadataChanged(updatedBranches)
                return@withLock NoteBranchSwitchResult(
                    branches = updatedBranches,
                    activeBranchId = documentState.activeNoteBranchId,
                    pendingOperationCount = persistenceController.pendingOperationCount.get(),
                )
            }
            val fallbackActiveBranchId = fallbackBranchId
            val pendingOperationCount = loadBranchState(fallbackActiveBranchId, updatedBranches)
            onBranchMetadataChanged(updatedBranches)
            onBranchActivated(fallbackActiveBranchId)
            persistenceController.setPendingOperationCount(pendingOperationCount)
            clearTransientEditState()
            refreshPreview(fallbackActiveBranchId, "active branch deleted noteId=$noteId")
            NoteBranchSwitchResult(
                branches = updatedBranches,
                activeBranchId = fallbackActiveBranchId,
                pendingOperationCount = pendingOperationCount,
            )
        }
    }

    private suspend fun loadAndApply(branchId: String): NoteBranchSwitchResult {
        val updatedBranches = contentRepository.setActiveNoteBranch(noteId, branchId)
        val activeBranchId = updatedBranches.firstOrNull { it.isActive }?.branchId ?: branchId
        val pendingOperationCount = loadBranchState(activeBranchId, updatedBranches)
        onBranchMetadataChanged(updatedBranches)
        onBranchActivated(activeBranchId)
        persistenceController.setPendingOperationCount(pendingOperationCount)
        clearTransientEditState()
        refreshPreview(activeBranchId, "active branch switched noteId=$noteId")
        return NoteBranchSwitchResult(
            branches = updatedBranches,
            activeBranchId = activeBranchId,
            pendingOperationCount = pendingOperationCount,
        )
    }

    private suspend fun loadBranchState(branchId: String, branches: List<NoteBranchMeta>): Int {
        // The image ID counter is per note; each branch's document starts its lasso IDs past it (#141 PR6).
        branchDocumentStateProvider(branchId).raiseImageObjectIdFloor(runCatching { contentRepository.imageObjectIdFloor(noteId) }
            .onFailure { if (it is java.util.concurrent.CancellationException) throw it }
            .getOrDefault(0L))
        val pageSession = branchDocumentSessionProvider(branchId)
        if (pageSession == null) {
            val content = contentRepository.loadNoteBranchContent(noteId, branchId)
            branchDocumentStateProvider(branchId).applyNoteBranchContent(content, branches)
            return content.pendingOperationCount
        }
        val manifest = pageSession.manifest(refresh = true)
        val firstPageId = manifest.pages.minByOrNull { it.pageIndex }?.pageId
        val temporaryOwnerId = "$documentDemandOwnerId:branch-switch:$branchId"
        val materialization = pageSession.updateDemand(
            DocumentPageDemand(
                ownerId = temporaryOwnerId,
                visiblePageIds = setOfNotNull(firstPageId),
                motion = DocumentViewportMotion.PowerSaver,
                pins = mapOf(DocumentPagePinReason.LoadJob to setOfNotNull(firstPageId)),
                adjacentPageCount = 0,
            ),
        )
        try {
            branchDocumentStateProvider(branchId).applyMaterialization(materialization)
        } finally {
            pageSession.removeDemand(temporaryOwnerId)
        }
        return manifest.pendingOperationCount
    }

    private fun clearTransientEditState() {
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        historyCanvasViewProvider()?.hiddenStrokeIds = emptySet()
        historyRedrawScheduler.flushNow("note-branch-switch")
    }
}
