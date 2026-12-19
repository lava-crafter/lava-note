// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * An import copies, decodes and inspects its source outside the note lock and
 * holds the lock only to publish the asset and commit the page list or image placement.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportPipelineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        val repository = lab.newRepository()
        state = ModelState(lab.observe().pages, emptyMap())
        runBlocking {
            listOf(AddPage(null), AddStrokes(0, listOf(1, 2)))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
        }
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** A source whose first read blocks until [release]; [entered] opens when a read is waiting. */
    private class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun stream(bytes: ByteArray): InputStream = object : InputStream() {
            private val delegate = ByteArrayInputStream(bytes)
            private fun pass() {
                entered.countDown()
                check(release.await(20, TimeUnit.SECONDS)) { "gate never released" }
            }

            override fun read(): Int {
                pass()
                return delegate.read()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                pass()
                return delegate.read(buffer, offset, length)
            }
        }
    }

    private fun gatedSource(name: String, bytes: ByteArray, gate: Gate): Uri {
        val uri = Uri.parse("content://storage-lab/${UUID.randomUUID()}/$name")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri, Supplier { gate.stream(bytes) })
        return uri
    }

    private fun pdfBytes(pages: Int) = "pages=$pages".toByteArray()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun pngBytes(): ByteArray = File(requireNotNull(lab.imageSource().path)).readBytes()

    private fun importImage(repository: NoteContentRepository, uri: Uri, policy: ImageImportAssetPolicy, pageId: Long? = null) =
        runBlocking(Dispatchers.IO) {
            repository.importImage(lab.noteId, lab.branchId, uri, 1, 200f, 300f, pageId, null, null, policy, null)
        }

    /**
     * Starts [import] and waits until it is blocked reading its source. Then the note must still
     * serve a page-list read and accept a stroke batch, which both need its lock.
     */
    private fun <T> assertLockFreeWhileStaging(gate: Gate, repository: NoteContentRepository, import: suspend () -> T): T = runBlocking {
        val running: Deferred<T> = async(Dispatchers.IO) { import() }
        try {
            assertTrue("import never read its source", withContext(Dispatchers.IO) { gate.entered.await(10, TimeUnit.SECONDS) })
            val pages = withTimeoutOrNull(3_000) {
                withContext(Dispatchers.IO) { repository.loadPageContents(lab.noteId, lab.branchId) }
            }
            assertNotNull("page-list read waited for the import's source", pages)
            val wrote = withTimeoutOrNull(3_000) {
                withContext(Dispatchers.IO) {
                    repository.appendMutations(
                        lab.noteId,
                        listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(90, state.pageAt(1), 1))),
                    )
                }
            }
            assertNotNull("stroke batch waited for the import's source", wrote)
        } finally {
            gate.release.countDown()
        }
        running.await()
    }

    @Test
    fun aPageAddedAfterPdfPagesTakesTheirSize() = runBlocking {
        val repository = lab.newRepository()
        val pdf = requireNotNull(repository.importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), null))
        val pdfPage = repository.loadPageContents(lab.noteId, lab.branchId)[pdf.insertedPageStart]
        assertEquals(NotePageKind.PDF, pdfPage.pageKind)

        val added = requireNotNull(repository.addStandardPage(lab.noteId, lab.branchId)).pageContents.last()
        assertEquals(NotePageKind.STANDARD, added.pageKind)
        assertEquals(PageSizeData(595f, 842f), pdfPage.pageSize)
        assertEquals(pdfPage.pageSize, added.pageSize)
        lab.assertPageStoreConsistent()
    }

    @Test
    fun aPdfSourceIsCopiedOutsideTheNoteLock() {
        val repository = lab.newRepository()
        val gate = Gate()
        val uri = gatedSource("slow.pdf", pdfBytes(2), gate)
        val result = assertLockFreeWhileStaging(gate, repository) { repository.importPdf(lab.noteId, lab.branchId, uri, null) }
        assertEquals(2, requireNotNull(result).insertedPageCount)
        lab.assertPageStoreConsistent()
    }

    @Test
    fun anImageSourceIsCopiedOutsideTheNoteLock() {
        val repository = lab.newRepository()
        val gate = Gate()
        val uri = gatedSource("slow.png", pngBytes(), gate)
        val result = assertLockFreeWhileStaging(gate, repository) {
            repository.importImage(lab.noteId, lab.branchId, uri, 1, 200f, 300f, null, null, null, ImageImportAssetPolicy.PRESERVE_SOURCE, null)
        }
        assertNotNull(result)
        lab.assertPageStoreConsistent()
    }

    @Test
    fun aClipboardImageIsEncodedOutsideTheNoteLock() {
        val repository = lab.newRepository()
        val gate = Gate()
        val uri = gatedSource("clip.png", pngBytes(), gate)
        val result = assertLockFreeWhileStaging(gate, repository) {
            repository.importImage(lab.noteId, lab.branchId, uri, 1, 200f, 300f, null, null, null, ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP, null)
        }
        assertTrue(requireNotNull(result).sourcePath.endsWith(".webp"))
        lab.assertPageStoreConsistent()
    }

    /**
     * Another pane adds a page in front while the PDF stages without the lock: the PDF still goes
     * between the two pages the user chose, not at the index that has since gone stale.
     */
    @Test
    fun aPageAddedWhileAPdfStagesDoesNotMoveItsInsertionPoint() {
        val repository = lab.newRepository()
        val (first, second) = state.pages
        val gate = Gate()
        val uri = gatedSource("anchored.pdf", pdfBytes(2), gate)
        val result = runBlocking {
            val import = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, uri, 1) }
            try {
                assertTrue("import never read its source", withContext(Dispatchers.IO) { gate.entered.await(10, TimeUnit.SECONDS) })
                requireNotNull(withContext(Dispatchers.IO) { repository.addStandardPage(lab.noteId, lab.branchId, 0) })
            } finally {
                gate.release.countDown()
            }
            requireNotNull(import.await())
        }
        val pages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
        assertEquals(
            listOf(NotePageKind.STANDARD, NotePageKind.STANDARD, NotePageKind.PDF, NotePageKind.PDF, NotePageKind.STANDARD),
            pages.map { it.pageKind },
        )
        assertEquals(listOf(first, second), listOf(pages[1].pageId, pages[4].pageId))
        assertEquals(2, result.insertedPageStart)
        lab.assertPageStoreConsistent()
    }

    /** Throws [failure] from the first [kind]/[phase] write event while [block] runs. */
    private fun <T> failingAt(kind: StorageWriteKind, phase: StorageWritePhase, failure: () -> Throwable, block: () -> T): T {
        val previous = StorageWriteProbe.observer
        var fired = false
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (!fired && event.kind == kind && event.phase == phase) {
                fired = true
                throw failure()
            }
        }
        try {
            return block()
        } finally {
            StorageWriteProbe.observer = previous
        }
    }

    /** The directory fsync fails after the image's rename: the published file goes, unreferenced. */
    @Test
    fun anImagePublishFailingAfterItsRenameLeavesNoFile() {
        val repository = lab.newRepository()
        val failure = runCatching {
            failingAt(StorageWriteKind.ASSET_PUBLISH, StorageWritePhase.AFTER, { IOException("directory fsync failed") }) {
                importImage(repository, lab.imageSource(), ImageImportAssetPolicy.PRESERVE_SOURCE)
            }
        }.exceptionOrNull()
        assertTrue("expected the IOException, got $failure", failure is IOException)
        assertEquals(emptyList<String>(), assetFiles("images"))
    }

    /** An Error once the PDF is published (OOM building the page list) still removes the file. */
    @Test
    fun anErrorAfterAPdfIsPublishedLeavesNoFile() {
        val repository = lab.newRepository()
        val before = lab.observe().pages
        val failure = runCatching {
            failingAt(StorageWriteKind.ASSET_PUBLISH, StorageWritePhase.AFTER, { OutOfMemoryError("simulated") }) {
                runBlocking { repository.importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), null) }
            }
        }.exceptionOrNull()
        assertTrue("expected the Error, got $failure", failure is OutOfMemoryError)
        assertEquals(emptyList<String>(), assetFiles("pdf"))
        assertEquals(before, lab.observe().pages)
    }

    /** F1: cancelled while the PDF is copied, the import leaves neither pages nor files. */
    @Test
    fun aCancelledPdfCopyLeavesNoPagesAndNoFiles() {
        val repository = lab.newRepository()
        val uri = Uri.parse("content://storage-lab/${UUID.randomUUID()}/cancelled.pdf")
        var importJob: Job? = null
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri, Supplier {
            importJob!!.cancel()
            // Large enough that a copy loop reads more than once.
            ByteArrayInputStream(pdfBytes(2) + ByteArray(256 * 1024))
        })
        val before = lab.observe().pages
        val outcome = runBlocking {
            val import = async(Dispatchers.IO, start = CoroutineStart.LAZY) { repository.importPdf(lab.noteId, lab.branchId, uri, null) }
            importJob = import
            runCatching { import.await() }
        }
        assertTrue("expected a cancellation, got $outcome", outcome.exceptionOrNull() is CancellationException)
        assertEquals(before, lab.observe().pages)
        assertEquals(emptyList<String>(), assetFiles("pdf"))
        lab.assertPageStoreConsistent()
    }

    /** A failed import takes no lock, so it writes no pending-sync marker either. */
    @Test
    fun aFailedImportWritesNothing() {
        val repository = lab.newRepository()
        val (pdf, pdfStats) = lab.recording { runBlocking { repository.importPdf(lab.noteId, lab.branchId, lab.unreadableSource("pdf"), null) } }
        assertNull(pdf)
        assertEquals(pdfStats.toString(), 0, pdfStats.events.size)
        val notPdf = gatedSource("not.pdf", "hello".toByteArray(), Gate().also { it.release.countDown() })
        val (notPdfResult, notPdfStats) = lab.recording { runBlocking { repository.importPdf(lab.noteId, lab.branchId, notPdf, null) } }
        assertNull(notPdfResult)
        assertEquals(notPdfStats.toString(), 0, notPdfStats.events.count { it.kind != StorageWriteKind.ASSET_STAGE })
        val (image, imageStats) = lab.recording {
            importImage(repository, lab.unreadableSource("png"), ImageImportAssetPolicy.PRESERVE_SOURCE)
        }
        assertNull(image)
        assertEquals(imageStats.toString(), 0, imageStats.events.size)
        assertEquals(emptyList<String>(), assetFiles("pdf") + assetFiles("images"))
    }

    @Test
    fun aNoteDeletedWhileStagingIsNotRecreated() {
        val repository = lab.newRepository()
        val gate = Gate()
        val uri = gatedSource("deleted.pdf", pdfBytes(1), gate)
        val result = runBlocking {
            val import = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, uri, null) }
            assertTrue(withContext(Dispatchers.IO) { gate.entered.await(10, TimeUnit.SECONDS) })
            repository.deleteNoteFiles(lab.noteId)
            gate.release.countDown()
            import.await()
        }
        assertNull(result)
        assertFalse("note directory came back: ${lab.noteDir.walkTopDown().toList()}", lab.noteDir.exists())
    }

    @Test
    fun anImageWhosePageWasDeletedWhileStagingIsNotPlaced() {
        val repository = lab.newRepository()
        val gate = Gate()
        val target = state.pageAt(1)
        val uri = gatedSource("orphan.png", pngBytes(), gate)
        val result = runBlocking {
            val import = async(Dispatchers.IO) {
                repository.importImage(lab.noteId, lab.branchId, uri, 1, 200f, 300f, target, null, null, ImageImportAssetPolicy.PRESERVE_SOURCE, null)
            }
            assertTrue(withContext(Dispatchers.IO) { gate.entered.await(10, TimeUnit.SECONDS) })
            requireNotNull(repository.deletePage(lab.noteId, lab.branchId, target))
            gate.release.countDown()
            import.await()
        }
        assertNull(result)
        assertEquals(emptyList<String>(), assetFiles("images"))
        val observed = lab.observe()
        assertTrue("$observed", observed.images.isEmpty() && observed.legacyImages.isNullOrEmpty())
    }

    @Test
    fun twoPdfsOfTheSameNameImportedAtOnceGetDistinctFiles() {
        val repository = lab.newRepository()
        val first = Gate()
        val second = Gate()
        val firstUri = gatedSource("same.pdf", pdfBytes(1), first)
        val secondUri = gatedSource("same.pdf", pdfBytes(2), second)
        val (a, b) = runBlocking {
            val one = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, firstUri, null) }
            val two = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, secondUri, null) }
            assertTrue(withContext(Dispatchers.IO) { first.entered.await(10, TimeUnit.SECONDS) && second.entered.await(10, TimeUnit.SECONDS) })
            first.release.countDown()
            second.release.countDown()
            one.await() to two.await()
        }
        assertNotEquals(requireNotNull(a).sourcePath, requireNotNull(b).sourcePath)
        assertEquals(listOf(1, 2).map { "${sha256(pdfBytes(it))}.pdf" }.sorted(), assetFiles("pdf"))
        assertEquals(state.pages.size + 3, lab.observe().pages.size)
        lab.assertPageStoreConsistent()
    }

    /** The staged bytes reach the disk before the rename, and the rename before the page list. */
    @Test
    fun anImportPublishesItsAssetDurablyBeforeTheCommit() {
        val repository = lab.newRepository()
        val (result, stats) = lab.recording { runBlocking { repository.importPdf(lab.noteId, lab.branchId, lab.pdfSource(1), null) } }
        requireNotNull(result)
        val done = stats.events.filter { it.phase == StorageWritePhase.AFTER }
        val stage = done.indexOfFirst { it.kind == StorageWriteKind.ASSET_STAGE }
        val publish = done.indexOfFirst { it.kind == StorageWriteKind.ASSET_PUBLISH }
        // The last manifest write is the page list's; an earlier one is the migration's.
        val pageList = done.indexOfLast { it.kind == StorageWriteKind.SNAPSHOT && it.file.name == "manifest.bin" }
        assertTrue("events: ${done.map { "${it.kind} ${it.file.name}" }}", stage in 0 until publish && publish < pageList)
        assertEquals(1, done[stage].fsyncs)
        assertEquals(1, done[publish].fsyncs)
    }

    /** Leftover staging files are removed when the document unloads; a live one is kept. */
    @Test
    fun unloadRemovesLeftoverStagingFilesButNotLiveOnes() {
        val repository = lab.newRepository()
        val pdfDir = File(lab.noteDir, "pdf").apply { mkdirs() }
        val imagesDir = File(lab.noteDir, "images").apply { mkdirs() }
        File(pdfDir, "import-dead.tmp").writeText("x")
        File(imagesDir, "image_old.webp.tmp").writeText("x")
        File(imagesDir, "keep.png").writeText("x")
        val gate = Gate()
        val uri = gatedSource("live.pdf", pdfBytes(1), gate)
        runBlocking {
            val import = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, uri, null) }
            assertTrue(withContext(Dispatchers.IO) { gate.entered.await(10, TimeUnit.SECONDS) })
            try {
                repository.collectPendingAssetGarbage(lab.noteId)
                assertEquals(listOf("keep.png"), assetFiles("images"))
                val pdfs = assetFiles("pdf")
                assertEquals("live staging file kept: $pdfs", 1, pdfs.size)
                assertTrue(pdfs.single().startsWith("import-") && pdfs.single() != "import-dead.tmp")
            } finally {
                gate.release.countDown()
            }
            requireNotNull(import.await())
        }
        assertEquals(listOf("${sha256(pdfBytes(1))}.pdf"), assetFiles("pdf"))
    }

    /** A backup or a note copy taken while an import stages neither fails nor carries the staging file. */
    @Test
    fun aCaptureWhileStagingLeavesTheStagingFileOut() {
        val repository = lab.newRepository()
        val gate = Gate()
        val uri = gatedSource("captured.pdf", pdfBytes(1), gate)
        val copyId = lab.noteId xor 0x5A5A5A5AL
        try {
            runBlocking {
                val import = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, uri, null) }
                assertTrue(withContext(Dispatchers.IO) { gate.entered.await(10, TimeUnit.SECONDS) })
                try {
                    assertEquals(1, assetFiles("pdf").size)
                    val paths = withContext(Dispatchers.IO) {
                        repository.readFrozenNoteFiles(lab.noteId) { frozen -> frozen.entries.map { it.path } }
                    }
                    assertTrue("$paths", requireNotNull(paths).none { "import-" in it })
                    withContext(Dispatchers.IO) { repository.copyNoteFilesTo(lab.noteId, lab.fileStore.noteDir(copyId)) }
                    assertTrue(File(lab.fileStore.noteDir(copyId), "pdf").listFiles().orEmpty().none { "import-" in it.name })
                } finally {
                    gate.release.countDown()
                }
                requireNotNull(import.await())
            }
        } finally {
            lab.fileStore.deleteNoteFiles(copyId)
        }
    }

    /** Cancelled while it waits for the note lock: the staging file goes and nothing is committed. */
    @Test
    fun aCancelWhileWaitingForTheLockCommitsNothing() {
        val repository = lab.newRepository()
        val inLock = Gate()
        val before = lab.observe().pages
        runBlocking {
            // Hold the note lock while the import stages and then waits for it. The import starts
            // only once the lock is held: a small PDF can stage before the blocker is scheduled.
            val blocker = async(Dispatchers.IO) {
                repository.withNoteLockForTest(lab.noteId) {
                    inLock.entered.countDown()
                    check(inLock.release.await(20, TimeUnit.SECONDS))
                }
            }
            assertTrue("blocker never took the lock", withContext(Dispatchers.IO) { inLock.entered.await(10, TimeUnit.SECONDS) })
            val import = async(Dispatchers.IO) { repository.importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), null) }
            // The import stages without the lock, then waits for it.
            withContext(Dispatchers.IO) {
                val deadline = System.currentTimeMillis() + 10_000
                while (System.currentTimeMillis() < deadline && assetFiles("pdf").isEmpty()) Thread.sleep(5)
            }
            import.cancel()
            inLock.release.countDown()
            blocker.await()
            assertTrue(runCatching { import.await() }.exceptionOrNull() is CancellationException)
        }
        assertEquals(before, lab.observe().pages)
        assertEquals(emptyList<String>(), assetFiles("pdf"))
    }

    /**
     * Cancelled once the pending-sync marker is written: the image commit does not suspend after
     * it, so the commit finishes and clears the marker; a stale one would make the next open
     * rebuild the page store from the legacy files.
     */
    @Test
    fun aCancelAfterTheSyncMarkerStillClearsIt() {
        val repository = lab.newRepository()
        val marker = lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId)
        var importJob: Job? = null
        val previous = StorageWriteProbe.observer
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.MARKER_WRITE && event.phase == StorageWritePhase.AFTER && event.file == marker) {
                importJob?.cancel()
            }
        }
        try {
            runBlocking {
                val import = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    repository.importImage(
                        lab.noteId, lab.branchId, lab.imageSource(), 1, 200f, 300f, state.pageAt(1), null, null,
                        ImageImportAssetPolicy.PRESERVE_SOURCE, null,
                    )
                }
                importJob = import
                runCatching { import.await() }
            }
        } finally {
            StorageWriteProbe.observer = previous
        }
        assertFalse("pending-sync marker left behind", marker.exists())
        assertEquals(1, assetFiles("images").size)
        lab.assertPageStoreConsistent()
    }

    /**
     * Process death at every write of a PDF and an image import: whatever the page list and the
     * image placements reference exists in full, and the next unload removes what staging left.
     */
    @Test
    fun aCrashAtAnyStepNeverLeavesAReferenceToAMissingAsset() {
        val ops = listOf<Op>(ImportPdf(1, pageCount = 2), ImportImage(1))
        val sourceBytes = mapOf(
            "pdf" to File(requireNotNull(lab.pdfSource(2).path)).readBytes(),
            "images" to pngBytes(),
        )
        val start = lab.capture()
        ops.forEach { op ->
            val events = lab.recording { runBlocking { op.run(lab.newRepository(), lab, state) } }.second.events.size
            for (index in 0 until events) {
                lab.restore(start)
                val injector = lab.runWithCrash(CrashPlan(index, CrashKind.PROCESS_DEATH)) {
                    runBlocking { op.run(lab.newRepository(), lab, state) }
                }
                val image = injector.crashImage ?: continue
                lab.restore(image)
                lab.activatePageStore()
                val repository = lab.newRepository()
                val pages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
                pages.mapNotNull { it.background.assetPath }.forEach { path ->
                    val file = File(lab.noteDir, path)
                    assertTrue("${op.label} crash at $index (${injector.crashedAt}): $path missing", file.isFile)
                    assertTrue("${op.label} crash at $index: $path incomplete", file.readBytes().contentEquals(sourceBytes.getValue("pdf")))
                }
                val observed = lab.observe()
                assertTrue("${op.label} crash at $index: $observed", observed.openable)
                File(lab.noteDir, "images").listFiles().orEmpty().filter { !it.name.endsWith(".tmp") }.forEach { file ->
                    assertTrue("${op.label} crash at $index: ${file.name} incomplete", file.readBytes().contentEquals(sourceBytes.getValue("images")))
                }
                runBlocking { repository.collectPendingAssetGarbage(lab.noteId) }
                assertTrue(
                    "${op.label} crash at $index left staging files",
                    (assetFiles("pdf") + assetFiles("images")).none { it.endsWith(".tmp") },
                )
            }
        }
        start.dispose()
    }

    private fun assetFiles(directory: String): List<String> =
        File(lab.noteDir, directory).listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted()
}
