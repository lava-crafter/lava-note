// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.DocumentSessionClosedException
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageStoreNeedsDegradedRecovery
import com.lavacrafter.notes.data.defaultNoteBranch
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [CanvasLoadController.pageSessionServedLastLoad] is what lets a page operation skip the reload.
 * A session that had closed when the note was loaded is still an object, but serves nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasLoadControllerTest {
    private val page = PageContentData(pageId = 1L, pageIndex = 0)
    private val manifest = NoteManifest(1L, "main", 1L, listOf(page), emptyList(), 0)
    private val calls = mutableListOf<String>()
    private val documentState = CanvasDocumentState()

    private val source = Proxy.newProxyInstance(DocumentSource::class.java.classLoader, arrayOf(DocumentSource::class.java)) { _, method, _ ->
        calls += method.name
        when (method.name) {
            "loadNote" -> NoteLoadResult(strokes = emptyList(), pageContents = listOf(page), pendingOperationCount = 0)
            "isPreviewStale" -> false
            else -> error("unexpected ${method.name}")
        }
    } as DocumentSource

    private fun session(closed: Boolean) =
        Proxy.newProxyInstance(DocumentSession::class.java.classLoader, arrayOf(DocumentSession::class.java)) { _, method, _ ->
            when (method.name) {
                "manifest" -> if (closed) throw DocumentSessionClosedException() else manifest
                "updateDemand" -> {
                    val snapshot = DocumentPageSnapshot(pageIndex = 0, pageId = page.pageId, pageContent = page)
                    DocumentMaterialization(manifest, listOf(snapshot), mapOf(page.pageId to DocumentPageState.Ready(snapshot, 0L, 1L)))
                }
                else -> error("unexpected ${method.name}")
            }
        } as DocumentSession

    private fun controller(session: DocumentSession?, branchId: () -> String = { "main" }) = CanvasLoadController(
        noteId = 1L,
        noteDao = Proxy.newProxyInstance(NoteDao::class.java.classLoader, arrayOf(NoteDao::class.java)) { _, _, _ -> null } as NoteDao,
        contentRepository = source,
        documentState = documentState,
        historyController = CanvasHistoryController(documentState.drawingData, documentState.imageObjects, documentState.mathWidgets),
        historyRedrawScheduler = NoOpHistoryRedrawScheduler,
        selectionController = SelectionController(),
        strokeSelectionState = StrokeSelectionState(),
        persistenceController = CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = source,
            onPreviewPathUpdated = {},
            currentBranchId = { "main" },
            currentActiveStrokeId = { null },
            snapshotCurrentStrokes = { emptyList() },
        ),
        currentBranchId = branchId,
        historyCanvasViewProvider = { null },
        documentSession = session,
    )

    @Test
    fun aLoadThroughThePageSessionCounts() = runBlocking {
        val controller = controller(session(closed = false))
        assertFalse("nothing is loaded yet", controller.pageSessionServedLastLoad)
        assertTrue(controller.loadNote().contentLoaded)
        assertTrue(controller.pageSessionServedLastLoad)
        assertFalse("loadNote" in calls)
    }

    @Test
    fun aLoadThatFellBackFromAClosedSessionDoesNot() = runBlocking {
        val controller = controller(session(closed = true))
        assertTrue(controller.loadNote().contentLoaded)
        assertFalse(controller.pageSessionServedLastLoad)
        assertTrue("loadNote" in calls)
        assertEquals(listOf(page), documentState.pageContents.toList())
    }

    @Test
    fun aLoadWithoutASessionDoesNot() = runBlocking {
        val controller = controller(null)
        assertTrue(controller.loadNote().contentLoaded)
        assertFalse(controller.pageSessionServedLastLoad)
    }

    /** The recovery works on the branch the document state names. */
    @Test
    fun aBranchWhosePageListIsUnreadableStaysTheActiveOne() = runBlocking {
        val feature = NoteBranchMeta("feature", "Feature", 1L, 1L)
        documentState.applyLoadResult(
            NoteLoadResult(
                strokes = emptyList(), noteBranches = listOf(defaultNoteBranch(), feature),
                activeNoteBranchId = "feature", pendingOperationCount = 0,
            ),
        )
        val unreadable = Proxy.newProxyInstance(DocumentSession::class.java.classLoader, arrayOf(DocumentSession::class.java)) { _, _, _ ->
            throw PageStoreNeedsDegradedRecovery(File("manifest.bin"), "unreadable")
        } as DocumentSession

        val result = controller(unreadable) { documentState.activeNoteBranchId }.loadNote()

        assertTrue(result.pageListUnreadable)
        assertEquals("feature", documentState.activeNoteBranchId)
        assertEquals(listOf("main", "feature"), documentState.noteBranches.map { it.branchId })
    }

    @Test
    fun aPageThatFailsOnAnUnreadablePageListAsksForTheRecovery() {
        fun materialization(vararg states: DocumentPageState) =
            DocumentMaterialization(manifest, emptyList(), states.withIndex().associate { (index, state) -> index.toLong() to state })
        val unreadable = PageStoreNeedsDegradedRecovery(File("manifest.bin"), "unreadable")

        assertTrue(materialization(DocumentPageState.Failed(RuntimeException("wrapped", unreadable), 1L)).needsPageListRecovery())
        assertFalse(materialization(DocumentPageState.Failed(java.io.IOException("read error"), 1L)).needsPageListRecovery())
        assertFalse(materialization(DocumentPageState.Unloaded).needsPageListRecovery())
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }
}
