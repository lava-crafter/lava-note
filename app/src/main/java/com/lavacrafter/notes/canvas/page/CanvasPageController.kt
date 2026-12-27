// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.page

import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.ui.CanvasRouteMetrics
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
    /** For changes that need no strokes on disk; [persistChanges] refuses while some are not. */
    private val persistDespiteUnsavedStrokes: (String, suspend () -> Unit) -> Job,
    private val refreshPreview: suspend (String) -> Unit,
    /**
     * Whether a page session served this pane's last load. Then a page operation applies its result
     * in place and the page demand loads what is missing; otherwise the note is reloaded. A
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
            val updatedMinCanvasScale = CanvasRouteMetrics.minCanvasScale(updatedLayout, viewportWidth, viewportHeight, topAnchorY)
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
        return performPageOperationAndReload("deletePage pageId=$pageId", clearSelectionUi, removedPageId = pageId, persist = persistDespiteUnsavedStrokes) {
            contentRepository.deletePage(noteId, currentBranchId(), pageId)
        }
    }

    fun copyPage(pageId: Long, insertAtPageIndex: Int? = null, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("copyPage pageId=$pageId", clearSelectionUi) {
            contentRepository.copyPage(noteId, currentBranchId(), pageId, insertAtPageIndex).also {
                // The copy's images took IDs from the note counter; the copied page may not stay loaded,
                // so the lasso must start past them, not past the loaded maximum.
                documentState.raiseImageObjectIdFloor(contentRepository.imageObjectIdFloor(noteId))
            }
        }
    }

    fun updatePageDefaults(defaults: NotePageDefaults, onSaved: () -> Unit): Job {
        return persistDespiteUnsavedStrokes("updatePageDefaults noteId=$noteId") {
            contentRepository.updatePageDefaults(noteId, defaults)
            onSaved()
        }
    }

    private fun performPageOperationAndReload(
        label: String,
        clearSelectionUi: () -> Unit,
        removedPageId: Long? = null,
        persist: (String, suspend () -> Unit) -> Job = persistChanges,
        operation: suspend () -> PageOperationResult?,
    ): Job {
        return persist("$label noteId=$noteId") {
            val result = operation() ?: return@persist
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
