// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.library.DocumentLibraryPdfImportGateway
import com.lavacrafter.notes.library.LibraryPdfImportResult
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
class PdfImportServiceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var notesRoot: File
    private lateinit var sourceRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var pageMetadataStore: PageMetadataStore
    private lateinit var pageStore: TestPageList
    private val noteId = 601L

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("pdf-import-notes").toFile()
        sourceRoot = Files.createTempDirectory("pdf-import-source").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)
        pageStore = TestPageList(fileStore)
        initializeTestNote(fileStore, noteId)
    }

    @After
    fun tearDown() {
        fileStore.pdfImportPreviewDir().deleteRecursively()
        notesRoot.deleteRecursively()
        sourceRoot.deleteRecursively()
    }

    @Test
    fun importCopiesAssetAndInsertsPagesWithVerifiedMetrics() = runBlocking {
        val sourceBytes = byteArrayOf(3, 1, 4, 1, 5)
        val source = File(sourceRoot, "lecture.pdf").apply { writeBytes(sourceBytes) }
        var inspectedCopy: ByteArray? = null
        val service = serviceWithInspector(
            inspector = { copiedFile ->
                inspectedCopy = copiedFile.readBytes()
                listOf(
                    PdfSourcePageSize(612f, 792f),
                    PdfSourcePageSize(842f, 595f),
                )
            },
        )

        val result = requireNotNull(
            service.import(
                noteId = noteId,
                branchId = DEFAULT_NOTE_BRANCH_ID,
                sourceUri = Uri.fromFile(source),
                insertAtPageIndex = 0,
            )
        )

        assertArrayEquals(sourceBytes, inspectedCopy)
        assertEquals(0, result.insertedPageStart)
        assertEquals(2, result.insertedPageCount)
        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(3, pages.size)
        assertEquals(listOf(0, 1, 2), pages.map { it.pageIndex })
        assertEquals(listOf(NotePageKind.PDF, NotePageKind.PDF), pages.take(2).map { it.pageKind })
        assertEquals(PageSizeData(612f, 792f), pages[0].pageSize)
        assertEquals(PageSizeData(842f, 595f), pages[1].pageSize)
        assertTrue(pages.take(2).all { it.background.pdfSourceMetricsVersion == 1 })
        assertEquals(listOf(0, 1), pages.take(2).map { it.background.pdfSourcePageIndex })
        val copiedAsset = File(fileStore.noteDir(noteId), result.sourcePath)
        assertTrue(copiedAsset.isFile)
        assertArrayEquals(sourceBytes, copiedAsset.readBytes())
    }

    @Test
    fun inspectionFailureDeletesUncommittedAsset() = runBlocking {
        val source = File(sourceRoot, "broken.pdf").apply { writeBytes(byteArrayOf(9, 9, 9)) }
        val service = serviceWithInspector(
            inspector = { null },
        )

        val result = service.import(
            noteId = noteId,
            branchId = DEFAULT_NOTE_BRANCH_ID,
            sourceUri = Uri.fromFile(source),
            insertAtPageIndex = null,
        )

        assertEquals(null, result)
        assertFalse(fileStore.pdfAssetsDir(noteId).listFiles().orEmpty().any { it.isFile })
        assertEquals(1, pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).size)
    }

    @Test
    fun genericImportWithNoInsertionIndexStillAppendsToExistingPages() = runBlocking {
        val source = File(sourceRoot, "append.pdf").apply { writeBytes(byteArrayOf(8, 6, 7, 5, 3, 0, 9)) }
        val service = serviceWithInspector { listOf(PdfSourcePageSize(612f, 792f)) }

        requireNotNull(service.import(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = null))

        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(listOf(NotePageKind.STANDARD, NotePageKind.PDF), pages.map { it.pageKind })
        assertEquals(listOf(0, 1), pages.map { it.pageIndex })
    }

    @Test
    fun libraryCreateFromPdfReplacesInitializedPlaceholderBeforeRefreshingPreview() = runBlocking {
        val source = File(sourceRoot, "library.pdf").apply { writeBytes(byteArrayOf(2, 7, 1, 8)) }
        val service = serviceWithInspector {
            listOf(PdfSourcePageSize(612f, 792f), PdfSourcePageSize(842f, 595f))
        }
        val refreshedPageKinds = mutableListOf<List<NotePageKind>>()
        val gateway = libraryGateway(service, refreshedPageKinds)

        val result: LibraryPdfImportResult? = gateway.importPdf(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source))

        requireNotNull(result)
        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(2, pages.size)
        assertEquals(listOf(NotePageKind.PDF, NotePageKind.PDF), pages.map { it.pageKind })
        assertEquals(listOf(0, 1), pages.map { it.pageIndex })
        assertEquals(listOf(0, 1), pages.map { it.background.pdfSourcePageIndex })
        assertEquals(listOf(listOf(NotePageKind.PDF, NotePageKind.PDF)), refreshedPageKinds)
    }

    @Test
    fun libraryCreateFromOnePagePdfLeavesOnlySourcePageZero() = runBlocking {
        val source = File(sourceRoot, "library-one-page.pdf").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val gateway = libraryGateway(
            serviceWithInspector { listOf(PdfSourcePageSize(612f, 792f)) },
            mutableListOf(),
        )

        requireNotNull(gateway.importPdf(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source)))

        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(1, pages.size)
        assertEquals(NotePageKind.PDF, pages.single().pageKind)
        assertEquals(0, pages.single().pageIndex)
        assertEquals(0, pages.single().background.pdfSourcePageIndex)
    }

    /** A selection of source pages is committed in the given order, keeping source page numbers. */
    @Test
    fun aSelectionOfSourcePagesKeepsItsSourceNumbers() = runBlocking {
        val source = File(sourceRoot, "select.pdf").apply { writeBytes(byteArrayOf(4, 4, 4)) }
        val service = serviceWithInspector { List(4) { PdfSourcePageSize(600f + it, 800f) } }

        val result = requireNotNull(service.stage(noteId, Uri.fromFile(source))).use { staged ->
            service.commitLocked(
                staged, DEFAULT_NOTE_BRANCH_ID, pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID),
                insertAtPageIndex = 0, sourcePageIndexes = listOf(2, 0),
            ) { written -> pageStore.writeCanonicalPageContents(noteId, DEFAULT_NOTE_BRANCH_ID, written) }
        }

        assertEquals(2, requireNotNull(result).insertedPageCount)
        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(listOf(2, 0), pages.take(2).map { it.background.pdfSourcePageIndex })
        assertEquals(listOf(602f, 600f), pages.take(2).map { it.pageSize.width })
        assertEquals(NotePageKind.STANDARD, pages[2].pageKind)
    }

    /** The preview copy moves into the note's `pdf/` as a staging file, once; a closed one cannot be adopted. */
    @Test
    fun aPreviewIsAdoptedIntoTheNoteOnce() = runBlocking {
        val sourceBytes = byteArrayOf(5, 4, 3, 2, 1)
        val source = File(sourceRoot, "preview.pdf").apply { writeBytes(sourceBytes) }
        val service = serviceWithInspector { List(3) { PdfSourcePageSize(612f, 792f) } }

        val preview = requireNotNull(service.stagePreview(Uri.fromFile(source), "preview.pdf"))
        assertEquals(fileStore.pdfImportPreviewDir().absolutePath, preview.file.parentFile?.absolutePath)
        assertEquals("preview.pdf", preview.displayName)
        val previewFile = preview.file

        val staged = requireNotNull(service.adopt(preview, noteId))
        staged.use {
            assertEquals(fileStore.pdfAssetsDir(noteId).absolutePath, staged.asset.file.parentFile?.absolutePath)
            assertTrue(ImportStaging.isStagingFileName(staged.asset.file.name))
            assertArrayEquals(sourceBytes, staged.asset.file.readBytes())
            assertFalse(previewFile.exists())
            assertEquals(null, service.adopt(preview, noteId))
        }
        assertFalse(staged.asset.file.exists())

        val closed = requireNotNull(service.stagePreview(Uri.fromFile(source), null))
        closed.close()
        assertFalse(closed.file.exists())
        assertEquals(null, service.adopt(closed, noteId))
    }

    private fun libraryGateway(
        service: PdfImportService,
        refreshedPageKinds: MutableList<List<NotePageKind>>,
    ) = DocumentLibraryPdfImportGateway(
            branchGateway = object : NoteBranchGateway {
                override suspend fun loadNoteBranches(noteId: Long): List<NoteBranchMeta> = listOf(defaultNoteBranch())

                override suspend fun loadNote(noteId: Long): NoteLoadResult =
                    NoteLoadResult(strokes = emptyList(), pendingOperationCount = 0)

                override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
                    DocumentPageSnapshot(pageIndex)

                override suspend fun appendAdd(noteId: Long, stroke: com.lavacrafter.notes.manager.Stroke) = Unit

                override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

                override suspend fun appendClear(noteId: Long) = Unit

                override suspend fun compact(
                    noteId: Long,
                    strokes: List<com.lavacrafter.notes.manager.Stroke>,
                ): NotePreviewGenerationResult = NotePreviewGenerationResult.Empty
            },
            assetImportService = object : AssetImportService {
                override suspend fun importPdf(
                    noteId: Long,
                    branchId: String,
                    sourceUri: Uri,
                    insertAtPageIndex: Int?,
                ): PdfImportResult? = service.import(noteId, branchId, sourceUri, insertAtPageIndex)

                override suspend fun importPdfReplacingPage(
                    noteId: Long,
                    branchId: String,
                    sourceUri: Uri,
                    replacePageId: Long,
                ): PdfImportResult? = service.stage(noteId, sourceUri)?.use { staged ->
                    service.commitLocked(
                        staged, branchId, pageStore.loadPageContents(noteId, branchId), insertAtPageIndex = null, replacePageId = replacePageId,
                    ) { written -> pageStore.writeCanonicalPageContents(noteId, branchId, written) }
                }
            },
            pageOperations = object : NotePageOperations {
                override suspend fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> =
                    pageStore.loadPageContents(noteId, branchId)

                override suspend fun deletePage(
                    noteId: Long,
                    branchId: String,
                    pageId: Long,
                ): PageOperationResult? {
                    val updated = pageStore.loadPageContents(noteId, branchId)
                        .filterNot { it.pageId == pageId }
                        .mapIndexed { index, page -> page.copy(pageIndex = index) }
                    if (updated.size == pageStore.loadPageContents(noteId, branchId).size) return null
                    pageStore.savePageContents(noteId, branchId, updated)
                    return PageOperationResult(updated, pageId)
                }
            },
            previewOperations = object : NotePreviewOperations {
                override suspend fun refreshPreview(noteId: Long, branchId: String): NotePreviewGenerationResult {
                    refreshedPageKinds += pageStore.loadPageContents(noteId, branchId).map { it.pageKind }
                    return NotePreviewGenerationResult.Empty
                }
            },
        )

    private fun serviceWithInspector(
        inspector: PdfSourceInspector,
    ): PdfImportService {
        return PdfImportService(
            context = context,
            fileStore = fileStore,
            pageMetadataStore = pageMetadataStore,
            branchPageStore = BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), ProtoBuf),
            readPageList = { noteId, branchId -> pageStore.readPageContentsForAssetScan(noteId, branchId) },
            sourceInspector = inspector,
        )
    }
}
