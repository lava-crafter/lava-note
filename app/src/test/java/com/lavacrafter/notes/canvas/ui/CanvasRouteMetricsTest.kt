// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasRouteMetricsTest {
    private val layout = PageLayout.build(
        pageContents = List(500) { index ->
            PageContentData(
                pageIndex = index,
                type = PageContentType.PDF,
                sourcePath = "pdf/a.pdf",
                sourcePageIndex = index,
                sourcePageWidth = 612f,
                sourcePageHeight = 792f,
            )
        },
        defaultPageWidthPx = 612f,
        defaultPageHeightPx = 792f,
        pageGapPx = 18f,
    )

    private fun viewportOf(state: CanvasUiState): RectF = CanvasRouteMetrics.viewportRect(
        viewportWidth = 2560f,
        viewportHeight = 1600f,
        screenOriginDocumentX = state.preciseScreenOriginDocumentX,
        screenOriginDocumentY = state.preciseScreenOriginDocumentY,
        viewportScale = state.scale,
    )

    @Test
    fun noPageIsVisibleBeforeTheViewportHasAScale() {
        val viewport = viewportOf(CanvasUiState(initialSavedCanvasPageHeight = null))

        assertTrue(viewport.isEmpty)
        assertEquals(0, layout.visiblePageSpecs(viewport).size)
        assertEquals(0, layout.pageSpecs.count { RectF.intersects(layout.pageRect(it), viewport) })
    }

    @Test
    fun onlyThePagesOnScreenAreVisibleOnceItHasOne() {
        val state = CanvasUiState(initialSavedCanvasPageHeight = null)
        state.updateViewport(scale = 2f, offsetX = 0f, offsetY = 0f)

        val viewport = viewportOf(state)

        assertEquals(RectF(0f, 0f, 1280f, 800f), viewport)
        assertEquals(listOf(0), layout.visiblePageSpecs(viewport).map { it.index })
    }
}
