// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.model.CanvasConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasViewportControllerRestingFitTest {
    @Test
    fun aTabWhoseDocumentIsReloadingKeepsItsViewport() {
        // The tab's viewport outlives its document: memory pressure in the background unloads the
        // document of an inactive tab, and reopening the tab reads it again with no pages yet.
        val pages = mutableListOf<PageContentData>()
        val state = fittedState()
        val controller = controller(state, pages)
        val onThirdPage = PreciseViewportPosition(1f, 0.0, PAGE_HEIGHT * 2.0 + 300.0)
        state.updateViewport(onThirdPage)

        controller.keepRestingViewportInDocument(
            isRealPageLayout = false,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )
        assertEquals(onThirdPage, state.preciseViewportPosition())

        pages += fivePages()
        controller.keepRestingViewportInDocument(
            isRealPageLayout = true,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )
        assertEquals(onThirdPage, state.preciseViewportPosition())
    }

    @Test
    fun aLoadedDocumentStillBoundsTheViewport() {
        val pages = fivePages().toMutableList()
        val state = fittedState()
        val controller = controller(state, pages)
        state.updateViewport(PreciseViewportPosition(1f, 0.0, 100_000.0))

        controller.keepRestingViewportInDocument(
            isRealPageLayout = true,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            toolbarHeightPx = TOOLBAR_HEIGHT,
            canvasTopGapPx = 0f,
        )

        assertEquals(PAGE_HEIGHT * 5.0 - VIEWPORT_HEIGHT, state.preciseViewportPosition().screenOriginDocumentY, 0.001)
    }

    private fun fivePages(): List<PageContentData> = (0 until 5).map { index ->
        PageContentData(
            pageId = index + 1L,
            pageIndex = index,
            pageSize = PageSizeData(width = PAGE_WIDTH, height = PAGE_HEIGHT),
        )
    }

    private fun fittedState(): CanvasUiState =
        CanvasUiState(initialSavedCanvasPageHeight = PAGE_HEIGHT).apply {
            savedCanvasWidth = PAGE_WIDTH
            toolbarBoundsPx = Rect(0f, 0f, VIEWPORT_WIDTH, TOOLBAR_HEIGHT)
            initialViewportSet = true
        }

    private fun controller(state: CanvasUiState, pages: List<PageContentData>): CanvasViewportController =
        CanvasViewportController(
            noteId = 1L,
            state = state,
            scope = CoroutineScope(Dispatchers.Unconfined),
            viewportScroller = NoOpViewportFlingScroller,
            defaultCanvasConfigProvider = { CanvasConfig() },
            canvasPageGapPxProvider = { 0f },
            pageContentsProvider = { pages.toList() },
            imageObjectsProvider = { emptyList() },
            mathWidgetsProvider = { emptyList() },
            layoutRevisionProvider = { 0 },
            strokePageCountProvider = { pages.size },
            noteDao = unusedNoteDao(),
            persistChanges = { _, _ -> Job().apply { complete() } },
            historyCanvasViewProvider = { null },
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            onViewportFlingFinished = {},
            awaitFrameNanos = { 0L },
        )

    private fun unusedNoteDao(): NoteDao =
        Proxy.newProxyInstance(NoteDao::class.java.classLoader, arrayOf(NoteDao::class.java)) { _, _, _ -> null } as NoteDao

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private object NoOpViewportFlingScroller : ViewportFlingScroller {
        override val currentX: Int = 0
        override val currentY: Int = 0
        override fun fling(
            startX: Int,
            startY: Int,
            velocityX: Int,
            velocityY: Int,
            minX: Int,
            maxX: Int,
            minY: Int,
            maxY: Int,
        ) = Unit
        override fun computeScrollOffset(): Boolean = false
        override fun forceFinished(finished: Boolean) = Unit
    }

    private companion object {
        const val PAGE_WIDTH = 1_000f
        const val PAGE_HEIGHT = 1_400f
        const val VIEWPORT_WIDTH = 1_000f
        const val VIEWPORT_HEIGHT = 1_000f
        const val TOOLBAR_HEIGHT = 100f
    }
}
