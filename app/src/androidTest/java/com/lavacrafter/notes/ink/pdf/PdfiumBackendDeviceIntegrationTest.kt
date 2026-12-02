// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import java.io.File
import java.nio.charset.StandardCharsets
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class PdfiumBackendDeviceIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var contentFixture: File
    private lateinit var annotatedFixture: File

    @Before
    fun setUp() {
        contentFixture = File(context.cacheDir, "pdfium-backend-content.pdf")
        annotatedFixture = File(context.cacheDir, "pdfium-backend-annotated.pdf")
        createContentFixture(contentFixture)
        createAnnotatedFixture(annotatedFixture)
    }

    @After
    fun tearDown() {
        contentFixture.delete()
        annotatedFixture.delete()
    }

    @Test
    fun typedBackendRendersTextImageAndMixedPagesWithCorrectGeometry() {
        val backend = PdfiumBackend(context)
        val handle = requireNotNull(backend.openDocument(contentFixture))
        try {
            assertEquals(
                listOf(612 to 792, 842 to 595, 612 to 792),
                requireNotNull(backend.getPageDimensions(handle, listOf(0, 1, 2))).map { it.width to it.height },
            )
            assertTrue(requireNotNull(backend.getPageTextCharCount(handle, 0)) > 0)
            assertEquals(0, backend.getPageTextCharCount(handle, 1))
            assertTrue(requireNotNull(backend.getPageTextCharCount(handle, 2)) > 0)
            listOf(0 to (612 to 792), 1 to (842 to 595), 2 to (612 to 792)).forEach { (index, size) ->
                render(backend, handle, index, size.first, size.second).recycle()
            }

            render(backend, handle, pageIndex = 0, width = 612, height = 792).useBitmap { full ->
                assertEquals(Color.BLUE, full.getPixel(120, 120))
                assertEquals(Color.RED, full.getPixel(420, 520))
            }
            render(backend, handle, pageIndex = 0, width = 80, height = 80, offsetX = -400f, offsetY = -500f)
                .useBitmap { clipped -> assertEquals(Color.RED, clipped.getPixel(20, 20)) }
            render(backend, handle, pageIndex = 0, width = 1224, height = 1584, scale = 2f).useBitmap { scaled ->
                assertEquals(Color.BLUE, scaled.getPixel(240, 240))
                assertEquals(Color.RED, scaled.getPixel(840, 1040))
            }

            assertEquals(PdfBackendRenderResult.InvalidPage, backend.renderPage(handle, -1, 1, 1))
            assertEquals(PdfBackendRenderResult.InvalidPage, backend.renderPage(handle, 3, 1, 1))
            repeat(10) { render(backend, handle, pageIndex = 2, width = 612, height = 792).recycle() }
        } finally {
            handle.close()
            handle.close()
        }

        repeat(10) {
            requireNotNull(backend.openDocument(contentFixture)).also { reopened ->
                assertEquals(3, reopened.pageCount)
                reopened.close()
            }
        }
        val initialFdCount = openFdCount()
        repeat(50) {
            requireNotNull(backend.openDocument(contentFixture)).close()
        }
        assertTrue("Backend descriptors grew from $initialFdCount to ${openFdCount()}", openFdCount() <= initialFdCount + 3)
    }

    @Test
    fun annotationsAreVisibleForBaseAndHighRasters() {
        val backend = PdfiumBackend(context)
        val handle = requireNotNull(backend.openDocument(annotatedFixture))
        try {
            render(backend, handle, pageIndex = 0, width = 612, height = 792).useBitmap { base ->
                assertEquals(Color.WHITE, base.getPixel(10, 10))
                assertEquals(Color.BLUE, base.getPixel(120, 120))
                val baseAnnotationPixels = redPixelCount(base)
                assertTrue("BASE raster did not include the PDF annotation", baseAnnotationPixels > 50)
                val baseBounds = redPixelBounds(base)
                render(backend, handle, pageIndex = 0, width = 1224, height = 1584, scale = 2f).useBitmap { high ->
                    assertEquals(Color.WHITE, high.getPixel(20, 20))
                    assertEquals(Color.BLUE, high.getPixel(240, 240))
                    val highAnnotationPixels = redPixelCount(high)
                    assertTrue("HIGH raster did not include the PDF annotation", highAnnotationPixels > baseAnnotationPixels * 3)
                    assertTrue("Annotation scale is inconsistent", highAnnotationPixels < baseAnnotationPixels * 5)
                    val highBounds = redPixelBounds(high)
                    assertEquals(baseBounds.centerX * 2f, highBounds.centerX, 4f)
                    assertEquals(baseBounds.centerY * 2f, highBounds.centerY, 4f)
                }
            }
        } finally {
            handle.close()
        }
    }

    private fun render(
        backend: PdfiumBackend,
        handle: com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle,
        pageIndex: Int,
        width: Int,
        height: Int,
        scale: Float = 1f,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
    ): Bitmap = when (val result = backend.renderPage(handle, pageIndex, width, height, scale, offsetX, offsetY)) {
        is PdfBackendRenderResult.Success -> result.bitmap
        else -> error("Unexpected render result: $result")
    }

    private inline fun Bitmap.useBitmap(block: (Bitmap) -> Unit) {
        try {
            block(this)
        } finally {
            recycle()
        }
    }

    private fun redPixelCount(bitmap: Bitmap): Int =
        (0 until bitmap.width step 2).sumOf { x ->
            (0 until bitmap.height step 2).count { y ->
                val color = bitmap.getPixel(x, y)
                Color.red(color) > 180 && Color.green(color) < 100 && Color.blue(color) < 100
            }
        }

    private fun redPixelBounds(bitmap: Bitmap): PixelBounds {
        var left = bitmap.width
        var top = bitmap.height
        var right = -1
        var bottom = -1
        for (x in 0 until bitmap.width step 2) {
            for (y in 0 until bitmap.height step 2) {
                val color = bitmap.getPixel(x, y)
                if (Color.red(color) > 180 && Color.green(color) < 100 && Color.blue(color) < 100) {
                    left = minOf(left, x)
                    top = minOf(top, y)
                    right = maxOf(right, x)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        check(right >= left && bottom >= top) { "No red annotation pixels" }
        return PixelBounds(left, top, right, bottom)
    }

    private fun openFdCount(): Int = File("/proc/self/fd").list()?.size ?: 0

    private fun createContentFixture(destination: File) {
        val document = PdfDocument()
        try {
            val vectorPage = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
            vectorPage.canvas.drawColor(Color.WHITE)
            drawMarkers(vectorPage.canvas)
            vectorPage.canvas.drawText("typed backend", 180f, 220f, Paint().apply { color = Color.BLACK; textSize = 24f })
            document.finishPage(vectorPage)

            val imagePage = document.startPage(PdfDocument.PageInfo.Builder(842, 595, 2).create())
            imagePage.canvas.drawColor(Color.WHITE)
            markerBitmap().also { bitmap ->
                imagePage.canvas.drawBitmap(bitmap, 0f, 0f, null)
                bitmap.recycle()
            }
            document.finishPage(imagePage)

            val mixedPage = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 3).create())
            mixedPage.canvas.drawColor(Color.WHITE)
            markerBitmap().also { bitmap ->
                mixedPage.canvas.drawBitmap(bitmap, 0f, 0f, null)
                bitmap.recycle()
            }
            mixedPage.canvas.drawText("mixed page", 180f, 220f, Paint().apply { color = Color.BLACK; textSize = 24f })
            document.finishPage(mixedPage)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private fun markerBitmap(): Bitmap = Bitmap.createBitmap(612, 792, Bitmap.Config.ARGB_8888).also { bitmap ->
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawMarkers(this)
        }
    }

    private fun drawMarkers(canvas: Canvas) {
        canvas.drawRect(100f, 100f, 140f, 140f, Paint().apply { color = Color.BLUE })
        canvas.drawRect(400f, 500f, 440f, 540f, Paint().apply { color = Color.RED })
    }

    private fun createAnnotatedFixture(destination: File) {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << >> /Contents 4 0 R /Annots [5 0 R] >>",
            "<< /Length 28 >>\nstream\n0 0 1 rg 100 652 40 40 re f\nendstream",
            "<< /Type /Annot /Subtype /Square /Rect [400 400 460 460] /C [1 0 0] /BS << /W 8 >> >>",
        )
        val output = StringBuilder("%PDF-1.4\n")
        val offsets = mutableListOf(0)
        objects.forEachIndexed { index, body ->
            offsets += output.toString().toByteArray(StandardCharsets.US_ASCII).size
            output.append("${index + 1} 0 obj\n$body\nendobj\n")
        }
        val xrefOffset = output.toString().toByteArray(StandardCharsets.US_ASCII).size
        output.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.drop(1).forEach { output.append("%010d 00000 n \n".format(it)) }
        output.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        destination.writeText(output.toString(), StandardCharsets.US_ASCII)
    }

    private data class PixelBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }
}
