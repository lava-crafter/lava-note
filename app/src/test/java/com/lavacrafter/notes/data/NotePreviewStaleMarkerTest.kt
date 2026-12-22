// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.canvas.CanvasLoadResult
import com.lavacrafter.notes.canvas.MissingPreviewBackfillSession
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NotePreviewStaleMarkerTest {
    private lateinit var context: Context
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private var noteId = 0L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        repository = newRepository()
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        initializeTestNote(fileStore, noteId)
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun cancelledPreviewIsRegeneratedAfterAProcessRestart() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val oldPreview = fileStore.previewFile(noteId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        saveMathContent()

        val cancelled = runCatching {
            withContext(Job().apply { cancel() }) { repository.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID) }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertTrue("old preview untouched", oldPreview.exists())

        val restarted = newRepository()
        assertTrue(restarted.isPreviewStale(noteId))
        assertTrue(MissingPreviewBackfillSession().shouldRefresh(DEFAULT_NOTE_BRANCH_ID, loadResult(stale = true)))

        assertEquals(NotePreviewGenerationResult.Empty, restarted.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID))

        assertFalse("thumbnail follows the saved content", oldPreview.exists())
        assertFalse(restarted.isPreviewStale(noteId))
    }

    @Test
    fun completedPreviewNeedsNoFurtherGeneration() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertFalse("nothing saved yet", repository.isPreviewStale(noteId))

        saveMathContent()
        assertTrue(repository.isPreviewStale(noteId))
        repository.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID)

        val stale = newRepository().isPreviewStale(noteId)
        assertFalse(stale)
        assertFalse(MissingPreviewBackfillSession().shouldRefresh(DEFAULT_NOTE_BRANCH_ID, loadResult(stale)))
    }

    @Test
    fun aSaveAfterTheLastPreviewMarksItStaleAgain() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        saveMathContent()
        repository.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID)

        saveMathContent(widgetId = 82L)

        assertTrue(repository.isPreviewStale(noteId))
    }

    @Test
    fun aViewportOnlySaveDoesNotMarkThePreviewStale() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        saveMathContent()
        repository.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID)
        val page = repository.ensureDefaultMathWorkspacePage(noteId)
        val stored = repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId)

        repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, stored)

        assertFalse(repository.isPreviewStale(noteId))
    }

    @Test
    fun onlyAnImageChangeOnTheFirstPageMarksThePreviewStale() = runBlocking {
        val branch = DEFAULT_NOTE_BRANCH_ID
        repository.addStandardPage(noteId, branch)
        val (first, second) = repository.loadPageContents(noteId, branch).sortedBy { it.pageIndex }
        repository.refreshPreview(noteId, branch)
        fun image(page: PageContentData, x: Float) = ImageObjectData(id = page.pageId, pageIndex = page.pageIndex,
            pageId = page.pageId, sourcePath = "images/a.png", xOnPage = x, yOnPage = 0f, width = 10f, height = 10f)
        val pages = setOf(first.pageId, second.pageId)

        repository.saveImageObjectsForPages(noteId, branch, pages, listOf(image(second, 0f)))
        assertFalse("the second page is not in the preview", repository.isPreviewStale(noteId))

        repository.saveImageObjectsForPages(noteId, branch, pages, listOf(image(first, 0f), image(second, 0f)))
        assertTrue(repository.isPreviewStale(noteId))
        assertTrue(repository.refreshPreview(noteId, branch) is NotePreviewGenerationResult.Generated)
        assertFalse(repository.isPreviewStale(noteId))

        repository.saveImageObjectsForPages(noteId, branch, pages, listOf(image(first, 0f), image(second, 0f)))
        assertFalse("nothing changed", repository.isPreviewStale(noteId))
        repository.saveImageObjectsForPages(noteId, branch, pages, listOf(image(second, 0f)))
        assertTrue("the image was removed", repository.isPreviewStale(noteId))
    }

    @Test
    fun deletingTheNoteRemovesTheMarker() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        saveMathContent()

        repository.deleteNoteFiles(noteId)

        assertFalse(repository.isPreviewStale(noteId))
    }

    private suspend fun saveMathContent(widgetId: Long = 81L) {
        val page = repository.ensureDefaultMathWorkspacePage(noteId)
        repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId,
            listOf(MathWidget(id = widgetId, pageIndex = 0, storageRole = MathWidgetStorageRole.WORKSPACE)))
    }

    private fun newRepository() = NoteContentRepository(context, StrokeManager())

    private fun loadResult(stale: Boolean) = CanvasLoadResult(
        savedCanvasWidth = null,
        savedCanvasHeight = null,
        savedCanvasPageHeight = null,
        pendingOperationCount = 0,
        previewMissing = false,
        previewStale = stale,
        contentLoaded = true,
    )
}
