// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.RectF
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.boundsOnPageOrNull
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
    /** Storage hands math over with bounds relative to the page. */
    private val storedOnPage = MathPagePlacement(0f, 0f, RectF())

    @Test
    fun mathSaveTargetsOnlyChangedMaterializedPages() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        fun widget(id: Long, page: PageContentData) = MathWidget(
            id = id, label = "original", notePageId = page.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            pagePlacement = storedOnPage,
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

    /** A refresh from storage (another pane saved a math page) keeps this pane's unsaved math edits. */
    @Test
    fun aRefreshFromStorageKeepsPagesWithUnsavedMathEdits() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        fun widget(id: Long, page: PageContentData, label: String = "original") = MathWidget(
            id = id, label = label, notePageId = page.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            pagePlacement = storedOnPage,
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

    private fun embedStoredOnPage(id: Long, page: PageContentData, boundsOnPage: RectF) = MathWidget(
        id = id, bounds = RectF(boundsOnPage), notePageId = page.pageId,
        pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
        interactionMode = MathWidgetInteractionMode.EMBED, storageRole = MathWidgetStorageRole.EMBED,
        pagePlacement = MathPagePlacement(0f, 0f, RectF(boundsOnPage)),
    )

    private fun CanvasDocumentState.materialize(pages: List<PageContentData>, vararg snapshots: DocumentPageSnapshot) {
        applyMaterialization(DocumentMaterialization(
            NoteManifest(1L, "main", 1L, pages, emptyList(), 0),
            snapshots.toList(),
            snapshots.associate { it.pageId to DocumentPageState.Ready(it, 0L, 1L) },
        ))
    }

    /** The reported bug: a wider PDF page widens the document and re-centers the page; the embed goes with it. */
    @Test
    fun anEmbedStaysOnItsPageWhenAWiderPageCentersIt() {
        val state = CanvasDocumentState().apply { pageGapPx = 18f }
        val page = PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f))
        val embed = embedStoredOnPage(10L, page, RectF(100f, 200f, 300f, 350f))
        state.materialize(listOf(page), DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = page, mathWidgets = listOf(embed)))
        assertEquals(RectF(100f, 200f, 300f, 350f), state.mathWidgets.single().bounds)

        // A landscape PDF page appended after it, as the add-page path applies it.
        state.pageContents.add(PageContentData(pageId = 2L, pageIndex = 1, pageKind = NotePageKind.PDF, pageSize = PageSizeData(1123f, 794f)))
        state.bumpLayoutRevision("add-page")

        val shift = (1123f - 794f) / 2f
        assertEquals(RectF(100f + shift, 200f, 300f + shift, 350f), state.mathWidgets.single().bounds)
        assertTrue("moving with its page is not an edit", state.changedMathPageIds().isEmpty())
        assertEquals(0, state.mathBoundsMigrationRequests)
    }

    @Test
    fun anEmbedStaysOnItsPageWhenAPageIsInsertedBeforeIt() {
        val state = CanvasDocumentState().apply { pageGapPx = 18f }
        val page = PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f))
        val embed = embedStoredOnPage(10L, page, RectF(100f, 200f, 300f, 350f))
        state.materialize(listOf(page), DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = page, mathWidgets = listOf(embed)))

        val inserted = PageContentData(pageId = 2L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f))
        state.applyPageOperation(listOf(inserted, page.copy(pageIndex = 1)), removedPageId = null)

        assertEquals(RectF(100f, 200f + 1123f + 18f, 300f, 350f + 1123f + 18f), state.mathWidgets.single().bounds)
        assertTrue(state.changedMathPageIds().isEmpty())
    }

    @Test
    fun mathSavedInDocumentCoordinatesIsKeptInPlaceAndWrittenAgainRelativeToItsPage() {
        val state = CanvasDocumentState().apply { pageGapPx = 18f }
        val pages = listOf(
            PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f)),
            PageContentData(pageId = 2L, pageIndex = 1, pageSize = PageSizeData(794f, 1123f)),
        )
        // An older version saved the embed on page 2 in document coordinates.
        val legacy = embedStoredOnPage(10L, pages[1], RectF(100f, 1341f, 300f, 1491f)).copy(pagePlacement = null)
        state.materialize(pages, DocumentPageSnapshot(pageId = 2L, pageIndex = 1, pageContent = pages[1], mathWidgets = listOf(legacy)))

        assertEquals(RectF(100f, 1341f, 300f, 1491f), state.mathWidgets.single().bounds)
        assertEquals(1, state.mathBoundsMigrationRequests)
        assertEquals("written again, relative to its page", setOf(2L), state.changedMathPageIds())
        val written = state.mathWidgets.single().toSnapshot()
        assertTrue(written.boundsOnPage)
        assertEquals(1341f - 1123f - 18f, written.bounds.top)

        state.recordMathPersisted(setOf(2L), state.mathWidgets.toList())
        assertTrue(state.changedMathPageIds().isEmpty())
    }

    @Test
    fun aPastedWidgetIsTiedToThePageItWasPastedOn() {
        val state = CanvasDocumentState().apply { pageGapPx = 18f }
        val pages = listOf(
            PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f)),
            PageContentData(pageId = 2L, pageIndex = 1, pageSize = PageSizeData(794f, 1123f)),
        )
        state.materialize(pages,
            DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = pages[0]),
            DocumentPageSnapshot(pageId = 2L, pageIndex = 1, pageContent = pages[1]))
        // A paste adds document bounds straight to the list, without a layout change.
        state.mathWidgets.add(embedStoredOnPage(10L, pages[1], RectF(100f, 1341f, 300f, 1491f)).copy(pagePlacement = null))

        state.placeMathWidgets()

        assertEquals(RectF(100f, 1341f, 300f, 1491f), state.mathWidgets.single().bounds)
        assertEquals(RectF(100f, 200f, 300f, 350f), state.mathWidgets.single().boundsOnPageOrNull())
    }

    @Test
    fun mathRemovedAfterASaveIsStillReportedAsAChangedPage() {
        val state = CanvasDocumentState()
        val page = PageContentData(pageId = 1L, pageIndex = 0)
        val manifest = NoteManifest(1L, "main", 1L, listOf(page), emptyList(), 0)
        val empty = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = page)
        state.applyMaterialization(DocumentMaterialization(manifest, listOf(empty), mapOf(1L to DocumentPageState.Ready(empty, 0L, 1L))))
        val widget = MathWidget(id = 21L, bounds = RectF(0f, 0f, 100f, 100f), storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = page.pageId, pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex))

        state.addMathWidgets(listOf(widget))
        assertEquals(setOf(1L), state.changedMathPageIds())
        state.recordMathPersisted(state.changedMathPageIds(), state.mathWidgets.toList())
        assertEquals(emptySet<Long>(), state.changedMathPageIds())

        // Undo of the add (or a redone deletion): back to the loaded state, but the page on disk has the widget.
        assertTrue(state.removeMathWidgetById(widget.id))
        assertEquals(setOf(1L), state.changedMathPageIds())
        state.recordMathPersisted(setOf(1L), state.mathWidgets.toList())
        assertEquals(emptySet<Long>(), state.changedMathPageIds())
    }
}
