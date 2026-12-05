// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageStoreManifestSnapshot
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.SnapshotReadResult
import com.lavacrafter.notes.data.StorageCorruptionException
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * D3: pages in [PageStoreManifestSnapshot.unwrittenPageIds] have no shard files. Nothing puts a
 * page there yet in 5b-1; the manifest is written by hand here, as 5b-2's page-list changes will.
 * The note has three pages: ink on page 0, pages 1 and 2 unwritten (their directories removed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class UnwrittenPageTest {
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        val repository = lab.newRepository()
        state = ModelState(lab.observe().pages, emptyMap())
        runBlocking {
            listOf(AddPage(null), AddPage(null), AddStrokes(0, listOf(1, 2)))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
        }
        val unwritten = setOf(state.pageAt(1), state.pageAt(2))
        unwritten.forEach { lab.pageDir(it).parentFile!!.deleteRecursively() }
        lab.rewriteManifest { it.copy(unwrittenPageIds = unwritten) }
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun unwritten(): Set<Long> = store.readManifest(lab.noteId, lab.branchId).unwrittenPageIds

    private fun apply(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun assertMatchesAfterRestart() {
        lab.activatePageStore()
        val observed = lab.observe()
        assertTrue("expected $state, found $observed", state.matches(observed))
        lab.assertPageStoreMatchesLegacy()
    }

    @Test
    fun unwrittenPagesReadAsEmptyAndMatchARebuild() {
        assertMatchesAfterRestart()
        assertEquals(setOf(state.pageAt(1), state.pageAt(2)), unwritten())
    }

    @Test
    fun filesLeftInAnUnwrittenPageAreIgnored() {
        val leftover = lab.pageDir(state.pageAt(1)).apply { mkdirs() }
        File(leftover, "strokes.snapshot").writeText("not a snapshot")
        File(leftover, "objects.bin").writeText("not images")
        assertMatchesAfterRestart()
    }

    @Test
    fun aMissingShardOfAWrittenPageIsStillDamage() {
        File(lab.pageDir(state.pageAt(0)), "objects.bin").delete()
        val manifest = store.readManifest(lab.noteId, lab.branchId)
        try {
            store.readPageImages(lab.noteId, lab.branchId, manifest, state.pageAt(0))
            fail("a missing objects.bin outside the unwritten set must be damage (A4)")
        } catch (_: StorageCorruptionException) {
        }
    }

    @Test
    fun strokesMaterializeThePage() {
        apply(AddStrokes(1, listOf(10, 11)))
        assertEquals(setOf(state.pageAt(2)), unwritten())
        assertMatchesAfterRestart()
        apply(RemoveStrokes(listOf(10)), Compact)
        assertMatchesAfterRestart()
    }

    @Test
    fun aClearThenStrokesMaterializeThePage() {
        apply(ClearStrokes, AddStrokes(2, listOf(20)))
        assertEquals(setOf(state.pageAt(1)), unwritten())
        assertMatchesAfterRestart()
    }

    @Test
    fun anImageMaterializesThePage() {
        apply(ImportImage(1))
        assertEquals(setOf(state.pageAt(2)), unwritten())
        assertMatchesAfterRestart()
    }

    /** The Canvas saves the images of every loaded page, most of which have none. */
    @Test
    fun savingNoImagesLeavesThePageUnwritten() {
        val pages = setOf(state.pageAt(0), state.pageAt(1), state.pageAt(2))
        val (_, stats) = lab.recording {
            runBlocking { lab.newRepository().saveImageObjectsForPages(lab.noteId, lab.branchId, pages, emptyList()) }
        }
        assertEquals(setOf(state.pageAt(1), state.pageAt(2)), unwritten())
        assertEquals(0, stats.shardWrites(state.pageAt(1)) + stats.shardWrites(state.pageAt(2)))
        assertFalse(lab.pageDir(state.pageAt(1)).exists())
        assertMatchesAfterRestart()
    }

    @Test
    fun mathMaterializesThePage() {
        apply(SaveMath(1, listOf("a")), SaveMath(2, listOf("b"), full = true))
        assertEquals(emptySet<Long>(), unwritten())
        assertMatchesAfterRestart()
    }

    @Test
    fun aSinglePageMathSaveMaterializesThePage() {
        val repository = lab.newRepository()
        val page = state.pageAt(2)
        runBlocking { repository.saveMathWidgets(lab.noteId, lab.branchId, 2, listOf(StorageLab.mathWidget(9_001, "c", page, 2))) }
        state = state.withMath(page, listOf("c"))
        assertEquals(setOf(state.pageAt(1)), unwritten())
        assertMatchesAfterRestart()
    }

    @Test
    fun compactionSkipsUnwrittenPagesAndRemovesOrphanPageDirectories() {
        apply(AddStrokes(0, listOf(3)))
        val orphan = File(lab.pageDir(state.pageAt(0)).parentFile!!.parentFile, "987654/g1").apply { mkdirs() }
        File(orphan, "strokes.snapshot").writeText("left by a page delete")
        apply(Compact)
        assertFalse(orphan.parentFile!!.exists())
        assertTrue(lab.pageDir(state.pageAt(0)).isDirectory)
        assertEquals(setOf(state.pageAt(1), state.pageAt(2)), unwritten())
        assertMatchesAfterRestart()
    }

    @Test
    fun aReaderThatDoesNotKnowTheFieldDecodesTheManifest() {
        val file = lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId)
        // Such a reader also predates the commit log, so it refuses the version (see
        // BranchPageStoreTest); the fields themselves still decode.
        val refused = RecoverableCompressedSnapshotStore(ProtoBuf).read(file, ManifestBeforePr5.serializer(), ManifestBeforePr5::version, setOf(1))
        assertEquals(SnapshotReadResult.UnsupportedVersion(2), refused)
        val result = RecoverableCompressedSnapshotStore(ProtoBuf).read(file, ManifestBeforePr5.serializer(), ManifestBeforePr5::version, setOf(1, 2))
        val decoded = (result as SnapshotReadResult.Present).value
        val current = store.readManifest(lab.noteId, lab.branchId)
        assertEquals(current.pages, decoded.pages)
        assertEquals(current.revision, decoded.revision)
        assertEquals(current.strokePageIndex, decoded.strokePageIndex)
    }

    /**
     * What a version before this field does with the manifest: it sees no unwritten pages, so an
     * unwritten page's missing shards are damage, and the page store is rebuilt from the legacy files.
     */
    @Test
    fun aReaderThatDoesNotKnowTheFieldRebuildsFromTheLegacyFiles() {
        lab.rewriteManifest { it.copy(unwrittenPageIds = emptySet()) }
        val repository = lab.newRepository()
        val page = runBlocking { repository.loadPage(lab.noteId, lab.branchId, 1) }
        assertEquals(state.pageAt(1), page.pageId)
        assertTrue(page.strokes.isEmpty())
        assertTrue(lab.pageDir(state.pageAt(1)).isDirectory)
        assertMatchesAfterRestart()
    }

    /** The manifest as an older version declared it. Field order is the protobuf numbering. */
    @Serializable
    private data class ManifestBeforePr5(
        val version: Int = 1,
        val branchId: String,
        val revision: Long = 1L,
        val storageGeneration: Long = 1L,
        val clearEpoch: Long = 0L,
        val pages: List<PageContentData>,
        val strokePageIndex: Map<Int, Long> = emptyMap(),
        val pendingOperationCount: Int = 0,
        val nextTransactionSequence: Long = 1L,
        val lastAppliedTransactionSequence: Long = 0L,
        val contentRevision: Long = 0L,
    )
}
