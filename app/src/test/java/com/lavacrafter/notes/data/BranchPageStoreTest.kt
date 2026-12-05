// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.RectF
import android.graphics.Color
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.io.File
import java.io.IOException
import java.nio.file.Files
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class BranchPageStoreTest {
    private lateinit var root: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var strokeManager: StrokeManager
    private val noteId = 71L
    private val branchId = DEFAULT_NOTE_BRANCH_ID

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        root = Files.createTempDirectory("branch-page-store").toFile()
        fileStore = NoteContentFileStore(context, root)
        strokeManager = StrokeManager()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `page-only read does not touch another page shard`() {
        val reads = mutableListOf<String>()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf, onFileRead = { reads += it.path })
        val pages = pages()
        store.replaceFromLegacy(
            noteId,
            branchId,
            pages,
            listOf(strokeData(1, pages[0]), strokeData(2, pages[1])),
            emptyList(),
            emptyList(),
            pendingOperationCount = 0,
        )
        val manifest = store.readManifest(noteId, branchId)
        val otherSnapshot = File(
            File(File(fileStore.branchPageShardsDir(noteId, branchId), pages[1].pageId.toString()), "g${manifest.storageGeneration}"),
            "strokes.snapshot",
        )
        otherSnapshot.writeText("corrupt-other-page")
        reads.clear()

        val loaded = store.readPageStrokeData(noteId, branchId, pages[0].pageId)

        assertEquals(listOf(1), loaded.map { it.id })
        assertFalse(reads.any { it.contains("/pages/${pages[1].pageId}/") })
    }

    /** A whole-note build releases each page's stored data once that page is built. */
    @Test
    fun `aggregate build takes each page's data as it builds it`() {
        // No strokes: a JVM test cannot build native ink. The release is per page either way.
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, pages(), emptyList(), emptyList(), emptyList(), pendingOperationCount = 0)
        val data = store.readAggregateData(noteId, branchId)
        assertEquals(2, data.pages.size)
        val unbuiltWhileBuilding = mutableListOf<Int>()

        val aggregate = store.buildAggregate(data, checkActive = { unbuiltWhileBuilding += data.pages.size })

        assertEquals(2, aggregate.manifest.pages.size)
        assertEquals("page 1 is taken when its build starts, page 2 when its build starts", listOf(1, 0), unbuiltWhileBuilding.distinct())
        assertTrue(data.pages.isEmpty())
    }

    @Test
    fun `math-only page read matches normal read order and rejects unknown page`() {
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        val page = pages().first()
        val widgets = listOf(MathWidget(id = 20L, notePageId = page.pageId), MathWidget(id = 10L, notePageId = page.pageId))
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), widgets, 0)
        val manifest = store.readManifest(noteId, branchId)

        val normal = store.readPage(noteId, branchId, manifest, page.pageId)
        assertEquals(normal.mathWidgets, store.readPageMathWidgets(noteId, branchId, manifest, page.pageId))
        assertEquals(listOf(20L, 10L), normal.mathWidgets.map { it.id })
        assertTrue(normal.strokes.isEmpty())
        try {
            store.readPageMathWidgets(noteId, branchId, manifest, 999L)
            throw AssertionError("Expected unknown page rejection")
        } catch (_: IOException) {
        }
    }

    @Test
    fun `shard reads reuse the commit log until it changes on disk`() {
        val reads = mutableListOf<File>()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf, onFileRead = { reads += it })
        val page = pages().first()
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        store.appendMutations(noteId, branchId, (1..1000).map { id ->
            BranchNoteMutation(branchId, OpType.ADD, testStroke(id, page))
        })
        val commitLog = fileStore.branchPageCommitLogFile(noteId, branchId)
        assertFalse(fileStore.branchPageTransactionsDir(noteId, branchId).exists())
        repeat(2) {
            reads.clear()
            assertEquals((1..1000).toList(), store.readPageStrokeData(noteId, branchId, page.pageId).map { it.id })
            // Its own append left the log known: no read at all.
            assertEquals(0, reads.count { it == commitLog })
        }
        reads.clear()
        val reopened = BranchPageStore(fileStore, strokeManager, ProtoBuf, onFileRead = { reads += it })
        assertEquals((1..1000).toList(), reopened.readPageStrokeData(noteId, branchId, page.pageId).map { it.id })
        assertEquals("a new store reads it once, for the manifest and the shard together", 1, reads.count { it == commitLog })

        assertTrue(commitLog.delete())
        reads.clear()
        assertTrue(store.readPageStrokeData(noteId, branchId, page.pageId).isEmpty())
        // Without their commits the records do not count; a changed log is read again.
        assertEquals(1, reads.count { it == commitLog })
    }

    @Test
    fun `a stroke batch writes its records once, in the page log`() {
        val page = pages().first()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val commitLog = fileStore.branchPageCommitLogFile(noteId, branchId)
        val pageLog = File(File(File(fileStore.branchPageShardsDir(noteId, branchId), page.pageId.toString()), "g1"), "strokes.ops")
        store.appendMutations(noteId, branchId, (1..200).map { id -> BranchNoteMutation(branchId, OpType.ADD, testStroke(id, page)) })

        assertTrue("the strokes are in the page log", pageLog.length() > 200 * 20)
        // Sequence, nonce, page and 200 index entries: a few bytes per stroke, no points.
        assertTrue("commit record of ${commitLog.length()} bytes", commitLog.length() < 200 * 10)
        assertEquals(2, store.readManifest(noteId, branchId).version)
    }

    @Test
    fun `clearing logs no removal per stroke`() {
        val page = pages().first()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        store.appendMutations(noteId, branchId, (1..2000).map { id -> BranchNoteMutation(branchId, OpType.ADD, testStroke(id, page)) })
        val commitLog = fileStore.branchPageCommitLogFile(noteId, branchId)
        val before = commitLog.length()

        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.CLEAR)))

        assertTrue("clear commit of ${commitLog.length() - before} bytes", commitLog.length() - before < 64)
        assertTrue(store.readManifest(noteId, branchId).strokePageIndex.isEmpty())
        assertTrue(BranchPageStore(fileStore, strokeManager, ProtoBuf).readPageStrokeData(noteId, branchId, page.pageId).isEmpty())
    }

    /** Each index update costs about 15 bytes here, so 150 000 of them exceed the 2 MiB record limit. */
    @Test
    fun `a batch too large for one commit record writes nothing`() {
        val page = PageContentData(pageId = 1L shl 40, pageIndex = 0)
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val before = store.readManifest(noteId, branchId)
        val batch = (0 until 150_000).map { BranchNoteMutation(branchId, OpType.ADD, testStroke(1_000_000_000 + it, page)) }

        try {
            store.appendMutations(noteId, branchId, batch)
            throw AssertionError("expected the batch to be refused")
        } catch (_: PageStoreCommitTooLargeException) {
        }

        val pageLog = File(File(File(fileStore.branchPageShardsDir(noteId, branchId), page.pageId.toString()), "g${before.storageGeneration}"), "strokes.ops")
        assertFalse("the page log took ${pageLog.length()} bytes of records nothing commits", pageLog.exists() && pageLog.length() > 0L)
        assertEquals(before, BranchPageStore(fileStore, strokeManager, ProtoBuf).readManifest(noteId, branchId))
    }

    @Test(expected = IOException::class)
    fun `manifest recovery still rejects corrupt unpublished transactions`() {
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, pages(), emptyList(), emptyList(), emptyList(), 0)
        val transaction = File(fileStore.branchPageTransactionsDir(noteId, branchId), "1.bin")
        transaction.parentFile!!.mkdirs()
        transaction.writeText("corrupt unpublished transaction")
        store.readManifest(noteId, branchId)
    }

    @Test(expected = IOException::class)
    fun `previously read commit does not hide later commit log corruption`() {
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        val page = pages().first()
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(1, page))))
        assertEquals(listOf(1), store.readPageStrokeData(noteId, branchId, page.pageId).map { it.id })
        fileStore.branchPageCommitLogFile(noteId, branchId).writeText("corrupt commit log")
        store.readPageStrokeData(noteId, branchId, page.pageId)
    }

    @Test
    fun `remove move clear and committed crash recovery preserve routing`() {
        val pages = pages()
        BranchPageStore(fileStore, strokeManager, ProtoBuf).replaceFromLegacy(
            noteId,
            branchId,
            pages,
            listOf(strokeData(1, pages[0]), strokeData(2, pages[0])),
            emptyList(),
            emptyList(),
            pendingOperationCount = 0,
        )
        val moved = testStroke(1, pages[1])
        var interrupt = true
        val crashingStore = BranchPageStore(
            fileStore,
            strokeManager,
            ProtoBuf,
            afterTransactionCommitted = {
                if (interrupt) {
                    interrupt = false
                    throw IOException("simulated process death")
                }
            },
        )
        try {
            crashingStore.appendMutations(
                noteId,
                branchId,
                listOf(BranchNoteMutation(branchId, OpType.ADD, moved)),
            )
            throw AssertionError("Expected simulated interruption")
        } catch (_: IOException) {
        }

        val recovered = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        assertTrue(recovered.readPageStrokeData(noteId, branchId, pages[0].pageId).none { it.id == 1 })
        assertEquals(listOf(1), recovered.readPageStrokeData(noteId, branchId, pages[1].pageId).map { it.id })

        val afterClear = testStroke(3, pages[1])
        recovered.appendMutations(
            noteId,
            branchId,
            listOf(
                BranchNoteMutation(branchId, OpType.CLEAR),
                BranchNoteMutation(branchId, OpType.ADD, afterClear),
                BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(999)),
            ),
        )

        assertTrue(recovered.readPageStrokeData(noteId, branchId, pages[0].pageId).isEmpty())
        assertEquals(listOf(3), recovered.readPageStrokeData(noteId, branchId, pages[1].pageId).map { it.id })
    }

    @Test
    fun `compaction keeps content revision while content writes advance it`() {
        val pages = pages()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(
            noteId, branchId, pages, listOf(strokeData(1, pages[0])), emptyList(), emptyList(),
            pendingOperationCount = 0,
        )
        val published = store.readManifest(noteId, branchId)
        assertEquals(published.revision, published.effectiveContentRevision)

        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(2, pages[0]))))
        val edited = store.readManifest(noteId, branchId)
        assertEquals(edited.revision, edited.effectiveContentRevision)
        assertTrue(edited.effectiveContentRevision > published.effectiveContentRevision)

        store.compact(noteId, branchId)
        val compacted = store.readManifest(noteId, branchId)
        assertTrue(compacted.revision > edited.revision)
        assertEquals(edited.effectiveContentRevision, compacted.effectiveContentRevision)
        assertEquals(listOf(1, 2), store.readPageStrokeData(noteId, branchId, pages[0].pageId).map { it.id })

        store.replaceMathPage(noteId, branchId, pages[1].pageIndex, emptyList())
        val mathChanged = store.readManifest(noteId, branchId)
        assertEquals(mathChanged.revision, mathChanged.effectiveContentRevision)
    }

    @Test
    fun `compaction rewrites only shards with operation records and keeps clear semantics`() {
        val pages = pages()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(
            noteId, branchId, pages, listOf(strokeData(1, pages[0]), strokeData(2, pages[1])), emptyList(), emptyList(),
            pendingOperationCount = 0,
        )
        val generation = store.readManifest(noteId, branchId).storageGeneration
        fun snapshot(page: PageContentData) = File(
            File(File(fileStore.branchPageShardsDir(noteId, branchId), page.pageId.toString()), "g$generation"),
            "strokes.snapshot",
        )
        val untouched = snapshot(pages[1])
        val untouchedBytes = untouched.readBytes()
        assertTrue(untouched.setLastModified(1_000L))
        assertTrue(snapshot(pages[0]).setLastModified(1_000L))

        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(3, pages[0]))))
        store.compact(noteId, branchId)

        assertTrue(snapshot(pages[0]).lastModified() != 1_000L)
        assertEquals(1_000L, untouched.lastModified())
        assertTrue(untouchedBytes.contentEquals(untouched.readBytes()))
        assertEquals(listOf(1, 3), store.readPageStrokeData(noteId, branchId, pages[0].pageId).map { it.id })
        assertEquals(listOf(2), store.readPageStrokeData(noteId, branchId, pages[1].pageId).map { it.id })

        // CLEAR writes no shard records; the skipped shards' older-epoch snapshots must stay empty.
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.CLEAR)))
        store.compact(noteId, branchId)
        assertTrue(store.readPageStrokeData(noteId, branchId, pages[0].pageId).isEmpty())
        assertTrue(store.readPageStrokeData(noteId, branchId, pages[1].pageId).isEmpty())

        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(4, pages[1]))))
        store.compact(noteId, branchId)
        val reopened = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        assertTrue(reopened.readPageStrokeData(noteId, branchId, pages[0].pageId).isEmpty())
        assertEquals(listOf(4), reopened.readPageStrokeData(noteId, branchId, pages[1].pageId).map { it.id })
    }

    @Test
    fun `manifest written before content revision existed treats revision as content revision`() {
        val legacy = PageStoreManifestSnapshot(branchId = branchId, revision = 7L, pages = pages())
        val decoded = ProtoBuf.decodeFromByteArray(
            PageStoreManifestSnapshot.serializer(),
            ProtoBuf.encodeToByteArray(PageStoreManifestSnapshot.serializer(), legacy),
        )

        assertEquals(0L, decoded.contentRevision)
        assertEquals(7L, decoded.effectiveContentRevision)
        val compacted = decoded.copy(revision = 8L, contentRevision = decoded.effectiveContentRevision)
        assertEquals(7L, compacted.effectiveContentRevision)
    }

    @Test
    fun `asset scan gives up while a committed transaction is not in the manifest`() {
        val pages = pages()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, pages, listOf(strokeData(1, pages[0])), emptyList(), emptyList(), 0)
        val manifestFile = fileStore.branchPageManifestFile(noteId, branchId)
        val beforeTransaction = manifestFile.readBytes()
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.CLEAR)))
        // A crash after the transaction committed and before the manifest was rewritten.
        manifestFile.writeBytes(beforeTransaction)

        val reopened = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        try {
            reopened.readAssetSourcesForScan(noteId, branchId)
            throw AssertionError("Expected the scan to give up")
        } catch (_: IOException) {
        }
        // Opening the branch applies the transaction; the scan then reads it.
        reopened.readManifest(noteId, branchId)
        assertEquals(pages.map { it.pageId }, reopened.readAssetSourcesForScan(noteId, branchId).pages.map { it.pageId })
    }

    @Test
    fun `published generation ignores old committed transactions after interrupted pruning`() {
        val pages = pages()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, pages, listOf(strokeData(1, pages[0])), emptyList(), emptyList(), 0)
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.CLEAR)))
        val previous = store.readManifest(noteId, branchId)
        assertEquals(1L, previous.lastAppliedTransactionSequence)
        try {
            BranchPageStore(fileStore, strokeManager, ProtoBuf, afterGenerationPublished = {
                throw IOException("simulated crash before transaction pruning")
            }).replaceFromLegacy(noteId, branchId, pages, listOf(strokeData(3, pages[0])), emptyList(), emptyList(), 0)
            throw AssertionError("Expected simulated interruption")
        } catch (_: IOException) {
        }

        val recovered = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        assertTrue("the old generation's commit is still logged", fileStore.branchPageCommitLogFile(noteId, branchId).length() > 0L)
        assertEquals(listOf(3), recovered.readPageStrokeData(noteId, branchId, pages[0].pageId).map { it.id })
        assertEquals(1L, recovered.readManifest(noteId, branchId).lastAppliedTransactionSequence)
        recovered.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(4, pages[0]))))
        assertEquals(listOf(3, 4), recovered.readPageStrokeData(noteId, branchId, pages[0].pageId).map { it.id })
        assertEquals(2L, recovered.readManifest(noteId, branchId).lastAppliedTransactionSequence)
    }

    @Test
    fun `migration does not rebind stale positive page id by legacy page index`() {
        val pages = pages()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(
            noteId,
            branchId,
            pages,
            listOf(strokeData(8, pages[1]).copy(pageId = 999_999L)),
            emptyList(),
            emptyList(),
            pendingOperationCount = 0,
        )

        assertTrue(store.readPageStrokeData(noteId, branchId, pages[1].pageId).isEmpty())
    }

    private fun pages(): List<PageContentData> = listOf(
        PageContentData(pageId = 101L, pageIndex = 0),
        PageContentData(pageId = 202L, pageIndex = 1),
    )

    private fun strokeData(id: Int, page: PageContentData) = StrokeData(
        id = id,
        points = listOf(
            PointData(id.toFloat(), 1f, 1f, 1L),
            PointData(id.toFloat() + 2f, 3f, 1f, 2L),
        ),
        color = 0xFF000000.toInt(),
        width = 4f,
        toolType = 0,
        pageIndex = page.pageIndex,
        pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    private fun testStroke(id: Int, page: PageContentData): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        bounds = RectF(id.toFloat(), 1f, id.toFloat() + 2f, 3f),
        points = listOf(
            StrokePoint(id.toFloat(), 1f, 1f, 1L),
            StrokePoint(id.toFloat() + 2f, 3f, 1f, 2L),
        ),
        pageIndex = page.pageIndex,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
        pageId = page.pageId,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
