// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.content.Context
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchStore
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.NoteQuarantine
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.sync.asset.AssetHashes
import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.asset.AssetTransfers
import com.lavacrafter.notes.sync.asset.PartialAssets
import com.lavacrafter.notes.sync.engine.Device
import com.lavacrafter.notes.sync.engine.Link
import com.lavacrafter.notes.sync.engine.SyncConfig
import com.lavacrafter.notes.sync.engine.TestClock
import com.lavacrafter.notes.sync.model.ContentHash
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The files of real notes: which are missing, which a peer gets, and what adding one does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NoteAssetStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
    private val uuid = UUID.randomUUID().toString()

    /** The library: UUIDs by note ID. */
    private val library = hashMapOf(noteId to uuid)
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var repository: NoteContentRepository

    private inner class Scope(private vararg val noteIds: Long) : AssetScope {
        override suspend fun noteUuids() = noteIds.toList().mapNotNull(library::get)
        override suspend fun noteId(noteUuid: String) = noteIds.firstOrNull { library[it] == noteUuid }
    }

    private lateinit var store: NoteAssetStore

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        fileStore = NoteContentFileStore(context)
        repository = NoteContentRepository(context, StrokeManager(), null, noteUuid = { library[it] })
        store = NoteAssetStore(repository.noteAssets, Scope(noteId))
        runBlocking { repository.loadPageContents(noteId) }
    }

    @After
    fun tearDown() {
        library.keys.forEach(fileStore::deleteNoteFiles)
    }

    private fun ref(path: String) = AssetRef(uuid, path)

    private fun pathOf(content: ByteArray, directory: String = "images", extension: String = "png") =
        "$directory/${ContentHash.of(content).toHex()}.$extension"

    private fun assetFile(path: String, id: Long = noteId) = File(fileStore.noteDir(id), path)

    private fun setImages(vararg paths: String, branchId: String = DEFAULT_NOTE_BRANCH_ID, id: Long = noteId) = runBlocking {
        val page = repository.loadPageContents(id, branchId).first()
        repository.saveImageObjects(
            id, branchId,
            paths.mapIndexed { i, path ->
                ImageObjectData(id = i + 1L, pageIndex = 0, pageId = page.pageId, sourcePath = path, xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f)
            },
        )
    }

    private fun setPdf(path: String, branchId: String = DEFAULT_NOTE_BRANCH_ID, id: Long = noteId) = runBlocking {
        val pages = repository.loadPageContents(id, branchId)
        val background = PageBackgroundData(PageBackgroundKind.PDF_PAGE, assetPath = path, pdfSourcePageIndex = 0)
        repository.savePageContents(id, branchId, listOf(pages.first().copy(pageKind = NotePageKind.PDF, background = background)) + pages.drop(1))
    }

    private fun missingPaths() = store.missing().map { assertEquals(uuid, it.noteUuid); it.path }.toSet()

    private fun received(content: ByteArray): File = folder.newFile().also { it.writeBytes(content) }

    private fun add(path: String, content: ByteArray): Boolean = store.add(ref(path), received(content), ContentHash.of(content))

    private fun put(path: String, content: ByteArray, id: Long = noteId) {
        assetFile(path, id).also { it.parentFile!!.mkdirs() }.writeBytes(content)
    }

    private fun collectGarbage() = runBlocking { repository.runPendingAssetGc(noteId) }

    @Test
    fun everyBranchTellsWhatIsMissing() {
        setPdf("pdf/My notes.pdf")
        setImages("images/image_1.png", "bare.webp", "images/there.png")
        val copy = runBlocking { repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy") }
        setImages("images/only in the copy.png", branchId = copy.branchId)
        put("images/there.png", byteArrayOf(1))

        assertEquals(setOf("pdf/My notes.pdf", "images/image_1.png", "images/bare.webp", "images/only in the copy.png"), missingPaths())
    }

    @Test
    fun aPathThatNamesNoFileOfTheNoteIsNotAskedForAndHidesNoOther() {
        setImages("../../outside.png", "/etc/passwd", "images/sub/deep.png", "images/half.png.tmp", "images/good.png")
        assertEquals(setOf("images/good.png"), missingPaths())
    }

    @Test
    fun aBranchThatCannotBeReadHidesOnlyItself() {
        val copy = runBlocking { repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy") }
        setImages("images/main.png")
        setImages("images/copy.png", branchId = copy.branchId)
        val manifest = fileStore.branchPageManifestFile(noteId, DEFAULT_NOTE_BRANCH_ID)
        val good = manifest.readBytes()
        manifest.writeText("corrupt")
        assertEquals(setOf("images/copy.png"), missingPaths())
        // Nothing wrote the note since, and still it is read again.
        manifest.writeBytes(good)
        assertEquals(setOf("images/main.png", "images/copy.png"), missingPaths())
    }

    @Test
    fun whatIsMissingFollowsTheFilesAndTheNote() {
        val content = byteArrayOf(1, 2, 3)
        setImages(pathOf(content), "images/other.png")
        assertEquals(setOf(pathOf(content), "images/other.png"), missingPaths())
        assertTrue(add(pathOf(content), content))
        assertEquals(setOf("images/other.png"), missingPaths())
        setImages("images/new.png")
        assertEquals(setOf("images/new.png"), missingPaths())
    }

    /** A note with [count] pages and one image on each, `images/<index>.png`; returns the page IDs. */
    private suspend fun fillPages(count: Int): List<Long> {
        repeat(count - 1) { repository.addStandardPage(noteId, null) }
        val pageIds = repository.loadPageContents(noteId).map { it.pageId }
        saveImages(pageIds.mapIndexed { i, pageId -> pageId to "images/$i.png" })
        return pageIds
    }

    private suspend fun saveImages(images: List<Pair<Long, String>>) {
        val pages = repository.loadPageContents(noteId).associateBy { it.pageId }
        repository.saveImageObjects(
            noteId, DEFAULT_NOTE_BRANCH_ID,
            images.mapIndexed { i, (pageId, path) ->
                val index = pages.getValue(pageId).pageIndex
                ImageObjectData(id = i + 1L, pageIndex = index, pageId = pageId, sourcePath = path, xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f)
            },
        )
    }

    /** The note's files under [lock], with [onImagesRead] called for every images file read. */
    private fun access(lock: NoteReadLock, onImagesRead: () -> Unit = {}) = NoteAssetAccess(
        fileStore, NoteBranchStore(fileStore, ProtoBuf),
        BranchPageStore(fileStore, StrokeManager(), ProtoBuf, onFileRead = { if (it.name == "objects.bin") onImagesRead() }),
        NoteQuarantine(fileStore), lock, { _, _ -> true }, {}, {},
    )

    @Test
    fun theLockIsHeldForAFewPagesAtATime() = runBlocking {
        fillPages(40)
        val readInHold = mutableListOf<Int>()
        var held = false
        val lock = object : NoteReadLock {
            override suspend fun <T> read(noteId: Long, block: suspend () -> T): T {
                check(!held)
                held = true
                readInHold += 0
                return try { block() } finally { held = false }
            }
            override fun writeGeneration(noteId: Long): Long = 0L
        }
        val access = access(lock) {
            assertTrue(held)
            readInHold[readInHold.lastIndex]++
        }
        assertEquals(List(40) { "images/$it.png" }.toSet(), access.missing(noteId).toSet())
        assertEquals(40, readInHold.sum())
        assertTrue("$readInHold", readInHold.all { it <= NoteObjectScanner.BATCH_PAGES })
        readInHold.clear()
        access.missing(noteId)
        assertEquals("nothing was written", 0, readInHold.size)
    }

    @Test
    fun aNoteWrittenWhileItIsReadIsReadToItsEndAndAgainNextTime() = runBlocking {
        val pageIds = fillPages(40)
        val images = pageIds.mapIndexed { i, pageId -> pageId to "images/$i.png" }
        var generation = 0L
        var reads = 0
        val lock = object : NoteReadLock {
            override suspend fun <T> read(noteId: Long, block: suspend () -> T): T {
                // After the branches and one batch of pages: one page goes, one that was read changes, and one that was not.
                if (++reads == 3) {
                    repository.deletePage(noteId, pageIds[30])
                    saveImages(images.filter { it.first != pageIds[30] } + listOf(pageIds[0] to "images/first.png", pageIds[39] to "images/last.png"))
                    generation++
                }
                return block()
            }
            override fun writeGeneration(noteId: Long): Long = generation
        }
        val access = access(lock)
        val now = List(40) { "images/$it.png" }.toSet() - "images/30.png" + "images/last.png"
        assertEquals(now, access.missing(noteId).toSet())
        assertEquals(now + "images/first.png", access.missing(noteId).toSet())
    }

    @Test
    fun aPeerGetsOnlyCompleteFilesOfTheNotesInItsScope() {
        put("images/a.png", byteArrayOf(1))
        put("images/sub/a.png", byteArrayOf(1))
        assertEquals(assetFile("images/a.png"), store.file(ref("images/a.png")))
        assertNull("a directory", store.file(ref("images/sub")))
        assertNull("another note", store.file(AssetRef(UUID.randomUUID().toString(), "images/a.png")))
        assertNull("out of scope", NoteAssetStore(repository.noteAssets, Scope()).file(ref("images/a.png")))

        put("secret.png", byteArrayOf(1))
        put("images/import-1.tmp", byteArrayOf(1))
        put("images/a.png.bak", byteArrayOf(1))
        put("images/a.backup", byteArrayOf(1))
        val outside = folder.newFile("outside.png").also { it.writeBytes(byteArrayOf(1)) }
        Files.createSymbolicLink(assetFile("images/link.png").toPath(), outside.toPath())
        val refused = listOf(
            "", "images", "images/", "images/.", "images/..", "images/../secret.png", "images/sub/a.png", "images//a.png",
            "/images/a.png", "./images/a.png", outside.path, "images\\a.png", "images/..\\secret.png", "images/a.png\u0000", "secret.png",
            "branches.bin", "branches/$DEFAULT_NOTE_BRANCH_ID", "quarantine/a.png", "images/import-1.tmp", "images/a.png.bak", "images/a.backup",
            "images/link.png", "images/absent.png",
        )
        for (path in refused) {
            assertNull(path, store.file(ref(path)))
            if (path != "images/absent.png") assertFalse(path, add(path, byteArrayOf(2)))
        }
        assertArrayEquals(byteArrayOf(1), outside.readBytes())

        // A whole directory that leads elsewhere.
        val elsewhere = folder.newFolder("elsewhere").also { File(it, "b.pdf").writeBytes(byteArrayOf(1)) }
        Files.createSymbolicLink(fileStore.pdfAssetsDir(noteId).toPath(), elsewhere.toPath())
        assertNull(store.file(ref("pdf/b.pdf")))
    }

    @Test
    fun aFileJustAddedSurvivesTheGarbageCollection() {
        val content = byteArrayOf(1, 2, 3)
        setImages("images/dropped.png", pathOf(content))
        store.missing()
        // Dropping a page's reference asks for a collection.
        runBlocking { repository.addStandardPage(noteId, null) }
        val second = runBlocking { repository.loadPageContents(noteId) }.last()
        runBlocking { repository.deletePage(noteId, second.pageId) }
        assertTrue(add(pathOf(content), content))
        assertEquals(emptyList<File>(), collectGarbage()!!.deletedFiles)
        assertArrayEquals(content, assetFile(pathOf(content)).readBytes())
    }

    @Test
    fun aFileWhoseReferenceWentWhileItWasOnItsWayIsCollected() {
        val content = byteArrayOf(1, 2, 3)
        setImages(pathOf(content))
        assertEquals(1, store.missing().size)
        setImages()
        collectGarbage()
        assertFalse(fileStore.assetGcPendingFile(noteId).exists())

        assertTrue(add(pathOf(content), content))

        assertTrue(assetFile(pathOf(content)).exists())
        assertEquals(1, collectGarbage()!!.deletedFiles.size)
        assertFalse(assetFile(pathOf(content)).exists())
    }

    @Test
    fun aFileThatIsStillReferredToAsksForNoCollection() {
        val content = byteArrayOf(1, 2, 3)
        setImages(pathOf(content))
        collectGarbage()
        fileStore.previewStaleMarkerFile(noteId).delete()
        val generation = repository.storedWriteGeneration(noteId)
        store.missing()
        assertTrue(add(pathOf(content), content))
        assertFalse(fileStore.assetGcPendingFile(noteId).exists())
        assertTrue("the preview may show it now", fileStore.previewStaleMarkerFile(noteId).exists())
        assertEquals("an open note need not read its page list again", generation, repository.storedWriteGeneration(noteId))
    }

    @Test
    fun aFileThatCannotBeAddedIsNotTakenForOneOfADeletedNote() {
        val content = byteArrayOf(1, 2, 3)
        setImages(pathOf(content))
        val directory = fileStore.imageAssetsDir(noteId)
        directory.deleteRecursively()
        assertTrue(directory.createNewFile())
        assertThrows(IOException::class.java) { add(pathOf(content), content) }
        assertEquals(setOf(pathOf(content)), missingPaths())
    }

    @Test
    fun thePreviewIsStaleAlsoWhenAddingTheFileIsCutShort() {
        val content = byteArrayOf(1, 2, 3)
        setImages(pathOf(content))
        fileStore.previewStaleMarkerFile(noteId).delete()
        StorageWriteProbe.observer = StorageWriteObserver {
            if (it.kind == StorageWriteKind.ASSET_PUBLISH && it.phase == StorageWritePhase.AFTER) throw IOException("cut short")
        }
        try {
            assertThrows(IOException::class.java) { add(pathOf(content), content) }
        } finally {
            StorageWriteProbe.observer = null
        }
        assertTrue(assetFile(pathOf(content)).exists())
        assertTrue(fileStore.previewStaleMarkerFile(noteId).exists())
    }

    @Test
    fun aNoteDeletedMeanwhileIsNotCreatedAgain() {
        val content = byteArrayOf(1, 2, 3)
        setImages(pathOf(content))
        store.missing()
        // Only the row, as in the middle of a deletion.
        library.remove(noteId)
        assertFalse(add(pathOf(content), content))
        assertFalse(runBlocking { repository.noteAssets.add(noteId, uuid, pathOf(content), received(content), ContentHash.of(content)) })
        assertFalse(assetFile(pathOf(content)).exists())
        // Only the files.
        library[noteId] = uuid
        repository.deleteNoteFiles(noteId)
        assertFalse(add(pathOf(content), content))
        assertFalse(fileStore.noteDir(noteId).exists())
    }

    @Test
    fun aFileThatIsThereIsReusedReplacedOrKept() {
        val content = byteArrayOf(1, 2, 3)
        put(pathOf(content), content)
        assertTrue(add(pathOf(content), content))
        assertFalse(fileStore.quarantineDir(noteId).exists())

        put(pathOf(content), byteArrayOf(9))
        assertTrue(add(pathOf(content), content))
        assertArrayEquals(content, assetFile(pathOf(content)).readBytes())
        val kept = fileStore.quarantineDir(noteId).listFiles()!!.single()
        assertArrayEquals(byteArrayOf(9), File(kept, assetFile(pathOf(content)).name).readBytes())

        put("pdf/My notes.pdf", byteArrayOf(7))
        assertTrue(add("pdf/My notes.pdf", content))
        assertArrayEquals(byteArrayOf(7), assetFile("pdf/My notes.pdf").readBytes())
    }

    /** Two notes with one UUID, as two devices have them. */
    @Test
    fun aNoteGetsItsFilesFromAPeer() {
        val pdf = Random(1).nextBytes(300_000)
        val image = Random(2).nextBytes(5_000)
        val peerNoteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        library[peerNoteId] = uuid
        runBlocking { repository.loadPageContents(peerNoteId) }
        for (id in listOf(noteId, peerNoteId)) {
            setPdf("pdf/My notes.pdf", id = id)
            setImages(pathOf(image), id = id)
        }
        put("pdf/My notes.pdf", pdf, peerNoteId)
        put(pathOf(image), image, peerNoteId)
        val clock = TestClock()
        val a = Device("a", 1, 11, clock)
        val b = Device("b", 2, 22, clock)
        val partials = folder.newFolder("partials")
        a.transfers = { AssetTransfers(store, PartialAssets(partials, 0), AssetHashes()) }
        b.transfers = { AssetTransfers(NoteAssetStore(repository.noteAssets, Scope(peerNoteId)), PartialAssets(folder.newFolder(), 0), AssetHashes()) }

        val link = Link(a, b, Random(3), SyncConfig(assetChunkBytes = 50_000))
        link.runToEnd()

        assertTrue(link.failure, link.finished)
        assertEquals(emptySet<AssetRef>(), link.sessionA.missingAssets)
        assertArrayEquals(pdf, assetFile("pdf/My notes.pdf").readBytes())
        assertArrayEquals(image, assetFile(pathOf(image)).readBytes())
        assertEquals(0, partials.list()!!.size)
    }
}
