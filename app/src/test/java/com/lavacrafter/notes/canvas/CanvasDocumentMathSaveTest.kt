// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasDocumentMathSaveTest {
    @Test
    fun mathSaveTargetsOnlyChangedMaterializedPages() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        fun widget(id: Long, page: PageContentData) = MathWidget(
            id = id, label = "original", notePageId = page.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
        )
        val first = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, mathWidgets = listOf(widget(1L, pages[0])))
        val second = DocumentPageSnapshot(pageId = 2L, pageIndex = 1, mathWidgets = listOf(widget(2L, pages[1])))
        state.applyMaterialization(DocumentMaterialization(
            NoteManifest(1L, "main", 1L, pages, emptyList(), 0),
            listOf(first, second),
            listOf(first, second).associate { it.pageId to DocumentPageState.Ready(it, 0L, 1L) },
        ))
        assertTrue(state.changedMathPageIds().isEmpty())

        state.updateMathWidgetById(1L) { it.copy(label = "edited") }
        assertEquals(setOf(1L), state.changedMathPageIds())
        state.removeMathWidgetById(2L)
        assertEquals(setOf(1L, 2L), state.changedMathPageIds())

        val reloadedFirst = first.copy(mathWidgets = listOf(widget(1L, pages[0]).copy(label = "edited")))
        val reloadedSecond = second.copy(mathWidgets = emptyList())
        state.replaceMathWidgetsFromStorage(listOf(reloadedFirst.mathWidgets.single()), listOf(reloadedFirst, reloadedSecond))
        assertTrue(state.changedMathPageIds().isEmpty())
    }

    /** Review H4: a refresh from storage (another pane saved a math page) keeps this pane's unsaved math edits. */
    @Test
    fun aRefreshFromStorageKeepsPagesWithUnsavedMathEdits() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        fun widget(id: Long, page: PageContentData, label: String = "original") = MathWidget(
            id = id, label = label, notePageId = page.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
        )
        val first = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, mathWidgets = listOf(widget(1L, pages[0])))
        val second = DocumentPageSnapshot(pageId = 2L, pageIndex = 1, mathWidgets = listOf(widget(2L, pages[1])))
        state.applyMaterialization(DocumentMaterialization(
            NoteManifest(1L, "main", 1L, pages, emptyList(), 0),
            listOf(first, second),
            listOf(first, second).associate { it.pageId to DocumentPageState.Ready(it, 0L, 1L) },
        ))
        // Page 1 is being edited here (not saved yet); storage has new embeds for both pages.
        state.updateMathWidgetById(1L) { it.copy(label = "moving") }
        state.mergeMathWidgetsFromStorage(listOf(
            first.copy(mathWidgets = listOf(widget(1L, pages[0], "stored"))),
            second.copy(mathWidgets = listOf(widget(2L, pages[1], "refreshed"))),
        ))
        assertEquals(listOf("moving", "refreshed"), state.mathWidgets.sortedBy { it.id }.map { it.label })
        assertEquals(setOf(1L), state.changedMathPageIds())
    }
}
