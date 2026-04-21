package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget

object NoopDocumentSource : DocumentSource {
    override suspend fun loadNote(noteId: Long): NoteLoadResult {
        return NoteLoadResult(
            strokes = emptyList(),
            mathWidgets = emptyList(),
            pendingOperationCount = 0
        )
    }

    override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot {
        return DocumentPageSnapshot(pageIndex = pageIndex)
    }

    override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): String? {
        return null
    }

    override suspend fun appendAdd(noteId: Long, stroke: Stroke) {
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
    }

    override suspend fun appendClear(noteId: Long) {
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? {
        return null
    }

    override fun deleteNoteFiles(noteId: Long) {
    }

    override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
    }
}