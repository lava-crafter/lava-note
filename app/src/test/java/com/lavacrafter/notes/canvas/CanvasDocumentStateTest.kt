package com.lavacrafter.notes.canvas

import android.graphics.RectF
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasDocumentStateTest {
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
