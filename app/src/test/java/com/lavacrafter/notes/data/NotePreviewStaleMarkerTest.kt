// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasLoadResult
import com.lavacrafter.notes.canvas.MissingPreviewBackfillSession
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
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
    fun onlyStrokesOnTheFirstPageMarkThePreviewStale() = runBlocking {
        val branch = DEFAULT_NOTE_BRANCH_ID
        repository.addStandardPage(noteId, branch)
        val (first, second) = repository.loadPageContents(noteId, branch).sortedBy { it.pageIndex }
        /** Whether [write] marks the preview stale, starting without the mark. */
        suspend fun marks(write: suspend () -> Unit): Boolean {
            fileStore.previewStaleMarkerFile(noteId).delete()
            write()
            return newRepository().isPreviewStale(noteId)
        }

        assertFalse("added to the second page", marks { repository.saveStrokes(noteId, listOf(add(stroke(1, second)))) })
        assertTrue("added to the first page", marks { repository.saveStrokes(noteId, listOf(add(stroke(2, first)))) })
        assertFalse("removed from the second page", marks { repository.appendRemoveMany(noteId, branch, listOf(1)) })
        assertTrue("moved to the second page", marks { repository.saveStrokes(noteId, listOf(add(stroke(2, second)))) })
        assertFalse("cleared with nothing on the first page", marks { repository.appendClear(noteId, branch) })
        repository.saveStrokes(noteId, listOf(add(stroke(3, first))))
        assertTrue("removed from the first page", marks { repository.appendRemoveMany(noteId, branch, listOf(3)) })
        repository.saveStrokes(noteId, listOf(add(stroke(4, first))))
        assertTrue("cleared", marks { repository.appendClear(noteId, branch) })

        assertEquals(NotePreviewGenerationResult.Empty, repository.refreshPreview(noteId, branch))
        assertFalse(repository.isPreviewStale(noteId))
    }

    /** The note opens on its active branch, so that is the one its cover shows. */
    @Test
    fun aPreviewIsStaleUntilTheActiveBranchIsDrawn() = runBlocking {
        val main = DEFAULT_NOTE_BRANCH_ID
        repository.loadPageContents(noteId, main)
        repository.refreshPreview(noteId, main)
        assertFalse(repository.isPreviewStale(noteId))

        val other = repository.createEmptyNoteBranch(noteId, "Other").branchId
        assertTrue("another branch became the active one", repository.isPreviewStale(noteId))
        repository.refreshPreview(noteId, main)
        assertTrue("drawn from the branch that is not active", repository.isPreviewStale(noteId))
        repository.refreshPreview(noteId, other)
        assertFalse(repository.isPreviewStale(noteId))

        repository.setActiveNoteBranch(noteId, other)
        assertFalse("already the active one", repository.isPreviewStale(noteId))
        repository.setActiveNoteBranch(noteId, main)
        assertTrue(repository.isPreviewStale(noteId))
        repository.refreshPreview(noteId, main)
        assertFalse(repository.isPreviewStale(noteId))

        repository.refreshPreview(noteId, other)
        assertTrue("drawn from another branch with nothing changed", repository.isPreviewStale(noteId))
        repository.refreshPreview(noteId, main)
        repository.deleteNoteBranch(noteId, main)
        assertTrue("the active branch was deleted", repository.isPreviewStale(noteId))
    }

    /** What a version left behind that did not mark the preview stale for strokes. */
    @Test
    fun aPreviewOlderThanTheStrokesOfItsPageIsStaleUntilItIsRedrawn() = runBlocking {
        val page = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single()
        repository.saveStrokes(noteId, listOf(add(stroke(1, page))))
        fileStore.previewStaleMarkerFile(noteId).delete()
        val preview = fileStore.previewFile(noteId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }

        preview.setLastModified(System.currentTimeMillis() + 60_000)
        assertFalse("drawn after them", newRepository().isPreviewStale(noteId))

        preview.setLastModified(System.currentTimeMillis() - 60_000)
        val opened = newRepository()
        assertTrue(opened.isPreviewStale(noteId))
        assertTrue("the redraw may have been cut short", opened.isPreviewStale(noteId))
        opened.appendRemoveMany(noteId, DEFAULT_NOTE_BRANCH_ID, listOf(1))
        opened.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertFalse(opened.isPreviewStale(noteId))
    }

    private fun add(stroke: Stroke) = BranchNoteMutation(DEFAULT_NOTE_BRANCH_ID, OpType.ADD, stroke = stroke)

    /** Its ink is never built: that needs the device's library. */
    private fun stroke(id: Int, page: PageContentData) = Stroke(
        id = id,
        brush = Brush(color = 0xff000000.toInt(), size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        points = listOf(StrokePoint(1f, 2f, 1f, 1L), StrokePoint(3f, 4f, 1f, 2L)),
        pageIndex = page.pageIndex,
        pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    @Suppress("UNCHECKED_CAST", "DEPRECATION")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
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
