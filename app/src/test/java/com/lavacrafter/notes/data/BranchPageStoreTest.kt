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
    fun `a batch too large for one commit record is committed in parts, in order`() {
        val page = PageContentData(pageId = 1L shl 40, pageIndex = 0)
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf, maxCommitBytes = 64)
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val before = store.readManifest(noteId, branchId)

        store.appendMutations(noteId, branchId, (1..40).map { BranchNoteMutation(branchId, OpType.ADD, testStroke(it, page)) })
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = (1..30).toList())))

        val after = BranchPageStore(fileStore, strokeManager, ProtoBuf).readManifest(noteId, branchId)
        assertEquals((31..40).toList(), store.readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        assertTrue("several commits", after.lastAppliedTransactionSequence - before.lastAppliedTransactionSequence > 2)
        assertEquals("the same generation", before.storageGeneration, after.storageGeneration)
        assertEquals("each change counted once", 41, after.pendingOperationCount - before.pendingOperationCount)
    }

    @Test
    fun `a single change too large for a commit record writes nothing`() {
        val page = PageContentData(pageId = 1L shl 40, pageIndex = 0)
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf, maxCommitBytes = 8)
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        val before = store.readManifest(noteId, branchId)

        try {
            store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(1_000_000_000, page))))
            throw AssertionError("expected the change to be refused")
        } catch (_: PageStoreCommitTooLargeException) {
        }

        val pageLog = File(File(File(fileStore.branchPageShardsDir(noteId, branchId), page.pageId.toString()), "g${before.storageGeneration}"), "strokes.ops")
        assertFalse("the page log took ${pageLog.length()} bytes of records nothing commits", pageLog.exists() && pageLog.length() > 0L)
        assertEquals(before, BranchPageStore(fileStore, strokeManager, ProtoBuf).readManifest(noteId, branchId))
    }

    @Test(expected = IOException::class)
    fun `previously read commit does not hide later commit log corruption`() {
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        val page = pages().first()
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(1, page))))
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(2, page))))
        assertEquals(listOf(1, 2), store.readPageStrokeData(noteId, branchId, page.pageId).map { it.id })
        // Damage to the first commit, with the second one's frame after it. The length stays: the
        // modification time tells the change, as it does on a device.
        val commitLog = fileStore.branchPageCommitLogFile(noteId, branchId)
        val modified = commitLog.lastModified()
        java.io.RandomAccessFile(commitLog, "rw").use { raf ->
            raf.seek(OperationLog.FRAME_HEADER_BYTES.toLong())
            val byte = raf.read()
            raf.seek(OperationLog.FRAME_HEADER_BYTES.toLong())
            raf.write(byte xor 0x10)
        }
        commitLog.setLastModified(modified + 2_000)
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
    fun `asset scan reads what commits not in the manifest made written`() {
        val pages = pages()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, pages.take(1), emptyList(), emptyList(), emptyList(), 0)
        store.applyPageList(noteId, branchId, pages)
        val manifestFile = fileStore.branchPageManifestFile(noteId, branchId)
        val unwritten = manifestFile.readBytes()
        store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(1, pages[1]))))
        val image = ImageObjectData(
            id = 5L, pageIndex = 1, pageId = pages[1].pageId, sourcePath = "images/a.png",
            xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f,
        )
        store.replaceImagePages(noteId, branchId, setOf(pages[1].pageId), listOf(image))
        // A power cut took the rename of the manifest the image save wrote.
        manifestFile.writeBytes(unwritten)

        val scanned = BranchPageStore(fileStore, strokeManager, ProtoBuf).readAssetSourcesForScan(noteId, branchId)

        assertEquals(pages.map { it.pageId }, scanned.pages.map { it.pageId })
        assertEquals(listOf("images/a.png"), scanned.images.map { it.sourcePath })
    }

    /** The second note's manifest is stored after each batch, as versions before this did. */
    @Test
    fun `commits applied together give the manifest they give one by one`() {
        val pages = pages()
        val unwritten = PageContentData(pageId = 303L, pageIndex = 2)
        val each = noteId + 1L
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        listOf(noteId, each).forEach { note ->
            store.replaceFromLegacy(note, branchId, pages, listOf(strokeData(1, pages[0]), strokeData(2, pages[1])), emptyList(), emptyList(), 3)
            store.applyPageList(note, branchId, pages + unwritten)
        }
        fun add(id: Int, page: PageContentData) = BranchNoteMutation(branchId, OpType.ADD, testStroke(id, page))
        fun remove(vararg ids: Int) = BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = ids.toList())
        val clear = BranchNoteMutation(branchId, OpType.CLEAR)
        listOf(
            listOf(add(3, pages[0]), add(4, pages[1])),
            listOf(add(1, pages[1])),
            listOf(remove(3), add(5, unwritten)),
            listOf(remove(5), add(3, pages[0])),
            listOf(clear),
            listOf(add(6, pages[0]), add(7, unwritten)),
            listOf(remove(6), clear, add(8, pages[1])),
            listOf(add(9, pages[0])),
        ).forEachIndexed { index, batch ->
            listOf(noteId, each).forEach { note -> store.appendMutations(note, branchId, batch) }
            val stored = BranchPageStore(fileStore, strokeManager, ProtoBuf).readManifest(each, branchId)
            RecoverableCompressedSnapshotStore(ProtoBuf)
                .write(fileStore.branchPageManifestFile(each, branchId), PageStoreManifestSnapshot.serializer(), stored)
            assertEquals("batch $index", stored, BranchPageStore(fileStore, strokeManager, ProtoBuf).readManifest(noteId, branchId))
        }
        val manifest = store.readManifest(noteId, branchId)
        assertEquals(mapOf(8 to pages[1].pageId, 9 to pages[0].pageId), manifest.strokePageIndex)
        assertEquals(2L, manifest.clearEpoch)
        assertEquals(emptySet<Long>(), manifest.unwrittenPageIds)
    }

    /**
     * The commit log cannot be read, so it does not say how high its sequences go, and the manifest
     * lacks all of them. If the log can be read again after the rebuild, they must not count there.
     */
    @Test
    fun `a rebuild over an unreadable commit log numbers its transactions above the log's`() {
        val page = pages().first()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        (1..5).forEach { store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(it, page)))) }
        val commitLog = fileStore.branchPageCommitLogFile(noteId, branchId)
        val readable = commitLog.readBytes()
        commitLog.writeBytes(readable.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        try {
            BranchPageStore(fileStore, strokeManager, ProtoBuf, afterGenerationPublished = {
                throw IOException("simulated crash before the commit log is emptied")
            }).replaceFromLegacy(noteId, branchId, listOf(page), listOf(strokeData(10, page)), emptyList(), emptyList(), 0)
            throw AssertionError("Expected simulated interruption")
        } catch (failure: IOException) {
            assertTrue(failure.toString(), failure.message!!.startsWith("simulated"))
        }
        commitLog.writeBytes(readable)

        val recovered = BranchPageStore(fileStore, strokeManager, ProtoBuf)
        assertEquals(mapOf(10 to page.pageId), recovered.readManifest(noteId, branchId).strokePageIndex)
        recovered.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(11, page))))
        assertEquals(listOf(10, 11), recovered.readPageStrokeData(noteId, branchId, page.pageId).map { it.id })
    }

    /** Sessions hold revisions that no stored manifest ever had. */
    @Test
    fun `a rebuild over a damaged manifest goes above the revisions of commits it lacked`() {
        val page = pages().first()
        val store = BranchPageStore(fileStore, strokeManager, ProtoBuf, unknownRevisionFloor = { 1L })
        store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)
        (1..5).forEach { store.appendMutations(noteId, branchId, listOf(BranchNoteMutation(branchId, OpType.ADD, testStroke(it, page)))) }
        val seen = store.readManifest(noteId, branchId).revision
        fileStore.branchPageManifestFile(noteId, branchId).writeText("not a manifest")

        val rebuilt = store.replaceFromLegacy(noteId, branchId, listOf(page), emptyList(), emptyList(), emptyList(), 0)

        assertTrue("$seen then ${rebuilt.revision}", rebuilt.revision > seen)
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
