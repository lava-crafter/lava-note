// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageBranchStore
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchStore
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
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

/**
 * Once a branch's page store stands alone its legacy files are moved, as they are, into
 * `legacy_retired/`, and nothing writes legacy files any more. A note or branch made now has none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class LegacyRetirementTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val retiredDir get() = lab.fileStore.branchLegacyRetiredDir(lab.noteId, lab.branchId)

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun legacyFilesInPlace(): List<String> =
        lab.fileStore.branchLegacyFiles(lab.noteId, lab.branchId).filter(File::exists).map(File::getName)

    private fun bytesByName(files: List<File>): Map<String, List<Byte>> = files.filter(File::isFile).associate { it.name to it.readBytes().toList() }

    @Test
    fun aMigrationRetiresTheLegacyFilesAsTheyAre() {
        lab.initializeNote()
        val before = bytesByName(lab.fileStore.branchLegacyFiles(lab.noteId, lab.branchId))
        assertEquals("precondition: five legacy files", 5, before.size)

        lab.activatePageStore()

        assertTrue(store.isActive(lab.noteId, lab.branchId))
        assertEquals(emptyList<String>(), legacyFilesInPlace())
        assertEquals(before, bytesByName(retiredDir.listFiles().orEmpty().toList()))
        lab.assertPageStoreConsistent("after the migration:")
    }

    @Test
    fun legacyFilesWrittenAgainAreRetiredByTheNextAccess() {
        lab.initializeNote()
        lab.activatePageStore()
        // As a version from before this change would, writing next to a page store.
        val stale = lab.fileStore.branchOperationFile(lab.noteId, lab.branchId).apply { writeBytes(byteArrayOf(7)) }
        File(stale.path + ".bak").writeBytes(byteArrayOf(8))

        runBlocking { lab.newRepository().loadPageContents(lab.noteId, lab.branchId) }
        lab.activatePageStore()

        assertEquals(emptyList<String>(), legacyFilesInPlace())
        assertFalse(File(stale.path + ".bak").exists())
        assertTrue(File(retiredDir, stale.name).readBytes().contentEquals(byteArrayOf(7)))
        assertTrue(File(retiredDir, stale.name + ".bak").readBytes().contentEquals(byteArrayOf(8)))
    }

    /** Every rename can be the last one before a crash: the next open moves the rest, and nothing is lost. */
    @Test
    fun aRetirementCutShortAnywhereIsFinishedByTheNextOpen() {
        lab.initializeNote()
        val start = lab.capture()
        val (_, stats) = lab.recording { lab.activatePageStore() }
        val retirements = stats.events.withIndex().filter { (_, event) -> event.kind == StorageWriteKind.RETIRE }.map { it.index }
        assertEquals("one per legacy file, before and after", 10, retirements.size)
        val expected = bytesByName(retiredDir.listFiles().orEmpty().toList())
        val pages = store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }

        retirements.forEach { index ->
            lab.restore(start)
            val injector = lab.runWithCrash(CrashPlan(index, CrashKind.PROCESS_DEATH)) { lab.activatePageStore() }
            lab.restore(injector.crashImage!!)

            lab.activatePageStore()

            val event = stats.events[index]
            val context = "crash at ${event.kind} ${event.phase} ${event.file.name}"
            assertEquals(context, emptyList<String>(), legacyFilesInPlace())
            assertEquals(context, expected, bytesByName(retiredDir.listFiles().orEmpty().toList()))
            assertEquals(context, pages, store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId })
        }
        start.dispose()
        assertTrue(stats.events.any { it.kind == StorageWriteKind.RETIRE && it.phase == StorageWritePhase.AFTER })
    }

    /** Retiring runs on reads too: when it cannot move the files, the note still opens, and a later access finishes it. */
    @Test
    fun aRetirementThatFailsLeavesTheNoteOpenAndIsRetried() {
        lab.initializeNote()
        val before = bytesByName(lab.fileStore.branchLegacyFiles(lab.noteId, lab.branchId))
        // A file where the directory should go: mkdirs fails.
        retiredDir.writeText("in the way")

        lab.activatePageStore()
        val pages = runBlocking { lab.newRepository().loadPageContents(lab.noteId, lab.branchId) }

        assertTrue(store.isActive(lab.noteId, lab.branchId))
        assertEquals(store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }, pages.map { it.pageId })
        assertEquals(before.keys.sorted(), legacyFilesInPlace().sorted())

        assertTrue(retiredDir.delete())
        lab.activatePageStore() // opens the note again

        assertEquals(emptyList<String>(), legacyFilesInPlace())
        assertEquals(before, bytesByName(retiredDir.listFiles().orEmpty().toList()))
    }

    @Test
    fun aNewNoteIsAPageStoreWithoutLegacyFiles() {
        lab.initializeNewNote()
        assertTrue(store.isActive(lab.noteId, lab.branchId))

        val (_, stats) = lab.recording {
            lab.activatePageStore()
            runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }
        }

        assertEquals(emptyList<String>(), legacyFilesInPlace())
        assertFalse(retiredDir.exists())
        assertEquals("nothing to migrate or retire: ${stats.files}", 0, stats.count(StorageWriteKind.RETIRE))
        lab.assertPageStoreConsistent("a new note:")
    }

    @Test
    fun theAssetGcKeepsWhatOnlyTheRetiredFilesName() {
        lab.initializeNote()
        val page = runBlocking { lab.newRepository().loadPageContents(lab.noteId, lab.branchId) }.single()
        val images = lab.fileStore.ensureImageAssetsDir(lab.noteId)
        val named = File(images, "named.png").apply { writeText("named") }
        val orphan = File(images, "orphan.png").apply { writeText("orphan") }
        ImageBranchStore(lab.fileStore, ProtoBuf).writeImageObjects(
            lab.noteId, lab.branchId,
            listOf(ImageObjectData(id = 1L, pageIndex = 0, pageId = page.pageId, sourcePath = "images/named.png", xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f)),
        )
        lab.activatePageStore()
        val repository = lab.newRepository()

        // The page store drops the image; only the retired image file still names it.
        runBlocking {
            repository.saveImageObjectsForPages(lab.noteId, lab.branchId, setOf(page.pageId), emptyList())
            repository.collectPendingAssetGarbage(lab.noteId)
        }

        assertTrue(named.exists())
        assertFalse(orphan.exists())
    }

    @Test
    fun aLostBranchRegistryIsRebuiltFromBranchesWithOnlyAPageStore() {
        lab.initializeNewNote()
        val other = runBlocking { lab.newRepository().createEmptyNoteBranch(lab.noteId, "other") }.branchId
        assertTrue(lab.fileStore.branchesFile(lab.noteId).delete())

        val branches = runBlocking { NoteBranchStore(lab.fileStore, ProtoBuf).ensureBranches(lab.noteId) }.map { it.branchId }.toSet()

        assertEquals(setOf(lab.branchId, other), branches)
    }

    /** A branch made or migrated now has no legacy image file: the recovery reads the page store. */
    @Test
    fun aLostImageCounterIsRecoveredFromThePageStore() {
        lab.initializeNewNote()
        val repository = lab.newRepository()
        val page = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        runBlocking {
            repository.saveImageObjectsForPages(
                lab.noteId, lab.branchId, setOf(page.pageId),
                listOf(ImageObjectData(id = 5L, pageIndex = 0, pageId = page.pageId, sourcePath = "images/a.png", xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f)),
            )
        }
        assertTrue(lab.fileStore.pageIdAllocatorFile(lab.noteId).delete())

        val floor = runBlocking { lab.newRepository().imageObjectIdFloor(lab.noteId) }

        assertTrue("$floor is past image 5", floor > 5L)
    }

    @Test
    fun aLostPageCounterIsRecoveredFromThePageStore() {
        lab.initializeNewNote()
        val pages = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }.pageContents.map { it.pageId }
        assertTrue(lab.fileStore.pageIdAllocatorFile(lab.noteId).delete())

        val added = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }.affectedPageId

        assertTrue("$added is past $pages", added > pages.max())
    }
}
