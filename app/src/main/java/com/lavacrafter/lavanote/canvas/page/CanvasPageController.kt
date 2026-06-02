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
import com.lavacrafter.notes.model.PageLayout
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
        legacyDocumentHeightPx: Float?,
        legacyPageHeightPx: Float?,
        setOffsets: (Float, Float) -> Unit,
        clearSelectionUi: () -> Unit,
    ) {
        val layout = viewportController.currentPageLayout() ?: return
        val updatedPageContents = PageLayout.canonicalPageContents(
            pageContents = documentState.pageContents.toList(),
            minimumPageCount = layout.pageCount + 1,
            legacyDocumentHeightPx = legacyDocumentHeightPx,
            legacyPageHeightPx = legacyPageHeightPx,
        )
        documentState.pageContents.clear()
        documentState.pageContents.addAll(updatedPageContents)
        documentState.bumpLayoutRevision()

        val updatedLayout = viewportController.currentPageLayout() ?: return
        viewportController.persistCanvasMetrics()
        clearSelectionUi()

        val newPageIndex = updatedLayout.pageCount - 1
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

        persistChanges("savePageContents noteId=$noteId") {
            contentRepository.savePageContents(noteId, updatedPageContents)
        }
    }
}
