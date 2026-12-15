// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageStoreManifestSnapshot
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.SnapshotReadResult
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.manager.StrokeManager
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Stroke batches do not write the manifest, so the stored one lacks every commit since the last
 * page operation, image or math save, rebuild or compaction. Each test starts from such a note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class UnappliedCommitsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    /** Pages 0 and 1 have compacted ink, page 2 its first ink after that; stroke 1 is erased again. */
    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        state = ModelState(lab.observe().pages, emptyMap())
        apply(
            AddPage(null), AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3)), Compact,
            AddStrokes(0, listOf(4)), RemoveStrokes(listOf(1)), AddStrokes(2, listOf(5)), AddStrokes(1, listOf(6), global = true),
        )
        assertEquals("four batches are not in the stored manifest", 4L, unapplied())
        assertTrue("page 2 is still unwritten there", state.pageAt(2) in storedManifest().unwrittenPageIds)
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun apply(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun manifest() = store.readManifest(lab.noteId, lab.branchId)

    private fun storedManifest(): PageStoreManifestSnapshot {
        val file = lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId)
        val read = RecoverableCompressedSnapshotStore(ProtoBuf).read(file, PageStoreManifestSnapshot.serializer())
        return (read as SnapshotReadResult.Present).value
    }

    private fun unapplied(): Long = manifest().lastAppliedTransactionSequence - storedManifest().lastAppliedTransactionSequence

    private fun assertMatchesAfterRestart(context: String) {
        val observed = lab.observe()
        assertTrue("$context: expected $state, found $observed", state.matches(observed))
        lab.assertPageStoreMatchesLegacy(context)
    }

    @Test
    fun openingAndReadingWritesNothing() {
        val (observed, stats) = lab.recording { lab.observe() }
        assertTrue("expected $state, found $observed", state.matches(observed))
        assertEquals(stats.files.toString(), 0, stats.writes + stats.deletes)
        assertEquals(4L, unapplied())
    }

    /**
     * Each applies on top of the unapplied commits, and later batches on top of it. Only deleting page
     * 1, which holds a global stroke, publishes a new generation.
     */
    @Test
    fun everyOtherWriteKeepsThem() {
        val start = lab.capture()
        val before = state
        val generation = manifest().storageGeneration
        listOf(
            AddPage(1), MovePage(0, 2), DeletePage(0), DeletePage(1), DeletePage(2), CopyPage(0), CopyPage(1), CopyPage(2),
            ImportImage(0), ImportImage(2), SaveMath(2, listOf("a")), SaveMath(0, listOf("b"), full = true),
            ImportPdf(1, pageCount = 2), Compact, ClearStrokes,
        ).forEach { op ->
            lab.restore(start)
            state = before
            apply(op)
            assertMatchesAfterRestart(op.label)
            apply(AddStrokes(0, listOf(100)), AddStrokes(2, listOf(101)))
            assertMatchesAfterRestart("${op.label}, then strokes")
            if (op.label != DeletePage(1).label) assertEquals("${op.label} without a rebuild", generation, manifest().storageGeneration)
        }
        start.dispose()
    }

    /** A damaged manifest is repaired from `manifest.bin.prev` and the commit log, which still has them. */
    @Test
    fun aRepairKeepsThemAndItsRevisionIsHigher() {
        val before = manifest()
        lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId).writeText("damaged")
        assertMatchesAfterRestart("repair")
        val repaired = manifest()
        assertTrue(repaired.storageGeneration > before.storageGeneration)
        assertTrue("${before.revision} then ${repaired.revision}", repaired.revision > before.revision)
        assertEquals(0L, unapplied())
        assertTrue(lab.fileStore.quarantineDir(lab.noteId).listFiles().orEmpty().any { "page-store-repair" in it.name })
    }

    @Test
    fun aCopiedNoteHasThem() {
        val copy = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        try {
            runBlocking { lab.newRepository().copyNoteFilesTo(lab.noteId, lab.fileStore.noteDir(copy.noteId)) }
            val observed = copy.observe()
            assertTrue("expected $state, found $observed", state.matches(observed))
            copy.assertPageStoreMatchesLegacy()
        } finally {
            copy.close()
        }
    }

    @Test
    fun newStrokesGetIdsAboveTheirs() {
        val strokes = StrokeManager()
        val session = NoteContentRepository(context, strokes).openDocumentSession(lab.noteId, lab.branchId)
        try {
            runBlocking { session.manifest(refresh = true) }
        } finally {
            session.close()
        }
        assertTrue(strokes.allocateStrokeId() > state.maxStrokeId())
    }

    /** A session keeps the page models it built as long as the content revision stays the same. */
    @Test
    fun everyBatchMovesTheContentRevisionAndCompactionDoesNot() {
        fun revisions() = manifest().let { it.revision to it.effectiveContentRevision }
        val (_, content) = revisions()
        apply(AddStrokes(0, listOf(50)))
        assertEquals(content + 1L, revisions().second)
        apply(RemoveStrokes(listOf(50)))
        val (revision, afterTwo) = revisions()
        assertEquals(content + 2L, afterTwo)
        apply(Compact)
        assertEquals(revision + 1L to afterTwo, revisions())
    }

    /** A power cut takes the rename of a manifest that had them applied; the commit log still has them all. */
    @Test
    fun aManifestWriteThatIsLostTakesNoStrokesWithIt() {
        val file = lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId)
        val old = file.readBytes()
        val page = manifest().pages.first()
        val writer = store
        writer.replaceMathPage(lab.noteId, lab.branchId, page.pageIndex, emptyList())
        writer.appendMutations(
            lab.noteId, lab.branchId,
            listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(60, page.pageId, page.pageIndex))),
        )
        val index = manifest().strokePageIndex
        file.writeBytes(old)

        assertEquals(index, manifest().strokePageIndex)
        assertEquals(listOf(2, 4, 60), store.readPageStrokeData(lab.noteId, lab.branchId, page.pageId).map { it.id })
    }

    /**
     * Only the commit log says what the last batch changed. A last commit record that is not whole
     * reads as an append cut short: its batch does not count, whether or not it was acknowledged
     * before the damage (the one loss of the commit log that is not detected). Nothing else may be
     * lost or come back, and new strokes get IDs above what is there.
     */
    @Test
    fun aDamagedLastCommitDropsOnlyItsBatch() {
        val start = lab.capture()
        val before = state
        listOf(AddStrokes(0, listOf(57)), RemoveStrokes(listOf(2)), ClearStrokes).forEach { op ->
            lab.restore(start)
            state = before
            apply(op)
            val log = lab.fileStore.branchPageCommitLogFile(lab.noteId, lab.branchId)
            log.writeBytes(log.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x55).toByte() })
            state = before

            newStrokesGetIdsAboveTheirs()
            // The legacy log has the batch; nothing reads it back.
            val recovered = lab.observe()
            assertTrue("${op.label}: expected $state, found $recovered", state.matches(recovered))
            apply(AddStrokes(0, listOf(100)))
            val observed = lab.observe()
            assertTrue("${op.label}, then strokes: expected $state, found $observed", state.matches(observed))
        }
        start.dispose()
    }

    /**
     * Later batches do not write the manifest again, so one that lists a page or makes it written must
     * be durable before the operation returns: a power cut may keep later commits and lose the rename.
     */
    @Test
    fun aManifestIsDurableBeforeTheOperationReturns() {
        val start = lab.capture()
        val before = state
        val manifestFile = lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId)
        listOf(
            AddPage(1), MovePage(0, 2), DeletePage(0), CopyPage(0), ImportPdf(1, pageCount = 2),
            ImportImage(0), SaveMath(0, listOf("a")), SaveMath(0, listOf("b"), full = true),
        ).forEach { op ->
            lab.restore(start)
            state = before
            val (_, stats) = lab.recording { apply(op) }
            val done = stats.events.filter { it.phase == StorageWritePhase.AFTER }
            val written = done.indexOfLast { it.kind == StorageWriteKind.SNAPSHOT && it.file == manifestFile }
            assertTrue("${op.label}: $done", written >= 0)
            assertTrue(
                "${op.label}: the manifest's directory is not fsynced: $done",
                done.drop(written).any { it.kind == StorageWriteKind.DIRECTORY_SYNC && it.file == manifestFile.parentFile },
            )
        }
        start.dispose()
    }
}
