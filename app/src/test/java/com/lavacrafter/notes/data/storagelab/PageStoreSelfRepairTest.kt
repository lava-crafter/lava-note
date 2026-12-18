// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.FrozenNoteFiles
import com.lavacrafter.notes.data.NoteQuarantine
import com.lavacrafter.notes.data.PageStoreNeedsDegradedRecovery
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.previousFile
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The page store recovers from damage to any of its files from its own files alone: the commit
 * log's lost commits from the shard logs, the manifest from `manifest.bin.prev`, a shard snapshot
 * from the one before the last compaction, a page's images and math from their previous save.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageStoreSelfRepairTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val noteId get() = lab.noteId
    private val branchId get() = lab.branchId

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        state = ModelState(lab.observe().pages, emptyMap())
        // A compaction records what the snapshots hold, so lost commits can be told apart.
        apply(AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(2)), Compact)
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun apply(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun manifest() = store.readManifest(noteId, branchId)

    private fun assertRecovered(context: String) {
        val observed = lab.observe()
        assertTrue("$context: expected $state, found $observed", state.matches(observed))
    }

    private fun repairs(): Int =
        lab.fileStore.quarantineDir(noteId).listFiles().orEmpty().count { "page-store-repair" in it.name }

    private fun commitLog(): File = lab.fileStore.branchPageCommitLogFile(noteId, branchId)

    private fun shardFile(pageId: Long, name: String): File = File(lab.pageDir(pageId), name)

    @Test
    fun aDeletedCommitLogIsRecoveredFromTheShardLogs() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)), RemoveStrokes(listOf(1)))
        val generation = manifest().storageGeneration
        assertTrue(commitLog().delete())

        assertRecovered("commit log deleted")
        assertTrue(manifest().storageGeneration > generation)
        assertEquals(1, repairs())
        apply(AddStrokes(0, listOf(5)))
        assertRecovered("then strokes")
    }

    @Test
    fun anEmptiedCommitLogIsRecoveredFromTheShardLogs() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)))
        commitLog().writeBytes(ByteArray(0))

        assertRecovered("commit log emptied")
        assertEquals(1, repairs())
    }

    /** Its one record could be an attempt that died before its commit: the batch is dropped. */
    @Test
    fun theLossOfASingleCommitIsNotDetected() {
        val before = state
        apply(AddStrokes(0, listOf(3)))
        assertTrue(commitLog().delete())
        state = before

        assertRecovered("one commit lost")
        assertEquals(0, repairs())
    }

    @Test
    fun aCommitLogDamagedBeforeItsEndKeepsTheCommitsAroundTheDamage() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)), AddStrokes(0, listOf(5)))
        val bytes = commitLog().readBytes()
        // Inside the first commit's payload, past its 28-byte frame header.
        bytes[40] = (bytes[40].toInt() xor 0x55).toByte()
        commitLog().writeBytes(bytes)

        assertRecovered("commit log damaged")
        assertEquals(1, repairs())
    }

    /**
     * An earlier process may have appended a commit and died before its fsync. A manifest that
     * applies it must not reach the disk first.
     */
    @Test
    fun aCommitLogIsFsyncedOnceBeforeAManifestAppliesIt() {
        apply(AddStrokes(0, listOf(3)))
        val (_, stats) = lab.recording { apply(AddPage(null), AddPage(null)) }
        val done = stats.events.filter { it.phase == StorageWritePhase.AFTER }
        val synced = done.indexOfFirst { it.kind == StorageWriteKind.FILE_SYNC && it.file == commitLog() }
        val manifest = done.indexOfFirst { it.kind == StorageWriteKind.SNAPSHOT && it.file == lab.fileStore.branchPageManifestFile(noteId, branchId) }
        assertTrue("$done", synced in 0 until manifest)
        assertEquals("once per process", 1, done.count { it.kind == StorageWriteKind.FILE_SYNC })
    }

    /** `manifest.bin.prev` is one manifest write older: the last page operation is lost, no stroke is. */
    @Test
    fun aDamagedManifestIsRecoveredFromItsPreviousVersion() {
        apply(AddStrokes(1, listOf(3)), MovePage(0, 1))
        val moved = state
        apply(AddPage(null), AddStrokes(0, listOf(4)))
        lab.fileStore.branchPageManifestFile(noteId, branchId).writeText("damaged")
        // The added page never had content, so nothing of it is left to list.
        state = state.copy(pages = moved.pages)

        assertRecovered("manifest damaged")
        assertEquals(1, repairs())
    }

    /** The previous manifest lacks the copy: its page directory is listed again, at the end. */
    @Test
    fun aPageTheLostManifestListedComesBackAtTheEnd() {
        apply(CopyPage(0))
        val copy = state.pages.single { it !in setOf(state.pageAt(0), state.pageAt(2)) }
        lab.fileStore.branchPageManifestFile(noteId, branchId).writeText("damaged")
        state = state.copy(pages = state.pages.filter { it != copy } + copy)

        assertRecovered("manifest of the copy lost")
    }

    @Test
    fun withBothManifestsUnreadableTheUserDecides() {
        val manifestFile = lab.fileStore.branchPageManifestFile(noteId, branchId)
        manifestFile.writeText("damaged")
        previousFile(manifestFile).writeText("damaged too")
        val repository = lab.newRepository()

        assertThrows(PageStoreNeedsDegradedRecovery::class.java) {
            runBlocking { repository.readAllPages(noteId, branchId) }
        }
        runBlocking { repository.recoverPageListWithDefaults(noteId, branchId) }

        // Pages in ID order, each with its content.
        state = state.copy(pages = state.pages.sorted())
        assertRecovered("degraded")
        assertTrue(manifest().pages.all { it.background == com.lavacrafter.notes.data.PageContentData().background })
    }

    /** Out of space halfway through the copy: what was copied would stay, at every attempt. */
    @Test
    fun aQuarantineCopyThatFailsLeavesNothingBehind() {
        var entrySyncs = 0
        val quarantine = NoteQuarantine(lab.fileStore, syncDirectory = { directory ->
            if (directory.parentFile == lab.fileStore.quarantineDir(noteId) && ++entrySyncs > 2) throw java.io.IOException("No space left on device")
        })
        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf, quarantine = quarantine)

        assertThrows(java.io.IOException::class.java) { store.quarantineForRepair(noteId, branchId, "test") }

        assertEquals(0, lab.fileStore.quarantineDir(noteId).listFiles().orEmpty().size)
    }

    /** The snapshot before the last compaction, and the log since: what that compaction folded is lost. */
    @Test
    fun aDamagedSnapshotFallsBackToTheOneBeforeTheLastCompaction() {
        apply(AddStrokes(0, listOf(3)), Compact, AddStrokes(0, listOf(4)))
        val page = state.pageAt(0)
        assertTrue(previousFile(shardFile(page, "strokes.snapshot")).isFile)
        shardFile(page, "strokes.snapshot").writeText("damaged")
        state = state.copy(strokes = state.strokes - 3)

        assertRecovered("snapshot damaged")
        assertEquals(1, repairs())
    }

    @Test
    fun damagedImagesFallBackToTheirPreviousSave() {
        apply(ImportImage(0))
        val first = state.images
        apply(ImportImage(0))
        shardFile(state.pageAt(0), "objects.bin").writeText("damaged")
        state = state.copy(images = first)

        assertRecovered("images damaged")
    }

    @Test
    fun backupsAndCopiesLeaveOutThePreviousVersions() = runBlocking {
        apply(ImportImage(0), ImportImage(0), Compact)
        val names = lab.newRepository().readFrozenNoteFiles(noteId) { frozen: FrozenNoteFiles -> frozen.entries.map { it.path } }!!
        assertTrue(lab.noteDir.walkTopDown().any { it.name.endsWith(".prev") })
        assertFalse("$names", names.any { it.endsWith(".prev") })
    }

    /** A crash between keeping the old file and installing the new one: the copy is all there is. */
    @Test
    fun aPreviousVersionWhoseFileIsMissingIsBackedUp() = runBlocking {
        val objects = shardFile(state.pageAt(0), "objects.bin")
        assertTrue(objects.renameTo(previousFile(objects)))
        val names = lab.newRepository().readFrozenNoteFiles(noteId) { frozen: FrozenNoteFiles -> frozen.entries.map { it.path } }!!
        assertTrue("$names", names.any { it.endsWith("objects.bin.prev") })
    }
}
