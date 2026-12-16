// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasDocumentStateTest {
    @Test
    fun lassoImageIdsStartPastTheNoteCounterNotJustTheLoadedPages() {
        val state = CanvasDocumentState()
        // Only page 1 is loaded; an unloaded page holds image 9, so the note counter is 10.
        state.imageObjects += ImageObjectData(id = 3L, pageIndex = 0, pageId = 1L, sourcePath = "images/a.png", xOnPage = 0f, yOnPage = 0f, width = 1f, height = 1f)
        assertEquals("without a counter, the loaded maximum", 4L, state.allocateImageObjectId())

        state.imageObjectIdFloor = 10L
        assertEquals(10L, state.allocateImageObjectId())
        assertEquals(11L, state.allocateImageObjectId())
        // An imported image above the floor moves the next ID past it.
        state.imageObjects += ImageObjectData(id = 20L, pageIndex = 0, pageId = 1L, sourcePath = "images/b.png", xOnPage = 0f, yOnPage = 0f, width = 1f, height = 1f)
        assertEquals(21L, state.allocateImageObjectId())
    }

    @Test
    fun theImageIdFloorIsOnlyRaised() {
        val state = CanvasDocumentState()
        state.raiseImageObjectIdFloor(10L)
        assertEquals(10L, state.allocateImageObjectId())
        // Reloading a kept document reads a counter that has not seen ID 10 saved yet.
        state.raiseImageObjectIdFloor(10L)
        state.raiseImageObjectIdFloor(4L)
        assertEquals(11L, state.allocateImageObjectId())
        // A page copy took 30 and 31 from the counter while that page is not loaded here.
        state.raiseImageObjectIdFloor(32L)
        assertEquals(32L, state.allocateImageObjectId())
    }

    @Test
    fun aFailedManifestMakesUnloadedPagesUnreadableAndNoPageWritableUntilADemandSucceeds() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        val manifest = NoteManifest(1L, "main", 1L, pages, emptyList(), 0)
        val first = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = pages[0])
        state.applyMaterialization(DocumentMaterialization(manifest, listOf(first), mapOf(1L to DocumentPageState.Ready(first, 0L, 1L))))

        state.markManifestUnreadable(setOf(1L, 2L))
        assertEquals(setOf(2L), state.failedPageIds)
        // The loaded page keeps its content without a placeholder, but nothing could save its ink.
        assertFalse(state.isPageWritable(1L))
        assertFalse(state.isPageWritable(2L))

        val second = DocumentPageSnapshot(pageId = 2L, pageIndex = 1, pageContent = pages[1])
        state.applyMaterialization(DocumentMaterialization(
            manifest,
            listOf(first, second),
            mapOf(1L to DocumentPageState.Ready(first, 0L, 1L), 2L to DocumentPageState.Ready(second, 0L, 1L)),
        ))
        assertEquals(emptySet<Long>(), state.failedPageIds)
        assertTrue(state.isPageWritable(1L))
        assertTrue(state.isPageWritable(2L))
    }

    @Test
    fun stalePageDemandCannotOverwriteStrokeCommittedDuringPageLoad() {
        val state = CanvasDocumentState()
        val page = PageContentData(pageId = 1L, pageIndex = 0)
        val manifest = NoteManifest(1L, "main", 1L, listOf(page), emptyList(), 0)
        val emptyPage = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = page)
        fun materialization(revision: Long, snapshot: DocumentPageSnapshot) = DocumentMaterialization(
            manifest.copy(revision = revision),
            listOf(snapshot),
            mapOf(1L to DocumentPageState.Ready(snapshot, 0L, revision)),
        )
        assertTrue(state.applyMaterialization(materialization(1L, emptyPage)))

        val revisionAtLoadStart = state.sceneContentRevision
        val stroke = Stroke(
            id = 7,
            brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            pageIndex = 0,
            pageId = 1L,
        )
        synchronized(state.drawingData.lock) { state.drawingData.strokes.add(stroke) }

        // The old read finishes after the commit. A no-op return would lose the retry signal.
        assertNull(state.applyMaterializationIfCurrent(materialization(2L, emptyPage), revisionAtLoadStart))
        assertEquals(listOf(stroke), state.drawingData.strokes.toList())
        assertEquals(setOf(1L), state.materializedPageIds())

        val refreshed = materialization(2L, emptyPage.copy(strokes = listOf(stroke)))
        assertFalse(state.applyMaterializationIfCurrent(refreshed, state.sceneContentRevision)!!)
        assertSame(stroke, state.drawingData.strokes.single())

        // A later, genuinely current page change must still be applied normally.
        assertTrue(state.applyMaterializationIfCurrent(materialization(3L, emptyPage), state.sceneContentRevision)!!)
        assertTrue(state.drawingData.strokes.isEmpty())
    }

    @Test
    fun exportUsesLiveMaterializedPageInsteadOfCachedReadySnapshot() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        val oldStroke = Stroke(
            id = 1,
            brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            pageIndex = 0,
            pageId = 1L,
        )
        val ready = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = pages[0], strokes = listOf(oldStroke))
        state.applyMaterialization(DocumentMaterialization(
            NoteManifest(1L, "main", 1L, pages, emptyList(), 0),
            listOf(ready),
            mapOf(1L to DocumentPageState.Ready(ready, 0L, 1L)),
        ))
        val editedStroke = oldStroke.copy(id = 9)
        synchronized(state.drawingData.lock) { state.drawingData.strokes.replaceAll(listOf(editedStroke)) }
        val widget = MathWidget(
            id = 11L, pageIndex = notePageIndexToStoredMathPageIndex(0), notePageId = 1L,
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
        )
        val image = image(12L).copy(pageId = 1L)
        state.mathWidgets.add(widget)
        state.imageObjects.add(image)

        val snapshots = state.materializedPagesForExport()
        assertEquals(setOf(1L), snapshots.keys)
        assertEquals(listOf(9), snapshots.getValue(1L).strokes.map { it.id })
        assertEquals(listOf(11L), snapshots.getValue(1L).mathWidgets.map { it.id })
        assertEquals(listOf(image), snapshots.getValue(1L).imageObjects)
        assertEquals(listOf(1), ready.strokes.map { it.id })
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    @Test
    fun reReadAfterALocalEditKeepsTheLiveInstancesOfUnchangedStrokes() {
        // The page is re-read from storage after a lasso edit was saved; the edited stroke comes back as a new
        // object with the same stored content. Replacing the live one would evict every HIGH history tile.
        val state = CanvasDocumentState()
        val page = PageContentData(pageId = 1L, pageIndex = 0)
        fun stroke(id: Int, x: Float) = Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            points = listOf(com.lavacrafter.notes.manager.StrokePoint(x, 1f, 1f, 0L)),
            pageIndex = 0,
            pageId = 1L,
        )
        fun materialization(revision: Long, vararg strokes: Stroke): DocumentMaterialization {
            val snapshot = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = page, strokes = strokes.toList())
            return DocumentMaterialization(
                NoteManifest(1L, "main", revision, listOf(page), emptyList(), 0),
                listOf(snapshot),
                mapOf(1L to DocumentPageState.Ready(snapshot, 0L, 1L)),
            )
        }
        val kept = stroke(1, 10f)
        state.applyMaterialization(materialization(1L, kept, stroke(2, 20f)))
        val moved = stroke(2, 80f)
        synchronized(state.drawingData.lock) {
            state.drawingData.strokes.removeAt(1)
            state.drawingData.strokes.add(moved)
        }
        val contentRevision = state.drawingData.contentRevision

        state.applyMaterialization(materialization(2L, kept, moved.copy(inkStroke = allocateWithoutConstructor(InkStroke::class.java))))

        assertEquals("unchanged content must not count as a change", contentRevision, state.drawingData.contentRevision)
        assertSame(kept, state.drawingData.strokes[0])
        assertSame(moved, state.drawingData.strokes[1])

        // Storage rounds coordinates to 0.01: a live stroke with full precision is still the same saved stroke.
        val precise = stroke(3, 33.3337f)
        synchronized(state.drawingData.lock) { state.drawingData.strokes.add(precise) }
        val beforeRounded = state.drawingData.contentRevision
        state.applyMaterialization(materialization(4L, kept, moved, stroke(3, 33.33f)))
        assertEquals(beforeRounded, state.drawingData.contentRevision)
        assertSame(precise, state.drawingData.strokes[2])

        // Two live samples that round to one stored sample come back as a single point (the re-read sanitizes
        // repeats away), so a lasso shrink that packs points closer than 0.01 is still the same saved stroke.
        fun pt(x: Float, t: Long) = com.lavacrafter.notes.manager.StrokePoint(x, 1f, 1f, t)
        val packed = stroke(4, 0f).copy(points = listOf(pt(50.001f, 5L), pt(50.003f, 5L), pt(60f, 9L)))
        synchronized(state.drawingData.lock) { state.drawingData.strokes.add(packed) }
        val beforePacked = state.drawingData.contentRevision
        state.applyMaterialization(
            materialization(6L, kept, moved, stroke(3, 33.33f), stroke(4, 0f).copy(points = listOf(pt(50f, 5L), pt(60f, 9L)))),
        )
        assertEquals(beforePacked, state.drawingData.contentRevision)
        assertSame(packed, state.drawingData.strokes[3])

        // Different stored content still replaces the live stroke.
        val beforeChange = state.drawingData.contentRevision
        val elsewhere = stroke(2, 120f)
        state.applyMaterialization(materialization(7L, kept, elsewhere, stroke(3, 33.33f), packed))
        assertTrue(state.drawingData.contentRevision > beforeChange)
        assertSame(elsewhere, state.drawingData.strokes[1])
    }

    @Test
    fun reReadAfterAStrokeOnAnEarlierPageIsNotAContentChange() {
        // Live strokes are in writing order across pages; a re-read delivers them page by page.
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        fun stroke(id: Int, pageIndex: Int) = Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            points = listOf(com.lavacrafter.notes.manager.StrokePoint(id.toFloat(), 1f, 1f, 0L)),
            pageIndex = pageIndex,
            pageId = pageIndex + 1L,
        )
        fun materialization(revision: Long, first: List<Stroke>, second: List<Stroke>): DocumentMaterialization {
            val ready = listOf(first, second).mapIndexed { index, strokes ->
                DocumentPageSnapshot(pageId = index + 1L, pageIndex = index, pageContent = pages[index], strokes = strokes)
            }
            return DocumentMaterialization(
                NoteManifest(1L, "main", revision, pages, emptyList(), 0),
                ready,
                ready.associate { it.pageId to DocumentPageState.Ready(it, 0L, revision) },
            )
        }
        val onFirst = stroke(1, 0)
        val onSecond = stroke(2, 1)
        state.applyMaterialization(materialization(1L, listOf(onFirst), listOf(onSecond)))
        val written = stroke(3, 0)
        synchronized(state.drawingData.lock) { state.drawingData.strokes.add(written) }
        val contentRevision = state.drawingData.contentRevision

        assertFalse(state.applyMaterialization(materialization(2L, listOf(onFirst, written), listOf(onSecond))))
        assertEquals(contentRevision, state.drawingData.contentRevision)
        assertEquals(listOf(1, 2, 3), state.drawingData.strokes.map(Stroke::id))

        // The order inside a page is what is drawn on top, so a change there is still applied.
        assertTrue(state.applyMaterialization(materialization(3L, listOf(written, onFirst), listOf(onSecond))))
        assertEquals(listOf(3, 1, 2), state.drawingData.strokes.map(Stroke::id))
    }

    @Test
    fun repeatedDemandForSamePagesDoesNotInvalidateContentOrHistory() {
        val state = CanvasDocumentState()
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1))
        val manifest = NoteManifest(1L, "main", 1L, pages, emptyList(), 0)
        val first = DocumentPageSnapshot(pageId = 1L, pageIndex = 0, pageContent = pages[0])
        val second = DocumentPageSnapshot(pageId = 2L, pageIndex = 1, pageContent = pages[1])
        fun materialization(ready: List<DocumentPageSnapshot>) = DocumentMaterialization(
            manifest, ready, ready.associate { it.pageId to DocumentPageState.Ready(it, 0L, 1L) },
        )

        assertTrue(state.applyMaterialization(materialization(listOf(first))))
        val revision = state.sceneContentRevision
        assertEquals(pages, state.pageContents.toList())
        assertEquals(emptyList<Any>(), state.drawingData.strokes.toList())
        assertEquals(setOf(1L), state.materializedPageIds())
        assertFalse(state.applyMaterialization(materialization(listOf(first))))
        assertEquals(revision, state.sceneContentRevision)
        repeat(50) { assertFalse(state.applyMaterialization(materialization(listOf(first)))) }
        assertTrue(state.applyMaterialization(materialization(listOf(first, second))))
        assertTrue(state.sceneContentRevision > revision)
        assertEquals(setOf(1L, 2L), state.materializedPageIds())
    }

    @Test
    fun materializedEmbedsAddedAfterInkKeepResolvedWorkspacePointsWithoutWorkspaceWidgetsInPageShard() {
        val state = CanvasDocumentState()
        val page = PageContentData(pageId = 7L, pageIndex = 0)
        val stroke = Stroke(
            id = 8,
            brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            pageIndex = 0,
            pageId = page.pageId,
        )
        val manifest = NoteManifest(1L, "main", 1L, listOf(page), emptyList(), 0)
        fun materialization(snapshot: DocumentPageSnapshot) = DocumentMaterialization(
            manifest,
            listOf(snapshot),
            mapOf(page.pageId to DocumentPageState.Ready(snapshot, 0L, 1L)),
        )
        val withInk = DocumentPageSnapshot(pageId = page.pageId, pageIndex = 0, pageContent = page, strokes = listOf(stroke))
        state.applyMaterialization(materialization(withInk))
        val sourcePoints = listOf(GeoObject.Point(1.0, 2.0), GeoObject.Point(5.0, 6.0))
        val embeds = listOf(11L, 12L).map { id ->
            MathWidget(
                id = id,
                bounds = RectF((id - 11) * 200f, 0f, (id - 11) * 200f + 100f, 100f),
                geoObjects = sourcePoints,
                storageRole = MathWidgetStorageRole.EMBED,
                interactionMode = MathWidgetInteractionMode.EMBED,
                workspaceId = 1L,
                workspacePageId = 1L,
                notePageId = page.pageId,
                pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
            )
        }
        state.applyMaterialization(materialization(withInk.copy(mathWidgets = embeds)))

        assertEquals(listOf(stroke), state.snapshotCurrentStrokes())
        assertEquals(listOf(11L, 12L), state.currentMathPageWidgets(page.pageIndex).map { it.id })
        assertEquals(listOf(11L, 12L), state.currentMainNoteMathWidgets().map { it.id })
        assertTrue(state.currentMainNoteMathWidgets().all { it.geoObjects == sourcePoints && !it.embedSourceMissing })
    }

    @Test
    fun sceneContentRevisionAdvancesForPageImageMathLayoutAndBranchMutations() {
        val state = CanvasDocumentState()

        assertRevisionAdvances(state) { state.pageContents.add(PageContentData(pageId = 1L)) }
        assertRevisionAdvances(state) { state.pageContents[0] = PageContentData(pageId = 1L, updatedAt = 2L) }
        assertRevisionAdvances(state) { state.imageObjects.add(image(1L)) }
        assertRevisionAdvances(state) { state.imageObjects.removeAll { it.id == 1L } }
        assertRevisionAdvances(state) { state.mathWidgets.add(MathWidget(id = 1L, bounds = RectF(0f, 0f, 10f, 10f))) }
        assertRevisionAdvances(state) { state.bumpLayoutRevision() }
        assertRevisionAdvances(state) {
            state.applyNoteBranchContent(NoteBranchContent(branchId = "branch-2"), branches = emptyList())
        }
    }

    private fun assertRevisionAdvances(state: CanvasDocumentState, mutation: () -> Unit) {
        val before = state.sceneContentRevision
        mutation()
        assertTrue("revision did not advance from $before", state.sceneContentRevision > before)
    }

    private fun image(id: Long) = ImageObjectData(
        id = id,
        pageIndex = 0,
        sourcePath = "images/$id.png",
        xOnPage = 0f,
        yOnPage = 0f,
        width = 10f,
        height = 10f,
    )
}
