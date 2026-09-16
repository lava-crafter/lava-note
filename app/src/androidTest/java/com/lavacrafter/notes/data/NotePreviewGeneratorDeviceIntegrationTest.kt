package com.lavacrafter.notes.data

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class NotePreviewGeneratorDeviceIntegrationTest {
    @Test
    fun realFirstPagePdfProducesDecodablePng() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "preview-generator-pdf-device-test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val noteId = 900L
            val fileStore = NoteContentFileStore(context, root)
            val asset = File(fileStore.ensurePdfAssetsDir(noteId), "source.pdf")
            writeOnePagePdf(asset)
            val generator = NotePreviewGenerator(context, fileStore)

            val result = generator.generate(
                noteId = noteId,
                content = NotePreviewContent(
                    strokes = emptyList(),
                    pageContents = listOf(
                        PageContentData(
                            pageId = 1L,
                            pageIndex = 0,
                            pageKind = NotePageKind.PDF,
                            pageSize = PageSizeData(612f, 792f),
                            background = PageBackgroundData(
                                kind = PageBackgroundKind.PDF_PAGE,
                                assetPath = "pdf/source.pdf",
                                pdfSourcePageIndex = 0,
                                pdfSourceWidth = 612f,
                                pdfSourceHeight = 792f,
                                pdfSourceMetricsVersion = 1,
                            ),
                        ),
                    ),
                ),
            )

            assertTrue(result is NotePreviewGenerationResult.Generated)
            val path = (result as NotePreviewGenerationResult.Generated).path
            assertTrue(File(path).isFile)
            assertNotNull(BitmapFactory.decodeFile(path))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun realFirstPageHandwritingProducesDecodablePng() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "preview-generator-device-test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val stroke = requireNotNull(
                StrokeManager().buildStrokeFromPoints(
                    strokeId = 1,
                    brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 8f),
                    points = listOf(
                        StrokePoint(40f, 60f, 1f, 0L),
                        StrokePoint(220f, 180f, 1f, 16L),
                    ),
                    pageIndex = 0,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                ),
            ).copy(pageId = 1L)
            val generator = NotePreviewGenerator(context, NoteContentFileStore(context, root))

            val result = generator.generate(
                noteId = 901L,
                content = NotePreviewContent(
                    strokes = listOf(stroke),
                    pageContents = listOf(PageContentData(pageId = 1L, pageIndex = 0)),
                ),
            )

            assertTrue(result is NotePreviewGenerationResult.Generated)
            val path = (result as NotePreviewGenerationResult.Generated).path
            val preview = File(path)
            assertTrue(preview.isFile)
            assertTrue(preview.length() > 0L)
            assertNotNull(BitmapFactory.decodeFile(path))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun secondPageOnlyHandwritingDoesNotGeneratePreview() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "preview-generator-second-page-device-test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val stroke = requireNotNull(
                StrokeManager().buildStrokeFromPoints(
                    strokeId = 2,
                    brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 8f),
                    points = listOf(StrokePoint(40f, 60f, 1f, 0L), StrokePoint(220f, 180f, 1f, 16L)),
                    pageIndex = 1,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                ),
            ).copy(pageId = 2L)
            val fileStore = NoteContentFileStore(context, root)
            val generator = NotePreviewGenerator(context, fileStore)

            val result = generator.generate(
                noteId = 902L,
                content = NotePreviewContent(
                    strokes = listOf(stroke),
                    pageContents = listOf(
                        PageContentData(pageId = 1L, pageIndex = 0),
                        PageContentData(pageId = 2L, pageIndex = 1),
                    ),
                ),
            )

            assertEquals(NotePreviewGenerationResult.Empty, result)
            assertTrue(!fileStore.previewFile(902L).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun writeOnePagePdf(destination: File) {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawRect(40f, 40f, 300f, 180f, android.graphics.Paint().apply { color = Color.BLUE })
            document.finishPage(page)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }
}
