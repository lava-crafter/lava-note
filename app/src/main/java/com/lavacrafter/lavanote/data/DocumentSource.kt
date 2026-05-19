package com.lavacrafter.notes.data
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


import android.net.Uri
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget

data class DocumentPageSnapshot(
    val pageIndex: Int,
    val strokes: List<Stroke> = emptyList(),
    val mathWidgets: List<MathWidget> = emptyList()
)

interface DocumentSource {
    suspend fun loadNote(noteId: Long): NoteLoadResult

    suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot

    suspend fun loadPages(noteId: Long, pageIndices: IntRange): List<DocumentPageSnapshot> {
        return pageIndices.map { pageIndex -> loadPage(noteId, pageIndex) }
    }

    suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): String? {
        var previewPath: String? = null
        widgets.groupBy { it.pageIndex }.forEach { (pageIndex, pageWidgets) ->
            previewPath = saveMathWidgets(noteId, pageIndex, pageWidgets)
        }
        return previewPath
    }

    suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): String?

    suspend fun loadPageContents(noteId: Long): List<PageContentData> {
        return emptyList()
    }

    suspend fun savePageContents(noteId: Long, pageContents: List<PageContentData>) {
    }

    suspend fun importPdf(noteId: Long, sourceUri: Uri, insertAtPageIndex: Int? = null): PdfImportResult? {
        return null
    }

    suspend fun importImage(
        noteId: Long,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float
    ): ImageImportResult? {
        return null
    }

    suspend fun saveImageObjects(noteId: Long, imageObjects: List<ImageObjectData>) {
    }

    suspend fun appendAdd(noteId: Long, stroke: Stroke)

    suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>)

    suspend fun appendClear(noteId: Long)

    suspend fun compact(noteId: Long, strokes: List<Stroke>): String?

    fun deleteNoteFiles(noteId: Long)

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long)

    fun noteContentFileStore(): NoteContentFileStore? {
        return null
    }
}
