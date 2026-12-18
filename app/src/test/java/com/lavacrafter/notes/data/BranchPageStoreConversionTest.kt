// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoType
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
 * A branch written before `commit.log`: transactions in `page_transactions/<sequence>.bin`, a
 * version 1 manifest. Old backups bring such branches back, so opening one converts it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class BranchPageStoreConversionTest {
    private lateinit var root: File
    private lateinit var fileStore: NoteContentFileStore
    private val strokeManager = StrokeManager()
    private val noteId = 72L
    private val branchId = DEFAULT_NOTE_BRANCH_ID
    private val page = PageContentData(pageId = 101L, pageIndex = 0)
    private val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        root = Files.createTempDirectory("branch-page-conversion").toFile()
        fileStore = NoteContentFileStore(context, root)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun store() = BranchPageStore(fileStore, strokeManager, ProtoBuf)

    private val transactionsDir get() = fileStore.branchPageTransactionsDir(noteId, branchId)
    private val commitLog get() = fileStore.branchPageCommitLogFile(noteId, branchId)
    private val pageLog get() = pageLog(page)

    private fun pageLog(of: PageContentData) =
        File(File(File(fileStore.branchPageShardsDir(noteId, branchId), of.pageId.toString()), "g1"), "strokes.ops")

    /** As the previous version did: a size before each record, no frame. */
    private fun appendOldRecord(file: File, bytes: ByteArray) = DataOutputStream(FileOutputStream(file, true)).use {
        it.writeInt(bytes.size)
        it.write(bytes)
    }

    /**
     * Writes the branch as the previous version left it: stroke 5 from before nonces (sequence 1,
     * nonce 0) and stroke 1 (sequence 2) published, strokes 2 and 3 committed but not yet in the
     * manifest (sequence 3, a crash before the manifest write), stroke 9 from an attempt that died
     * staged (sequence 4, which the next batch takes again).
     */
    private fun writeOldBranch(pages: List<PageContentData> = listOf(page)) {
        store().replaceFromLegacy(noteId, branchId, pages, emptyList(), emptyList(), emptyList(), 0)
        commitLog.delete()
        transaction(1, 0L, listOf(5), committed = true)
        transaction(2, 22L, listOf(1), committed = true)
        transaction(3, 33L, listOf(2, 3), committed = true)
        transaction(4, 44L, listOf(9), committed = false)
        rewriteManifest(version = 1, lastApplied = 2, next = 3, index = mapOf(5 to 101L, 1 to 101L))
    }

    private fun transaction(sequence: Long, nonce: Long, strokeIds: List<Int>, committed: Boolean, page: PageContentData = this.page) {
        val records = strokeIds.map { id ->
            OldRecord(transactionSequence = sequence, clearEpoch = 0L, operation = NoteOperation(OpType.ADD, stroke = strokeData(id, page)), transactionNonce = nonce)
        }
        records.forEach { appendOldRecord(pageLog(page), ProtoBuf.encodeToByteArray(OldRecord.serializer(), it)) }
        snapshots.write(
            File(transactionsDir, "$sequence.bin"),
            OldTransaction.serializer(),
            OldTransaction(
                sequence = sequence,
                committed = committed,
                resultingClearEpoch = 0L,
                records = records.map { OldRouted(page.pageId, it) },
                indexUpdates = strokeIds.map { OldIndexUpdate(it, page.pageId) },
                pendingOperationDelta = 1,
                nonce = nonce,
            ),
        )
    }

    private fun rewriteManifest(version: Int, lastApplied: Long, next: Long, index: Map<Int, Long>) {
        val file = fileStore.branchPageManifestFile(noteId, branchId)
        val current = (snapshots.read(file, PageStoreManifestSnapshot.serializer()) as SnapshotReadResult.Present).value
        snapshots.write(
            file,
            PageStoreManifestSnapshot.serializer(),
            current.copy(version = version, lastAppliedTransactionSequence = lastApplied, nextTransactionSequence = next, strokePageIndex = index),
        )
    }

    @Test
    fun `opening converts the transaction files and keeps every committed stroke`() {
        writeOldBranch()

        val manifest = store().readManifest(noteId, branchId)

        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        assertFalse(transactionsDir.exists())
        assertTrue(commitLog.length() > 0L)
        assertEquals(3L, manifest.lastAppliedTransactionSequence)
        assertEquals(4L, manifest.nextTransactionSequence)
        assertEquals(mapOf(1 to 101L, 2 to 101L, 3 to 101L, 5 to 101L), manifest.strokePageIndex)
        val stored = snapshots.read(fileStore.branchPageManifestFile(noteId, branchId), PageStoreManifestSnapshot.serializer())
        assertEquals(2, (stored as SnapshotReadResult.Present).value.version)
    }

    @Test
    fun `a damaged transaction file costs no stroke of the branch`() {
        writeOldBranch()
        File(transactionsDir, "2.bin").writeText("damaged")
        assertThrows(StorageCorruptionException::class.java) { store().readManifest(noteId, branchId) }

        store().repairFromOwnFiles(noteId, branchId)

        // Stroke 9 was never committed. Stroke 1's transaction cannot say whether it was: it is taken.
        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        assertFalse(transactionsDir.exists())
    }

    /** Stroke batches do not write the manifest: until a page operation, the conversion's `.prev` is the one there is. */
    @Test
    fun `a manifest damaged after the conversion is repaired from its previous version`() {
        writeOldBranch(listOf(page, PageContentData(pageId = 102L, pageIndex = 1)))
        store().readManifest(noteId, branchId)
        fileStore.branchPageManifestFile(noteId, branchId).writeText("damaged")

        store().repairFromOwnFiles(noteId, branchId)

        assertEquals(listOf(101L, 102L), store().readManifest(noteId, branchId).pages.sortedBy { it.pageIndex }.map { it.pageId })
        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
    }

    @Test
    fun `a repair keeps the transaction files in quarantine`() {
        writeOldBranch()
        val quarantine = NoteQuarantine(fileStore)
        BranchPageStore(fileStore, strokeManager, ProtoBuf, quarantine = quarantine).quarantineForRepair(noteId, branchId, "test")

        val kept = fileStore.quarantineDir(noteId).walkTopDown().map(File::getName).toList()
        assertTrue("$kept", (1..4).all { n -> kept.any { it.endsWith("page_transactions_$n.bin") } })
    }

    @Test
    fun `a converted branch takes new batches and compacts`() {
        writeOldBranch()
        val store = store()
        store.readManifest(noteId, branchId)
        val next = store.readManifest(noteId, branchId).nextTransactionSequence

        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(2))))
        assertEquals(next, store.readManifest(noteId, branchId).lastAppliedTransactionSequence)
        assertEquals(listOf(1, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())

        assertTrue(store.compact(noteId, branchId).skipped.isEmpty())
        assertEquals(0L, commitLog.length())
        assertEquals(listOf(1, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
    }

    /** The repair starts the missing log anew: the conversion must also say what of it is committed. */
    @Test
    fun `damage to a log the conversion wrote is found`() {
        writeOldBranch()
        pageLog.delete()
        rewriteManifest(version = 1, lastApplied = 0, next = 1, index = emptyMap())
        store().readManifest(noteId, branchId)
        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())

        pageLog.writeBytes(pageLog.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })

        org.junit.Assert.assertThrows(CorruptOperationLogException::class.java) { store().readPageStrokeData(noteId, branchId, page.pageId) }
    }

    /** Nothing about the other pages depends on a log the conversion did not write. */
    @Test
    fun `a damaged page log fails its page alone`() {
        val other = PageContentData(pageId = 102L, pageIndex = 1)
        writeOldBranch(listOf(page, other))
        transaction(5, 55L, listOf(7), committed = true, page = other)
        rewriteManifest(version = 1, lastApplied = 5, next = 6, index = mapOf(1 to 101L, 2 to 101L, 3 to 101L, 5 to 101L, 7 to 102L))
        appendOldRecord(pageLog(other), ByteArray(5) { 0x7f })

        store().readManifest(noteId, branchId)

        assertFalse(transactionsDir.exists())
        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        org.junit.Assert.assertThrows(CorruptOperationLogException::class.java) { store().readPageStrokeData(noteId, branchId, other.pageId) }
    }

    /** A crash after the commits were appended and before the directory went: converting again adds none. */
    @Test
    fun `converting again after a crash appends no commit twice`() {
        writeOldBranch()
        val saved = File(root, "saved-transactions")
        transactionsDir.copyRecursively(saved)
        store().readManifest(noteId, branchId)
        val converted = commitLog.length()
        saved.copyRecursively(transactionsDir)

        store().readManifest(noteId, branchId)

        assertEquals(converted, commitLog.length())
        assertFalse(transactionsDir.exists())
        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
    }

    /** A crash after the manifest was written and before any commit was appended. */
    @Test
    fun `converting again after the manifest alone was written keeps the strokes`() {
        writeOldBranch()
        val saved = File(root, "saved-transactions")
        transactionsDir.copyRecursively(saved)
        store().readManifest(noteId, branchId)
        commitLog.delete()
        saved.copyRecursively(transactionsDir)

        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        assertFalse(transactionsDir.exists())
    }

    /**
     * A newer build committed sequences 1..4 to `commit.log`; an older build, which knows no
     * `commit.log`, then refused the version 2 manifest, rebuilt, and numbered its transaction files
     * from 1 again with new nonces. Upgrading again must not take the leftover commits for these.
     */
    @Test
    fun `a commit log left from before a downgrade is not trusted`() {
        val newer = 73L
        val store = store()
        store.replaceFromLegacy(newer, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        (70..73).forEach { id ->
            store.appendMutations(newer, branchId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(id))))
        }
        val leftover = fileStore.branchPageCommitLogFile(newer, branchId).readBytes()
        writeOldBranch()
        commitLog.writeBytes(leftover)

        val manifest = store().readManifest(noteId, branchId)

        assertEquals(listOf(1, 2, 3, 5), store().readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        assertEquals(3L, manifest.lastAppliedTransactionSequence)
        assertEquals(4L, manifest.nextTransactionSequence)
        assertEquals(mapOf(1 to 101L, 2 to 101L, 3 to 101L, 5 to 101L), manifest.strokePageIndex)
    }

    @Test
    fun `the asset scan gives up on an unconverted branch with an unapplied commit`() {
        writeOldBranch()
        try {
            store().readAssetSourcesForScan(noteId, branchId)
            throw AssertionError("Expected the scan to give up")
        } catch (_: java.io.IOException) {
        }
        store().readManifest(noteId, branchId)
        assertEquals(listOf(page.pageId), store().readAssetSourcesForScan(noteId, branchId).pages.map { it.pageId })
    }

    private fun strokeData(id: Int, page: PageContentData) = StrokeData(
        id = id,
        points = listOf(PointData(id.toFloat(), 1f, 1f, 1L), PointData(id.toFloat() + 2f, 3f, 1f, 2L)),
        color = 0xFF000000.toInt(),
        width = 4f,
        toolType = 0,
        pageIndex = page.pageIndex,
        pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    /** The page-log record, routed record, index update and transaction as the previous version declared them. */
    @Serializable
    private data class OldRecord(
        val version: Int = 1,
        val transactionSequence: Long,
        val clearEpoch: Long,
        val operation: NoteOperation,
        @ProtoType(ProtoIntegerType.FIXED)
        val transactionNonce: Long = 0L,
    )

    @Serializable
    private data class OldRouted(val pageId: Long, val record: OldRecord)

    @Serializable
    private data class OldIndexUpdate(val strokeId: Int, val pageId: Long? = null)

    @Serializable
    private data class OldTransaction(
        val version: Int = 1,
        val sequence: Long,
        val committed: Boolean,
        val resultingClearEpoch: Long,
        val records: List<OldRouted>,
        val indexUpdates: List<OldIndexUpdate>,
        val pendingOperationDelta: Int,
        @ProtoType(ProtoIntegerType.FIXED)
        val nonce: Long = 0L,
    )
}
