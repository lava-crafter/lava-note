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
import com.lavacrafter.notes.data.UnsavedStrokesException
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

    /** A repair writes every page of the branch again; overlapping ink must stay as it was layered. */
    @Test
    fun aRepairKeepsTheStrokesInTheOrderTheyWereDrawn() {
        apply(AddStrokes(0, listOf(40, 7, 300, 8)), Compact, AddStrokes(0, listOf(5, 260)))
        val page = state.pageAt(0)
        val drawn = store.readPageStrokeData(noteId, branchId, page).map { it.id }
        shardFile(state.pageAt(1), "math.bin").writeText("damaged")

        assertRecovered("another page damaged")
        assertEquals(drawn, store.readPageStrokeData(noteId, branchId, page).map { it.id })
    }

    /** Erased and drawn again, a stroke is on top. */
    @Test
    fun aRepairKeepsAStrokeThatCameBackOnTop() {
        apply(AddStrokes(0, listOf(3, 4)))
        val page = state.pageAt(0)
        runBlocking {
            lab.newRepository().appendMutations(
                noteId,
                listOf(
                    BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(3)),
                    BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(3, page, 0)),
                ),
            )
        }
        assertEquals(listOf(1, 4, 3), store.readPageStrokeData(noteId, branchId, page).map { it.id })
        shardFile(state.pageAt(1), "math.bin").writeText("damaged")

        assertRecovered("another page damaged")
        assertEquals(listOf(1, 4, 3), store.readPageStrokeData(noteId, branchId, page).map { it.id })
    }

    @Test
    fun strokesErasedBeforeTheLastCompactionStayErased() {
        apply(AddStrokes(0, listOf(3, 4)), Compact, RemoveStrokes(listOf(3)), Compact)
        shardFile(state.pageAt(0), "strokes.snapshot").writeText("damaged")

        assertRecovered("snapshot damaged after an erase was folded in")
    }

    /** The deleted page's log is the one that shows the loss. */
    @Test
    fun aPageDeleteFindsLostCommitsBeforeItDeletesTheLog() {
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)))
        commitLog().writeBytes(ByteArray(0))

        apply(DeletePage(1), AddStrokes(0, listOf(5)))
        assertRecovered("page deleted after the commit log was emptied")
    }

    @Test
    fun aMigratedNoteHasAPreviousManifestAtOnce() {
        StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE).let { fresh ->
            try {
                fresh.initializeNote()
                fresh.activatePageStore()
                val pages = fresh.observe().pages
                fresh.fileStore.branchPageManifestFile(fresh.noteId, branchId).writeText("damaged")
                val observed = fresh.observe()
                assertEquals("$observed", pages, observed.pages)
            } finally {
                fresh.close()
            }
        }
    }

    @Test
    fun aRepairedNoteHasAPreviousManifestAtOnce() {
        apply(MovePage(0, 1))
        shardFile(state.pageAt(0), "math.bin").writeText("damaged")
        assertRecovered("first damage")
        apply(AddStrokes(0, listOf(3)))
        manifestFile.writeText("damaged")

        assertRecovered("manifest damaged after the repair")
    }

    @Test
    fun aDuplicatedBranchHasAPreviousManifestAtOnce() {
        apply(MovePage(0, 1))
        val repository = lab.newRepository()
        val copy = runBlocking { repository.duplicateNoteBranch(noteId, branchId, "copy") }.branchId
        lab.fileStore.branchPageManifestFile(noteId, copy).writeText("damaged")

        runBlocking { lab.newRepository().readAllPages(noteId, copy) }
        assertEquals(state.pages, store.readManifest(noteId, copy).pages.sortedBy { it.pageIndex }.map { it.pageId })
    }

    /** A store of an older version, or one restored from a backup or copied, comes without one. */
    @Test
    fun theFirstAppendKeepsAPreviousManifestWhenThereIsNone() {
        apply(MovePage(0, 1))
        assertTrue(previousFile(manifestFile).delete())
        apply(AddStrokes(0, listOf(3)))
        manifestFile.writeText("damaged")

        assertRecovered("manifest damaged")
    }

    /** Its file went with the last reference to it; `objects.bin.prev` does not count as one. */
    @Test
    fun anImageWhoseFileIsGoneDoesNotComeBack() {
        apply(ImportImage(0))
        val page = state.pageAt(0)
        val source = store.readPageImages(noteId, branchId, store.readManifest(noteId, branchId), page).single().sourcePath
        runBlocking { lab.newRepository().saveImageObjects(noteId, branchId, emptyList()) }
        state = state.copy(images = emptyMap())
        assertTrue(File(lab.noteDir, source).delete())
        shardFile(page, "objects.bin").writeText("damaged")

        assertRecovered("objects damaged after the image was deleted")
    }

    @Test
    fun aRetriedRepairKeepsWhatWasWrittenSinceTheFirstAttempt() {
        val repository = lab.newRepository()
        val (damaged, other) = state.pageAt(0) to state.pageAt(1)
        shardFile(damaged, "math.bin").writeText("damaged")
        assertThrows(IOException::class.java) {
            observing({ event ->
                if (event.kind == StorageWriteKind.SNAPSHOT && event.phase == StorageWritePhase.BEFORE) throw IOException("No space left on device")
            }) { runBlocking { repository.readAllPages(noteId, branchId) } }
        }
        runBlocking { state = AddStrokes(1, listOf(9)).let { it.expected(state, it.run(repository, lab, state)) } }
        val written = shardFile(other, "strokes.ops").readBytes()
        assertTrue(written.isNotEmpty())

        runBlocking { repository.readAllPages(noteId, branchId) }

        val entry = lab.fileStore.quarantineDir(noteId).listFiles().orEmpty().single { "page-store-repair" in it.name }
        val kept = entry.listFiles().orEmpty().single { "_${other}_" in it.name && it.name.endsWith("strokes.ops") }
        assertTrue("the copy is of the first attempt", written.contentEquals(kept.readBytes()))
        assertRecovered("second attempt")
    }

    /** Its only page was inserted and never written on, so no directory names it. */
    @Test
    fun aNoteWithoutAnyWrittenPageOpensWithABlankOne() {
        apply(AddPage(null), DeletePage(0), DeletePage(0))
        val last = state.pages.single()
        damageBothManifests()

        runBlocking { lab.newRepository().recoverPageListWithDefaults(noteId, branchId) }

        val observed = lab.observe()
        assertEquals("$observed", 1, observed.pages.size)
        assertTrue("a page ID is never used again", observed.pages.single() > last)
    }

    /** The batch waits for the recovery, so "make a copy and open" cannot wait for the batch. */
    @Test
    fun aNoteToBeRecoveredCanBeCopiedWhileStrokesWaitForTheRecovery() {
        val repository = lab.newRepository()
        damageBothManifests()
        val added = BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(3, state.pageAt(0), 0))
        assertThrows(UnsavedStrokesException::class.java) { runBlocking { repository.saveStrokes(noteId, listOf(added)) } }
        val copy = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        try {
            val target = lab.fileStore.noteDir(copy.noteId)
            assertThrows(UnsavedStrokesException::class.java) { runBlocking { repository.copyNoteFilesTo(noteId, target) } }
            runBlocking { repository.copyNoteFilesTo(noteId, target, asOnDisk = true) }
            assertEquals("damaged", copy.fileStore.branchPageManifestFile(copy.noteId, branchId).readText())
        } finally {
            copy.close()
        }

        runBlocking {
            repository.recoverPageListWithDefaults(noteId, branchId)
            repository.retryUnsavedStrokes(noteId)
        }
        state = state.copy(strokes = state.strokes + (3 to state.pageAt(0)))
        assertRecovered("strokes saved after the recovery")
    }

    @Test
    fun theUserIsToldOnlyWhenARepairMayHaveLostContent() {
        val repository = lab.newRepository()
        apply(AddStrokes(0, listOf(3)), AddStrokes(1, listOf(4)))
        commitLog().writeBytes(ByteArray(0))
        runBlocking { repository.readAllPages(noteId, branchId) }
        assertEquals(1, repairs())
        assertEquals("every record was taken", emptySet<Long>(), repository.notesRepairedWithLosses.value)

        shardFile(state.pageAt(0), "strokes.snapshot").writeText("damaged")
        runBlocking { repository.readAllPages(noteId, branchId) }
        assertEquals(setOf(noteId), repository.notesRepairedWithLosses.value)

        repository.acknowledgeRepairLosses(setOf(noteId))
        assertEquals(emptySet<Long>(), repository.notesRepairedWithLosses.value)
    }

    /** The previous manifest still lists the PDF's page, which the user deleted and never wrote on. */
    @Test
    fun aDeletedPdfPageWhoseFileIsGoneDoesNotComeBack() {
        val before = state
        apply(ImportPdf(null, 1))
        val imported = state.pages.single { it !in before.pages }
        val pdf = store.readManifest(noteId, branchId).pages.single { it.pageId == imported }.background.assetPath!!
        apply(DeletePage(state.indexOf(imported)))
        File(lab.noteDir, pdf).delete()
        manifestFile.writeText("damaged")

        assertRecovered("manifest damaged after the page was deleted")
    }
}
