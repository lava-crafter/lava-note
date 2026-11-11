package com.lavacrafter.notes.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.PdfExportRasterPolicy
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 9 record §12.19: a real `NotePdfExporter` export of an imported PDF, reopened and checked against the source.
 *
 * `PdfExportRasterPolicyTest` only proves the strip policy. Here every PDF page of the note is exported through the
 * production strip loop, the file is reopened with the platform `PdfRenderer` and compared with the source page
 * (whole page at low resolution, and at full export resolution around every strip boundary), and finally the
 * exported file is imported again as a new note. The source pages are filled edge to edge with a page-specific colour,
 * a vertical green ramp and dark lines every 8 pt, so a gap shows as a paper-coloured row, a shifted strip as moved
 * line edges, and a missing, repeated or reordered page as the wrong colour.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class NotePdfExportDeviceIntegrationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = DeviceTestFixture(context)
    private val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
    private val pageStore = BranchPageContentStore(context, fixture.fileStore, metadataStore, ProtoBuf)
    private val workDir = File(context.cacheDir, "pdf-export-device-test")

    /** Source pages in points and their identifying base colour (red, blue). */
    private val sourcePages = listOf(
        Triple(612 to 792, 200, 40),
        Triple(842 to 595, 40, 200),
        Triple(612 to 1008, 120, 120),
    )

    @Before
    fun setUp() {
        workDir.deleteRecursively()
        workDir.mkdirs()
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun multiPageStripExportReopensWithEveryPageInOrderAndNoSeam() {
        val testId = "PDF-DEVICE-EXPORT-01"
        val note = importedNote(testId)
        val exported = File(workDir, "multi.pdf")
        val options = NotePdfExportOptions(pageIndices = note.pdfPageIndices, dpi = 600)
        export(note, exported, options)

        val expected = note.pdfPageIndices.map { note.layout.pageSpec(it)!! }
        val report = verifyExport(exported, note, expected, options.dpi)
        assertTrue("600 DPI must split at least one page into several strips: $report",
            report.stripsPerPage.any { it >= 2 })
        val reimported = reimport(testId, exported)
        assertEquals(expected.size, reimported)
        DebugTestDiagnostics.record(context, TestRun.runId, testId, "pdf-export", "multi-page-verified",
            report.asMap() + mapOf("reimportedPages" to reimported))
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-export-multi")
    }

    @Test
    fun singlePageExportContainsOnlyThatPage() {
        val testId = "PDF-DEVICE-EXPORT-02"
        val note = importedNote(testId)
        val selected = note.pdfPageIndices[1]
        val exported = File(workDir, "single.pdf")
        val options = NotePdfExportOptions(pageIndices = listOf(selected), dpi = 300)
        export(note, exported, options)

        val report = verifyExport(exported, note, listOf(note.layout.pageSpec(selected)!!), options.dpi)
        assertEquals(1, reimport(testId, exported))
        DebugTestDiagnostics.record(context, TestRun.runId, testId, "pdf-export", "single-page-verified", report.asMap())
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-export-single")
    }

    @Test
    fun aDpiBeyondTheSafePageLimitIsRefusedBeforeAnythingIsWritten() {
        val testId = "PDF-DEVICE-EXPORT-03"
        val note = importedNote(testId)
        val exported = File(workDir, "too-large.pdf")
        val options = NotePdfExportOptions(pageIndices = note.pdfPageIndices, dpi = 2_400)
        try {
            export(note, exported, options)
            fail("A $options export must be refused by the size protection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty(), expected.message.orEmpty().contains("exceeds the safe"))
        }
        assertFalse("A refused export must not create the destination", exported.exists())
        DebugTestDiagnostics.record(context, TestRun.runId, testId, "pdf-export", "size-protection-refused",
            mapOf("dpi" to options.dpi, "memoryClassMb" to memoryClassMb()))
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-export-size-protection")
    }

    private class ImportedNote(
        val noteId: Long,
        val source: File,
        val pageContents: List<PageContentData>,
        val layout: PageLayout,
        val pdfPageIndices: List<Int>,
    )

    private fun importedNote(testId: String): ImportedNote {
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF export note")
        val source = File(workDir, "source.pdf")
        writeSourcePdf(source)
        val result = requireNotNull(
            PdfImportService(context, fixture.fileStore, metadataStore, pageStore)
                .import(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0)
        ) { "import failed" }
        assertEquals(sourcePages.size, result.insertedPageCount)
        val contents = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val defaults = NotePageDefaults()
        val layout = PageLayout.build(contents, defaults.defaultPageSize.width, defaults.defaultPageSize.height, pageGapPx = 0f)
        val pdfPages = layout.orderedPageSpecs().filter { it.content.pageKind == NotePageKind.PDF }.map { it.index }
        assertEquals(sourcePages.size, pdfPages.size)
        return ImportedNote(noteId, source, contents, layout, pdfPages)
    }

    private fun export(note: ImportedNote, target: File, options: NotePdfExportOptions) = runBlocking {
        NotePdfExporter(context).exportToUri(
            targetUri = Uri.fromFile(target),
            noteId = note.noteId,
            drawingData = DrawingData(),
            mathWidgets = emptyList(),
            pageLayout = note.layout,
            canvasConfig = CanvasConfig(),
            pageContents = note.pageContents,
            imageObjects = emptyList(),
            noteContentFileStore = fixture.fileStore,
            options = options,
        )
    }

    private fun reimport(testId: String, exported: File): Int {
        val noteId = fixture.seedNote(TestRun.runId, testId, "Reopened export")
        val result = requireNotNull(
            PdfImportService(context, fixture.fileStore, metadataStore, pageStore)
                .import(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(exported), insertAtPageIndex = 0)
        ) { "reimport of the exported file failed" }
        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).filter { it.pageKind == NotePageKind.PDF }
        assertTrue(pages.all { it.background.pdfSourceMetricsVersion == 1 })
        return result.insertedPageCount
    }

    private data class ExportReport(
        val pages: Int,
        val stripsPerPage: List<Int>,
        val worstPageRowDiff: Int,
        val worstBoundaryRowDiff: Int,
        val boundariesChecked: Int,
    ) {
        fun asMap() = mapOf("pages" to pages, "stripsPerPage" to stripsPerPage, "worstPageRowDiff" to worstPageRowDiff,
            "worstBoundaryRowDiff" to worstBoundaryRowDiff, "boundariesChecked" to boundariesChecked)
    }

    /** Page count, sizes, order and content of [exported] against the source pages of [expected]. */
    private fun verifyExport(exported: File, note: ImportedNote, expected: List<PageSpec>, dpi: Int): ExportReport {
        val scale = dpi / 96f
        val budget = PdfExportRasterPolicy.stripBudgetBytes(memoryClassMb())
        val strips = ArrayList<Int>()
        var worstPage = 0
        var worstBoundary = 0
        var boundaries = 0
        openPdf(exported) { output ->
            assertEquals("exported page count", expected.size, output.pageCount)
            openPdf(note.source) { source ->
                expected.forEachIndexed { exportIndex, spec ->
                    val widthPx = (spec.widthPx * scale).roundToInt()
                    val heightPx = (spec.heightPx * scale).roundToInt()
                    val sourceIndex = requireNotNull(spec.content.background.pdfSourcePageIndex) { "page ${spec.index} has no PDF source page" }
                    output.openPage(exportIndex).use { page ->
                        assertEquals("page $exportIndex width", widthPx, page.width)
                        assertEquals("page $exportIndex height", heightPx, page.height)
                        source.openPage(sourceIndex).use { sourcePage ->
                            // Whole page at low resolution: right page, right order, nothing missing.
                            val diff = rowDiff(render(page, 256, null), render(sourcePage, 256, null))
                            assertTrue("page $exportIndex differs from source page $sourceIndex (row diff $diff)", diff <= PAGE_TOLERANCE)
                            worstPage = max(worstPage, diff)
                            // Full export resolution around each strip boundary of the production loop.
                            var top = 0
                            var count = 0
                            while (top < heightPx) {
                                val height = PdfExportRasterPolicy.stripHeightPx(widthPx, heightPx - top, budget)
                                top += height
                                count++
                                if (top < heightPx) {
                                    val band = maxOf(0, top - BAND / 2)
                                    val boundaryDiff = rowDiff(render(page, widthPx, band), render(sourcePage, widthPx, band))
                                    assertTrue("seam at strip boundary $top of page $exportIndex (row diff $boundaryDiff)",
                                        boundaryDiff <= BOUNDARY_TOLERANCE)
                                    worstBoundary = max(worstBoundary, boundaryDiff)
                                    boundaries++
                                }
                            }
                            strips += count
                        }
                    }
                }
            }
        }
        return ExportReport(expected.size, strips, worstPage, worstBoundary, boundaries)
    }

    /**
     * Renders [page] scaled to [widthPx] wide; with [bandTop] only a [BAND]-row band starting at that row of the
     * full-width rendering, otherwise the whole page.
     */
    private fun render(page: PdfRenderer.Page, widthPx: Int, bandTop: Int?): Bitmap {
        val scale = widthPx.toFloat() / page.width
        val height = if (bandTop == null) (page.height * scale).roundToInt() else BAND
        val bitmap = Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            if (bandTop != null) postTranslate(0f, -bandTop.toFloat())
        }
        page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }

    /**
     * Worst row of [actual] against [expected]: per row, the largest channel difference of the row means, taking the
     * best of the expected rows one above, level and one below (resampling may move an edge by a row).
     */
    private fun rowDiff(actual: Bitmap, expected: Bitmap): Int {
        val rows = minOf(actual.height, expected.height)
        val a = rowMeans(actual, rows)
        val e = rowMeans(expected, rows)
        var worst = 0
        for (y in 0 until rows) {
            val best = (maxOf(0, y - 1)..minOf(rows - 1, y + 1)).minOf { other ->
                (0 until 3).maxOf { channel -> abs(a[y][channel] - e[other][channel]) }
            }
            worst = max(worst, best)
        }
        actual.recycle()
        expected.recycle()
        return worst
    }

    private fun rowMeans(bitmap: Bitmap, rows: Int): Array<IntArray> {
        val pixels = IntArray(bitmap.width)
        return Array(rows) { y ->
            bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, 1)
            var r = 0L; var g = 0L; var b = 0L
            pixels.forEach { r += Color.red(it); g += Color.green(it); b += Color.blue(it) }
            intArrayOf((r / pixels.size).toInt(), (g / pixels.size).toInt(), (b / pixels.size).toInt())
        }
    }

    private fun <T> openPdf(file: File, block: (PdfRenderer) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use(block)
        }

    private fun memoryClassMb(): Int =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.memoryClass ?: 256

    private fun writeSourcePdf(destination: File) {
        val document = PdfDocument()
        val paint = Paint()
        try {
            sourcePages.forEachIndexed { index, (size, red, blue) ->
                val (width, height) = size
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                val canvas = page.canvas
                for (y in 0 until height) {
                    paint.color = Color.rgb(red, (255 * y / height), blue)
                    canvas.drawRect(0f, y.toFloat(), width.toFloat(), y + 1f, paint)
                }
                paint.color = Color.rgb(20, 20, 20)
                var line = 4f
                while (line < height) {
                    canvas.drawRect(0f, line, width.toFloat(), line + 2f, paint)
                    line += 8f
                }
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private companion object {
        /** Rows rendered around a strip boundary: wider than the 8 pt line period at 300–600 DPI. */
        const val BAND = 128
        /** Largest channel difference of row means allowed after a one-row slack (0–255). */
        const val PAGE_TOLERANCE = 24
        const val BOUNDARY_TOLERANCE = 24
    }
}
