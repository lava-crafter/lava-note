// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.data.BranchMathEmbedStore
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.NoteBranchStore
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.nextMathWidgetId
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Reads that used the legacy files while the page store was ready now use the page store: math ID
 * reservation, the older-math placement check, page lists, legacy loads' stroke IDs, and branch
 * copies, which copy the branch's files as they are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class ReadsFromPageStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        lab.close()
    }

    private fun add(id: Int, pageIndex: Int, branchId: String = lab.branchId): BranchNoteMutation {
        val page = store.readManifest(lab.noteId, branchId).pages[pageIndex]
        return BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(id, page.pageId, page.pageIndex))
    }

    /** Stroke ID to page ID, as the page store reads [branchId]. */
    private fun strokes(branchId: String): Map<Int, Long> {
        val manifest = store.readManifest(lab.noteId, branchId)
        return manifest.pages.flatMap { page -> store.readPageStrokeData(lab.noteId, branchId, manifest, page.pageId).map { it.id to page.pageId } }.toMap()
    }

    private fun openSession(branchId: String = lab.branchId, repository: com.lavacrafter.notes.data.NoteContentRepository = lab.newRepository()) {
        val session = repository.openDocumentSession(lab.noteId, branchId)
        try {
            runBlocking { session.manifest(refresh = true) }
        } finally {
            session.close()
        }
    }

    private fun relativeFiles(directory: File): Map<String, ByteArray> =
        directory.walkTopDown().filter { it.isFile }.associate { it.relativeTo(directory).invariantSeparatorsPath to it.readBytes() }

    @Test
    fun mathIdsAreReservedFromThePageStoreOfEveryBranch() = runBlocking {
        val repository = lab.newRepository()
        val other = repository.duplicateNoteBranch(lab.noteId, lab.branchId, "other").branchId
        val page = store.readManifest(lab.noteId, other).pages.single()
        // Far above anything this JVM has handed out: the counter is process-wide.
        val high = nextMathWidgetId() + 10_000_000L
        repository.saveMathWidgetsForPages(lab.noteId, other, setOf(page.pageId), listOf(StorageLab.mathWidget(high, "high", page.pageId, 0)))
        // Only the page store has it now.
        BranchMathEmbedStore(lab.fileStore, ProtoBuf).writeWidgets(lab.noteId, other, emptyList())

        openSession()

        assertTrue("past the other branch's page store", nextMathWidgetId() > high)
    }

    @Test
    fun mathIdsOfABatchThePendingReplayCouldNotPublishAreReserved() {
        val page = store.readManifest(lab.noteId, lab.branchId).pages.single()
        val high = nextMathWidgetId() + 10_000_000L
        // The page-store half of a math save failed: the widget is only in the legacy file, under a
        // pending marker.
        BranchMathEmbedStore(lab.fileStore, ProtoBuf).writeWidgets(lab.noteId, lab.branchId, listOf(StorageLab.mathWidget(high, "high", page.pageId, 0)))
        val marker = lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId)
        marker.apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1)) }
        // An unreadable legacy page list (every copy) fails the replay on open before it reads the math.
        val pageList = lab.fileStore.branchPageContentFile(lab.noteId, lab.branchId)
        listOf(".new", ".bak", ".tmp").forEach { File(pageList.path + it).delete() }
        pageList.writeBytes(byteArrayOf(1, 2, 3))

        openSession()

        assertTrue("the replay failed", marker.exists())
        // A writer's replay publishes the widget later; a new one must not take its ID first.
        assertTrue("past the pending widget", nextMathWidgetId() > high)
    }

    @Test
    fun aBranchWhoseMathIsPlacedIsNotReadAgainForPlacement() = runBlocking {
        val repository = lab.newRepository()
        val page = store.readManifest(lab.noteId, lab.branchId).pages.single()
        repository.saveMathWidgetsForPages(
            lab.noteId, lab.branchId, setOf(page.pageId),
            listOf(StorageLab.mathWidget(1L, "a", page.pageId, 0).copy(bounds = RectF(10f, 20f, 110f, 70f))),
        )
        assertTrue("placed on its page", repository.placeMathOnPages(lab.noteId, lab.branchId, 18f))
        val reopened = lab.newRepository()
        openSession(repository = reopened)
        // Both copies of the math are damaged now: a check that read the page store would rebuild it,
        // one that read the legacy file would set it aside.
        File(lab.pageDir(page.pageId), "math.bin").writeBytes(byteArrayOf(1, 2, 3))
        lab.fileStore.branchMathEmbedFile(lab.noteId, lab.branchId).writeBytes(byteArrayOf(1, 2, 3))

        val (placed, stats) = lab.recording { runBlocking { reopened.placeMathOnPages(lab.noteId, lab.branchId, 18f) } }

        assertFalse(placed)
        assertEquals("nothing read, nothing rebuilt: $stats", 0, stats.writes)
    }

    @Test
    fun mathSavedWithoutAPagePlacementIsPlacedOnTheNextCheck() = runBlocking {
        val repository = lab.newRepository()
        openSession(repository = repository)
        val page = store.readManifest(lab.noteId, lab.branchId).pages.single()
        // As an older version saved it: document coordinates, nothing tying it to the page.
        val older = StorageLab.mathWidget(1L, "a", page.pageId, 0).copy(bounds = RectF(10f, 20f, 110f, 70f))
        repository.saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(page.pageId), listOf(older))

        assertTrue(repository.placeMathOnPages(lab.noteId, lab.branchId, 18f))
        assertNotNull(repository.loadMathWidgets(lab.noteId, lab.branchId).single().pagePlacement)
    }

    @Test
    fun thePageListIsReadFromThePageStore() = runBlocking {
        lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null)
        val expected = store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }
        lab.fileStore.branchPageContentFile(lab.noteId, lab.branchId).writeBytes(byteArrayOf(1, 2, 3))

        assertEquals(expected, lab.newRepository().loadPageContents(lab.noteId, lab.branchId).map { it.pageId })
    }

    @Test
    fun aLegacyLoadDoesNotDecodeTheOtherBranches() = runBlocking {
        val repository = lab.newRepository()
        val legacyOnly = repository.createEmptyNoteBranch(lab.noteId, "legacy").branchId
        val unreadable = repository.createEmptyNoteBranch(lab.noteId, "unreadable").branchId
        assertFalse(store.isActive(lab.noteId, legacyOnly))
        lab.fileStore.branchSnapshotFile(lab.noteId, unreadable).writeBytes(byteArrayOf(1, 2, 3))

        val loaded = lab.newRepository().loadNote(lab.noteId, legacyOnly)

        assertEquals(1, loaded.pageContents.size)
    }

    @Test
    fun aBranchCopyIsTheSourcesFilesWithItsCommitsAndNeedsNoRebuild() = runBlocking {
        val repository = lab.newRepository()
        repository.addStandardPage(lab.noteId, lab.branchId, null)
        repository.appendMutations(lab.noteId, listOf(add(1, 0), add(2, 1)))
        assertTrue("commits not yet compacted", lab.fileStore.branchPageCommitLogFile(lab.noteId, lab.branchId).length() > 0L)
        val sourceFiles = relativeFiles(lab.fileStore.branchDir(lab.noteId, lab.branchId))

        val copy = lab.newRepository().duplicateNoteBranch(lab.noteId, lab.branchId, "copy").branchId

        val copiedFiles = relativeFiles(lab.fileStore.branchDir(lab.noteId, copy))
        assertEquals(sourceFiles.keys, copiedFiles.keys)
        // Byte for byte, but the manifest: it names its branch.
        (sourceFiles - "manifest.bin").forEach { (path, bytes) -> assertTrue(path, bytes.contentEquals(copiedFiles.getValue(path))) }
        val raw = com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore(ProtoBuf)
        fun stored(branchId: String) = (raw.read(
            lab.fileStore.branchPageManifestFile(lab.noteId, branchId),
            com.lavacrafter.notes.data.PageStoreManifestSnapshot.serializer(),
            com.lavacrafter.notes.data.PageStoreManifestSnapshot::version,
            setOf(1, 2),
        ) as com.lavacrafter.notes.data.SnapshotReadResult.Present<com.lavacrafter.notes.data.PageStoreManifestSnapshot>).value
        assertEquals(stored(lab.branchId).copy(branchId = copy), stored(copy))
        val generation = store.readManifest(lab.noteId, copy).storageGeneration
        openSession(copy)
        assertEquals("opened without a rebuild", generation, store.readManifest(lab.noteId, copy).storageGeneration)
        assertEquals(strokes(lab.branchId), strokes(copy))
        assertEquals(copy, NoteBranchStore(lab.fileStore, ProtoBuf).ensureBranches(lab.noteId).single { it.isActive }.branchId)
        lab.assertPageStoreMatchesLegacy("after the copy:")
    }

    @Test
    fun aCopiedBranchAndItsSourceChangeIndependently() = runBlocking {
        val repository = lab.newRepository()
        repository.addStandardPage(lab.noteId, lab.branchId, null)
        repository.appendMutations(lab.noteId, listOf(add(1, 0), add(2, 1)))
        val copy = repository.duplicateNoteBranch(lab.noteId, lab.branchId, "copy").branchId
        val pages = store.readManifest(lab.noteId, copy).pages

        repository.appendMutations(lab.noteId, listOf(add(3, 0, copy)))
        repository.copyPage(lab.noteId, copy, pages[1].pageId, null)
        repository.deletePage(lab.noteId, lab.branchId, pages[0].pageId)
        repository.compact(lab.noteId, copy, emptyList())

        assertEquals(mapOf(2 to pages[1].pageId), strokes(lab.branchId))
        val copied = strokes(copy)
        assertEquals(pages[0].pageId, copied[1])
        assertEquals(pages[0].pageId, copied[3])
        assertEquals(pages[1].pageId, copied[2])
        assertEquals("the page copy's stroke", 4, copied.size)
        assertEquals(3, store.readManifest(lab.noteId, copy).pages.size)
        assertEquals(1, store.readManifest(lab.noteId, lab.branchId).pages.size)
        lab.assertPageStoreMatchesLegacy("after both changed:")
    }

    @Test
    fun aFailedBranchCopyLeavesNoBranch() = runBlocking {
        val repository = lab.newRepository()
        repository.appendMutations(lab.noteId, listOf(add(1, 0)))
        val branchesBefore = NoteBranchStore(lab.fileStore, ProtoBuf).ensureBranches(lab.noteId)
        val directoriesBefore = lab.fileStore.existingBranchIds(lab.noteId)
        var copies = 0
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.COPY && ++copies == 3) throw IOException("disk full")
        }

        val failure = runCatching { lab.newRepository().duplicateNoteBranch(lab.noteId, lab.branchId, "copy") }.exceptionOrNull()
        StorageWriteProbe.observer = null

        assertTrue("$failure", failure is IOException)
        assertEquals(directoriesBefore, lab.fileStore.existingBranchIds(lab.noteId))
        assertEquals(branchesBefore, NoteBranchStore(lab.fileStore, ProtoBuf).ensureBranches(lab.noteId))
    }

    @Test
    fun aBranchWithoutAPageStoreIsCopiedAsItsLegacyFiles() = runBlocking {
        val repository = lab.newRepository()
        val legacyOnly = repository.createEmptyNoteBranch(lab.noteId, "legacy").branchId
        assertFalse(store.isActive(lab.noteId, legacyOnly))

        val copy = repository.duplicateNoteBranch(lab.noteId, legacyOnly, "copy").branchId

        assertFalse(store.isActive(lab.noteId, copy))
        assertEquals(
            relativeFiles(lab.fileStore.branchDir(lab.noteId, legacyOnly)).keys,
            relativeFiles(lab.fileStore.branchDir(lab.noteId, copy)).keys,
        )
        assertEquals(1, lab.newRepository().loadNote(lab.noteId, copy).pageContents.size)
        assertTrue("migrated on open", store.isActive(lab.noteId, copy))
    }

    @Test
    fun aBranchCopyFsyncsEveryFileAndDirectoryBeforeTheRegistry() = runBlocking {
        lab.newRepository().appendMutations(lab.noteId, listOf(add(1, 0)))

        val (copy, stats) = lab.recording { runBlocking { lab.newRepository().duplicateNoteBranch(lab.noteId, lab.branchId, "copy").branchId } }

        val branchDir = lab.fileStore.branchDir(lab.noteId, copy)
        val manifest = lab.fileStore.branchPageManifestFile(lab.noteId, copy).absoluteFile
        val done = stats.events.filter { it.phase == StorageWritePhase.AFTER }
        val copied = done.filter { it.kind == StorageWriteKind.COPY }
        // Every file but the manifest, which is written for the copy (a snapshot install, fsynced).
        assertEquals(branchDir.walkTopDown().filter { it.isFile }.map { it.absoluteFile }.toSet() - manifest, copied.map { it.file.absoluteFile }.toSet())
        assertTrue(copied.all { it.fsyncs == 1 })
        assertTrue(done.any { it.kind == StorageWriteKind.SNAPSHOT && it.file.absoluteFile == manifest })
        val synced = done.filter { it.kind == StorageWriteKind.DIRECTORY_SYNC }.map { it.file.absoluteFile }.toSet()
        assertTrue(synced.containsAll(branchDir.walkTopDown().filter { it.isDirectory }.map { it.absoluteFile }.toList()))
        assertTrue(lab.fileStore.branchesDir(lab.noteId).absoluteFile in synced)
        val registryWrite = done.indexOfFirst { it.file.name == "branches.bin" }
        val lastCopy = done.indexOfLast { it.file.absoluteFile.startsWith(branchDir.absoluteFile) || it.file.absoluteFile == lab.fileStore.branchesDir(lab.noteId).absoluteFile }
        assertTrue("registry after the copy: $registryWrite > $lastCopy", registryWrite < 0 || registryWrite > lastCopy)
    }
}
