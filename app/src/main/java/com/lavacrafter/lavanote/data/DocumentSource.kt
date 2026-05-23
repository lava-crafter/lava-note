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

    suspend fun saveMathWidgets(noteId: Long, annotationSetId: String, widgets: List<MathWidget>): String? {
        var previewPath: String? = null
        widgets.groupBy { it.pageIndex }.forEach { (pageIndex, pageWidgets) ->
            previewPath = saveMathWidgets(noteId, annotationSetId, pageIndex, pageWidgets)
        }
        return previewPath
    }

    suspend fun saveMathWidgets(noteId: Long, annotationSetId: String, pageIndex: Int, widgets: List<MathWidget>): String? {
        return saveMathWidgets(noteId, pageIndex, widgets)
    }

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

    suspend fun importImage(
        noteId: Long,
        annotationSetId: String,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float
    ): ImageImportResult? {
        return importImage(noteId, sourceUri, pageIndex, pageWidthPx, pageHeightPx)
    }

    suspend fun saveImageObjects(noteId: Long, imageObjects: List<ImageObjectData>) {
    }

    suspend fun saveImageObjects(noteId: Long, annotationSetId: String, imageObjects: List<ImageObjectData>) {
        saveImageObjects(noteId, imageObjects)
    }

    suspend fun loadPdfAnnotationSets(noteId: Long): List<PdfAnnotationSetData> {
        return listOf(defaultPdfAnnotationSet())
    }

    suspend fun loadPdfAnnotationSetContent(noteId: Long, annotationSetId: String): PdfAnnotationSetContent {
        val result = loadNote(noteId)
        return PdfAnnotationSetContent(
            annotationSetId = result.activePdfAnnotationSetId,
            strokes = result.strokes,
            mathWidgets = result.mathWidgets,
            imageObjects = result.imageObjects,
            pendingOperationCount = result.pendingOperationCount,
        )
    }

    suspend fun createPdfAnnotationSet(noteId: Long, name: String): PdfAnnotationSetData {
        return defaultPdfAnnotationSet().copy(name = name)
    }

    suspend fun setActivePdfAnnotationSet(noteId: Long, annotationSetId: String): List<PdfAnnotationSetData> {
        return loadPdfAnnotationSets(noteId)
    }

    suspend fun setPdfAnnotationSetVisible(
        noteId: Long,
        annotationSetId: String,
        visible: Boolean,
    ): List<PdfAnnotationSetData> {
        return loadPdfAnnotationSets(noteId)
    }

    suspend fun appendAdd(noteId: Long, stroke: Stroke)

    suspend fun appendAdd(noteId: Long, annotationSetId: String, stroke: Stroke) {
        appendAdd(noteId, stroke)
    }

    suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>)

    suspend fun appendRemoveMany(noteId: Long, annotationSetId: String, targetIds: List<Int>) {
        appendRemoveMany(noteId, targetIds)
    }

    suspend fun appendClear(noteId: Long)

    suspend fun appendClear(noteId: Long, annotationSetId: String) {
        appendClear(noteId)
    }

    suspend fun compact(noteId: Long, strokes: List<Stroke>): String?

    suspend fun compact(noteId: Long, annotationSetId: String, strokes: List<Stroke>): String? {
        return compact(noteId, strokes)
    }

    fun deleteNoteFiles(noteId: Long)

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long)

    fun noteContentFileStore(): NoteContentFileStore? {
        return null
    }
}
