// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.math

import android.graphics.RectF
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasMathControllerTest {
    private class Saves(var failures: Int) : DocumentSource {
        val written = mutableListOf<Set<Long>>()
        override suspend fun appendAdd(noteId: Long, stroke: com.lavacrafter.notes.manager.Stroke) = Unit
        override suspend fun loadNote(noteId: Long) = error("unused")
        override suspend fun loadPage(noteId: Long, pageIndex: Int) = error("unused")
        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit
        override suspend fun appendClear(noteId: Long) = Unit
        override suspend fun compact(noteId: Long, strokes: List<com.lavacrafter.notes.manager.Stroke>) = NotePreviewGenerationResult.Empty
        override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>) = NotePreviewGenerationResult.Empty
        override fun deleteNoteFiles(noteId: Long) = Unit
        override suspend fun saveMathWidgetsForPages(noteId: Long, branchId: String, pageIds: Set<Long>, widgets: List<MathWidget>): NotePreviewGenerationResult {
            if (failures-- > 0) throw java.io.IOException("disk full")
            written += pageIds
            return NotePreviewGenerationResult.Empty
        }
    }

    /**
     * Review: the pages were marked saved before the write ran, so a failed write was never retried and a later
     * refresh reloaded the older version over the edit. A page counts as saved only once it is written.
     */
    @Test fun aFailedSaveLeavesThePageChangedAndTheNextSaveWritesIt() = runBlocking {
        val state = CanvasDocumentState()
        val page = PageContentData(pageId = 1L, pageIndex = 0)
        val empty = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = page)
        state.applyMaterialization(DocumentMaterialization(NoteManifest(1L, "main", 1L, listOf(page), emptyList(), 0), listOf(empty),
            mapOf(1L to DocumentPageState.Ready(empty, 0L, 1L))))
        val saves = Saves(failures = 1)
        val jobs = mutableListOf<Job>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        // As the canvas's persistence queue: a failure is logged, not rethrown.
        val controller = CanvasMathController(1L, CanvasMathState(), state, saves, { "main" },
            { _, block -> scope.launch { runCatching { block() } }.also(jobs::add) }, scope)
        state.addMathWidgets(listOf(MathWidget(id = 21L, bounds = RectF(0f, 0f, 100f, 100f), storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = page.pageId, pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex))))

        controller.persistMathWidgets()
        jobs.forEach { it.join() }
        assertEquals(emptyList<Set<Long>>(), saves.written)
        assertEquals(setOf(1L), state.changedMathPageIds())

        controller.persistMathWidgets()
        jobs.forEach { it.join() }
        assertEquals(listOf(setOf(1L)), saves.written)
        assertEquals(emptySet<Long>(), state.changedMathPageIds())
    }
}
