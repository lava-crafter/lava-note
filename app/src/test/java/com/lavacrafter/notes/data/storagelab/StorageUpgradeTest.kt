// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteSnapshot
import com.lavacrafter.notes.data.NoteStorageFormat
import com.lavacrafter.notes.data.NoteStorageUpgrade
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.OperationLog
import com.lavacrafter.notes.data.PageStoreManifestSnapshot
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.SnapshotReadResult
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.boundsOnPageOrNull
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * The one-time storage upgrade: each of the older formats a branch can be in is brought to the final one,
 * its content unchanged, and the marker is written only once every branch passes the check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class StorageUpgradeTest {
    private lateinit var context: Context
    private val labs = mutableListOf<StorageLab>()
    private lateinit var lab: StorageLab
    private val gap = 18f
    private val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        lab = newLab()
        NoteStorageFormat(lab.fileStore).clear()
    }

    @After
    fun tearDown() {
        labs.forEach(StorageLab::close)
        NoteStorageFormat(lab.fileStore).clear()
    }

    private fun newLab() = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE).also { labs += it }

    private fun store() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

    private fun upgrade(repository: NoteContentRepository = lab.newRepository(), of: StorageLab = lab): List<String> =
        runBlocking { repository.upgradeBranchToFinalFormat(of.noteId, of.branchId, gap) }

    private fun problems(of: StorageLab = lab): List<String> =
        runBlocking { of.newRepository().finalFormatProblems(of.noteId, of.branchId, gap) }

    private fun strokeIds(pageId: Long): List<Int> =
        store().readPageStrokeData(lab.noteId, lab.branchId, pageId).map(StrokeData::id).sorted()

    private fun firstPageId(): Long = store().readManifest(lab.noteId, lab.branchId).pages.first().pageId

    private fun legacyStroke(id: Int, pageId: Long) = StrokeData(
        id = id,
        points = listOf(PointData(id.toFloat(), 1f, 1f, 1L), PointData(id.toFloat() + 2f, 3f, 1f, 2L)),
        color = 0xFF000000.toInt(),
        width = 4f,
        toolType = 0,
        pageIndex = 0,
        pageId = pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    private fun append(vararg ids: Int) = runBlocking {
        val pageId = firstPageId()
        lab.newRepository().appendMutations(
            lab.noteId,
            ids.map { BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(it, pageId, 0)) },
        )
    }

    private fun storedManifest(): PageStoreManifestSnapshot =
        (snapshots.read(lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId), PageStoreManifestSnapshot.serializer()) as SnapshotReadResult.Present).value

    private fun branchLogs(): List<File> = lab.fileStore.branchDir(lab.noteId, lab.branchId).walkTopDown()
        .filter { it.isFile && (it.name == "strokes.ops" || it.name == "commit.log") && !it.path.contains("legacy_retired") }
        .toList()

    /**
     * Rewrites every log of the branch as versions before frames wrote them: a size before each record, and
     * commit records that name no logs (they named only logs with frames).
     */
    private fun makeLogsOlderFormat() {
        branchLogs().filter { it.length() > 0L }.forEach { log ->
            val bytes = log.readBytes()
            val out = ByteArrayOutputStream()
            DataOutputStream(out).use { data ->
                var offset = 0
                while (offset + OperationLog.FRAME_HEADER_BYTES <= bytes.size) {
                    val header = ByteBuffer.wrap(bytes, offset, OperationLog.FRAME_HEADER_BYTES)
                    assertEquals(OperationLog.FRAME_MAGIC, header.int)
                    val size = header.int
                    val start = offset + OperationLog.FRAME_HEADER_BYTES
                    var record = bytes.copyOfRange(start, start + size)
                    if (log.name == "commit.log") record = withoutField(record, COMMIT_LOGS_FIELD)
                    data.writeInt(record.size)
                    data.write(record)
                    offset = start + size
                }
            }
            log.writeBytes(out.toByteArray())
        }
    }

    /** [bytes], a protobuf message, without field [field]. */
    private fun withoutField(bytes: ByteArray, field: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = bytes[i++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        while (i < bytes.size) {
            val start = i
            val key = varint()
            when ((key and 7L).toInt()) {
                0 -> varint()
                1 -> i += 8
                2 -> { val length = varint().toInt(); i += length }
                5 -> i += 4
                else -> error("unexpected wire type in $key")
            }
            if ((key ushr 3).toInt() != field) out.write(bytes, start, i - start)
        }
        return out.toByteArray()
    }

    @Test
    fun aBranchWithLegacyFilesOnlyIsMigratedAndItsLegacyFilesRetired() {
        val page = com.lavacrafter.notes.data.initializeLegacyNote(lab.fileStore, lab.noteId)
        snapshots.write(
            lab.fileStore.branchSnapshotFile(lab.noteId, lab.branchId),
            NoteSnapshot.serializer(),
            NoteSnapshot(strokes = listOf(legacyStroke(5, page.pageId), legacyStroke(6, page.pageId))),
        )
        assertTrue(problems().toString(), "no page store" in problems())

        assertEquals(emptyList<String>(), upgrade())

        assertEquals(listOf(5, 6), strokeIds(page.pageId))
        assertTrue(File(lab.fileStore.branchLegacyRetiredDir(lab.noteId, lab.branchId), "snapshot.bin").isFile)
        assertFalse(lab.fileStore.branchSnapshotFile(lab.noteId, lab.branchId).exists())
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun legacyFilesBesideAPageStoreAreRetired() {
        lab.initializeNewNote()
        lab.activatePageStore()
        val leftover = File(lab.fileStore.branchDir(lab.noteId, lab.branchId), "page_content.bin.bak")
        leftover.writeText("left by an older version")
        assertEquals(listOf("legacy file page_content.bin.bak"), problems())

        assertEquals(emptyList<String>(), upgrade())

        assertFalse(leftover.exists())
        assertTrue(File(lab.fileStore.branchLegacyRetiredDir(lab.noteId, lab.branchId), leftover.name).isFile)
    }

    @Test
    fun logsOfTheOlderFormatAreEmptiedAndKeepEveryStroke() {
        lab.initializeNewNote()
        lab.activatePageStore()
        append(1, 2)
        append(3)
        val pageId = firstPageId()
        makeLogsOlderFormat()
        // The fixture reads as before: the older format is still read.
        assertEquals(listOf(1, 2, 3), strokeIds(pageId))
        assertTrue(problems().toString(), problems().any { it.startsWith("older log") && it.endsWith("strokes.ops") })
        assertTrue(problems().toString(), problems().any { it.startsWith("older log") && it.endsWith("commit.log") })

        assertEquals(emptyList<String>(), upgrade())

        assertEquals(listOf(1, 2, 3), strokeIds(pageId))
        branchLogs().forEach { assertEquals(it.path, 0L, it.length()) }
        append(4)
        assertTrue(branchLogs().filter { it.length() > 0L }.all { OperationLog.FRAME_MAGIC == ByteBuffer.wrap(it.readBytes(), 0, 4).int })
        assertEquals(listOf(1, 2, 3, 4), strokeIds(pageId))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aVersionOneManifestIsConverted() {
        lab.initializeNewNote()
        lab.activatePageStore()
        val file = lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId)
        snapshots.write(file, PageStoreManifestSnapshot.serializer(), storedManifest().copy(version = 1))
        lab.fileStore.branchPageTransactionsDir(lab.noteId, lab.branchId).mkdirs()
        assertEquals(listOf("manifest version 1", "transaction files"), problems())

        assertEquals(emptyList<String>(), upgrade())

        assertEquals(2, storedManifest().version)
        assertFalse(lab.fileStore.branchPageTransactionsDir(lab.noteId, lab.branchId).exists())
    }

    @Test
    fun mathInDocumentCoordinatesIsPlacedOnItsPage() = runBlocking {
        lab.initializeNewNote()
        lab.activatePageStore()
        val repository = lab.newRepository()
        repository.addStandardPage(lab.noteId, lab.branchId, null)
        val pages = repository.loadPageContents(lab.noteId, lab.branchId)
        val second = pages[1]
        val secondTop = pages[0].pageSize.height + gap
        val older = StorageLab.mathWidget(1L, "a", second.pageId, 1).copy(bounds = RectF(10f, secondTop + 20f, 110f, secondTop + 70f))
        repository.saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(second.pageId), listOf(older))
        assertEquals(listOf("math in document coordinates"), problems())

        assertEquals(emptyList<String>(), upgrade())

        val placed = lab.newRepository().loadMathWidgets(lab.noteId, lab.branchId).single()
        assertEquals(RectF(10f, 20f, 110f, 70f), placed.boundsOnPageOrNull())
    }

    @Test
    fun aBranchThatCannotBeMigratedFailsAndKeepsItsLegacyFiles() {
        com.lavacrafter.notes.data.initializeLegacyNote(lab.fileStore, lab.noteId)
        val pageList = lab.fileStore.branchPageContentFile(lab.noteId, lab.branchId)
        pageList.writeText("not a page list")

        assertThrows(Exception::class.java) { upgrade() }

        assertTrue(pageList.isFile)
        assertNull(lab.fileStore.branchLegacyRetiredDir(lab.noteId, lab.branchId).listFiles())
        assertTrue(problems().toString(), "no page store" in problems())
    }

    @Test
    fun theMarkerIsWrittenOnceEveryBranchOfEveryNoteIsFinal() = runBlocking {
        com.lavacrafter.notes.data.initializeLegacyNote(lab.fileStore, lab.noteId)
        val other = newLab()
        other.initializeNewNote()
        other.activatePageStore()
        val gone = newLab() // a note row whose directory is gone
        val repository = lab.newRepository()
        val format = NoteStorageFormat(lab.fileStore)
        val upgrade = NoteStorageUpgrade(repository, lab.fileStore, { listOf(lab.noteId, other.noteId, gone.noteId) }, gap)

        assertEquals(emptyList<Any>(), upgrade.run())

        assertTrue(format.isFinal())
        assertEquals(emptyList<String>(), problems())
        assertEquals(emptyList<String>(), problems(other))
    }

    @Test
    fun aBranchLeftBehindKeepsTheMarkerAwayUntilItPasses() = runBlocking {
        lab.initializeNewNote()
        lab.activatePageStore()
        val broken = newLab()
        com.lavacrafter.notes.data.initializeLegacyNote(broken.fileStore, broken.noteId)
        broken.fileStore.branchPageContentFile(broken.noteId, broken.branchId).writeText("not a page list")
        val format = NoteStorageFormat(lab.fileStore)
        val noteIds = mutableListOf(lab.noteId, broken.noteId)
        val upgrade = NoteStorageUpgrade(lab.newRepository(), lab.fileStore, { noteIds.toList() }, gap)

        val failures = upgrade.run()

        assertEquals(listOf(broken.noteId to broken.branchId), failures.map { it.noteId to it.branchId })
        assertEquals(failures, upgrade.failures.value)
        assertFalse(format.isFinal())
        // The user deletes the note: the next start passes.
        noteIds.remove(broken.noteId)
        broken.fileStore.deleteNoteFiles(broken.noteId)
        assertEquals(emptyList<Any>(), upgrade.run())
        assertTrue(format.isFinal())
        assertEquals(emptyList<Any>(), upgrade.failures.value)
    }

    @Test
    fun aBranchCopiedFromOneNotYetUpgradedIsUpgradedInTheNextRound() = runBlocking {
        val upgraded = mutableListOf<String>()
        val final = mutableSetOf<String>()
        val branches = mutableListOf("a")
        val format = NoteStorageFormat(File(lab.fileStore.storageFormatFile().path + "-rounds"))
        val upgrade = NoteStorageUpgrade(
            format = format,
            noteIds = { listOf(1L) },
            branchIds = { branches.toList() },
            upgradeBranch = { _, branchId ->
                upgraded += branchId
                final += branchId
                // Copied from "a" while the run went on, before "a" was upgraded.
                if (branchId == "a" && "b" !in branches) branches += "b"
                emptyList()
            },
            checkBranch = { _, branchId -> if (branchId in final) emptyList() else listOf("older") },
            noteExists = { true },
        )
        try {
            assertEquals(emptyList<Any>(), upgrade.run())
            assertEquals(listOf("a", "b"), upgraded)
            assertTrue(format.isFinal())
        } finally {
            format.clear()
        }
    }

    @Test
    fun aForcedRunThatLeavesABranchBehindRemovesTheMarker() = runBlocking {
        val format = NoteStorageFormat(File(lab.fileStore.storageFormatFile().path + "-forced"))
        format.markFinal()
        var checked = 0
        val upgrade = NoteStorageUpgrade(
            format = format,
            noteIds = { listOf(1L) },
            branchIds = { listOf("a") },
            upgradeBranch = { _, _ -> throw java.io.IOException("cannot read") },
            checkBranch = { _, _ -> checked++; listOf("no page store") },
            noteExists = { true },
        )
        try {
            assertEquals(emptyList<Any>(), upgrade.run())
            assertEquals("a device with the marker is not checked", 0, checked)

            assertEquals(1, upgrade.run(force = true).size)

            assertFalse(format.isFinal())
        } finally {
            format.clear()
        }
    }

    @Test
    fun clearingAMarkerThatWasNeverWrittenNeedsNoDirectory() {
        val format = NoteStorageFormat(File(lab.fileStore.storageFormatFile().path + "-missing", "note_storage_format"))
        format.clear()
        assertFalse(format.isFinal())
    }

    private companion object {
        /** `PageStoreCommit.logs`. */
        const val COMMIT_LOGS_FIELD = 8
    }
}
