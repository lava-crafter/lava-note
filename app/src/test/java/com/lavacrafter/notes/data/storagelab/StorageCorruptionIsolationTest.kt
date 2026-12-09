// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.CorruptOperationLogException
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.NoteSnapshot
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.OperationLog
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.StorageCorruptionException
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Damage stays local, missing page files are damage, reconciliation keeps what
 * it removes, and logs that are corrupt refuse appends instead of hiding them.
 *
 * Host tests cannot build native ink, so pages read through a session carry no strokes; strokes
 * are checked at the data level with [StorageLab.observe].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class StorageCorruptionIsolationTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private val noteId get() = lab.noteId
    private val branchId get() = lab.branchId

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun pageStore() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    /** Two pages with shard files: a new page has none until written (D3), so the second is written (no math). */
    private fun twoPages(): Pair<PageContentData, PageContentData> = runBlocking {
        val second = lab.newRepository().addStandardPage(noteId, branchId, null).affectedPageId
        pageStore().replaceMathPage(noteId, branchId, 1, emptyList())
        val pages = pageStore().readManifest(noteId, branchId).pages.sortedBy { it.pageIndex }
        pages[0] to pages[1]
    }

    /** Leaves the pending-sync marker an interrupted write would: the next open rebuilds from the legacy files. */
    private fun markPendingSync() {
        lab.fileStore.branchPageLegacySyncFile(noteId, branchId).apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))
    }

    private fun shardFile(pageId: Long, name: String): File {
        val generation = pageStore().readManifest(noteId, branchId).storageGeneration
        return File(File(lab.fileStore.branchPageShardsDir(noteId, branchId), pageId.toString()), "g$generation/$name")
    }

    private fun add(id: Int, page: PageContentData) =
        BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(id, page.pageId, page.pageIndex))

    /** A whole record, checksum included, that does not decode: corruption, not a torn tail. */
    private fun appendUndecodableRecord(file: File) {
        OperationLog("garbage", encode = { bytes: ByteArray -> bytes }, decode = { it }).append(file, listOf(ByteArray(5) { 0x7f }))
    }

    private fun quarantineEntries(reason: String): List<File> =
        lab.fileStore.quarantineDir(noteId).listFiles().orEmpty().filter { it.name.substringAfter('-').startsWith(reason) }

    private fun demand(vararg pageIds: Long): Map<Long, DocumentPageState> {
        val session = lab.newRepository().openDocumentSession(noteId, branchId)
        try {
            return runBlocking {
                session.updateDemand(DocumentPageDemand("pane", pageIds.toSet(), motion = DocumentViewportMotion.PowerSaver)).states
            }
        } finally {
            session.close()
        }
    }

    // --- A3 ------------------------------------------------------------------------------------

    @Test
    fun a3_damagedShardIsRebuiltFromLegacyAndKeptInQuarantine() {
        val (first, second) = twoPages()
        val damaged = shardFile(second.pageId, "strokes.snapshot")
        damaged.writeText("not a snapshot")

        val states = demand(first.pageId, second.pageId)

        assertTrue("$states", states[first.pageId] is DocumentPageState.Ready)
        assertTrue("$states", states[second.pageId] is DocumentPageState.Ready)
        val entry = quarantineEntries("page-store").single()
        assertEquals("not a snapshot", File(entry, "strokes.snapshot").readText())
        assertTrue(lab.observe().openable)
    }

    /** The rebuild empties the commit log the old generation needs: the new one must be on disk by then. */
    @Test
    fun a3_rebuildIsDurableBeforeTheOldCommitsAreDropped() {
        val (first, second) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first), add(2, second))) }
        appendUndecodableRecord(shardFile(second.pageId, "strokes.ops"))
        val injector = CrashInjector(lab.noteDir, plan = null, tmpParent = lab.noteDir)
        val emptied = mutableListOf<String>()
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.TRUNCATE && event.phase == StorageWritePhase.BEFORE && event.file.length() > 0L) {
                emptied += event.file.name
            }
            injector.onEvent(event)
            assertFalse("a rename is not durable at $event", injector.lostRename)
        }
        try {
            // Refused by the damaged page log, so the store is rebuilt.
            runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(3, second))) }
        } finally {
            StorageWriteProbe.observer = null
        }
        assertEquals(listOf("commit.log"), emptied)
        assertEquals(mapOf(1 to first.pageId, 2 to second.pageId, 3 to second.pageId), lab.observe().strokes)
    }

    @Test
    fun a3_pageThatNoCopyCanRebuildFailsAloneAndIsNotRetriedOnEveryDemand() {
        val (first, second) = twoPages()
        shardFile(second.pageId, "strokes.snapshot").writeText("not a snapshot")
        lab.fileStore.branchSnapshotFile(noteId, branchId).writeText("not a legacy snapshot")

        val repository = lab.newRepository()
        val session = repository.openDocumentSession(noteId, branchId)
        try {
            runBlocking {
                val demand = DocumentPageDemand("pane", setOf(first.pageId, second.pageId), motion = DocumentViewportMotion.PowerSaver)
                val states = session.updateDemand(demand).states
                assertTrue("$states", states[first.pageId] is DocumentPageState.Ready)
                val failed = states[second.pageId] as DocumentPageState.Failed
                assertTrue(failed.cause is StorageCorruptionException)
                // The same demand again keeps the result instead of reading and rebuilding again.
                assertTrue(session.updateDemand(demand).states[second.pageId] === failed)

                // A write elsewhere retries the page, but not the rebuild that already failed.
                repository.appendMutations(noteId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(77))))
                assertTrue(session.updateDemand(demand).states[second.pageId] is DocumentPageState.Failed)
            }
        } finally {
            session.close()
        }
        assertEquals(1, quarantineEntries("page-store").size)
    }

    @Test
    fun a3_aRebuildThatFailedWithoutDamageIsTriedAgain() {
        val (first, second) = twoPages()
        shardFile(second.pageId, "strokes.snapshot").writeText("not a snapshot")
        // The new generation cannot be written there: a plain I/O failure, as with a full disk.
        val pageDir = File(lab.fileStore.branchPageShardsDir(noteId, branchId), second.pageId.toString())
        assertTrue(pageDir.setWritable(false))

        val repository = lab.newRepository()
        val session = repository.openDocumentSession(noteId, branchId)
        try {
            runBlocking {
                val demand = DocumentPageDemand("pane", setOf(first.pageId, second.pageId), motion = DocumentViewportMotion.PowerSaver)
                assertTrue(session.updateDemand(demand).states[second.pageId] is DocumentPageState.Failed)

                assertTrue(pageDir.setWritable(true))
                repository.appendMutations(noteId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(77))))
                val states = session.updateDemand(demand).states
                assertTrue("$states", states[second.pageId] is DocumentPageState.Ready)
            }
        } finally {
            pageDir.setWritable(true)
            session.close()
        }
        // The retry did not copy the same damage again.
        assertEquals(1, quarantineEntries("page-store").size)
    }

    @Test
    fun a3_branchContentFallsBackToLegacyWhenThePageStoreCannotBeRebuilt() {
        val (first, second) = twoPages()
        shardFile(second.pageId, "strokes.snapshot").writeText("not a snapshot")
        // The rebuild cannot write its new generation; the legacy files still read.
        val pageDir = File(lab.fileStore.branchPageShardsDir(noteId, branchId), second.pageId.toString())
        assertTrue(pageDir.setWritable(false))
        try {
            val content = runBlocking { lab.newRepository().loadNoteBranchContent(noteId, branchId) }
            assertEquals(listOf(first.pageId, second.pageId), content.pageContents.sortedBy { it.pageIndex }.map { it.pageId })
        } finally {
            pageDir.setWritable(true)
        }
    }

    @Test
    fun a3_strokeIdsOfABatchThePendingReplayCouldNotPublishAreReserved() {
        val (_, second) = twoPages()
        // The page-store half of this write fails: the batch is only in the legacy log, under a
        // pending marker. The page directory stays read-only, so the replay on open fails too.
        val pageDir = File(lab.fileStore.branchPageShardsDir(noteId, branchId), second.pageId.toString())
        val pageLog = shardFile(second.pageId, "strokes.ops")
        assertTrue(pageDir.setWritable(false))
        assertTrue(pageLog.setWritable(false))
        try {
            assertThrows(java.io.IOException::class.java) {
                runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(7, second))) }
            }
            assertTrue(lab.fileStore.branchPageLegacySyncFile(noteId, branchId).exists())

            val strokeManager = StrokeManager()
            val repository = NoteContentRepository(RuntimeEnvironment.getApplication(), strokeManager)
            repository.openDocumentSession(noteId, branchId).use { runBlocking { it.manifest(refresh = true) } }

            // A writer's replay publishes stroke 7 later; a new stroke must not take its ID first.
            assertTrue(strokeManager.allocateStrokeId() > 7)
        } finally {
            pageLog.setWritable(true)
            pageDir.setWritable(true)
        }
    }

    @Test
    fun a3_damagedManifestIsRebuiltWithARevisionAboveTheOldOne() {
        twoPages()
        val before = pageStore().readManifest(noteId, branchId).revision
        lab.fileStore.branchPageManifestFile(noteId, branchId).writeText("not a manifest")

        val observation = lab.observe()

        assertTrue(observation.toString(), observation.openable)
        assertEquals(2, observation.pages.size)
        assertTrue(pageStore().readManifest(noteId, branchId).revision > before)
    }

    @Test
    fun a3_aSecondManifestRebuildStaysAboveTheFirstAfterTheClockWentBack() {
        twoPages()
        var clock = 1_000L
        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf, unknownRevisionFloor = { clock })
        val pages = store.readManifest(noteId, branchId).pages
        val manifest = lab.fileStore.branchPageManifestFile(noteId, branchId)

        manifest.writeText("not a manifest")
        val first = store.replaceFromLegacy(noteId, branchId, pages, emptyList(), emptyList(), emptyList(), 0).revision
        clock = 10L
        manifest.writeText("not a manifest")
        val second = store.replaceFromLegacy(noteId, branchId, pages, emptyList(), emptyList(), emptyList(), 0).revision

        assertTrue("$first then $second", second > first)
    }

    @Test
    fun a3_compactionSkipsADamagedShardAndKeepsTheCommitLog() {
        val (first, second) = twoPages()
        val store = pageStore()
        store.appendMutations(noteId, branchId, listOf(add(1, first), add(2, second)))
        appendUndecodableRecord(shardFile(second.pageId, "strokes.ops"))

        val result = store.compact(noteId, branchId)

        assertEquals(shardFile(second.pageId, "strokes.ops"), result.skipped.single().file)
        assertEquals(0L, shardFile(first.pageId, "strokes.ops").length())
        assertEquals(listOf(1), store.readPageStrokeData(noteId, branchId, first.pageId).map { it.id })
        assertTrue(lab.fileStore.branchPageCommitLogFile(noteId, branchId).length() > 0L)
        assertTrue(store.readManifest(noteId, branchId).pendingOperationCount > 0)
    }

    @Test
    fun a3_repositoryCompactionRebuildsTheShardItSkipped() {
        // Page 1 stays empty: compaction previews it, and host tests cannot build native ink.
        val (_, second) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, second), add(2, second))) }
        appendUndecodableRecord(shardFile(second.pageId, "strokes.ops"))

        runBlocking { lab.newRepository().compact(noteId, branchId, emptyList()) }

        val observation = lab.observe()
        assertEquals(mapOf(1 to second.pageId, 2 to second.pageId), observation.strokes)
        assertEquals(1, quarantineEntries("page-store").size)
    }

    @Test
    fun a3_compactionWithAnUnreadableFirstPageStillCompactsTheOthers() {
        val (first, second) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, second))) }
        shardFile(first.pageId, "strokes.snapshot").writeText("not a snapshot")
        // The legacy strokes still compact, but a damaged legacy page list fails the rebuild.
        lab.fileStore.branchPageContentFile(noteId, branchId).writeText("not a page list")

        val result = runBlocking { lab.newRepository().compact(noteId, branchId, emptyList()) }

        assertTrue("$result", result is NotePreviewGenerationResult.Failed)
        assertEquals(0L, shardFile(second.pageId, "strokes.ops").length())
        assertEquals(listOf(1), pageStore().readPageStrokeData(noteId, branchId, second.pageId).map { it.id })
    }

    @Test
    fun a3_compactionWithBothCopiesDamagedLeavesNoMarkerAndOnlyThatPageFails() {
        val (first, second) = twoPages()
        shardFile(second.pageId, "strokes.snapshot").writeText("not a snapshot")
        lab.fileStore.branchSnapshotFile(noteId, branchId).writeText("not a legacy snapshot")

        // The legacy compaction meets the damaged snapshot and cannot repair it from the page store.
        runBlocking { lab.newRepository().compact(noteId, branchId, emptyList()) }

        assertFalse(lab.fileStore.branchLegacyCompactionFile(noteId, branchId).exists())
        val states = demand(first.pageId, second.pageId)
        assertTrue("$states", states[first.pageId] is DocumentPageState.Ready)
        assertTrue("$states", states[second.pageId] is DocumentPageState.Failed)
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first))) }
        assertEquals(1, pageStore().readPageStrokeData(noteId, branchId, first.pageId).single().id)
    }

    @Test
    fun a3_interruptedLegacyCompactionWithADamagedShardStillOpensTheOtherPages() {
        val (first, second) = twoPages()
        val marker = lab.fileStore.branchLegacyCompactionFile(noteId, branchId)
        marker.parentFile!!.mkdirs()
        marker.writeBytes(byteArrayOf(1))
        shardFile(second.pageId, "strokes.snapshot").writeText("not a snapshot")
        val legacySnapshot = lab.fileStore.branchSnapshotFile(noteId, branchId).readBytes()

        val states = demand(first.pageId, second.pageId)

        assertTrue("$states", states[first.pageId] is DocumentPageState.Ready)
        assertTrue("$states", states[second.pageId] is DocumentPageState.Failed)
        // The legacy strokes may repeat a folded log, so they neither rebuild the shard nor get
        // overwritten from a page store that cannot be read in full.
        assertTrue(marker.exists())
        assertTrue(legacySnapshot.contentEquals(lab.fileStore.branchSnapshotFile(noteId, branchId).readBytes()))
        assertTrue(quarantineEntries("page-store").isEmpty())
    }

    @Test
    fun a3_strokeIdsOfABranchSkippedAsUnreadableAreReservedOnceItCanBeRead() {
        val setup = lab.newRepository()
        val other = runBlocking { setup.createEmptyNoteBranch(noteId, "other") }.branchId
        setup.openDocumentSession(noteId, other).use { runBlocking { it.manifest(refresh = true) } }
        val page = pageStore().readManifest(noteId, other).pages.first()
        runBlocking {
            setup.appendMutations(noteId, listOf(BranchNoteMutation(other, OpType.ADD, StorageLab.stroke(500, page.pageId, page.pageIndex))))
        }
        val files = listOf(
            lab.fileStore.branchPageManifestFile(noteId, other),
            lab.fileStore.branchSnapshotFile(noteId, other),
            lab.fileStore.branchOperationFile(noteId, other),
        ).filter(File::isFile)
        val saved = files.associateWith(File::readBytes)
        files.forEach { it.writeText("damaged") }

        val strokeManager = StrokeManager()
        val repository = NoteContentRepository(RuntimeEnvironment.getApplication(), strokeManager)
        // Opening the active branch skips the branch neither copy of which can be read.
        repository.openDocumentSession(noteId, branchId).use { runBlocking { it.manifest(refresh = true) } }
        saved.forEach { (file, bytes) -> file.writeBytes(bytes) }
        repository.openDocumentSession(noteId, other).use { runBlocking { it.manifest(refresh = true) } }

        assertTrue(strokeManager.allocateStrokeId() > 500)
    }

    // --- Appending to a corrupt log ----------------------------------------------------------------

    @Test
    fun appendToACorruptPageLogIsRefusedAndTheRebuildKeepsTheBatch() {
        val (_, second) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, second))) }
        val log = shardFile(second.pageId, "strokes.ops")
        appendUndecodableRecord(log)
        val damagedLength = log.length()

        assertThrows(CorruptOperationLogException::class.java) {
            pageStore().appendMutations(noteId, branchId, listOf(add(9, second)))
        }
        assertEquals("a refused append writes nothing", damagedLength, log.length())

        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(2, second))) }

        val observation = lab.observe()
        assertEquals(mapOf(1 to second.pageId, 2 to second.pageId), observation.strokes)
        assertEquals(observation.strokes, observation.legacyStrokes)
        assertFalse(lab.fileStore.branchPageLegacySyncFile(noteId, branchId).exists())
    }

    @Test
    fun appendToACorruptLegacyLogRepairsItFromThePageStore() {
        val (first, _) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first))) }
        val legacyLog = lab.fileStore.branchOperationFile(noteId, branchId)
        appendUndecodableRecord(legacyLog)
        val damaged = legacyLog.readBytes()

        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(2, first))) }

        val observation = lab.observe()
        assertEquals(mapOf(1 to first.pageId, 2 to first.pageId), observation.strokes)
        assertEquals(observation.strokes, observation.legacyStrokes)
        val entry = quarantineEntries("legacy-strokes").single()
        assertTrue(damaged.contentEquals(File(entry, "operation.bin").readBytes()))
        assertFalse(lab.fileStore.branchPageLegacySyncFile(noteId, branchId).exists())
    }

    private val tornRecord = byteArrayOf(0, 0, 0, 40, 1, 2, 3)

    private fun tear(log: File) = FileOutputStream(log, true).use { it.write(tornRecord) }

    /** No entry can be made, as on a full disk. */
    private fun blockQuarantine() = lab.fileStore.quarantineDir(noteId).let { dir ->
        assertFalse(dir.exists())
        dir.writeText("")
    }

    private fun mark(marker: File) {
        marker.parentFile!!.mkdirs()
        marker.writeBytes(byteArrayOf(1))
    }

    /** The new generation is already published, and failing would leave the old one on disk with every retry. */
    @Test
    fun aRebuildDoesNotNeedTheDroppedTailOfTheCommitLog() {
        val (first, _) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first))) }
        tear(lab.fileStore.branchPageCommitLogFile(noteId, branchId))
        mark(lab.fileStore.branchPageLegacySyncFile(noteId, branchId))
        blockQuarantine()

        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(2, first))) }

        assertEquals(mapOf(1 to first.pageId, 2 to first.pageId), lab.observe().strokes)
        assertEquals(1, File(lab.fileStore.branchPageShardsDir(noteId, branchId), first.pageId.toString()).list()!!.size)
    }

    /** The page store has every acknowledged stroke. */
    @Test
    fun restoringTheLegacyStrokesDoesNotNeedTheDroppedTailOfTheirLog() {
        val (first, _) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first))) }
        tear(lab.fileStore.branchOperationFile(noteId, branchId))
        mark(lab.fileStore.branchLegacyCompactionFile(noteId, branchId))
        blockQuarantine()

        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(2, first))) }

        val observation = lab.observe()
        assertEquals(mapOf(1 to first.pageId, 2 to first.pageId), observation.strokes)
        assertEquals(observation.strokes, observation.legacyStrokes)
    }

    /** Nothing after the committed end of a page log was ever acknowledged. */
    @Test
    fun droppedPageLogTailNeedsNoCopy() {
        val (first, _) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first))) }
        tear(shardFile(first.pageId, "strokes.ops"))

        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(2, first))) }

        assertEquals(mapOf(1 to first.pageId, 2 to first.pageId), lab.observe().strokes)
        assertEquals(emptyList<File>(), quarantineEntries("dropped-tail"))
    }

    @Test
    fun droppedTailsOfTheOtherLogsGoToQuarantine() {
        val logs = listOf(lab.fileStore.branchOperationFile(noteId, branchId), lab.fileStore.branchPageCommitLogFile(noteId, branchId))
        val (first, _) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first))) }
        val writes = listOf<suspend (NoteContentRepository) -> Unit>(
            { it.appendMutations(noteId, listOf(add(2, first))) },
            { it.compact(noteId, branchId, emptyList()) },
        )
        writes.forEach { write ->
            logs.forEach(::tear)
            runBlocking { write(lab.newRepository()) }

            assertEquals(mapOf(1 to first.pageId, 2 to first.pageId), lab.observe().strokes)
            val entries = quarantineEntries("dropped-tail")
            val kept = entries.flatMap { it.listFiles()!!.toList() }.filter { ".dropped-" in it.name }
            assertEquals(logs.map(File::getName).sorted(), kept.map { it.name.substringBefore(".dropped-") }.sorted())
            kept.forEach { assertArrayEquals(tornRecord, it.readBytes()) }
            assertTrue(logs.first().parentFile!!.list()!!.none { ".dropped-" in it })
            entries.forEach { it.deleteRecursively() }
        }
    }

    @Test
    fun aDroppedTailThatCannotBeQuarantinedKeepsItsGenerationWithoutFailingTheWrite() {
        val (first, _) = twoPages()
        val oldGeneration = shardFile(first.pageId, "strokes.ops").parentFile!!
        File(oldGeneration, "strokes.ops.dropped-5").writeBytes(byteArrayOf(1, 2, 3))
        val quarantineRoot = lab.fileStore.quarantineDir(noteId)
        assertTrue(quarantineRoot.mkdirs() || quarantineRoot.isDirectory)
        assertTrue(quarantineRoot.setWritable(false))
        // A rebuild from the legacy files writes a new generation and cleans up the old one. A
        // pending marker makes the next open rebuild. (Page operations no longer rebuild.)
        fun republish() {
            markPendingSync()
            lab.activatePageStore()
        }
        try {
            republish()
            assertTrue(oldGeneration.isDirectory)
        } finally {
            quarantineRoot.setWritable(true)
        }

        republish()

        assertFalse(oldGeneration.exists())
        val entry = quarantineEntries("dropped-tail").single()
        assertTrue(entry.list()!!.toList().toString(), entry.list()!!.any { it.endsWith("strokes.ops.dropped-5") })
    }

    // --- A4 ------------------------------------------------------------------------------------

    @Test
    fun a4_missingPageObjectsOrMathAreDamageNotEmpty() {
        val (_, second) = twoPages()
        for (name in listOf("objects.bin", "math.bin")) {
            val file = shardFile(second.pageId, name)
            assertTrue(file.delete())
            val failure = assertThrows(name, StorageCorruptionException::class.java) {
                pageStore().readPage(noteId, branchId, second.pageId)
            }
            assertEquals(file, failure.file)

            // The repository treats it as damage and rebuilds the page from the legacy files.
            assertTrue(demand(second.pageId)[second.pageId] is DocumentPageState.Ready)
            assertTrue(name, shardFile(second.pageId, name).isFile)
        }
    }

    @Test
    fun a4_mathDamagedAfterThePageLoadedIsRebuiltOrKeptByTheRefresh() {
        val (first, second) = twoPages()
        val session = lab.newRepository().openDocumentSession(noteId, branchId)
        try {
            runBlocking {
                session.updateDemand(DocumentPageDemand("pane", setOf(first.pageId, second.pageId), motion = DocumentViewportMotion.PowerSaver))
                assertTrue(shardFile(second.pageId, "math.bin").delete())

                // The legacy files rebuild the page store.
                assertEquals(2, session.refreshMathWidgets(setOf(first.pageId, second.pageId)).size)
                assertTrue(shardFile(second.pageId, "math.bin").isFile)

                // With the legacy copy damaged too, that page keeps its math and the other refreshes.
                assertTrue(shardFile(second.pageId, "math.bin").delete())
                lab.fileStore.branchPageContentFile(noteId, branchId).writeText("not a page list")
                assertEquals(2, session.refreshMathWidgets(setOf(first.pageId, second.pageId)).size)
            }
        } finally {
            session.close()
        }
    }

    // --- A5 ------------------------------------------------------------------------------------

    @Test
    fun a5_reconciliationKeepsContentWhosePageLeftTheListInQuarantine() {
        val (first, second) = twoPages()
        runBlocking { lab.newRepository().appendMutations(noteId, listOf(add(1, first), add(2, second))) }

        // A legacy page list that lost a page, e.g. cut short by damage or a bad merge, and a
        // rebuild from it. (Saving a page list through the repository no longer rebuilds.)
        BranchPageContentStore(context, lab.fileStore, PageMetadataStore(lab.fileStore), ProtoBuf)
            .savePageContents(noteId, branchId, listOf(first))
        markPendingSync()

        assertEquals(mapOf(1 to first.pageId), lab.observe().strokes)
        val entry = quarantineEntries("orphans").single()
        val kept = ProtoBuf.decodeFromByteArray(NoteSnapshot.serializer(), File(entry, "strokes.bin").readBytes())
        assertEquals(listOf(2), kept.strokes.map { it.id })
        assertEquals(second.pageId, kept.strokes.single().pageId)
        assertNull(File(entry, "images.bin").takeIf(File::exists))
        assertNotNull(File(entry, "reason.txt").readText())
    }
}
