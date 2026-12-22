// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import com.lavacrafter.notes.NotePdfPagePainter
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** The whole strip at the preview's scale is 9216 px high, more than the PDF backend draws at once. */
    @Test
    fun aVeryLongPdfPageShowsItsStartUnstretched() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "preview-generator-strip-device-test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val noteId = 903L
            val fileStore = NoteContentFileStore(context, root)
            val document = PdfDocument()
            val page = document.startPage(PdfDocument.PageInfo.Builder(200, 14_400, 1).create())
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawRect(0f, 400f, 200f, 800f, android.graphics.Paint().apply { color = Color.BLUE })
            document.finishPage(page)
            File(fileStore.ensurePdfAssetsDir(noteId), "strip.pdf").outputStream().use(document::writeTo)
            document.close()

            val result = NotePreviewGenerator(context, fileStore).generate(
                noteId = noteId,
                content = NotePreviewContent(
                    strokes = emptyList(),
                    pageContents = listOf(
                        PageContentData(
                            pageId = 1L,
                            pageIndex = 0,
                            pageKind = NotePageKind.PDF,
                            pageSize = PageSizeData(200f, 14_400f),
                            background = PageBackgroundData(
                                kind = PageBackgroundKind.PDF_PAGE,
                                assetPath = "pdf/strip.pdf",
                                pdfSourcePageIndex = 0,
                                pdfSourceWidth = 200f,
                                pdfSourceHeight = 14_400f,
                                pdfSourceMetricsVersion = 1,
                            ),
                        ),
                    ),
                ),
            )

            val bitmap = requireNotNull(BitmapFactory.decodeFile((result as NotePreviewGenerationResult.Generated).path))
            assertTrue("${bitmap.width} x ${bitmap.height}", bitmap.width == 128 && bitmap.height == 1024)
            // 400 to 800 on the page is 256 to 512 in the preview.
            fun blue(y: Int) = bitmap.getPixel(64, y).let { Color.blue(it) > 200 && Color.red(it) < 60 }
            assertTrue(blue(262) && blue(506))
            assertFalse(blue(250) || blue(518))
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
            val fileStore = NoteContentFileStore(context, root)
            val painter = NotePdfPagePainter(context, retainInkCacheBetweenPages = false)
            // Keep the helper strongly alive: ending a preview must not leave the
            // SDK cache in its retained-renderer field. No GC / native manual free.
            val generator = NotePreviewGenerator(context, fileStore, pagePainter = painter)
            val reference = NotePreviewGenerator(context, fileStore, pagePainter = NotePdfPagePainter(context))
            val content = NotePreviewContent(strokes = listOf(stroke),
                pageContents = listOf(PageContentData(pageId = 1L, pageIndex = 0)))
            fun decode(result: NotePreviewGenerationResult): IntArray {
                assertTrue(result is NotePreviewGenerationResult.Generated)
                val preview = File((result as NotePreviewGenerationResult.Generated).path)
                assertTrue(preview.isFile && preview.length() > 0L)
                val bitmap = requireNotNull(BitmapFactory.decodeFile(preview.path))
                return try {
                    IntArray(bitmap.width * bitmap.height).also {
                        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    }
                } finally { bitmap.recycle() }
            }
            val expected = decode(reference.generate(901L, content))
            assertTrue("reference must contain actual Ink pixels", expected.any { Color.alpha(it) > 0 })
            val retained = painter.javaClass.getDeclaredField("inkRenderer\$delegate").run {
                isAccessible = true
                get(painter) as Lazy<*>
            }
            repeat(2) {
                assertTrue("preview operation changed pixels", expected.contentEquals(decode(generator.generate(901L, content))))
                assertFalse("preview helper retained SDK renderer", retained.isInitialized())
            }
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
