package com.lavacrafter.notes

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.content.Context
import android.app.ActivityManager
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.functionDisplayName
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.lavacrafter.notes.data.DocumentPageSnapshot

class NotePdfExporter(
    private val context: Context,
    computedMathContent: Map<Long, com.lavacrafter.notes.math.MathComputedContent> = emptyMap(),
) {
    private companion object {
        const val BASE_CANVAS_DPI = 96f
    }

    private val applicationContext: Context = context.applicationContext
    private val computedMathContent = computedMathContent.toMap()
    private val pagePainter = NotePdfPagePainter(applicationContext, computedMathContent = this.computedMathContent)
    private val functionPreparer = com.lavacrafter.notes.math.compute.MathFunctionPreparer(applicationContext)

    suspend fun exportToUri(
        targetUri: Uri,
        noteId: Long,
        drawingData: DrawingData,
        mathWidgets: List<MathWidget>,
        pageLayout: PageLayout,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
        options: NotePdfExportOptions = NotePdfExportOptions(pageIndices = pageLayout.orderedPageSpecs().map { it.index }),
        mathRenderConfig: MathRenderConfig = MathRenderConfig.Default,
        pageSnapshotLoader: (suspend (PageSpec) -> DocumentPageSnapshot?)? = null,
    ) {
        require(computedMathContent.values.all { it.geometry != null && !it.stale }) {
            "Current computed math geometry is required for PDF export"
        }
        val document = PdfDocument()
        val handlesByPath = LinkedHashMap<String, PdfiumDocumentHandle>()
        val outputScale = options.dpi.coerceAtLeast(1) / BASE_CANVAS_DPI
        val memoryClassMb = (applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
            ?.memoryClass ?: 256
        val stripBudgetBytes = PdfExportRasterPolicy.stripBudgetBytes(memoryClassMb)
        val maximumDimension = PdfExportRasterPolicy.maxOutputDimension(memoryClassMb)
        val maximumPdfRasterWidth = PdfExportRasterPolicy.maxPdfRasterWidth(memoryClassMb)
        val exportJob = currentCoroutineContext()[Job]
        val pagesToExport = options.pageIndices
            .distinct()
            .mapNotNull { pageLayout.pageSpec(it) }
            .ifEmpty { pageLayout.orderedPageSpecs() }

        pagesToExport.forEach { pageSpec ->
            val width = (pageSpec.widthPx * outputScale).roundToInt().coerceAtLeast(1)
            val height = (pageSpec.heightPx * outputScale).roundToInt().coerceAtLeast(1)
            val pageWidthLimit = if (pageContents.any {
                    it.pageIndex == pageSpec.index && it.type == PageContentType.PDF
                }
            ) {
                maximumPdfRasterWidth
            } else {
                maximumDimension
            }
            require(width <= pageWidthLimit && height <= maximumDimension) {
                "The selected ${options.dpi} DPI exceeds the safe " +
                    "${pageWidthLimit}px × ${maximumDimension}px page limit for this device."
            }
        }

        try {
            var mathOutputEngine: String? = null
            pagesToExport.forEachIndexed { exportIndex, pageSpec ->
                currentCoroutineContext().ensureActive()
                val streamedPage = pageSnapshotLoader?.invoke(pageSpec)
                val pageDrawingData = streamedPage?.let { snapshot ->
                    DrawingData().also { data ->
                        synchronized(data.lock) { data.strokes.addAll(snapshot.strokes) }
                    }
                } ?: drawingData
                val pageMathWidgets = com.lavacrafter.notes.math.snapshotMathRenderWidgets(streamedPage?.mathWidgets ?: mathWidgets)
                val pageImageObjects = streamedPage?.imageObjects ?: imageObjects
                val renderWidgets = resolveRenderableMathWidgetsForPage(pageMathWidgets, pageSpec.pageId, pageSpec.index, pageLayout.pageRect(pageSpec))
                val preparedWidgets = renderWidgets.filterNot { it.id in computedMathContent }
                val preparedFunctions = functionPreparer.prepareViewport(preparedWidgets, pageLayout.pageRect(pageSpec), 1f, isolateFailures = true)
                // Review H1: the PDF is still all or nothing (never silently without a function), but it says which.
                val missing = preparedWidgets.filter(preparedFunctions::notPrepared)
                if (missing.isNotEmpty()) throw IllegalStateException(applicationContext.getString(R.string.math_pdf_export_function_not_prepared,
                    missing.joinToString(", ") { it.functionDisplayName() }))
                // Nor without a curve the installed plugin cannot draw (it would export as placeholder text).
                val undrawableCurves = preparedWidgets.filter(preparedFunctions::hasUnsupportedCurve)
                if (undrawableCurves.isNotEmpty()) throw IllegalStateException(applicationContext.getString(R.string.math_pdf_export_curve_needs_plugin_update,
                    undrawableCurves.joinToString(", ") { it.functionDisplayName() }))
                mathOutputEngine = com.lavacrafter.notes.math.consistentMathOutputEngine(mathOutputEngine, preparedFunctions)
                currentCoroutineContext().ensureActive()
                val pageWidth = (pageSpec.widthPx * outputScale).roundToInt().coerceAtLeast(1)
                val pageHeight = (pageSpec.heightPx * outputScale).roundToInt().coerceAtLeast(1)
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, exportIndex + 1).create()
                val page = document.startPage(pageInfo)
                try {
                    pagePainter.drawPage(
                        canvas = page.canvas,
                        noteId = noteId,
                        drawingData = pageDrawingData,
                        mathWidgets = pageMathWidgets,
                        pageLayout = pageLayout,
                        pageSpec = pageSpec,
                        canvasConfig = canvasConfig,
                        pageContents = pageContents,
                        imageObjects = pageImageObjects,
                        noteContentFileStore = noteContentFileStore,
                        handlesByPath = handlesByPath,
                        outputScale = outputScale,
                        colorMode = options.colorMode,
                        mathRenderConfig = mathRenderConfig,
                        pdfStripBudgetBytes = stripBudgetBytes,
                        isCanceled = { exportJob?.isActive == false },
                        preparedFunctions = preparedFunctions,
                    )
                } finally {
                    document.finishPage(page)
                }
            }

            applicationContext.contentResolver.openOutputStream(targetUri)?.use { output ->
                currentCoroutineContext().ensureActive()
                document.writeTo(output)
            } ?: throw IllegalStateException("Unable to open export destination")
        } finally {
            handlesByPath.values.forEach { handle ->
                runCatching { handle.close() }
            }
            document.close()
        }
    }
}
