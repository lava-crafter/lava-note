// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.nio.file.Files
import java.util.UUID
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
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

/** Note-level counters for image object IDs and math workspace IDs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class StorageIdAllocationTest {
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var metadata: PageMetadataStore
    private val noteId = 7L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        root = Files.createTempDirectory("pr6-ids").toFile()
        fileStore = NoteContentFileStore(context, root)
        metadata = PageMetadataStore(fileStore, ProtoBuf)
        metadata.initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun theCounterIsRecoveredOnceThenOnlyMovesForward() {
        var recoveries = 0
        val recover = { recoveries += 1; 41L }

        assertEquals(listOf(41L, 42L), metadata.allocateImageObjectIds(noteId, 2, floor = 1L, recover = recover))
        assertEquals(listOf(43L), metadata.allocateImageObjectIds(noteId, 1, floor = 1L, recover = recover))
        assertEquals(1, recoveries)
        assertEquals(44L, metadata.peekNextImageObjectId(noteId))
    }

    @Test
    fun theFloorWinsOverALaggingCounter() {
        metadata.allocateImageObjectIds(noteId, 1, floor = 1L) { 5L }
        assertEquals(listOf(100L), metadata.allocateImageObjectIds(noteId, 1, floor = 100L) { error("no recovery") })
        assertEquals(listOf(101L), metadata.allocateImageObjectIds(noteId, 1, floor = 1L) { error("no recovery") })
    }

    @Test
    fun pageAndImageCountersKeepEachOther() {
        val pageBefore = metadata.allocatePageIds(noteId, 1).single()
        metadata.allocateImageObjectIds(noteId, 3, floor = 1L) { 10L }
        val pageAfter = metadata.allocatePageIds(noteId, 1).single()
        metadata.ensureNextPageIdAtLeast(noteId, pageAfter + 50L)

        assertEquals(pageBefore + 1L, pageAfter)
        assertEquals(13L, metadata.peekNextImageObjectId(noteId))
        assertEquals(pageAfter + 50L, metadata.allocatePageIds(noteId, 1).single())
    }

    @Test
    fun idsTheCanvasChoseMoveTheCounterOnlyForward() {
        metadata.allocateImageObjectIds(noteId, 1, floor = 1L) { 10L }
        metadata.ensureNextImageObjectIdAtLeast(noteId, 30L)
        assertEquals(30L, metadata.peekNextImageObjectId(noteId))
        metadata.ensureNextImageObjectIdAtLeast(noteId, 20L)
        assertEquals(30L, metadata.peekNextImageObjectId(noteId))
    }

    @Test
    fun aCopiedPageNeverReusesTheIdsOfADeletedCopy() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val repoFiles = NoteContentFileStore(context)
        val note = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            val page = repository.loadPageContents(note, DEFAULT_NOTE_BRANCH_ID).single()
            val image = ImageObjectData(
                id = 5L, pageIndex = 0, pageId = page.pageId, sourcePath = "images/a.png",
                xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f,
            )
            repository.saveImageObjectsForPages(note, DEFAULT_NOTE_BRANCH_ID, setOf(page.pageId), listOf(image))

            val first = requireNotNull(repository.copyPage(note, DEFAULT_NOTE_BRANCH_ID, page.pageId, null)).affectedPageId
            val firstIds = repository.loadNote(note, DEFAULT_NOTE_BRANCH_ID).imageObjects.filter { it.pageId == first }.map { it.id }
            repository.deletePage(note, DEFAULT_NOTE_BRANCH_ID, first)
            val second = requireNotNull(repository.copyPage(note, DEFAULT_NOTE_BRANCH_ID, page.pageId, null)).affectedPageId
            val secondIds = repository.loadNote(note, DEFAULT_NOTE_BRANCH_ID).imageObjects.filter { it.pageId == second }.map { it.id }

            assertEquals(listOf(6L), firstIds)
            // max + 1 would hand out 6 again; undo of the delete would then restore a duplicate.
            assertEquals(listOf(7L), secondIds)
        } finally {
            repoFiles.deleteNoteFiles(note)
        }
    }

    @Test
    fun idsACanvasSavedMoveTheCounterAndTheNextFloorStartsPastThem() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val repoFiles = NoteContentFileStore(context)
        val note = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            val page = repository.loadPageContents(note, DEFAULT_NOTE_BRANCH_ID).single()
            assertEquals(1L, repository.imageObjectIdFloor(note))
            // A lasso paste chose 50 from the canvas floor.
            val pasted = ImageObjectData(
                id = 50L, pageIndex = 0, pageId = page.pageId, sourcePath = "images/a.png",
                xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f,
            )
            repository.saveImageObjectsForPages(note, DEFAULT_NOTE_BRANCH_ID, setOf(page.pageId), listOf(pasted))
            assertEquals(51L, repository.imageObjectIdFloor(note))

            val copy = requireNotNull(repository.copyPage(note, DEFAULT_NOTE_BRANCH_ID, page.pageId, null)).affectedPageId
            assertEquals(listOf(51L), repository.loadNote(note, DEFAULT_NOTE_BRANCH_ID).imageObjects.filter { it.pageId == copy }.map { it.id })
            assertEquals(52L, repository.imageObjectIdFloor(note))
        } finally {
            repoFiles.deleteNoteFiles(note)
        }
    }

    @Test
    fun everyImageCounterWriteFsyncsItsDirectory() {
        val counter = fileStore.pageIdAllocatorFile(noteId)
        val events = recordWrites {
            metadata.initializeNextImageObjectId(noteId) { 10L }
            metadata.allocateImageObjectIds(noteId, 1, floor = 1L) { error("no recovery") }
            metadata.ensureNextImageObjectIdAtLeast(noteId, 30L)
        }

        val counterWrites = events.indices.filter { events[it].kind == StorageWriteKind.SNAPSHOT && events[it].phase == StorageWritePhase.AFTER && events[it].file == counter }
        assertEquals(3, counterWrites.size)
        counterWrites.forEach { index ->
            // Without it a power cut can bring back the older counter while images with the IDs it gave survive.
            val next = events.drop(index + 1).first { it.phase == StorageWritePhase.AFTER }
            assertEquals(StorageWriteKind.DIRECTORY_SYNC, next.kind)
            assertEquals(counter.parentFile, next.file)
        }
    }

    @Test
    fun idsACanvasChoseMoveTheCounterBeforeAnyImageIsWritten() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val repoFiles = NoteContentFileStore(context)
        val note = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            val page = repository.loadPageContents(note, DEFAULT_NOTE_BRANCH_ID).single()
            assertEquals(1L, repository.imageObjectIdFloor(note))
            val counter = repoFiles.pageIdAllocatorFile(note)
            val legacyImages = repoFiles.branchImageObjectFile(note, DEFAULT_NOTE_BRANCH_ID)
            fun pasted(id: Long) = ImageObjectData(
                id = id, pageIndex = 0, pageId = page.pageId, sourcePath = "images/a.png",
                xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f,
            )
            listOf<suspend () -> Unit>(
                { repository.saveImageObjectsForPages(note, DEFAULT_NOTE_BRANCH_ID, setOf(page.pageId), listOf(pasted(50L))) },
                { repository.saveImageObjects(note, DEFAULT_NOTE_BRANCH_ID, listOf(pasted(50L), pasted(60L))) },
            ).forEach { save ->
                val events = recordWrites { runBlocking { save() } }
                val firstImageWrite = events.indexOfFirst { event ->
                    event.kind == StorageWriteKind.SNAPSHOT && (event.file == legacyImages || event.file.name == "objects.bin")
                }
                val counterSynced = events.indexOfFirst { it.kind == StorageWriteKind.DIRECTORY_SYNC && it.phase == StorageWritePhase.AFTER && it.file == counter.parentFile }
                assertTrue("image written at $firstImageWrite before the counter was durable at $counterSynced", counterSynced in 0 until firstImageWrite)
            }
            assertEquals(61L, repository.imageObjectIdFloor(note))
        } finally {
            repoFiles.deleteNoteFiles(note)
        }
    }

    @Test
    fun aRebuildFromLegacyMovesTheCounterPastTheImagesItFinds() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val repoFiles = NoteContentFileStore(context)
        val note = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            val page = repository.loadPageContents(note, DEFAULT_NOTE_BRANCH_ID).single()
            repository.loadNote(note, DEFAULT_NOTE_BRANCH_ID)
            assertEquals(1L, repository.imageObjectIdFloor(note))
            // An interrupted write by an older version: its image reached the legacy file, the counter never moved.
            ImageBranchStore(repoFiles, ProtoBuf).writeImageObjects(
                note, DEFAULT_NOTE_BRANCH_ID,
                listOf(ImageObjectData(id = 80L, pageIndex = 0, pageId = page.pageId, sourcePath = "images/a.png",
                    xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f)),
            )
            repoFiles.branchPageLegacySyncFile(note, DEFAULT_NOTE_BRANCH_ID).apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1)) }

            assertEquals(listOf(80L), repository.loadNote(note, DEFAULT_NOTE_BRANCH_ID).imageObjects.map { it.id })
            assertEquals(81L, repository.imageObjectIdFloor(note))
        } finally {
            repoFiles.deleteNoteFiles(note)
        }
    }

    private fun recordWrites(block: () -> Unit): List<StorageWriteEvent> {
        val events = java.util.Collections.synchronizedList(mutableListOf<StorageWriteEvent>())
        StorageWriteProbe.observer = StorageWriteObserver { events += it }
        try {
            block()
        } finally {
            StorageWriteProbe.observer = null
        }
        return events.toList()
    }

    @Test
    fun aDeletedMathWorkspaceIdIsNotReused() {
        val shared = SharedNoteContentStore(context, fileStore, ProtoBuf)
        shared.ensureDefaultMathWorkspace(noteId)
        val first = shared.createMathWorkspace(noteId, "A")
        val firstPage = shared.readMathWorkspacePages(noteId, first.workspaceId).single()
        shared.deleteMathWorkspaceSource(noteId, first.workspaceId)

        val second = shared.createMathWorkspace(noteId, "B")
        val secondPage = shared.readMathWorkspacePages(noteId, second.workspaceId).single()

        assertNotEquals(first.workspaceId, second.workspaceId)
        assertNotEquals(firstPage.workspacePageId, secondPage.workspacePageId)

        val extra = shared.createMathWorkspacePage(noteId, second.workspaceId)
        shared.deleteMathWorkspacePageSource(noteId, second.workspaceId, extra.workspacePageId)
        assertNotEquals(extra.workspacePageId, shared.createMathWorkspacePage(noteId, second.workspaceId).workspacePageId)
    }

    @Test
    fun aNoteFromBeforeTheCountersDoesNotReuseItsNewestDeletedWorkspaceId() {
        val shared = SharedNoteContentStore(context, fileStore, ProtoBuf)
        shared.ensureDefaultMathWorkspace(noteId)
        val newest = shared.createMathWorkspace(noteId, "A")
        val extra = shared.createMathWorkspacePage(noteId, newest.workspaceId)
        // Written by an older version: the snapshot has no counters.
        val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)
        val file = fileStore.mathSnapshotFile(noteId)
        val current = (snapshots.read(file, MathSnapshot.serializer(), MathSnapshot::version, setOf(7, 8, 9, 10, 11, 12)) as SnapshotReadResult.Present).value
        snapshots.write(file, MathSnapshot.serializer(), current.copy(nextWorkspaceId = 0L, nextWorkspacePageId = 0L))

        shared.deleteMathWorkspacePageSource(noteId, newest.workspaceId, extra.workspacePageId)
        assertNotEquals(extra.workspacePageId, shared.createMathWorkspacePage(noteId, newest.workspaceId).workspacePageId)
        shared.deleteMathWorkspaceSource(noteId, newest.workspaceId)
        assertNotEquals(newest.workspaceId, shared.createMathWorkspace(noteId, "B").workspaceId)
    }
}
