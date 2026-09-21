package com.lavacrafter.notes.canvas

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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportSnapshot
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.manager.Stroke

@Stable
internal class CanvasDocumentState(initialActiveBranchId: String = DEFAULT_NOTE_BRANCH_ID) {
    val drawingData = DrawingData()
    val mathWidgets = mutableStateListOf<MathWidget>()
    val pageContents = mutableStateListOf<PageContentData>()
    val imageObjects = mutableStateListOf<ImageObjectData>()
    val noteBranches = mutableStateListOf<NoteBranchMeta>()
    var activeNoteBranchId by mutableStateOf(initialActiveBranchId)
    var layoutRevision by mutableIntStateOf(0)
        private set
    private val loadedPageIds = linkedSetOf<Long>()

    fun bumpLayoutRevision() {
        layoutRevision += 1
    }

    fun clearForReload() {
        synchronized(drawingData.lock) {
            drawingData.strokes.clear()
        }
        mathWidgets.clear()
        pageContents.clear()
        imageObjects.clear()
        noteBranches.clear()
        loadedPageIds.clear()
        activeNoteBranchId = DEFAULT_NOTE_BRANCH_ID
        bumpLayoutRevision()
    }

    fun applyLoadResult(result: NoteLoadResult) {
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(result.strokes)
        }
        mathWidgets.clear()
        mathWidgets.addAll(result.mathWidgets)
        pageContents.clear()
        pageContents.addAll(result.pageContents)
        imageObjects.clear()
        imageObjects.addAll(result.imageObjects)
        noteBranches.clear()
        noteBranches.addAll(result.noteBranches)
        loadedPageIds.clear()
        loadedPageIds.addAll(result.pageContents.map(PageContentData::pageId))
        activeNoteBranchId = result.activeNoteBranchId
        bumpLayoutRevision()
    }

    fun applyNoteBranchContent(
        content: NoteBranchContent,
        branches: List<NoteBranchMeta>,
    ) {
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(content.strokes)
        }
        mathWidgets.clear()
        mathWidgets.addAll(content.mathWidgets)
        pageContents.clear()
        pageContents.addAll(content.pageContents)
        imageObjects.clear()
        imageObjects.addAll(content.imageObjects)
        noteBranches.clear()
        noteBranches.addAll(branches)
        loadedPageIds.clear()
        loadedPageIds.addAll(content.pageContents.map(PageContentData::pageId))
        activeNoteBranchId = content.branchId
        bumpLayoutRevision()
    }

    fun applyNoteBranches(branches: List<NoteBranchMeta>) {
        noteBranches.clear()
        noteBranches.addAll(branches)
        activeNoteBranchId = branches.firstOrNull { it.isActive }?.branchId ?: DEFAULT_NOTE_BRANCH_ID
    }

    /** Refreshes branch metadata without changing the branch whose content this state holds. */
    fun updateNoteBranches(branches: List<NoteBranchMeta>) {
        noteBranches.clear()
        noteBranches.addAll(branches)
    }

    fun applyMaterialization(materialization: DocumentMaterialization) {
        val manifest = materialization.manifest
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(
                materialization.readyPages.flatMap { it.strokes }.distinctBy(Stroke::id),
            )
        }
        mathWidgets.clear()
        mathWidgets.addAll(materialization.readyPages.flatMap { it.mathWidgets }.distinctBy(MathWidget::id))
        imageObjects.clear()
        imageObjects.addAll(materialization.readyPages.flatMap { it.imageObjects }.distinctBy(ImageObjectData::id))
        pageContents.clear()
        pageContents.addAll(manifest.pages)
        noteBranches.clear()
        noteBranches.addAll(manifest.noteBranches)
        activeNoteBranchId = manifest.branchId
        loadedPageIds.clear()
        loadedPageIds.addAll(materialization.readyPages.map(DocumentPageSnapshot::pageId))
        bumpLayoutRevision()
    }

    fun materializedPageIds(): Set<Long> = loadedPageIds.toSet()

    fun clearHeavyweightState() {
        synchronized(drawingData.lock) { drawingData.strokes.clear() }
        mathWidgets.clear()
        imageObjects.clear()
        loadedPageIds.clear()
        bumpLayoutRevision()
    }

    fun snapshotCurrentStrokes(): List<Stroke> = synchronized(drawingData.lock) {
        drawingData.strokes.toList()
    }

    fun currentMathPageWidgets(pageIndex: Int): List<MathWidget> {
        return mathWidgets.filter { it.matchesCanvasNotePage(pageIndex) }
    }

    fun currentMainNoteMathWidgets(): List<MathWidget> {
        return resolveMathEmbedWidgets(mathWidgets.toList()).filter { it.isRenderableOnMainNote() }
    }

    fun updateMathWidget(index: Int, updater: (MathWidget) -> MathWidget) {
        if (index in mathWidgets.indices) {
            mathWidgets[index] = updater(mathWidgets[index])
            bumpLayoutRevision()
        }
    }

    fun updateMathWidgetById(widgetId: Long, updater: (MathWidget) -> MathWidget) {
        val index = mathWidgets.indexOfFirst { it.id == widgetId }
        if (index >= 0) {
            mathWidgets[index] = updater(mathWidgets[index])
            bumpLayoutRevision()
        }
    }

    fun removeMathWidgetById(widgetId: Long): Boolean {
        val index = mathWidgets.indexOfFirst { it.id == widgetId }
        if (index < 0) {
            return false
        }
        mathWidgets.removeAt(index)
        bumpLayoutRevision()
        return true
    }

    fun addMathWidgets(newWidgets: List<MathWidget>) {
        if (newWidgets.isEmpty()) {
            return
        }
        mathWidgets.addAll(newWidgets)
        bumpLayoutRevision()
    }

    fun replaceMathWidgets(newWidgets: List<MathWidget>) {
        mathWidgets.clear()
        mathWidgets.addAll(newWidgets)
        bumpLayoutRevision()
    }

    fun snapshotForExport(
        pageLayout: PageLayout?,
        canvasConfig: CanvasConfig,
        noteContentFileStore: com.lavacrafter.notes.data.NoteContentFileStore?,
    ): CanvasPdfExportSnapshot? {
        val layout = pageLayout ?: return null
        return CanvasPdfExportSnapshot(
            drawingData = drawingData,
            mathWidgets = mathWidgets.toList(),
            pageLayout = layout,
            canvasConfig = canvasConfig,
            pageContents = pageContents.toList(),
            imageObjects = imageObjects.toList(),
            noteContentFileStore = noteContentFileStore,
        )
    }
}

@Composable
internal fun rememberCanvasDocumentState(noteId: Long): CanvasDocumentState {
    return remember(noteId) { CanvasDocumentState() }
}
