package com.lavacrafter.notes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.ink.AndroidxInkHistoryRenderer
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal class NotePdfPagePainter(context: Context) {
    private companion object {
        const val MIN_PDF_BACKGROUND_RENDER_SCALE = 2f
    }

    private val applicationContext = context.applicationContext
    private val inkRenderer = AndroidxInkHistoryRenderer()
    private val imageObjectRenderer = ImageObjectRenderer()
    private val mathWidgetRenderer = MathWidgetRenderer()
    private val pdfiumBackend = PdfiumBackend(applicationContext)
    private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val grayscalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }

    fun drawPage(
        canvas: Canvas,
        noteId: Long,
        drawingData: DrawingData,
        mathWidgets: List<MathWidget>,
        pageLayout: PageLayout,
        pageSpec: PageSpec,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
        handlesByPath: MutableMap<String, PdfiumDocumentHandle>,
        outputScale: Float = 1f,
        colorMode: PdfExportColorMode = PdfExportColorMode.COLOR,
    ) {
        val safeScale = outputScale.coerceAtLeast(0.001f)
        val saveCount = canvas.save()
        try {
            canvas.scale(safeScale, safeScale)
            val layerSaveCount = if (colorMode == PdfExportColorMode.GRAYSCALE) {
                canvas.saveLayer(RectF(0f, 0f, pageSpec.widthPx, pageSpec.heightPx), grayscalePaint)
            } else {
                -1
            }
            try {
                drawPageBackground(
                    canvas = canvas,
                    noteId = noteId,
                    pageIndex = pageSpec.index,
                    pageWidth = pageSpec.widthPx,
                    pageHeight = pageSpec.heightPx,
                    pageContents = pageContents,
                    noteContentFileStore = noteContentFileStore,
                    handlesByPath = handlesByPath,
                    outputScale = safeScale,
                )
                drawMathWidgets(
                    canvas = canvas,
                    pageLayout = pageLayout,
                    pageSpec = pageSpec,
                    mathWidgets = mathWidgets,
                    embedOnly = true,
                )
                drawImageObjects(
                    canvas = canvas,
                    noteId = noteId,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                    pageIndex = pageSpec.index,
                    pageTop = pageSpec.topPx,
                    pageWidth = pageSpec.widthPx,
                    pageHeight = pageSpec.heightPx,
                )
                drawInkPage(
                    canvas = canvas,
                    noteId = noteId,
                    drawingData = drawingData,
                    pageLayout = pageLayout,
                    pageSpec = pageSpec,
                    canvasConfig = canvasConfig,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                )
                drawMathWidgets(
                    canvas = canvas,
                    pageLayout = pageLayout,
                    pageSpec = pageSpec,
                    mathWidgets = mathWidgets,
                    embedOnly = false,
                )
            } finally {
                if (layerSaveCount >= 0) {
                    canvas.restoreToCount(layerSaveCount)
                }
            }
        } finally {
            canvas.restoreToCount(saveCount)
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
        outputScale: Float,
    ) {
        drawPaperBackground(canvas, pageWidth, pageHeight)

        val pageContent = pageContents.firstOrNull { it.pageIndex == pageIndex }
        pageContent?.background?.let { drawTemplateBackground(canvas, pageWidth, pageHeight, it) }
        val sourcePath = pageContent?.sourcePath
        if (pageContent?.type != PageContentType.PDF || sourcePath.isNullOrBlank()) {
            return
        }

        val sourceFile = resolvePdfSourceFile(noteContentFileStore, noteId, sourcePath) ?: return
        if (!sourceFile.exists()) {
            return
        }

        val handle = handlesByPath.getOrPut(sourceFile.absolutePath) {
            pdfiumBackend.openDocument(sourceFile) ?: return
        }

        val renderScale = max(MIN_PDF_BACKGROUND_RENDER_SCALE, outputScale)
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
        pageSpec: PageSpec,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        imageObjects: List<ImageObjectData>,
        noteContentFileStore: NoteContentFileStore?,
    ) {
        val pageRect = pageLayout.pageRect(pageSpec)
        inkRenderer.render(
            canvas = canvas,
            state = InkHistoryRenderState(
                drawingData = drawingData,
                hiddenStrokeIds = emptySet(),
                canvasConfig = canvasConfig,
                canvasDimensions = Size(pageSpec.widthPx.roundToInt().coerceAtLeast(1), pageSpec.heightPx.roundToInt().coerceAtLeast(1)),
                pageLayout = pageLayout,
                pageGapPx = pageLayout.pageGapPx,
                viewportTransform = CanvasViewportTransform(
                    scale = 1f,
                    offsetX = -pageRect.left,
                    offsetY = -pageRect.top,
                ),
                viewportRect = RectF(pageRect),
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
                    scale = 1f,
                )
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawMathWidgets(
        canvas: Canvas,
        pageLayout: PageLayout,
        pageSpec: PageSpec,
        mathWidgets: List<MathWidget>,
        embedOnly: Boolean,
    ) {
        val pageRect = pageLayout.pageRect(pageSpec)
        val pageWidgets = resolveRenderableMathWidgetsForPage(mathWidgets, pageSpec.index, pageRect)
            .filter { widget -> widget.isEmbedWidget() == embedOnly }
        if (pageWidgets.isEmpty()) {
            return
        }
        val visibleRect = RectF(pageRect)
        val saveCount = canvas.save()
        try {
            canvas.translate(-pageRect.left, -pageRect.top)
            canvas.clipRect(visibleRect)
            pageWidgets.forEach { widget ->
                canvas.drawMathWidget(
                    widget = widget,
                    viewport = visibleRect,
                    zoom = 1f,
                    renderer = mathWidgetRenderer,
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

    private fun drawTemplateBackground(
        canvas: Canvas,
        pageWidth: Float,
        pageHeight: Float,
        background: PageBackgroundData,
    ) {
        val spacing = background.params["spacingPx"]?.toFloatOrNull()?.coerceIn(8f, 256f) ?: 32f
        paperPaint.style = Paint.Style.STROKE
        paperPaint.strokeWidth = 1f
        paperPaint.color = 0xFFD7DCE1.toInt()
        fun horizontalLines() {
            var y = spacing
            while (y < pageHeight) {
                canvas.drawLine(0f, y, pageWidth, y, paperPaint)
                y += spacing
            }
        }
        when (background.kind) {
            PageBackgroundKind.LINED -> horizontalLines()
            PageBackgroundKind.GRID -> {
                horizontalLines()
                var x = spacing
                while (x < pageWidth) {
                    canvas.drawLine(x, 0f, x, pageHeight, paperPaint)
                    x += spacing
                }
            }
            PageBackgroundKind.DOT -> {
                var y = spacing
                while (y < pageHeight) {
                    var x = spacing
                    while (x < pageWidth) {
                        canvas.drawCircle(x, y, 1.25f, paperPaint)
                        x += spacing
                    }
                    y += spacing
                }
            }
            PageBackgroundKind.CORNELL -> {
                horizontalLines()
                canvas.drawLine(pageWidth * 0.3f, 0f, pageWidth * 0.3f, pageHeight, paperPaint)
                canvas.drawLine(0f, pageHeight * 0.15f, pageWidth, pageHeight * 0.15f, paperPaint)
            }
            PageBackgroundKind.BLANK,
            PageBackgroundKind.CUSTOM_IMAGE,
            PageBackgroundKind.PDF_PAGE -> Unit
        }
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

internal fun resolveRenderableMathWidgetsForPage(
    mathWidgets: List<MathWidget>,
    pageIndex: Int,
    pageRect: RectF,
): List<MathWidget> {
    return resolveMathEmbedWidgets(mathWidgets).filter { widget ->
        widget.isRenderableOnMainNote() && (
            if (widget.isEmbedWidget()) {
                rectsIntersect(widget.bounds, pageRect)
            } else {
                widget.matchesCanvasNotePage(pageIndex)
            }
        )
    }
}

private fun rectsIntersect(left: RectF, right: RectF): Boolean {
    return left.left < right.right &&
        left.right > right.left &&
        left.top < right.bottom &&
        left.bottom > right.top
}
