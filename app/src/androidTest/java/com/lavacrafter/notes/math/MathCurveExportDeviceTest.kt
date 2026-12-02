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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.PI

/**
 * P7-B4: parametric, polar and implicit curves saved as source v10, reopened and drawn by the real
 * plugin (math2/7) in a cold note preview and a streamed PDF. Each curve has its own colour; pixels are
 * checked on each curve and where the curve must not be (outside a parameter range, across a pole).
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class MathCurveExportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun widget(id: Long, left: Float, top: Float, curve: GeoObject.Curve) = MathWidget(id = id,
        bounds = RectF(left, top, left + 120f, top + 120f), contentViewport = RectF(-3f, -3f, 3f, 3f),
        geoObjects = listOf(curve), storageRole = MathWidgetStorageRole.NOTE_PAGE, notePageId = 1, pageIndex = 1,
        gridVisible = false, axisVisible = false, showMeasurements = false)

    @Test fun curvesReopenAndDrawInColdPreviewAndPdf() = runBlocking {
        val root = File(context.cacheDir, "curve-export-${UUID.randomUUID()}").apply { mkdirs() }
        val artifacts = File(context.getExternalFilesDir(null), "e2e/math-p7-curve-export").apply { mkdirs() }
        try {
            val fileStore = NoteContentFileStore(context, root)
            // Upper half circle of radius 2 (t from 0 to π), a 3-petal rose, and the hyperbola xy = 1.
            val half = GeoObject.Curve("(2\\cos(t), 2\\sin(t))", MathCurveKind.PARAMETRIC, MathScalarInput("0", 0.0),
                MathScalarInput("\\pi", PI), strokeWidth = 3f, color = Color.RED)
            val rose = GeoObject.Curve("r=2\\cos(3\\theta)", MathCurveKind.POLAR, MathScalarInput("0", 0.0), MathScalarInput("\\pi", PI),
                strokeWidth = 3f, color = Color.rgb(0, 160, 0))
            val hyperbola = GeoObject.Curve("xy=1", MathCurveKind.IMPLICIT, strokeWidth = 3f, color = Color.BLUE)
            val widgets = listOf(widget(381, 4f, 4f, half), widget(382, 132f, 4f, rose), widget(383, 4f, 132f, hyperbola))
            val source = File(root, "source.bin")
            val store = MathSourceSnapshotStore(ProtoBuf)
            store.write(source, MathSnapshot(widgets = widgets.map { it.toSnapshot() }))
            val read = store.read(source)!!
            assertEquals(10, read.version)
            val restored = read.widgets.map { it.toMathWidget() }
            assertEquals(listOf(half, rose, hyperbola), restored.map { (it.geoObjects.single() as GeoObject.Curve).copy(metadata = null) })
            val sourceBytes = source.readBytes()
            val page = PageContentData(pageId = 1, pageIndex = 0, pageSize = PageSizeData(256f, 256f))
            val pages = listOf(page)
            val layout = PageLayout.build(pages, 256f, 256f, 0f)
            val result = NotePreviewGenerator(context, fileStore).generate(781, NotePreviewContent(emptyList(), pages, restored))
            assertTrue(result.toString(), result is NotePreviewGenerationResult.Generated)
            val previewFile = File((result as NotePreviewGenerationResult.Generated).path)
            val preview = BitmapFactory.decodeFile(previewFile.path)!!
            try { verifyPixels(preview, restored) } finally { preview.recycle() }
            previewFile.copyTo(File(artifacts, "preview.png"), overwrite = true)
            val pdf = File(root, "streamed.pdf")
            NotePdfExporter(context).exportToUri(Uri.fromFile(pdf), 781, DrawingData(), restored, layout,
                CanvasConfig(), pages, emptyList(), fileStore, NotePdfExportOptions(listOf(0), dpi = 192),
                pageSnapshotLoader = { spec -> DocumentPageSnapshot(spec.index, spec.pageId, page, mathWidgets = restored) })
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    renderer.openPage(0).use { pdfPage ->
                        val bitmap = Bitmap.createBitmap(pdfPage.width * 2, pdfPage.height * 2, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            verifyPixels(bitmap, restored)
                            File(artifacts, "pdf.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        } finally { bitmap.recycle() }
                    }
                }
            }
            pdf.copyTo(File(artifacts, "output.pdf"), overwrite = true)
            assertArrayEquals(sourceBytes, source.readBytes())
            File(artifacts, "checks.json").writeText(JSONObject().put("sourceVersion", read.version)
                .put("curves", restored.size).put("coldPreviewAndPdfPixels", true).put("sourceUnchanged", true).toString(2))
        } finally { root.deleteRecursively() }
    }

    private fun verifyPixels(bitmap: Bitmap, widgets: List<MathWidget>) {
        fun colourNear(widget: MathWidget, x: Float, y: Float, test: (Int) -> Boolean): Boolean {
            val document = widget.contentToDocument(Offset(x, y))
            val px = (document.x * bitmap.width / 256f).toInt()
            val py = (document.y * bitmap.height / 256f).toInt()
            val radius = (2f * bitmap.width / 256).toInt().coerceAtLeast(2)
            return (py - radius..py + radius).any { j -> (px - radius..px + radius).any { i ->
                i in 0 until bitmap.width && j in 0 until bitmap.height && test(bitmap.getPixel(i, j)) } }
        }
        val red = { p: Int -> Color.red(p) > 180 && Color.green(p) < 110 && Color.blue(p) < 110 }
        val green = { p: Int -> Color.green(p) > 110 && Color.red(p) < 110 && Color.blue(p) < 110 }
        val blue = { p: Int -> Color.blue(p) > 180 && Color.red(p) < 110 && Color.green(p) < 110 }
        val (half, rose, hyperbola) = widgets
        // Content y follows the widget's mapping; (0, ±2) are the two ends of the circle's vertical diameter.
        assertTrue("half circle at θ = π/2", colourNear(half, 0f, 2f, red))
        assertFalse("no lower half outside t ∈ [0, π]", colourNear(half, 0f, -2f, red))
        assertTrue("rose petal tip at θ = 0", colourNear(rose, 2f, 0f, green))
        assertFalse("rose has no petal along θ = π/2 (r = 0 there)", colourNear(rose, 0f, 1.5f, green))
        assertTrue("hyperbola branch at (2, 1/2)", colourNear(hyperbola, 2f, .5f, blue))
        assertTrue("hyperbola branch at (−2, −1/2)", colourNear(hyperbola, -2f, -.5f, blue))
        assertFalse("no line across the pole", colourNear(hyperbola, 0f, 0f, blue) || colourNear(hyperbola, .05f, 2.5f, blue))
    }
}
