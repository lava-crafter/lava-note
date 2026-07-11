package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageOperationsTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private var noteId: Long = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        repository = NoteContentRepository(context, StrokeManager())
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun addMoveCopyAndPerPageMetadataUseStableIds() = runBlocking {
        val initial = repository.loadPageContents(noteId).single()
        repository.updatePageDefaults(
            noteId,
            NotePageDefaults(
                defaultPageSize = PageSizeData(500f, 700f),
                defaultBackground = PageBackgroundData(PageBackgroundKind.GRID),
            ),
        )
        val added = requireNotNull(repository.addStandardPage(noteId)).pageContents.last()

        assertTrue(initial.pageId > 0L)
        assertNotEquals(initial.pageId, added.pageId)
        assertEquals(PageSizeData(500f, 700f), added.pageSize)
        assertEquals(PageBackgroundKind.GRID, added.background.kind)

        val moved = requireNotNull(repository.movePage(noteId, added.pageId, 0)).pageContents
        assertEquals(added.pageId, moved.first().pageId)
        assertEquals(listOf(0, 1), moved.map { it.pageIndex })

        val copiedId = requireNotNull(repository.copyPage(noteId, added.pageId)).affectedPageId
        val copied = repository.loadPageContents(noteId).first { it.pageId == copiedId }
        assertNotEquals(added.pageId, copied.pageId)
        assertEquals(PageSizeData(500f, 700f), copied.pageSize)
        assertEquals(PageBackgroundKind.GRID, copied.background.kind)
    }

    @Test
    fun pageSnapshotRecoversVerifiedLegacyBackupBeforeLoading() = runBlocking {
        val original = repository.loadPageContents(noteId)
        val target = fileStore.branchPageContentFile(noteId, DEFAULT_NOTE_BRANCH_ID)
        val backup = java.io.File("${target.path}.bak")
        target.copyTo(backup, overwrite = true)
        target.writeText("corrupt")

        val recovered = repository.loadPageContents(noteId)

        assertEquals(original, recovered)
        assertFalse(backup.exists())
    }

    @Test
    fun deletingOnlyPageCreatesFreshBlankPage() = runBlocking {
        val original = repository.loadPageContents(noteId).single()
        repository.deletePage(noteId, original.pageId)
        val replacement = repository.loadPageContents(noteId).single()

        assertTrue(replacement.pageId > original.pageId)
        assertEquals(NotePageKind.STANDARD, replacement.pageKind)
        assertEquals(PageBackgroundKind.BLANK, replacement.background.kind)
    }

    @Test
    fun copiedAndDeletedPageRemapImageOwnershipByPageId() = runBlocking {
        val source = repository.loadPageContents(noteId).single()
        repository.saveImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 1L,
                    pageIndex = 0,
                    pageId = source.pageId,
                    sourcePath = "images/shared.png",
                    xOnPage = 10f,
                    yOnPage = 20f,
                    width = 100f,
                    height = 80f,
                ),
            ),
        )

        val copiedPageId = requireNotNull(repository.copyPage(noteId, source.pageId)).affectedPageId
        val copiedImages = repository.loadNote(noteId).imageObjects
        assertEquals(2, copiedImages.size)
        assertEquals(setOf(source.pageId, copiedPageId), copiedImages.map { it.pageId }.toSet())
        assertEquals(2, copiedImages.map { it.id }.distinct().size)

        repository.movePage(noteId, copiedPageId, 0)
        val movedImages = repository.loadNote(noteId).imageObjects
        assertEquals(0, movedImages.single { it.pageId == copiedPageId }.pageIndex)
        assertEquals(1, movedImages.single { it.pageId == source.pageId }.pageIndex)

        repository.deletePage(noteId, copiedPageId)
        val remainingImages = repository.loadNote(noteId).imageObjects
        assertEquals(listOf(source.pageId), remainingImages.map { it.pageId })
    }

    @Test
    fun missingBranchOwnedStateFailsClosedWithoutCreatingAnEmptyReplacement() = runBlocking {
        val imageFile = fileStore.branchImageObjectFile(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertTrue(imageFile.delete())

        try {
            repository.loadNote(noteId)
            throw AssertionError("Expected strict branch load to fail")
        } catch (_: IOException) {
            assertFalse(imageFile.exists())
        }
    }

    @Test
    fun missingRegistryRebuildsOnlyAfterBranchPageSnapshotsVerify() = runBlocking {
        val registry = fileStore.branchesFile(noteId)
        assertTrue(registry.delete())

        val loaded = repository.loadNoteBranches(noteId)

        assertEquals(listOf(DEFAULT_NOTE_BRANCH_ID), loaded.map { it.branchId })
        assertTrue(registry.isFile)
    }
}
