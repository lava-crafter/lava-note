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
import com.lavacrafter.notes.data.DEFAULT_INK_BRANCH_ID
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.InkBranchContent
import com.lavacrafter.notes.data.InkBranchMeta
import com.lavacrafter.notes.data.NoteLoadResult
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
internal class CanvasDocumentState {
    val drawingData = DrawingData()
    val mathWidgets = mutableStateListOf<MathWidget>()
    val pageContents = mutableStateListOf<PageContentData>()
    val imageObjects = mutableStateListOf<ImageObjectData>()
    val inkBranches = mutableStateListOf<InkBranchMeta>()
    var activeInkBranchId by mutableStateOf(DEFAULT_INK_BRANCH_ID)
    var layoutRevision by mutableIntStateOf(0)
        private set

    fun bumpLayoutRevision() {
        layoutRevision += 1
    }

    fun clearForReload() {
        synchronized(drawingData.lock) {
            drawingData.strokes.clear()
            drawingData.undoStack.clear()
            drawingData.redoStack.clear()
        }
        mathWidgets.clear()
        pageContents.clear()
        imageObjects.clear()
        inkBranches.clear()
        activeInkBranchId = DEFAULT_INK_BRANCH_ID
        bumpLayoutRevision()
    }

    fun applyLoadResult(result: NoteLoadResult) {
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(result.strokes)
            drawingData.undoStack.clear()
            drawingData.redoStack.clear()
        }
        mathWidgets.clear()
        mathWidgets.addAll(result.mathWidgets)
        pageContents.clear()
        pageContents.addAll(result.pageContents)
        imageObjects.clear()
        imageObjects.addAll(result.imageObjects)
        inkBranches.clear()
        inkBranches.addAll(result.inkBranches)
        activeInkBranchId = result.activeInkBranchId
        bumpLayoutRevision()
    }

    fun applyInkBranchContent(
        content: InkBranchContent,
        branches: List<InkBranchMeta>,
    ) {
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(content.strokes)
            drawingData.undoStack.clear()
            drawingData.redoStack.clear()
        }
        imageObjects.clear()
        imageObjects.addAll(content.imageObjects)
        inkBranches.clear()
        inkBranches.addAll(branches)
        activeInkBranchId = content.branchId
        bumpLayoutRevision()
    }

    fun applyInkBranches(branches: List<InkBranchMeta>) {
        inkBranches.clear()
        inkBranches.addAll(branches)
        activeInkBranchId = branches.firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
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
