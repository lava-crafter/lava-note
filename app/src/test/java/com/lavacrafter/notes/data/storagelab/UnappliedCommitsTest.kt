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

    /** Each applies on top of the unapplied commits, without a rebuild, and later batches on top of it. */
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
            assertEquals("${op.label} without a rebuild", generation, manifest().storageGeneration)
        }
        start.dispose()
    }

    @Test
    fun aRebuildKeepsThemAndItsRevisionIsHigher() {
        val before = manifest()
        assertTrue(lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId).createNewFile())
        assertMatchesAfterRestart("rebuild")
        val rebuilt = manifest()
        assertTrue(rebuilt.storageGeneration > before.storageGeneration)
        assertTrue("${before.revision} then ${rebuilt.revision}", rebuilt.revision > before.revision)
        assertEquals(0L, unapplied())
    }

    @Test
    fun aCopiedNoteHasThem() {
        val copy = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        try {
            runBlocking { lab.newRepository().copyNoteFiles(lab.noteId, copy.noteId) }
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
}
