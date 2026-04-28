package com.lavacrafter.notes.data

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
