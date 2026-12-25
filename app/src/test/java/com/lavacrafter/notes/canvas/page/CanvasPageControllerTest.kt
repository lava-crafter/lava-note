// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.page

import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.viewport.AndroidViewportFlingScroller
import com.lavacrafter.notes.canvas.viewport.CanvasViewportController
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageOperationResult
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** With a page session, a page operation applies its result in place instead of reloading the note. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasPageControllerTest {
    private val pages = listOf(1L, 2L, 3L).mapIndexed { index, id -> PageContentData(pageId = id, pageIndex = index) }
    private val calls = mutableListOf<String>()
    private var nextResult: PageOperationResult? = null
    private val documentState = CanvasDocumentState()
    private var strokesUnsaved = false
    private var notSaved = 0

    /** Records calls; page operations return [nextResult], loadNote the original note. */
    private val source = Proxy.newProxyInstance(DocumentSource::class.java.classLoader, arrayOf(DocumentSource::class.java)) { _, method, _ ->
        calls += method.name
        when (method.name) {
            "addStandardPage", "movePage", "deletePage", "copyPage" -> nextResult
            "updatePageDefaults" -> Unit
            "loadNote" -> NoteLoadResult(strokes = emptyList(), pageContents = pages, pendingOperationCount = 0)
            // The note counter after a copy took image IDs 7 and 8.
            "imageObjectIdFloor" -> 9L
            else -> error("unexpected ${method.name}")
        }
    } as DocumentSource

    private fun controller(pageSessionActive: Boolean): CanvasPageController {
        val viewport = CanvasViewportController(
            noteId = 1L,
            state = CanvasUiState(initialSavedCanvasPageHeight = 1000f),
            scope = CoroutineScope(Dispatchers.Unconfined),
            viewportScroller = AndroidViewportFlingScroller(android.widget.OverScroller(RuntimeEnvironment.getApplication())),
            defaultCanvasConfigProvider = { CanvasConfig() },
            canvasPageGapPxProvider = { 0f },
            pageContentsProvider = { documentState.pageContents },
            imageObjectsProvider = { documentState.imageObjects },
            mathWidgetsProvider = { documentState.mathWidgets },
            layoutRevisionProvider = { documentState.layoutRevision },
            strokePageCountProvider = { 1 },
            noteDao = Proxy.newProxyInstance(NoteDao::class.java.classLoader, arrayOf(NoteDao::class.java)) { _, _, _ -> null } as NoteDao,
            persistChanges = { _, _ -> Job().apply { complete() } },
            historyCanvasViewProvider = { null },
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            onViewportFlingFinished = {},
        )
        return CanvasPageController(
            noteId = 1L,
            documentState = documentState,
            viewportController = viewport,
            contentRepository = source,
            currentBranchId = { "main" },
            persistChanges = { _, block ->
                if (strokesUnsaved) notSaved++ else runBlocking { block() }
                Job().apply { complete() }
            },
            persistDespiteUnsavedStrokes = { _, block -> runBlocking { block() }; Job().apply { complete() } },
            refreshPreview = {},
            pageSessionActive = { pageSessionActive },
        )
    }

    @Test
    fun unsavedStrokesHoldUpOnlyWhatCopiesOrMovesThem() {
        strokesUnsaved = true
        nextResult = PageOperationResult(pages.drop(1), 1L)
        val controller = controller(pageSessionActive = true)
        controller.copyPage(1L) {}
        controller.movePage(1L, 2) {}
        assertEquals(2, notSaved)
        assertEquals(emptyList<String>(), calls)

        controller.deletePage(1L) {}
        var defaultsShown = false
        controller.updatePageDefaults(com.lavacrafter.notes.data.NotePageDefaults()) { defaultsShown = true }
        assertEquals(listOf("deletePage", "updatePageDefaults"), calls)
        assertEquals(true, defaultsShown)
    }

    /** Every page loaded with one stroke (id = page), one image (10 x page) and one widget (100 x page). */
    private fun materializeAll() {
        val snapshots = pages.map { page ->
            DocumentPageSnapshot(
                pageIndex = page.pageIndex,
                pageId = page.pageId,
                pageContent = page,
                strokes = listOf(stroke(page.pageId.toInt(), page.pageId, page.pageIndex)),
                mathWidgets = listOf(widget(100L * page.pageId, page.pageId, page.pageIndex)),
                imageObjects = listOf(image(10L * page.pageId, page.pageId, page.pageIndex)),
            )
        }
        documentState.applyMaterialization(DocumentMaterialization(
            NoteManifest(1L, "main", 1L, pages, emptyList(), 0),
            snapshots,
            snapshots.associate { it.pageId to DocumentPageState.Ready(it, 0L, 1L) },
        ))
    }

    private fun reordered(vararg ids: Long) = ids.mapIndexed { index, id -> PageContentData(pageId = id, pageIndex = index) }

    private fun strokeIndexes() = documentState.snapshotCurrentStrokes().associate { it.pageId to it.pageIndex }
    private fun imageIndexes() = documentState.imageObjects.associate { it.pageId to it.pageIndex }
    private fun mathIndexes() = documentState.mathWidgets.associate { it.notePageId to it.pageIndex }

    @Test
    fun aMoveMovesLoadedContentToTheNewIndexesWithoutReloading() {
        materializeAll()
        nextResult = PageOperationResult(reordered(2L, 3L, 1L), affectedPageId = 1L)
        controller(pageSessionActive = true).movePage(1L, 2) {}

        assertEquals(listOf("movePage"), calls)
        assertEquals(reordered(2L, 3L, 1L), documentState.pageContents.toList())
        assertEquals(mapOf(2L to 0, 3L to 1, 1L to 2), strokeIndexes())
        assertEquals(mapOf(2L to 0, 3L to 1, 1L to 2), imageIndexes())
        assertEquals(
            mapOf<Long?, Int>(2L to 0, 3L to 1, 1L to 2).mapValues { notePageIndexToStoredMathPageIndex(it.value) },
            mathIndexes(),
        )
        assertEquals(setOf(1L, 2L, 3L), documentState.materializedPageIds())
        // Re-indexed math is not an edit: no page is saved for it.
        assertEquals(emptySet<Long>(), documentState.changedMathPageIds())
    }

    @Test
    fun aDeleteDropsThePagesContentWithoutReloading() {
        materializeAll()
        nextResult = PageOperationResult(reordered(1L, 3L), affectedPageId = 2L)
        controller(pageSessionActive = true).deletePage(2L) {}

        assertEquals(listOf("deletePage"), calls)
        assertEquals(mapOf(1L to 0, 3L to 1), strokeIndexes())
        assertEquals(mapOf(1L to 0, 3L to 1), imageIndexes())
        assertEquals(mapOf<Long?, Int>(1L to 1, 3L to 2), mathIndexes())
        assertEquals(setOf(1L, 3L), documentState.materializedPageIds())
        assertEquals(emptySet<Long>(), documentState.changedMathPageIds())
    }

    @Test
    fun anInsertAndACopyLeaveTheNewPageToThePageDemand() {
        materializeAll()
        nextResult = PageOperationResult(reordered(1L, 4L, 2L, 3L), affectedPageId = 4L)
        val pages = controller(pageSessionActive = true)
        pages.addStandardPage(1) {}
        nextResult = PageOperationResult(reordered(1L, 4L, 5L, 2L, 3L), affectedPageId = 5L)
        pages.copyPage(4L) {}

        assertEquals(listOf("addStandardPage", "copyPage", "imageObjectIdFloor"), calls)
        assertEquals(mapOf(1L to 0, 2L to 3, 3L to 4), strokeIndexes())
        assertEquals(setOf(1L, 2L, 3L), documentState.materializedPageIds())
        // The copied page is left to the page demand, so its images may never load here; the lasso starts past them.
        assertEquals(9L, documentState.imageObjectIdFloor)
    }

    @Test
    fun withoutAPageSessionTheNoteIsReloaded() {
        nextResult = PageOperationResult(reordered(2L, 3L, 1L), affectedPageId = 1L)
        controller(pageSessionActive = false).movePage(1L, 2) {}
        assertEquals(listOf("movePage", "loadNote"), calls)
    }

    private fun stroke(id: Int, pageId: Long, pageIndex: Int) = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        points = listOf(StrokePoint(1f, 2f, 1f, 1L)),
        pageIndex = pageIndex,
        pageId = pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    private fun image(id: Long, pageId: Long, pageIndex: Int) = ImageObjectData(
        id = id, pageIndex = pageIndex, pageId = pageId, sourcePath = "images/a.png",
        xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f,
    )

    /** As storage hands it over: bounds relative to the page. */
    private fun widget(id: Long, pageId: Long, pageIndex: Int) = MathWidget(
        id = id, bounds = RectF(0f, 0f, 10f, 10f), storageRole = MathWidgetStorageRole.NOTE_PAGE,
        notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(pageIndex),
        pagePlacement = MathPagePlacement(0f, 0f, RectF(0f, 0f, 10f, 10f)),
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        return (field.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    @Test
    fun aMoveGoesToTheGivenIndexAndIsRefusedWhileTheNoteCannotChange() {
        nextResult = PageOperationResult(pages, 1L)
        var blocked = true
        val actions = CanvasRoutePageActions(
            scope = CoroutineScope(Dispatchers.Unconfined),
            pageController = controller(pageSessionActive = true),
            notifyIfDocumentMutationBlocked = { blocked },
            clearPageMutationUi = {},
            onPageDefaultsChanged = {},
        )
        assertEquals(false, actions.movePage(1L, 0))
        assertEquals(emptyList<String>(), calls)
        blocked = false
        assertEquals(true, actions.movePage(1L, 0))
        assertEquals(listOf("movePage"), calls)
        assertEquals("ended", false, actions.inFlight)
    }
}
