// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument as AndroidPdfDocument
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfiumCore
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class Pdfium203CompatibilityDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var source: File

    @Before
    fun setUp() {
        source = File(context.cacheDir, "pdfium-203-compatibility.pdf")
        createFixture(source)
    }

    @After
    fun tearDown() {
        source.delete()
    }

    @Test
    fun documentLifecycleCanOpenAndCloseRepeatedlyWithoutFdGrowth() {
        val core = PdfiumCore(context)
        val initialFdCount = openFdCount()

        repeat(50) {
            withDocument(core) { document -> assertEquals(2, document.getPageCount()) }
        }

        assertTrue(
            "PDF descriptors grew from $initialFdCount to ${openFdCount()}",
            openFdCount() <= initialFdCount + 3,
        )
    }

    @Test
    fun pageGeometryAndTextCountsMatchFixture() {
        val core = PdfiumCore(context)
        withDocument(core) { document ->
            assertEquals(2, document.getPageCount())
            val sizes = document.getPageSizes(72)
            assertEquals(listOf(612 to 792, 842 to 595), sizes.map { it.width to it.height })
            requireNotNull(document.openPage(1)).use { page ->
                assertEquals(842, page.getPageWidthPoint())
                assertEquals(595, page.getPageHeightPoint())
            }
            assertTrue("Text fixture page has no detected text", document.getPageCharCounts()[0] > 0)
            assertEquals(0, document.getPageCharCounts()[1])
        }
    }

    @Test
    fun renderProducesExpectedFullPageClippedAndScaledPixels() {
        val core = PdfiumCore(context)
        withDocument(core) { document ->
            requireNotNull(document.openPage(0)).use { page ->
                val full = render(page, width = 612, height = 792, Matrix())
                try {
                    assertFalse("Full page render is transparent", isFullyTransparent(full))
                    assertEquals(Color.BLUE, full.getPixel(120, 120))
                    assertEquals(Color.RED, full.getPixel(420, 520))
                } finally {
                    full.recycle()
                }

                val clipped = render(
                    page = page,
                    width = 80,
                    height = 80,
                    matrix = Matrix().apply { setTranslate(-400f, -500f) },
                )
                try {
                    assertEquals(Color.RED, clipped.getPixel(20, 20))
                    assertTrue("Clip unexpectedly includes blue marker", clipped.getPixel(20, 20) != Color.BLUE)
                } finally {
                    clipped.recycle()
                }

                val halfScale = render(
                    page = page,
                    width = 306,
                    height = 396,
                    matrix = Matrix().apply { setScale(0.5f, 0.5f) },
                )
                try {
                    assertEquals(Color.BLUE, halfScale.getPixel(60, 60))
                    assertEquals(Color.RED, halfScale.getPixel(210, 260))
                } finally {
                    halfScale.recycle()
                }
            }
        }
    }

    private inline fun <T> withDocument(core: PdfiumCore, block: (PdfDocument) -> T): T {
        val descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
        val document = core.newDocument(descriptor)
        return try {
            block(document)
        } finally {
            document.close()
            descriptor.close()
        }
    }

    private fun render(page: io.legere.pdfiumandroid.PdfPage, width: Int, height: Int, matrix: Matrix): Bitmap {
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            page.renderPageBitmap(
                bitmap = bitmap,
                matrix = matrix,
                clipRect = RectF(0f, 0f, width.toFloat(), height.toFloat()),
                renderAnnot = true,
                textMask = false,
                canvasColor = 0,
                pageBackgroundColor = Color.WHITE,
            )
        }
    }

    private fun openFdCount(): Int = File("/proc/self/fd").list()?.size ?: 0

    private fun isFullyTransparent(bitmap: Bitmap): Boolean =
        (0 until bitmap.width step 20).all { x ->
            (0 until bitmap.height step 20).all { y -> Color.alpha(bitmap.getPixel(x, y)) == 0 }
        }

    private fun createFixture(destination: File) {
        val document = AndroidPdfDocument()
        try {
            val textPage = document.startPage(AndroidPdfDocument.PageInfo.Builder(612, 792, 1).create())
            drawMarkers(textPage.canvas, includeText = true)
            document.finishPage(textPage)
            val imageOnlyPage = document.startPage(AndroidPdfDocument.PageInfo.Builder(842, 595, 2).create())
            drawMarkers(imageOnlyPage.canvas, includeText = false)
            document.finishPage(imageOnlyPage)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private fun drawMarkers(canvas: Canvas, includeText: Boolean) {
        canvas.drawColor(Color.WHITE)
        canvas.drawRect(100f, 100f, 140f, 140f, Paint().apply { color = Color.BLUE })
        canvas.drawRect(400f, 500f, 440f, 540f, Paint().apply { color = Color.RED })
        if (includeText) {
            canvas.drawText("Pdfium 2.0.3", 180f, 200f, Paint().apply {
                color = Color.BLACK
                textSize = 24f
            })
        }
    }
}
