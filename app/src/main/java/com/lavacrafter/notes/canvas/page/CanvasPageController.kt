package com.lavacrafter.notes.canvas.page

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

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.viewport.CanvasViewportController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageOperationResult
import kotlinx.coroutines.Job

internal class CanvasPageController(
    private val noteId: Long,
    private val documentState: CanvasDocumentState,
    private val viewportController: CanvasViewportController,
    private val contentRepository: DocumentSource,
    private val currentBranchId: () -> String,
    private val persistChanges: (String, suspend () -> Unit) -> Job,
    private val refreshPreview: suspend (String) -> Unit,
    /**
     * Whether a page session served this pane's last load. Then a page operation applies its result
     * in place and the page demand loads what is missing (P5); otherwise the note is reloaded. A
     * session that exists but had closed by the time of the load does not count.
     */
    private val pageSessionActive: () -> Boolean,
) {
    fun addNextPageAndScrollToIt(
        currentOffsetX: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        currentScale: Float,
        topAnchorY: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        animateScrollToNewPage: Boolean,
        setOffsets: (Float, Float) -> Unit,
        clearSelectionUi: () -> Unit,
    ): Job {
        return persistChanges("addStandardPage noteId=$noteId") {
            val result = contentRepository.addStandardPage(noteId, currentBranchId()) ?: return@persistChanges
            documentState.pageContents.clear()
            documentState.pageContents.addAll(result.pageContents)
            documentState.bumpLayoutRevision("add-standard-page")
            val updatedLayout = viewportController.currentPageLayout() ?: return@persistChanges
            clearSelectionUi()

            val newPageIndex = updatedLayout.pageIndexForId(result.affectedPageId) ?: return@persistChanges
            val updatedMinCanvasScale = updatedLayout
                .minScaleToFit(viewportWidth, viewportHeight, topAnchorY)
                .coerceAtLeast(0.1f)
            val targetScale = if (animateScrollToNewPage) {
                currentScale.coerceAtLeast(updatedMinCanvasScale)
            } else {
                currentScale
            }
            val targetOffsetY = topAnchorY - updatedLayout.pageTop(newPageIndex) * targetScale
            val normalizedOffsets = viewportController.normalizedViewportOffsets(
                proposedOffsetX = currentOffsetX,
                proposedOffsetY = targetOffsetY,
                currentScale = targetScale,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            val scrollAnimationJob = if (animateScrollToNewPage) {
                viewportController.acceptDocumentGeometryForAnimatedTransition(
                    documentWidthPx = updatedLayout.documentWidthPx,
                    documentHeightPx = updatedLayout.documentHeightPx,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                    topAnchorY = topAnchorY,
                    minCanvasScale = updatedMinCanvasScale,
                )
                viewportController.animateToViewportOffsets(
                    targetOffsetX = normalizedOffsets.x,
                    targetOffsetY = normalizedOffsets.y,
                    targetScale = targetScale,
                )
            } else {
                setOffsets(normalizedOffsets.x, normalizedOffsets.y)
                null
            }
            viewportController.persistCanvasMetrics()
            refreshPreview("addStandardPage noteId=$noteId")
            scrollAnimationJob?.join()
        }
    }

    fun addStandardPage(insertAtPageIndex: Int, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("addStandardPage insertAt=$insertAtPageIndex", clearSelectionUi) {
            contentRepository.addStandardPage(noteId, currentBranchId(), insertAtPageIndex)
        }
    }

    fun movePage(pageId: Long, targetPageIndex: Int, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("movePage pageId=$pageId", clearSelectionUi) {
            contentRepository.movePage(noteId, currentBranchId(), pageId, targetPageIndex)
        }
    }

    fun deletePage(pageId: Long, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("deletePage pageId=$pageId", clearSelectionUi, removedPageId = pageId) {
            contentRepository.deletePage(noteId, currentBranchId(), pageId)
        }
    }

    fun copyPage(pageId: Long, insertAtPageIndex: Int? = null, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("copyPage pageId=$pageId", clearSelectionUi) {
            contentRepository.copyPage(noteId, currentBranchId(), pageId, insertAtPageIndex).also {
                // The copy's images took IDs from the note counter; the copied page may not stay loaded,
                // so the lasso must start past them, not past the loaded maximum (#141 I4).
                documentState.raiseImageObjectIdFloor(contentRepository.imageObjectIdFloor(noteId))
            }
        }
    }

    fun updatePageDefaults(defaults: NotePageDefaults): Job {
        return persistChanges("updatePageDefaults noteId=$noteId") {
            contentRepository.updatePageDefaults(noteId, defaults)
        }
    }

    private fun performPageOperationAndReload(
        label: String,
        clearSelectionUi: () -> Unit,
        removedPageId: Long? = null,
        operation: suspend () -> PageOperationResult?,
    ): Job {
        return persistChanges("$label noteId=$noteId") {
            val result = operation() ?: return@persistChanges
            if (pageSessionActive()) {
                documentState.applyPageOperation(result.pageContents, removedPageId)
            } else {
                documentState.applyLoadResult(contentRepository.loadNote(noteId, currentBranchId()))
            }
            refreshPreview("$label noteId=$noteId")
            viewportController.persistCanvasMetrics()
            clearSelectionUi()
        }
    }
}
