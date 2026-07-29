package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.file.Files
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
    private lateinit var pageStore: BranchPageContentStore
    private val noteId = 601L

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("pdf-import-notes").toFile()
        sourceRoot = Files.createTempDirectory("pdf-import-source").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)
        pageStore = BranchPageContentStore(context, fileStore, pageMetadataStore, ProtoBuf)
        pageMetadataStore.initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
        sourceRoot.deleteRecursively()
    }

    @Test
    fun importCopiesAssetAndInsertsPagesWithVerifiedMetrics() {
        val sourceBytes = byteArrayOf(3, 1, 4, 1, 5)
        val source = File(sourceRoot, "lecture.pdf").apply { writeBytes(sourceBytes) }
        var inspectedCopy: ByteArray? = null
        var warmedNoteId: Long? = null
        var warmedSource: File? = null
        var warmedPageSizes: List<PdfSourcePageSize>? = null
        var pageCountAtWarm: Int? = null
        val service = serviceWithInspector(
            inspector = { copiedFile ->
                inspectedCopy = copiedFile.readBytes()
                listOf(
                    PdfSourcePageSize(612f, 792f),
                    PdfSourcePageSize(842f, 595f),
                )
            },
            warmer = { warmNoteId, warmSource, warmPageSizes ->
                warmedNoteId = warmNoteId
                warmedSource = warmSource
                warmedPageSizes = warmPageSizes
                pageCountAtWarm = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).size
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
        assertEquals(noteId, warmedNoteId)
        assertEquals(copiedAsset, warmedSource)
        assertEquals(listOf(PdfSourcePageSize(612f, 792f), PdfSourcePageSize(842f, 595f)), warmedPageSizes)
        assertEquals(3, pageCountAtWarm)
    }

    @Test
    fun inspectionFailureDeletesUncommittedAsset() {
        val source = File(sourceRoot, "broken.pdf").apply { writeBytes(byteArrayOf(9, 9, 9)) }
        var warmCount = 0
        val service = serviceWithInspector(
            inspector = { null },
            warmer = { _, _, _ -> warmCount++ },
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
        assertEquals(0, warmCount)
    }

    @Test
    fun warmerFailureDoesNotFailCommittedImport() {
        val source = File(sourceRoot, "lecture.pdf").apply { writeBytes(byteArrayOf(2, 7, 1, 8)) }
        val service = serviceWithInspector(
            inspector = { listOf(PdfSourcePageSize(612f, 792f)) },
            warmer = { _, _, _ -> error("warmup failure") },
        )

        val result = service.import(
            noteId = noteId,
            branchId = DEFAULT_NOTE_BRANCH_ID,
            sourceUri = Uri.fromFile(source),
            insertAtPageIndex = null,
        )

        assertTrue(result != null)
        assertTrue(File(fileStore.noteDir(noteId), requireNotNull(result).sourcePath).isFile)
        assertEquals(2, pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).size)
    }

    private fun serviceWithInspector(
        inspector: PdfSourceInspector,
        warmer: PdfOverviewSourceWarmer = PdfOverviewSourceWarmer { _, _, _ -> },
    ): PdfImportService {
        return PdfImportService(
            context = context,
            fileStore = fileStore,
            pageMetadataStore = pageMetadataStore,
            branchPageContentStore = pageStore,
            sourceInspector = inspector,
            overviewSourceWarmer = warmer,
        )
    }
}
