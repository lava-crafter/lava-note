// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.FrozenNoteFiles
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageStoreNeedsDegradedRecovery
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.previousFile
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.io.IOException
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
 * Damage that meets the repair in an awkward state: content only a snapshot still knows, a loss that
 * only another shard shows, a repair that fails halfway, and files that are not damaged at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageStoreRepairEdgeCasesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val noteId get() = lab.noteId
    private val branchId get() = lab.branchId
    private val manifestFile get() = lab.fileStore.branchPageManifestFile(noteId, branchId)

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        state = ModelState(lab.observe().pages, emptyMap())
        apply(AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(2)), Compact)
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        lab.close()
    }

    private fun apply(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun assertRecovered(context: String) {
        val observed = lab.observe()
        assertTrue("$context: expected $state, found $observed", state.matches(observed))
    }

    private fun repairs(): Int =
        lab.fileStore.quarantineDir(noteId).listFiles().orEmpty().count { "page-store-repair" in it.name }

    private fun commitLog(): File = lab.fileStore.branchPageCommitLogFile(noteId, branchId)

    private fun shardFile(pageId: Long, name: String): File = File(lab.pageDir(pageId), name)

    private fun damageBothManifests() {
        manifestFile.writeText("damaged")
        previousFile(manifestFile).writeText("damaged too")
    }

    private fun generations(): Set<String> =
        lab.fileStore.branchPageShardsDir(noteId, branchId).listFiles().orEmpty().flatMap { it.list().orEmpty().toList() }.toSet()

    private fun <T> observing(observer: (StorageWriteEvent) -> Unit, block: () -> T): T {
        StorageWriteProbe.observer = object : StorageWriteObserver {
            override fun onEvent(event: StorageWriteEvent) = observer(event)
        }
        return try {
            block()
        } finally {
            StorageWriteProbe.observer = null
        }
    }

    /** The compaction's manifest replaced one from before the clear, and emptied the commit log that named it. */
    @Test
    fun aClearBeforeTheLastCompactionSurvivesADamagedManifest() {
        apply(ClearStrokes, AddStrokes(0, listOf(3)), Compact)
        manifestFile.writeText("damaged")

        assertRecovered("manifest damaged after a clear and a compaction")
    }

    /** Page 1's only record could be an interrupted append; page 2's shows that commits are lost. */
    @Test
    fun aCompactionFindsLostCommitsBeforeItEmptiesAnyLog() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)))
        commitLog().writeBytes(ByteArray(0))

        apply(Compact)
        assertRecovered("compaction after the commit log was emptied")
        assertEquals(1, repairs())
    }

    @Test
    fun anAppendFindsLostCommitsBeforeItTakesTheirSequence() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)))
        commitLog().writeBytes(ByteArray(0))

        apply(AddStrokes(0, listOf(5)))
        assertRecovered("append after the commit log was emptied")
        assertEquals(1, repairs())
    }

    /** The old shard's log still has the removal when the new shard's log is already folded. */
    @Test
    fun aMovedStrokeStaysWhenItsOldShardIsDamaged() {
        apply(Compact)
        val (from, to) = state.pageAt(0) to state.pageAt(1)
        runBlocking {
            lab.newRepository().appendMutations(noteId, listOf(BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(1, to, 1))))
        }
        state = state.copy(strokes = state.strokes + (1 to to))
        shardFile(from, "strokes.snapshot").writeText("damaged")

        apply(Compact)
        assertRecovered("old shard of a moved stroke damaged")
    }

    /** The user allowed the recovery, and the app died while it wrote the new generation. */
    @Test
    fun aRetriedRecoveryDoesNotTakeTheUnfinishedGeneration() {
        damageBothManifests()
        var snapshots = 0
        val crash = assertThrows(SimulatedCrash::class.java) {
            observing({ event ->
                if (event.kind == StorageWriteKind.SNAPSHOT && event.phase == StorageWritePhase.AFTER && ++snapshots == 3) throw SimulatedCrash("after one page")
            }) { runBlocking { lab.newRepository().recoverPageListWithDefaults(noteId, branchId) } }
        }
        assertEquals("after one page", crash.message)
        assertEquals(2, generations().size)

        runBlocking { lab.newRepository().recoverPageListWithDefaults(noteId, branchId) }
        state = state.copy(pages = state.pages.sorted())
        assertRecovered("second attempt")
    }

    @Test
    fun aRecoveryThatCannotWriteLeavesNoUnfinishedGeneration() {
        damageBothManifests()
        val before = generations()
        var snapshots = 0
        assertThrows(IOException::class.java) {
            observing({ event ->
                if (event.kind == StorageWriteKind.SNAPSHOT && event.phase == StorageWritePhase.AFTER && ++snapshots == 4) throw IOException("No space left on device")
            }) { runBlocking { lab.newRepository().recoverPageListWithDefaults(noteId, branchId) } }
        }
        assertEquals(before, generations())
    }

    @Test
    fun aRepairDoesNotReplaceTheGoodPreviousManifestWithTheDamagedOne() {
        apply(MovePage(0, 1))
        val moved = state
        apply(AddPage(null))
        state = moved
        manifestFile.writeText("damaged")
        val injector = StorageWriteObserverThatDiesAtTheManifest()
        observing(injector::onEvent) { runCatching { runBlocking { lab.newRepository().readAllPages(noteId, branchId) } } }
        assertTrue(injector.fired)

        assertRecovered("the repair died before it installed a manifest")
    }

    private inner class StorageWriteObserverThatDiesAtTheManifest {
        var fired = false
        fun onEvent(event: StorageWriteEvent) {
            if (fired || event.kind != StorageWriteKind.SNAPSHOT || event.phase != StorageWritePhase.BEFORE || event.file != manifestFile) return
            fired = true
            throw SimulatedCrash("before the manifest")
        }
    }

    /** The file is whole; only a newer version of the app can read it. */
    @Test
    fun aFileOfANewerVersionIsLeftAlone() {
        val math = shardFile(state.pageAt(0), "math.bin")
        RecoverableCompressedSnapshotStore(ProtoBuf).write(math, MathSnapshot.serializer(), MathSnapshot(version = 999))
        val bytes = math.readBytes()
        val generation = store.readManifest(noteId, branchId).storageGeneration

        lab.observe()
        assertEquals(generation, store.readManifest(noteId, branchId).storageGeneration)
        assertTrue(bytes.contentEquals(math.readBytes()))
        assertEquals(0, repairs())

        // Nor does the repair of another page of the note replace it.
        shardFile(state.pageAt(1), "strokes.snapshot").writeText("damaged")
        lab.observe()
        assertTrue(bytes.contentEquals(math.readBytes()))
    }

    @Test
    fun aBackupKeepsThePreviousVersionOfADamagedFile() = runBlocking {
        apply(ImportImage(0), ImportImage(0))
        manifestFile.writeText("damaged")
        File(lab.fileStore.branchPageShardsDir(noteId, branchId), "${state.pageAt(0)}").walkTopDown()
            .single { it.name == "objects.bin" }.writeText("damaged")

        val names = lab.newRepository().readFrozenNoteFiles(noteId) { frozen: FrozenNoteFiles -> frozen.entries.map { it.path } }!!

        assertEquals(setOf("manifest.bin.prev", "objects.bin.prev"), names.filter { it.endsWith(".prev") }.map { it.substringAfterLast('/') }.toSet())
    }

    @Test
    fun aRecoveryTheUserHasToAllowCopiesNothingBeforeThat() {
        damageBothManifests()
        repeat(2) {
            assertThrows(PageStoreNeedsDegradedRecovery::class.java) {
                runBlocking { lab.newRepository().readAllPages(noteId, branchId) }
            }
        }
        assertEquals(0, repairs())
    }

    @Test
    fun aWidgetMovedToAnotherPageDoesNotComeBackOnItsOldOne() {
        apply(SaveMath(0, listOf("moved")))
        val (from, to) = state.pageAt(0) to state.pageAt(1)
        val widget = store.readPageMathWidgets(noteId, branchId, store.readManifest(noteId, branchId), from).single()
        runBlocking {
            lab.newRepository().saveMathWidgetsForPages(
                noteId, branchId, setOf(from, to), listOf(StorageLab.mathWidget(widget.id, "moved", to, 1)),
            )
        }
        state = state.withMath(from, emptyList()).withMath(to, listOf("moved"))
        shardFile(from, "math.bin").writeText("damaged")

        assertRecovered("old page of a moved widget damaged")
    }

    /** An open session holds the revision with every commit applied, also those the log then lost. */
    @Test
    fun aRepairAfterLostCommitsStaysAboveTheRevisionsHandedOut() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)), AddStrokes(0, listOf(5)))
        val open = store
        val held = open.readManifest(noteId, branchId).revision
        commitLog().writeBytes(ByteArray(0))

        open.repairFromOwnFiles(noteId, branchId)

        assertTrue(open.readManifest(noteId, branchId).revision > held)
        assertFalse(commitLog().length() > 0L)
    }
}
