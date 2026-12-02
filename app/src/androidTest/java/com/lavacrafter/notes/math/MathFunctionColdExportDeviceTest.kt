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

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class MathFunctionColdExportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun sourceReopenColdPreviewAndStreamingPdfUseCoreForYOfX() = runBlocking { checkColdOutput(false) }
    @Test fun sourceReopenColdPreviewAndStreamingPdfUseCoreForXOfY() = runBlocking { checkColdOutput(true) }
    @Test fun explicitDomainIsRetainedInColdPdf() = runBlocking { checkColdOutput(false, positiveDomain = true) }

    private suspend fun checkColdOutput(vertical: Boolean, positiveDomain: Boolean = false) {
        val root = File(context.cacheDir, "function-cold-${UUID.randomUUID()}").apply { mkdirs() }
        val label = if (positiveDomain) "domain" else if (vertical) "x-of-y" else "y-of-x"
        val artifacts = File(context.getExternalFilesDir(null), "math-function-cold/$label").apply { mkdirs() }
        try {
            val fileStore = NoteContentFileStore(context, root)
            val raw = if (vertical) "x=\\sqrt[3]{y}" else "y=\\sqrt[3]{x}"
            val graph = GeoObject.FunctionGraph(if (vertical) "y^(1/3)" else "x^(1/3)",
                variableName = if (vertical) "y" else "x", orientation = if (vertical) GraphOrientation.X_OF_Y else GraphOrientation.Y_OF_X,
                rawInput = raw, color = Color.RED, domainStart = if (positiveDomain) 0.0 else null)
            val widget = MathWidget(id = 371, bounds = RectF(24f, 24f, 232f, 232f), contentViewport = RectF(-8f, -8f, 8f, 8f),
                geoObjects = listOf(graph), storageRole = MathWidgetStorageRole.NOTE_PAGE, notePageId = 1, pageIndex = 1,
                gridVisible = false, axisVisible = false, showMeasurements = false)
            val source = File(root, "source.bin")
            val store = MathSourceSnapshotStore(ProtoBuf)
            store.write(source, MathSnapshot(widgets = listOf(widget.toSnapshot())))
            val restored = store.read(source)!!.widgets.single().toMathWidget()
            assertEquals(raw, (restored.geoObjects.single() as GeoObject.FunctionGraph).rawInput)
            val sourceBytes = source.readBytes()
            val page = PageContentData(pageId = 1, pageIndex = 0, pageSize = PageSizeData(256f, 256f))
            val pages = listOf(page)
            val layout = PageLayout.build(pages, 256f, 256f, 0f)
            val result = NotePreviewGenerator(context, fileStore).generate(773,
                NotePreviewContent(emptyList(), pages, listOf(restored)))
            assertTrue(result.toString(), result is NotePreviewGenerationResult.Generated)
            val previewFile = File((result as NotePreviewGenerationResult.Generated).path)
            val preview = BitmapFactory.decodeFile(previewFile.path)!!
            try { verifyPixels(preview, restored, vertical, positiveDomain) }
            finally { preview.recycle() }
            previewFile.copyTo(File(artifacts, "preview.png"), overwrite = true)
            val pdf = File(root, "streamed.pdf")
            var loaded = false
            // An invalid aggregate would fail; only the actual streamed page is eligible.
            val invalidAggregate = restored.copy(geoObjects = listOf(graph.copy(rawInput = "unknown(x)")))
            NotePdfExporter(context).exportToUri(Uri.fromFile(pdf), 773, DrawingData(), listOf(invalidAggregate), layout,
                CanvasConfig(), pages, emptyList(), fileStore, NotePdfExportOptions(listOf(0), dpi = 96),
                pageSnapshotLoader = { spec -> loaded = true; DocumentPageSnapshot(spec.index, spec.pageId, page, mathWidgets = listOf(restored)) })
            assertTrue(loaded)
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    renderer.openPage(0).use { pdfPage ->
                        val bitmap = Bitmap.createBitmap(pdfPage.width, pdfPage.height, Bitmap.Config.ARGB_8888)
                        try {
                            pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            verifyPixels(bitmap, restored, vertical, positiveDomain)
                            File(artifacts, "pdf.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        } finally { bitmap.recycle() }
                    }
                }
            }
            pdf.copyTo(File(artifacts, "output.pdf"), overwrite = true)
            assertArrayEquals(sourceBytes, source.readBytes())
            File(artifacts, "checks.json").writeText(JSONObject().put("api", 24).put("raw", raw)
                .put("positiveDomain", positiveDomain).put("coldPreviewAndPdfPixels", true).put("streamedPageUsed", loaded)
                .put("sourceUnchanged", true).put("editorOpened", false).toString(2))
        } finally { root.deleteRecursively() }
    }

    private fun verifyPixels(bitmap: Bitmap, widget: MathWidget, vertical: Boolean, positiveDomain: Boolean) {
        val negative = if (vertical) Offset(-1.5f, -3.375f) else Offset(-3.375f, -1.5f)
        val positive = if (vertical) Offset(1.5f, 3.375f) else Offset(3.375f, 1.5f)
        fun redAt(point: Offset): Boolean {
            val document = widget.contentToDocument(point)
            val x = (document.x * bitmap.width / 256f).toInt()
            val y = (document.y * bitmap.height / 256f).toInt()
            val radius = (3f * bitmap.width / 256).toInt().coerceAtLeast(2)
            return (y-radius..y+radius).any { py -> (x-radius..x+radius).any { px ->
                if (px !in 0 until bitmap.width || py !in 0 until bitmap.height) false else bitmap.getPixel(px, py).let {
                    Color.red(it) > 180 && Color.green(it) < 100 && Color.blue(it) < 100
                }
            } }
        }
        assertTrue("Positive real cube-root reference must be drawn", redAt(positive))
        assertEquals("Negative real root must follow the explicit domain", !positiveDomain, redAt(negative))
        assertFalse("Transposed function must not be drawn", redAt(Offset(negative.y, negative.x)))
    }
}
