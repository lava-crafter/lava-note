package com.lavacrafter.notes.canvas

import android.graphics.RectF
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasDocumentStateTest {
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
