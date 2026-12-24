// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Pages read for their thumbnails, next to an open canvas. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoredPageReadTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private var noteId = 0L
    private lateinit var pages: List<PageContentData>

    @Before
    fun setUp() = runBlocking {
        repository = NoteContentRepository(RuntimeEnvironment.getApplication(), StrokeManager())
        fileStore = NoteContentFileStore(RuntimeEnvironment.getApplication())
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        initializeTestNote(fileStore, noteId)
        repository.addStandardPage(noteId, branch)
        pages = repository.loadPageContents(noteId, branch)
        assertEquals(2, pages.size)
    }

    @After
    fun tearDown() {
        NoteLockProbe.observer = null
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun readingAPageHoldsTheLockAsAReaderAndLeavesTheSessionsManifest() = runBlocking {
        val session = repository.openDocumentSession(noteId, branch)
        try {
            session.updateDemand(DocumentPageDemand("pane", setOf(pages[0].pageId), motion = DocumentViewportMotion.PowerSaver))
            val holds: MutableList<NoteLockHold> = Collections.synchronizedList(mutableListOf())
            NoteLockProbe.observer = NoteLockObserver(holds::add)
            val read = repository.readStoredPage(noteId, branch, pages[1].pageId)
            val version = repository.storedPageVersion(noteId, branch, pages[1].pageId)
            NoteLockProbe.observer = null

            assertEquals(pages[1].pageId, read.content.pageId)
            assertEquals(read.version, version)
            assertEquals(repository.storedWriteGeneration(noteId), version.writeGeneration)
            assertEquals(listOf(NoteLockMode.READ, NoteLockMode.READ), holds.map { it.mode })
            assertTrue(session.servesFromMemory(setOf(pages[0].pageId)))
            assertTrue(session.pageStates()[pages[1].pageId] !is DocumentPageState.Ready)
        } finally {
            session.close()
        }
    }

    @Test
    fun aStrokeChangesTheVersionOfItsOwnPageOnly() = runBlocking {
        // Both pages have files, as after any use.
        pages.forEachIndexed { index, page -> save(index + 1, page) }
        val before = pages.map { repository.storedPageVersion(noteId, branch, it.pageId) }

        save(3, pages[1])

        val after = pages.map { repository.storedPageVersion(noteId, branch, it.pageId) }
        assertNotEquals(before[0].writeGeneration, after[0].writeGeneration)
        assertEquals(before[0].stamp, after[0].stamp)
        assertNotEquals(before[1].stamp, after[1].stamp)
    }

    @Test
    fun movingAPageKeepsItsVersionAndTheFirstStrokeOfAPageChangesIt() = runBlocking {
        save(1, pages[0])
        val written = repository.storedPageVersion(noteId, branch, pages[0].pageId)
        val empty = repository.storedPageVersion(noteId, branch, pages[1].pageId)

        repository.movePage(noteId, branch, pages[0].pageId, 1)
        assertEquals(written.stamp, repository.storedPageVersion(noteId, branch, pages[0].pageId).stamp)
        // The page without ink: a plain JVM test cannot build native strokes.
        assertEquals(0, repository.readStoredPage(noteId, branch, pages[1].pageId).content.pageIndex)

        save(2, pages[1])
        assertNotEquals(empty.stamp, repository.storedPageVersion(noteId, branch, pages[1].pageId).stamp)
    }

    private suspend fun save(id: Int, page: PageContentData) =
        repository.saveStrokes(noteId, listOf(BranchNoteMutation(branch, OpType.ADD, testStroke(id, page))))

    private fun testStroke(id: Int, page: PageContentData): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        points = listOf(StrokePoint(1f, 2f, 1f, 1L), StrokePoint(3f, 4f, 1f, 2L)),
        pageIndex = page.pageIndex,
        pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
