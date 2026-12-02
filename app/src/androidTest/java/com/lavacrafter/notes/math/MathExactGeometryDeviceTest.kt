// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.compute.MathExactGeometrySolver
import com.lavacrafter.notes.math.compute.MathInputClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The six exact examples on real workspace objects: typed through Core as the editor does, made
 * exact on constructed objects and measurements by the installed plugin (math2/5), saved through
 * the workspace store with its cold preview, and still exact after reopening.
 */
@RunWith(AndroidJUnit4::class)
class MathExactGeometryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = MathInputClient(context)

    private fun labels(widget: MathWidget) = widget.measurements().associate { it.label.substringAfter('.') to it.formattedValue(4) }

    @Test fun sixExamplesStayExactThroughConstructionSaveReopenAndPreview() {
        val raws = listOf("1/3+1/6", "9007199254740993+1", "\\sqrt{8}", "\\sin(\\pi/6)", "\\pi", "\\sqrt{2}", "0.1", "0")
        val calculations = runBlocking { client.evaluate(raws, 0) }
        val typed = raws.zip(calculations).associate { (raw, calculation) ->
            raw to MathScalarInput(raw, calculation.approximation!!.toDouble(), calculation.json().toString())
        }
        fun point(id: Long, x: String, y: String) = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(typed.getValue(x).projection, typed.getValue(y).projection), label = "P$id",
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
            scalarInputs = mapOf("pointX" to typed.getValue(x), "pointY" to typed.getValue(y))), emptyList(), solver = PureGeometryOnly).single().copy(id = id)
        val half = point(1, "1/3+1/6", "9007199254740993+1")
        val trig = point(2, "\\sin(\\pi/6)", "\\pi")
        val root = point(3, "\\sqrt{2}", "0")
        val decimal = point(4, "0.1", "0")
        val circle = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0),
            circleCenter = MathPoint(0.0, 0.0), circleRadius = typed.getValue("\\sqrt{8}").projection, label = "C",
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
            scalarInputs = mapOf("circleRadius" to typed.getValue("\\sqrt{8}"))), emptyList(), solver = PureGeometryOnly).single().copy(id = 5)
        val midpoint = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0),
            guess = MathPoint(1.0, 1.5), selectedWidgetIds = listOf(2L, 3L), label = "M", measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON),
            listOf(trig, root), solver = PureGeometryOnly).single().copy(id = 6)

        val solver = MathExactGeometrySolver(client)
        val enriched = runBlocking { solver.enrich(listOf(half, trig, root, decimal, circle, midpoint)) }
        fun check(widgets: List<MathWidget>) {
            val byId = widgets.associateBy { it.id }
            assertEquals("1/2", labels(byId.getValue(1))["P1.x"])
            assertEquals("9007199254740994", labels(byId.getValue(1))["P1.y"])
            assertEquals("1/2", labels(byId.getValue(2))["P2.x"])
            assertEquals("π", labels(byId.getValue(2))["P2.y"])
            assertEquals("√2", labels(byId.getValue(3))["P3.x"])
            assertEquals("≈0.1", labels(byId.getValue(4))["P4.x"])
            val circleLabels = labels(byId.getValue(5))
            assertEquals("2√2", circleLabels["C.radius"])
            assertEquals("4√2", circleLabels["C.diameter"])
            assertEquals("8π", circleLabels["C.area"])
            // Midpoint of (1/2, π) and (√2, 0): computed exactly by the plugin, not read from a double.
            val mid = labels(byId.getValue(6))
            assertEquals("π/2", mid["M.y"])
            assertTrue(mid["M.x"]!!, mid["M.x"]!!.contains("√2"))
        }
        check(enriched)

        // Reopen through the real source store (exact caches are part of the saved object metadata).
        val tempRoot = File(context.cacheDir, "exact-geometry-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val artifacts = File(context.getExternalFilesDir(null), "math-exact-geometry").apply { mkdirs() }
        try {
            val notePage = enriched.mapIndexed { index, widget -> widget.copy(storageRole = MathWidgetStorageRole.NOTE_PAGE, notePageId = 1,
                pageIndex = 1, bounds = android.graphics.RectF(16f, 16f + index * 1f, 496f, 496f + index * 1f), contentViewport = android.graphics.RectF(-4f, -4f, 4f, 4f)) }
            val source = File(tempRoot, "source.bin")
            val store = com.lavacrafter.notes.data.MathSourceSnapshotStore(kotlinx.serialization.protobuf.ProtoBuf)
            store.write(source, com.lavacrafter.notes.data.MathSnapshot(widgets = notePage.map { it.toSnapshot() }))
            val reopened = store.read(source)!!.widgets.map { it.toMathWidget() }
            check(reopened)
            // Cold preview and streamed PDF draw labels from the same stored values; kept for inspection.
            val fileStore = com.lavacrafter.notes.data.NoteContentFileStore(context, tempRoot)
            val page = com.lavacrafter.notes.data.PageContentData(pageId = 1, pageIndex = 0, pageSize = com.lavacrafter.notes.data.PageSizeData(512f, 512f))
            val result = runBlocking { com.lavacrafter.notes.data.NotePreviewGenerator(context, fileStore).generate(881,
                com.lavacrafter.notes.data.NotePreviewContent(emptyList(), listOf(page), reopened)) }
            assertTrue(result.toString(), result is com.lavacrafter.notes.data.NotePreviewGenerationResult.Generated)
            File((result as com.lavacrafter.notes.data.NotePreviewGenerationResult.Generated).path).copyTo(File(artifacts, "preview.png"), overwrite = true)
            val pdf = File(tempRoot, "exact.pdf")
            runBlocking { com.lavacrafter.notes.NotePdfExporter(context).exportToUri(android.net.Uri.fromFile(pdf), 881, com.lavacrafter.notes.data.DrawingData(),
                reopened, com.lavacrafter.notes.model.PageLayout.build(listOf(page), 512f, 512f, 0f), com.lavacrafter.notes.model.CanvasConfig(),
                listOf(page), emptyList(), fileStore, com.lavacrafter.notes.NotePdfExportOptions(listOf(0), dpi = 144),
                pageSnapshotLoader = { spec -> com.lavacrafter.notes.data.DocumentPageSnapshot(spec.index, spec.pageId, page, mathWidgets = reopened) }) }
            android.os.ParcelFileDescriptor.open(pdf, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                android.graphics.pdf.PdfRenderer(fd).use { renderer ->
                    renderer.openPage(0).use { pdfPage ->
                        val bitmap = android.graphics.Bitmap.createBitmap(pdfPage.width, pdfPage.height, android.graphics.Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        pdfPage.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        File(artifacts, "pdf.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                    }
                }
            }
        } finally { tempRoot.deleteRecursively() }
    }
}
