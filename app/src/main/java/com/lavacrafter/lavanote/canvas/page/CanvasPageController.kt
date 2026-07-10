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
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageOperationResult
import com.lavacrafter.notes.data.PageSizeData
import kotlinx.coroutines.Job

internal class CanvasPageController(
    private val noteId: Long,
    private val documentState: CanvasDocumentState,
    private val viewportController: CanvasViewportController,
    private val contentRepository: DocumentSource,
    private val persistChanges: (String, suspend () -> Unit) -> Job,
) {
    fun addNextPageAndScrollToIt(
        currentOffsetX: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        currentScale: Float,
        topAnchorY: Float,
        toolbarHeightPx: Float,
        canvasTopGapPx: Float,
        setOffsets: (Float, Float) -> Unit,
        clearSelectionUi: () -> Unit,
    ) {
        persistChanges("addStandardPage noteId=$noteId") {
            val result = contentRepository.addStandardPage(noteId) ?: return@persistChanges
            documentState.pageContents.clear()
            documentState.pageContents.addAll(result.pageContents)
            documentState.bumpLayoutRevision()

            val updatedLayout = viewportController.currentPageLayout() ?: return@persistChanges
            viewportController.persistCanvasMetrics()
            clearSelectionUi()

            val newPageIndex = updatedLayout.pageIndexForId(result.affectedPageId) ?: return@persistChanges
            val targetOffsetY = topAnchorY - updatedLayout.pageTop(newPageIndex) * currentScale
            val normalizedOffsets = viewportController.normalizedViewportOffsets(
                proposedOffsetX = currentOffsetX,
                proposedOffsetY = targetOffsetY,
                currentScale = currentScale,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            setOffsets(normalizedOffsets.x, normalizedOffsets.y)
        }
    }

    fun addStandardPage(insertAtPageIndex: Int, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("addStandardPage insertAt=$insertAtPageIndex", clearSelectionUi) {
            contentRepository.addStandardPage(noteId, insertAtPageIndex)
        }
    }

    fun movePage(pageId: Long, targetPageIndex: Int, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("movePage pageId=$pageId", clearSelectionUi) {
            contentRepository.movePage(noteId, pageId, targetPageIndex)
        }
    }

    fun deletePage(pageId: Long, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("deletePage pageId=$pageId", clearSelectionUi) {
            contentRepository.deletePage(noteId, pageId)
        }
    }

    fun copyPage(pageId: Long, insertAtPageIndex: Int? = null, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("copyPage pageId=$pageId", clearSelectionUi) {
            contentRepository.copyPage(noteId, pageId, insertAtPageIndex)
        }
    }

    fun updatePageSize(pageId: Long, pageSize: PageSizeData, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("updatePageSize pageId=$pageId", clearSelectionUi) {
            contentRepository.updatePageSize(noteId, pageId, pageSize)
        }
    }

    fun updatePageBackground(pageId: Long, background: PageBackgroundData, clearSelectionUi: () -> Unit): Job {
        return performPageOperationAndReload("updatePageBackground pageId=$pageId", clearSelectionUi) {
            contentRepository.updatePageBackground(noteId, pageId, background)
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
        operation: suspend () -> PageOperationResult?,
    ): Job {
        return persistChanges("$label noteId=$noteId") {
            operation() ?: return@persistChanges
            documentState.applyLoadResult(contentRepository.loadNote(noteId))
            viewportController.persistCanvasMetrics()
            clearSelectionUi()
        }
    }
}
