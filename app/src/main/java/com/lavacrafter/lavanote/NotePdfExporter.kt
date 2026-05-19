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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Size
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.AndroidxInkHistoryRenderer
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import java.io.File
import kotlin.math.roundToInt

class NotePdfExporter(
    private val context: Context,
) {
    private companion object {
        const val PDF_BACKGROUND_RENDER_SCALE = 2f
    }

    private val applicationContext: Context = context.applicationContext
    private val inkRenderer = AndroidxInkHistoryRenderer()
    private val imageObjectRenderer = ImageObjectRenderer()
    private val mathRenderer = MathWidgetRenderer()
    private val pdfiumBackend = PdfiumBackend(applicationContext)
    private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    fun exportToUri(
        targetUri: Uri,
        noteId: Long,
        drawingData: DrawingData,
        mathWidgets: List<MathWidget>,
        pageLayout: PageLayout,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
    ) {
        val document = PdfDocument()
        val handlesByPath = LinkedHashMap<String, PdfiumDocumentHandle>()

        try {
            pageLayout.orderedPageSpecs().forEach { pageSpec ->
                val pageWidth = pageSpec.widthPx.roundToInt().coerceAtLeast(1)
                val pageHeight = pageSpec.heightPx.roundToInt().coerceAtLeast(1)
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageSpec.index + 1).create()
                val page = document.startPage(pageInfo)
                try {
                    val pageCanvas = page.canvas
                    drawPageBackground(
                        canvas = pageCanvas,
                        noteId = noteId,
                        pageIndex = pageSpec.index,
                        pageWidth = pageSpec.widthPx,
                        pageHeight = pageSpec.heightPx,
                        pageContents = pageContents,
                        noteContentFileStore = noteContentFileStore,
                        handlesByPath = handlesByPath,
                    )
                    drawImageObjects(
                        canvas = pageCanvas,
                        noteId = noteId,
                        imageObjects = imageObjects,
                        noteContentFileStore = noteContentFileStore,
                        pageIndex = pageSpec.index,
                        pageTop = pageSpec.topPx,
                        pageWidth = pageSpec.widthPx,
                        pageHeight = pageSpec.heightPx,
                    )
                    drawInkPage(
                        canvas = pageCanvas,
                        noteId = noteId,
                        drawingData = drawingData,
                        pageLayout = pageLayout,
                        canvasConfig = canvasConfig,
                        pageContents = pageContents,
                        imageObjects = imageObjects,
                        noteContentFileStore = noteContentFileStore,
                        pageTop = pageSpec.topPx,
                        pageWidth = pageSpec.widthPx,
                        pageHeight = pageSpec.heightPx,
                    )
                } finally {
                    document.finishPage(page)
                }
            }

            applicationContext.contentResolver.openOutputStream(targetUri)?.use { output ->
                document.writeTo(output)
            } ?: throw IllegalStateException("Unable to open export destination")
        } finally {
            handlesByPath.values.forEach { handle ->
                runCatching { handle.close() }
            }
            document.close()
        }
    }

    private fun drawPageBackground(
        canvas: Canvas,
        noteId: Long,
        pageIndex: Int,
        pageWidth: Float,
        pageHeight: Float,
        pageContents: List<PageContentData>,
        noteContentFileStore: NoteContentFileStore?,
        handlesByPath: MutableMap<String, PdfiumDocumentHandle>,
    ) {
        drawPaperBackground(canvas, pageWidth, pageHeight)

        val pageContent = pageContents.firstOrNull { it.pageIndex == pageIndex }
        if (pageContent?.type != PageContentType.PDF || pageContent.sourcePath.isNullOrBlank()) {
            return
        }

        val sourceFile = resolvePdfSourceFile(noteContentFileStore, noteId, pageContent.sourcePath) ?: return
        if (!sourceFile.exists()) {
            return
        }

        val handle = handlesByPath.getOrPut(sourceFile.absolutePath) {
            pdfiumBackend.openDocument(sourceFile) ?: return
        }

        val renderScale = PDF_BACKGROUND_RENDER_SCALE
        val bitmap = pdfiumBackend.renderPage(
            handle = handle,
            pageIndex = pageContent.sourcePageIndex,
            widthPx = (pageWidth * renderScale).roundToInt().coerceAtLeast(1),
            heightPx = (pageHeight * renderScale).roundToInt().coerceAtLeast(1),
            highQuality = true,
            renderScale = renderScale,
            nativeWidthPoints = pageWidth.roundToInt(),
            nativeHeightPoints = pageHeight.roundToInt(),
        ) ?: return

        try {
            canvas.drawBitmap(bitmap, null, RectF(0f, 0f, pageWidth, pageHeight), bitmapPaint)
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawInkPage(
        canvas: Canvas,
        noteId: Long,
        drawingData: DrawingData,
        pageLayout: PageLayout,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
        pageTop: Float,
        pageWidth: Float,
        pageHeight: Float,
    ) {
        inkRenderer.render(
            canvas = canvas,
            state = InkHistoryRenderState(
                drawingData = drawingData,
                hiddenStrokeIds = emptySet(),
                canvasConfig = canvasConfig,
                canvasDimensions = Size(pageWidth.roundToInt().coerceAtLeast(1), pageHeight.roundToInt().coerceAtLeast(1)),
                pageLayout = pageLayout,
                pageGapPx = pageLayout.pageGapPx,
                viewportTransform = CanvasViewportTransform(
                    scale = 1f,
                    offsetX = 0f,
                    offsetY = -pageTop,
                ),
                viewportRect = RectF(0f, pageTop, pageWidth, pageTop + pageHeight),
                contentRevision = drawingData.contentRevision,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteContentFileStore = noteContentFileStore,
                pageBackgroundRenderer = PageBackgroundRenderer(applicationContext),
                renderImageObjects = false,
                renderPageBackgrounds = false,
            )
        )
    }

    private fun drawImageObjects(
        canvas: Canvas,
        noteId: Long,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
        pageIndex: Int,
        pageTop: Float,
        pageWidth: Float,
        pageHeight: Float,
    ) {
        val pageImages = imageObjects.filter { it.pageIndex == pageIndex }
        if (pageImages.isEmpty()) {
            return
        }
        val saveCount = canvas.save()
        try {
            canvas.translate(0f, -pageTop)
            canvas.clipRect(RectF(0f, pageTop, pageWidth, pageTop + pageHeight))
            pageImages.forEach { imageObject ->
                imageObjectRenderer.renderImage(
                    canvas = canvas,
                    imageObject = imageObject,
                    noteId = noteId,
                    fileStore = noteContentFileStore,
                    pageTopPx = pageTop,
                    scale = 2f,
                )
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawMathPage(
        canvas: Canvas,
        mathWidgets: List<MathWidget>,
        pageTop: Float,
        pageWidth: Float,
        pageHeight: Float,
    ) {
        if (mathWidgets.isEmpty()) {
            return
        }

        val viewport = RectF(0f, pageTop, pageWidth, pageTop + pageHeight)
        val saveCount = canvas.save()
        try {
            canvas.translate(0f, -pageTop)
            canvas.clipRect(viewport)
            mathWidgets.forEach { widget ->
                canvas.drawMathWidget(
                    widget = widget,
                    viewport = viewport,
                    zoom = 1f,
                    renderer = mathRenderer,
                    showWidgetChrome = false,
                )
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawPaperBackground(canvas: Canvas, pageWidth: Float, pageHeight: Float) {
        paperPaint.style = Paint.Style.FILL
        paperPaint.color = Color.WHITE
        canvas.drawRect(0f, 0f, pageWidth, pageHeight, paperPaint)

        paperPaint.style = Paint.Style.STROKE
        paperPaint.strokeWidth = 1f
        paperPaint.color = 0xFFE0E0E0.toInt()
        canvas.drawRect(0f, 0f, pageWidth, pageHeight, paperPaint)
    }

    private fun resolvePdfSourceFile(
        fileStore: NoteContentFileStore?,
        noteId: Long,
        sourcePath: String,
    ): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        if (fileStore != null) {
            val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
            if (noteRelative.exists()) {
                return noteRelative
            }

            val pdfRelativePath = normalizedPath.removePrefix("pdf/")
            val pdfAsset = File(fileStore.pdfAssetsDir(noteId), pdfRelativePath)
            if (pdfAsset.exists()) {
                return pdfAsset
            }
        }

        return if (normalizedPath.startsWith("/")) {
            File(normalizedPath).takeIf { it.exists() }
        } else {
            null
        }
    }
}
