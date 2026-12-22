// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import com.lavacrafter.notes.ink.FileImageObjectRenderer
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.placedAt
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class PdfBackgroundRenderStatus {
    NotRequested,
    Rendered,
    Failed,
}

internal interface NotePreviewPagePainter {
    fun drawPdfAndInkPage(
        canvas: Canvas,
        noteId: Long,
        drawingData: DrawingData,
        pageLayout: PageLayout,
        pageSpec: PageSpec,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        noteContentFileStore: NoteContentFileStore?,
        handlesByPath: MutableMap<String, PdfiumDocumentHandle>,
        mathWidgets: List<MathWidget> = emptyList(),
        mathRenderConfig: MathRenderConfig = MathRenderConfig.Default,
        outputScale: Float = 1f,
        preparedFunctions: com.lavacrafter.notes.math.MathPreparedFunctions? = null,
        imageObjects: List<ImageObjectData> = emptyList(),
    ): PdfBackgroundRenderStatus
}

internal class NotePdfPagePainter(
    context: Context,
    private val retainInkCacheBetweenPages: Boolean = true,
    private val inkRendererFactory: () -> com.lavacrafter.notes.ink.InkHistoryRenderer = { AndroidxInkHistoryRenderer() },
    computedMathContent: Map<Long, com.lavacrafter.notes.math.MathComputedContent> = emptyMap(),
    private val imageObjectRenderer: FileImageObjectRenderer = FileImageObjectRenderer(),
) : NotePreviewPagePainter {
    private val applicationContext = context.applicationContext
    private val mathText = com.lavacrafter.notes.math.MathRenderText.of(context)
    private val inkRenderer by lazy(inkRendererFactory)
    private val computedMathContent = computedMathContent.toMap()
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
        mathRenderConfig: MathRenderConfig = MathRenderConfig.Default,
        pdfStripBudgetBytes: Long = 16L * 1024L * 1024L,
        isCanceled: () -> Boolean = { false },
        preparedFunctions: com.lavacrafter.notes.math.MathPreparedFunctions? = null,
    ) {
        throwIfCanceled(isCanceled)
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
                val pdfStatus = drawPageBackground(
                    canvas = canvas,
                    noteId = noteId,
                    pageIndex = pageSpec.index,
                    pageWidth = pageSpec.widthPx,
                    pageHeight = pageSpec.heightPx,
                    pageContents = pageContents,
                    noteContentFileStore = noteContentFileStore,
                    handlesByPath = handlesByPath,
                    outputScale = safeScale,
                    pdfStripBudgetBytes = pdfStripBudgetBytes,
                    isCanceled = isCanceled,
                )
                check(pdfStatus != PdfBackgroundRenderStatus.Failed) {
                    "Unable to render PDF background for noteId=$noteId page=${pageSpec.index}"
                }
                drawMathWidgets(
                    canvas = canvas,
                    pageLayout = pageLayout,
                    pageSpec = pageSpec,
                    mathWidgets = mathWidgets,
                    embedOnly = true,
                    mathRenderConfig = mathRenderConfig,
                    preparedFunctions = preparedFunctions,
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
                    outputScale = safeScale,
                    isCanceled = isCanceled,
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
                    mathRenderConfig = mathRenderConfig,
                    preparedFunctions = preparedFunctions,
                )
                throwIfCanceled(isCanceled)
            } finally {
                if (layerSaveCount >= 0) {
                    canvas.restoreToCount(layerSaveCount)
                }
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    /** Draws the physical page, images, ink, and main-note math used by note previews. An image that cannot be read is left out. */
    override fun drawPdfAndInkPage(
        canvas: Canvas,
        noteId: Long,
        drawingData: DrawingData,
        pageLayout: PageLayout,
        pageSpec: PageSpec,
        canvasConfig: CanvasConfig,
        pageContents: List<PageContentData>,
        noteContentFileStore: NoteContentFileStore?,
        handlesByPath: MutableMap<String, PdfiumDocumentHandle>,
        mathWidgets: List<MathWidget>,
        mathRenderConfig: MathRenderConfig,
        outputScale: Float,
        preparedFunctions: com.lavacrafter.notes.math.MathPreparedFunctions?,
        imageObjects: List<ImageObjectData>,
    ): PdfBackgroundRenderStatus {
        val safeScale = outputScale.coerceAtLeast(0.001f)
        drawPaperBackground(canvas, pageSpec.widthPx, pageSpec.heightPx)
        // Of a very long or wide page a preview shows only the start. The rest is not rasterized: at the
        // scale of the part shown it can be larger than the backend draws.
        val shown = canvas.clipBounds
        val pdfStatus = drawPdfBackground(
            canvas = canvas,
            noteId = noteId,
            pageIndex = pageSpec.index,
            pageWidth = pageSpec.widthPx,
            pageHeight = pageSpec.heightPx,
            pageContents = pageContents,
            noteContentFileStore = noteContentFileStore,
            handlesByPath = handlesByPath,
            outputScale = safeScale,
            shownWidth = if (shown.isEmpty) pageSpec.widthPx else minOf(pageSpec.widthPx, shown.right.toFloat()),
            shownHeight = if (shown.isEmpty) pageSpec.heightPx else minOf(pageSpec.heightPx, shown.bottom.toFloat()),
        )
        drawMathWidgets(
            canvas = canvas,
            pageLayout = pageLayout,
            pageSpec = pageSpec,
            mathWidgets = mathWidgets,
            embedOnly = true,
            mathRenderConfig = mathRenderConfig,
            preparedFunctions = preparedFunctions,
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
            outputScale = safeScale,
            isCanceled = { false },
            leaveOutTooLarge = true,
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
            mathRenderConfig = mathRenderConfig,
            preparedFunctions = preparedFunctions,
        )
        return pdfStatus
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
        pdfStripBudgetBytes: Long,
        isCanceled: () -> Boolean,
    ): PdfBackgroundRenderStatus {
        drawPaperBackground(canvas, pageWidth, pageHeight)

        val pageContent = pageContents.firstOrNull { it.pageIndex == pageIndex }
        pageContent?.background?.let { drawTemplateBackground(canvas, pageWidth, pageHeight, it) }
        return drawPdfBackground(
            canvas = canvas,
            noteId = noteId,
            pageIndex = pageIndex,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            pageContents = pageContents,
            noteContentFileStore = noteContentFileStore,
            handlesByPath = handlesByPath,
            outputScale = outputScale,
            pdfStripBudgetBytes = pdfStripBudgetBytes,
            isCanceled = isCanceled,
        )
    }

    private fun drawPdfBackground(
        canvas: Canvas,
        noteId: Long,
        pageIndex: Int,
        pageWidth: Float,
        pageHeight: Float,
        pageContents: List<PageContentData>,
        noteContentFileStore: NoteContentFileStore?,
        handlesByPath: MutableMap<String, PdfiumDocumentHandle>,
        outputScale: Float,
        pdfStripBudgetBytes: Long = 16L * 1024L * 1024L,
        isCanceled: () -> Boolean = { false },
        /** The part of the page to draw, from its top left corner. */
        shownWidth: Float = pageWidth,
        shownHeight: Float = pageHeight,
    ): PdfBackgroundRenderStatus {
        val pageContent = pageContents.firstOrNull { it.pageIndex == pageIndex }
        val sourcePath = pageContent?.sourcePath
        if (pageContent?.type != PageContentType.PDF || sourcePath.isNullOrBlank()) {
            return if (pageContent?.type == PageContentType.PDF) {
                PdfBackgroundRenderStatus.Failed
            } else {
                PdfBackgroundRenderStatus.NotRequested
            }
        }

        val sourceFile = resolvePdfSourceFile(noteContentFileStore, noteId, sourcePath)
            ?: return PdfBackgroundRenderStatus.Failed
        if (!sourceFile.exists()) {
            return PdfBackgroundRenderStatus.Failed
        }

        val handle = handlesByPath.getOrPut(sourceFile.absolutePath) {
            pdfiumBackend.openDocument(sourceFile) ?: return PdfBackgroundRenderStatus.Failed
        }

        val renderScale = outputScale.coerceAtLeast(0.001f)
        val widthPx = (shownWidth * renderScale).roundToInt().coerceAtLeast(1)
        val heightPx = (shownHeight * renderScale).roundToInt().coerceAtLeast(1)
        var stripTopPx = 0
        while (stripTopPx < heightPx) {
            throwIfCanceled(isCanceled)
            val stripHeightPx = PdfExportRasterPolicy.stripHeightPx(
                widthPx = widthPx,
                remainingHeightPx = heightPx - stripTopPx,
                budgetBytes = pdfStripBudgetBytes,
            )
            val renderResult = pdfiumBackend.renderPage(
                handle = handle,
                pageIndex = pageContent.sourcePageIndex,
                widthPx = widthPx,
                heightPx = stripHeightPx,
                renderScale = renderScale,
                offsetY = -stripTopPx.toFloat(),
                isCanceled = isCanceled,
            )
            val bitmap = (renderResult as? com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult.Success)?.bitmap
                ?: run {
                    throwIfCanceled(isCanceled)
                    return PdfBackgroundRenderStatus.Failed
                }
            try {
                val destinationTop = stripTopPx / renderScale
                val destinationBottom = minOf(shownHeight, (stripTopPx + stripHeightPx) / renderScale)
                canvas.drawBitmap(bitmap, null, RectF(0f, destinationTop, shownWidth, destinationBottom), bitmapPaint)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            stripTopPx += stripHeightPx
        }
        throwIfCanceled(isCanceled)
        return PdfBackgroundRenderStatus.Rendered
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
        if (drawingData.strokes.isEmpty()) {
            return
        }
        val renderer = if (retainInkCacheBetweenPages) inkRenderer else inkRendererFactory()
        try {
            val pageRect = pageLayout.pageRect(pageSpec)
            val unusedBackgroundRenderer = PageBackgroundRenderer(applicationContext)
            try {
                renderer.render(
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
                        noteContentFileStore = noteContentFileStore,
                        pageBackgroundRenderer = unusedBackgroundRenderer,
                        renderPageBackgrounds = false,
                    ),
                )
            } finally {
                unusedBackgroundRenderer.close()
            }
        } finally {
            if (!retainInkCacheBetweenPages) renderer.close()
        }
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
        outputScale: Float,
        isCanceled: () -> Boolean,
        /** For a preview, which is better without one image than not redrawn at all. An export must not lose one. */
        leaveOutTooLarge: Boolean = false,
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
                throwIfCanceled(isCanceled)
                val imageSaveCount = canvas.save()
                try {
                    imageObjectRenderer.renderImage(
                        canvas = canvas,
                        imageObject = imageObject,
                        noteId = noteId,
                        fileStore = noteContentFileStore,
                        pageTopPx = pageTop,
                        scale = outputScale,
                    )
                } catch (tooLarge: OutOfMemoryError) {
                    if (!leaveOutTooLarge) throw tooLarge
                } finally {
                    canvas.restoreToCount(imageSaveCount)
                }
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
        mathRenderConfig: MathRenderConfig,
        preparedFunctions: com.lavacrafter.notes.math.MathPreparedFunctions?,
    ) {
        val pageRect = pageLayout.pageRect(pageSpec)
        val pageWidgets = resolveRenderableMathWidgetsForPage(mathWidgets, pageSpec.pageId, pageSpec.index, pageRect, pageLayout)
            .filter { widget -> widget.isEmbedWidget() == embedOnly }
        if (pageWidgets.isEmpty()) {
            return
        }
        val visibleRect = RectF(pageRect)
        val mathWidgetRenderer = MathWidgetRenderer(mathRenderConfig, computedMathContent, preparedFunctions, strictFunctions = preparedFunctions != null)
            .apply { text = mathText }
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
                    showDocumentLabels = true,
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
            PageBackgroundKind.CORNELL -> Unit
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

    private fun throwIfCanceled(isCanceled: () -> Boolean) {
        if (isCanceled()) throw java.util.concurrent.CancellationException("PDF rendering canceled")
    }
}

internal fun resolveRenderableMathWidgetsForPage(
    mathWidgets: List<MathWidget>,
    pageId: Long,
    pageIndex: Int,
    pageRect: RectF,
    /** Where math of other pages (an embed overhanging this one) is placed: on its own page in this layout. */
    pageLayout: PageLayout,
): List<MathWidget> {
    // Page-backed snapshots already contain resolved embeds but not their source workspace.
    // Re-resolving that partial list would replace the live points with a missing-source stub.
    val resolved = if (mathWidgets.any { !it.isRenderableOnMainNote() }) {
        resolveMathEmbedWidgets(mathWidgets)
    } else {
        mathWidgets
    }
    val onPage: (MathWidget) -> Boolean = { widget ->
        // By page id when both sides have one: a stored index goes stale when pages move.
        if (pageId > 0L) widget.matchesCanvasNotePage(pageId, pageIndex) else widget.matchesCanvasNotePage(pageIndex)
    }
    val ownPageRect: (MathWidget) -> RectF? = { widget ->
        if (onPage(widget)) pageRect
        else (widget.notePageId?.let(pageLayout::pageSpecById) ?: widget.notePageIndexForCanvas()?.let(pageLayout::pageSpec))
            ?.let(pageLayout::pageRect)
    }
    return resolved.mapNotNull { widget ->
        if (!widget.isRenderableOnMainNote()) return@mapNotNull null
        // Math is placed on its page in this layout. Math saved in document coordinates by an older
        // version (no placement) keeps its bounds; math saved on a page this layout lacks is not drawn,
        // as its page coordinates would land on the wrong page.
        val pageRectOfWidget = ownPageRect(widget)
        val placed = when {
            pageRectOfWidget != null -> widget.placedAt(pageRectOfWidget.left, pageRectOfWidget.top)
            widget.pagePlacement == null -> widget
            else -> return@mapNotNull null
        }
        placed.takeIf {
            if (it.isEmbedWidget()) rectsIntersect(it.documentBounds(), pageRect) else onPage(it)
        }
    }
}

private fun rectsIntersect(left: RectF, right: RectF): Boolean {
    return left.left < right.right &&
        left.right > right.left &&
        left.top < right.bottom &&
        left.bottom > right.top
}
