// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** P6-3: the cold preview and the streamed PDF draw a function's removable hole open, and its condition. */
@RunWith(AndroidJUnit4::class)
class MathFunctionHoleExportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun coldPreviewAndPdfDrawTheHoleOpenAndTheCondition() = runBlocking<Unit> {
        val root = File(context.cacheDir, "function-hole-${UUID.randomUUID()}").apply { mkdirs() }
        val artifacts = File(context.getExternalFilesDir(null), "e2e/math-function-hole").apply { mkdirs() }
        try {
            val fileStore = NoteContentFileStore(context, root)
            // (x²−1)/(x−1) = x + 1 except at x = 1: a hole at (1, 2).
            val graph = GeoObject.FunctionGraph("(x^2-1)/(x-1)", rawInput = "y=\\frac{x^2-1}{x-1}", color = Color.RED)
            val widget = MathWidget(id = 372, bounds = RectF(24f, 24f, 232f, 232f), contentViewport = RectF(-8f, -8f, 8f, 8f),
                geoObjects = listOf(graph), storageRole = MathWidgetStorageRole.NOTE_PAGE, notePageId = 1, pageIndex = 1,
                gridVisible = false, axisVisible = false, showMeasurements = false)
            val page = PageContentData(pageId = 1, pageIndex = 0, pageSize = PageSizeData(256f, 256f))
            val pages = listOf(page)
            val layout = PageLayout.build(pages, 256f, 256f, 0f)

            val result = NotePreviewGenerator(context, fileStore).generate(774, NotePreviewContent(emptyList(), pages, listOf(widget)))
            assertTrue(result.toString(), result is NotePreviewGenerationResult.Generated)
            val previewFile = File((result as NotePreviewGenerationResult.Generated).path)
            val preview = BitmapFactory.decodeFile(previewFile.path)!!
            try { verify(preview, widget) } finally { preview.recycle() }
            previewFile.copyTo(File(artifacts, "preview.png"), overwrite = true)

            val pdf = File(root, "hole.pdf")
            NotePdfExporter(context).exportToUri(Uri.fromFile(pdf), 774, DrawingData(), listOf(widget), layout,
                CanvasConfig(), pages, emptyList(), fileStore, NotePdfExportOptions(listOf(0), dpi = 96),
                pageSnapshotLoader = { spec -> DocumentPageSnapshot(spec.index, spec.pageId, page, mathWidgets = listOf(widget)) })
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    renderer.openPage(0).use { pdfPage ->
                        val bitmap = Bitmap.createBitmap(pdfPage.width, pdfPage.height, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            File(artifacts, "pdf.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            verify(bitmap, widget)
                        } finally { bitmap.recycle() }
                    }
                }
            }
            pdf.copyTo(File(artifacts, "hole.pdf"), overwrite = true)
        } finally { root.deleteRecursively() }
    }

    private fun verify(bitmap: Bitmap, widget: MathWidget) {
        fun at(point: Offset): Pair<Int, Int> = widget.contentToDocument(point).let {
            (it.x * bitmap.width / 256f).toInt() to (it.y * bitmap.height / 256f).toInt()
        }
        fun red(p: Int) = Color.red(p) > 180 && Color.green(p) < 120 && Color.blue(p) < 120
        fun redNear(point: Offset): Boolean {
            val (x, y) = at(point); val r = (3f * bitmap.width / 256).toInt().coerceAtLeast(2)
            return (y - r..y + r).any { py -> (x - r..x + r).any { px -> px in 0 until bitmap.width && py in 0 until bitmap.height && red(bitmap.getPixel(px, py)) } }
        }
        val (hx, hy) = at(Offset(1f, 2f))
        assertFalse("the hole's centre is open", red(bitmap.getPixel(hx, hy)))
        assertTrue("the curve is drawn beside the hole", redNear(Offset(3f, 4f)))
        assertTrue("the ring is drawn around the hole", redNear(Offset(1.45f, 2f)))
        // "x ≠ 1" in the curve's colour, below-right of the label point: the curve point nearest the
        // centre of the view, (−0.5, 0.5); the text box lies away from the rising curve.
        val anchor = widget.contentToDocument(Offset(-.5f, .5f))
        val scale = bitmap.width / 256f
        val x0 = ((anchor.x + 8f) * scale).toInt(); val x1 = ((anchor.x + 34f) * scale).toInt()
        val y0 = ((anchor.y + 8f) * scale).toInt(); val y1 = ((anchor.y + 18f) * scale).toInt()
        val text = (y0..y1).sumOf { y -> (x0..x1).count { x -> x in 0 until bitmap.width && y in 0 until bitmap.height && red(bitmap.getPixel(x, y)) } }
        assertTrue("the condition text is drawn ($text red pixels)", text >= 6)
    }
}
