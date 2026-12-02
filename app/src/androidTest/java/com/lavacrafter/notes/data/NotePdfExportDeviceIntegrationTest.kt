// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
 * (the whole page band by band, and a band around every strip boundary, at full export resolution), and finally the
 * exported file is imported again as a new note. The source pages are filled edge to edge with a page-specific colour,
 * a vertical green ramp and dark lines every 8 pt, so a gap shows as a paper-coloured row, a shifted strip as moved
 * line edges, and a missing, repeated or reordered page as the wrong colour.
 *
 * Record §12.21 (after the §12.20 run): a row of the export passes when, per channel, its mean lies within the range
 * of the source rows one above, level and one below (± tolerance). The §12.19 rule ("close to one of those rows")
 * failed on a correct export, because an image edge renders one blended row that a hard vector edge never has.
 * Every check is computed and recorded before anything is asserted, and the exported files are kept in
 * `files/test-artifacts/pdf-export/` for the runner to pull.
 *
 * Record §12.26 (after the §12.23 run, reviewed in §12.25): the whole page is compared at full export resolution,
 * band by band, instead of at 256 px wide. At 256 px a 2 pt line is under one pixel, and the export (an image scaled
 * down about 15x) and the source (vectors) sample it differently, so a correct export failed on one row. The 256 px
 * reading is still recorded, report only.
 *
 * Record §12.33 (after the §12.31 A1 run): every band is rendered with one context row above and below and only its
 * own rows are judged. A band judged on its own has no row below its last row, so a correct half-pixel line edge that
 * the export's image blends and the vector source fills solid failed on the band's last row (98–112 at rows 2687 and
 * 5887 of the 600 DPI pages; inside a band the next row covers it).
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
        if (report.stripsPerPage.none { it >= 2 }) report.failures += "600 DPI split no page into several strips"
        finish(testId, "multi-page", exported, note, report)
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
        finish(testId, "single-page", exported, note, report)
    }

    /** Keeps the files, re-imports the export, records everything, then asserts. */
    private fun finish(testId: String, name: String, exported: File, note: ImportedNote, report: ExportReport) {
        val kept = File(context.filesDir, "test-artifacts/pdf-export").apply { mkdirs() }
        note.source.copyTo(File(kept, "$testId-source.pdf"), overwrite = true)
        if (exported.isFile) exported.copyTo(File(kept, "$testId-export.pdf"), overwrite = true)
        val reimported = runCatching { reimport(testId, exported) }
            .onFailure { report.failures += "reimport: ${it.message}" }.getOrNull()
        if (reimported != null && reimported != report.pages) report.failures += "reimported $reimported pages, expected ${report.pages}"
        DebugTestDiagnostics.record(context, TestRun.runId, testId, "pdf-export", "$name-measured",
            report.asMap() + mapOf("reimportedPages" to reimported))
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-export-$name")
        assertTrue(report.failures.joinToString("; "), report.failures.isEmpty())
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
                .importBlocking(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0)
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
                .importBlocking(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(exported), insertAtPageIndex = 0)
        ) { "reimport of the exported file failed" }
        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).filter { it.pageKind == NotePageKind.PDF }
        check(pages.all { it.background.pdfSourceMetricsVersion == 1 }) { "reimported pages lack pdfSourceMetricsVersion 1" }
        return result.insertedPageCount
    }

    private class ExportReport(val pages: Int) {
        val stripsPerPage = ArrayList<Int>()
        val pageExcess = ArrayList<Int>()
        val pageExcess256 = ArrayList<Int>()
        val boundaryExcess = ArrayList<Int>()
        val failures = ArrayList<String>()
        fun asMap() = mapOf("pages" to pages, "stripsPerPage" to stripsPerPage, "pageExcess" to pageExcess,
            "pageExcess256ReportOnly" to pageExcess256, "boundaryExcess" to boundaryExcess,
            "boundariesChecked" to boundaryExcess.size, "failures" to failures)
    }

    /** Page count, sizes, order and content of [exported] against the source pages of [expected]; collects, never throws. */
    private fun verifyExport(exported: File, note: ImportedNote, expected: List<PageSpec>, dpi: Int): ExportReport {
        val report = ExportReport(expected.size)
        if (!exported.isFile) {
            report.failures += "no exported file"
            return report
        }
        val scale = dpi / 96f
        val budget = PdfExportRasterPolicy.stripBudgetBytes(memoryClassMb())
        openPdf(exported) { output ->
            if (output.pageCount != expected.size) {
                report.failures += "exported page count ${output.pageCount}, expected ${expected.size}"
                return@openPdf
            }
            openPdf(note.source) { source ->
                expected.forEachIndexed { exportIndex, spec ->
                    val widthPx = (spec.widthPx * scale).roundToInt()
                    val heightPx = (spec.heightPx * scale).roundToInt()
                    val sourceIndex = requireNotNull(spec.content.background.pdfSourcePageIndex) { "page ${spec.index} has no PDF source page" }
                    output.openPage(exportIndex).use { page ->
                        if (page.width != widthPx || page.height != heightPx) {
                            report.failures += "page $exportIndex is ${page.width}x${page.height}, expected ${widthPx}x$heightPx"
                            return@use
                        }
                        source.openPage(sourceIndex).use { sourcePage ->
                            // Report only (§12.25): the whole page at 256 px wide. A 15x downscale of the export's
                            // image aliases 2 pt lines differently from the vector source, so it is not a judgement.
                            report.pageExcess256 += rangeExcess(render(page, 256, null), render(sourcePage, 256, null))
                            // Whole page at full export resolution, band by band: right page, right order, nothing
                            // missing or shifted anywhere on the page.
                            var bandTop = 0
                            var excess = 0
                            while (bandTop < heightPx) {
                                excess = max(excess, bandExcess(page, sourcePage, widthPx, heightPx, bandTop))
                                bandTop += BAND
                            }
                            report.pageExcess += excess
                            if (excess > TOLERANCE) report.failures += "page $exportIndex vs source page $sourceIndex: excess $excess"
                            // Full export resolution around each strip boundary of the production loop.
                            var top = 0
                            var count = 0
                            while (top < heightPx) {
                                top += PdfExportRasterPolicy.stripHeightPx(widthPx, heightPx - top, budget)
                                count++
                                if (top < heightPx) {
                                    val boundary = bandExcess(page, sourcePage, widthPx, heightPx, maxOf(0, top - BAND / 2))
                                    report.boundaryExcess += boundary
                                    if (boundary > TOLERANCE) report.failures += "seam at strip boundary $top of page $exportIndex: excess $boundary"
                                }
                            }
                            report.stripsPerPage += count
                        }
                    }
                }
            }
        }
        return report
    }

    /**
     * [rangeExcess] of the [BAND] rows from [top] (fewer at the page end), rendered with one context row above and below
     * where the page has one, so the band's first and last rows are judged against both neighbours (§12.33).
     */
    private fun bandExcess(page: PdfRenderer.Page, sourcePage: PdfRenderer.Page, widthPx: Int, heightPx: Int, top: Int): Int {
        val from = maxOf(0, top - 1)
        val to = minOf(heightPx, top + BAND + 1)
        val judged = (top - from) until (minOf(heightPx, top + BAND) - from)
        return rangeExcess(render(page, widthPx, from, to - from), render(sourcePage, widthPx, from, to - from), judged)
    }

    /**
     * Renders [page] scaled to [widthPx] wide; with [bandTop] only [rows] rows starting at that row of the full-width
     * rendering, otherwise the whole page.
     */
    private fun render(page: PdfRenderer.Page, widthPx: Int, bandTop: Int?, rows: Int = BAND): Bitmap {
        val scale = widthPx.toFloat() / page.width
        val height = if (bandTop == null) (page.height * scale).roundToInt() else rows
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
     * Worst amount by which a row of [actual] leaves the expected range: per row and channel, the row mean must lie
     * within [min, max] of the [expected] row means one above, level and one below (resampling may move an edge by a
     * row, and an image edge may render one blended row between the two sides). Only the [judged] rows are judged;
     * the rows around them serve as neighbours.
     */
    private fun rangeExcess(actual: Bitmap, expected: Bitmap,
                            judged: IntRange = 0 until minOf(actual.height, expected.height)): Int {
        val rows = minOf(actual.height, expected.height)
        val a = rowMeans(actual, rows)
        val e = rowMeans(expected, rows)
        var worst = 0
        for (y in judged) {
            val near = maxOf(0, y - 1)..minOf(rows - 1, y + 1)
            for (channel in 0 until 3) {
                val low = near.minOf { e[it][channel] }
                val high = near.maxOf { e[it][channel] }
                worst = max(worst, max(low - a[y][channel], a[y][channel] - high))
            }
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
        /** Largest amount (0–255) a row mean may leave the expected range, whole page and strip boundaries alike. */
        const val TOLERANCE = 24
    }
}
