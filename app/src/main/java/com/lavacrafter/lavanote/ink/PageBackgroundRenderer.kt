package com.lavacrafter.notes.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey
import com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderRequest
import com.lavacrafter.notes.ink.pdf.PdfReflection
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PageBackgroundRenderer(vararg args: Any?) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val VISIBILITY_MARGIN_FRACTION: Float = 0.75f
    }

    @Volatile
    private var cacheRevisionValue: Long = 0L

    @Volatile
    private var lastRenderedSnapshotKey: PdfBitmapCacheKey? = null

    private val initialContext: Context? = PdfReflection.extractContext(args)

    init {
        if (initialContext != null) {
            PdfRenderCoordinator.shared(initialContext)
        }
    }

    fun draw(vararg args: Any?) {
        drawInternal(args)
    }

    fun render(vararg args: Any?) {
        drawInternal(args)
    }

    fun drawBackground(vararg args: Any?) {
        drawInternal(args)
    }

    fun renderBackground(vararg args: Any?) {
        drawInternal(args)
    }

    fun drawPageBackground(vararg args: Any?) {
        drawInternal(args)
    }

    fun renderPageBackground(vararg args: Any?) {
        drawInternal(args)
    }

    fun paintPageBackground(vararg args: Any?) {
        drawInternal(args)
    }

    private fun drawInternal(args: Array<out Any?>) {
        val canvas: Canvas = args.firstOrNull { candidate -> candidate is Canvas } as? Canvas ?: return
        val coordinator: PdfRenderCoordinator? = PdfRenderCoordinator.shared(PdfReflection.extractContext(args) ?: initialContext)
        val pageContent: Any? = PdfReflection.extractFirstOfType(args, "PageContentData")
        val pageIndex: Int = extractPageIndex(args, pageContent)
        val pageLayout: Any? = PdfReflection.extractFirstOfType(args, "PageLayout")
        val viewportTransform: Any? = PdfReflection.extractFirstOfType(args, "CanvasViewportTransform")
        val pageRect: RectF? = resolvePageRect(args, pageLayout, pageIndex)
        val viewportRect: RectF? = resolveViewportRect(args, viewportTransform, pageRect)
        val noteId: Long? = PdfReflection.extractLong(pageContent, "noteId", "documentId", "bookId")
            ?: PdfReflection.extractLongFromArgs(args, "noteId", "documentId", "bookId")
        val sourcePath: String? = PdfReflection.extractString(pageContent, "sourcePath", "pdfSourcePath", "filePath", "relativePath")
            ?: PdfReflection.extractStringFromArgs(args, "sourcePath", "pdfSourcePath", "filePath", "relativePath")
        val sourcePageIndex: Int = PdfReflection.extractInt(pageContent, "sourcePageIndex", "pageIndex", "pdfPageIndex") ?: pageIndex

        val isPdfPage: Boolean = PdfReflection.isPdfPageContent(pageContent)
        if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null || noteId == null || sourcePath.isNullOrBlank()) {
            if (pageRect != null) {
                drawPaperBackground(canvas, pageRect)
            }
            if (isPdfPage && coordinator == null) {
                Log.d(TAG, "PDF backend disabled or unavailable; falling back to paper background")
            }
            return
        }
        if (!isPdfPage) {
            if (pageRect != null) {
                drawPaperBackground(canvas, pageRect)
            }
            return
        }

        val sourceFile: File? = resolveSourceFile(args, noteId, sourcePath)
        if (sourceFile == null || !sourceFile.exists()) {
            Log.w(TAG, "Unable to resolve PDF source for noteId=$noteId sourcePath=$sourcePath")
            return
        }

        val renderRequest: PdfRenderRequest? = buildRenderRequest(
            args = args,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
            viewportRect = viewportRect,
        )
        if (renderRequest == null || (!renderRequest.visible && !renderRequest.nearVisible)) {
            return
        }

        if (pageRect != null) {
            drawPaperBackground(canvas, pageRect)
        }

        val snapshot: PdfBitmapSnapshot? = coordinator.requestSnapshot(renderRequest)
        drawCachedBitmap(canvas, pageRect, coordinator, renderRequest, snapshot)
    }

    private fun drawCachedBitmap(
        canvas: Canvas,
        pageRect: RectF?,
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
        snapshot: PdfBitmapSnapshot?,
    ) {
        val resolvedSnapshot: PdfBitmapSnapshot? = snapshot ?: coordinator.peekSnapshot(request)
        val bitmap: Bitmap = resolvedSnapshot?.bitmap ?: return
        registerRenderedSnapshot(resolvedSnapshot.cacheKey)
        val targetRect: RectF = pageRect ?: return
        val paint: Paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(bitmap, null, targetRect, paint)
    }

    private fun buildRenderRequest(
        args: Array<out Any?>,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF?,
        viewportRect: RectF?,
    ): PdfRenderRequest? {
        if (pageRect == null) {
            return null
        }
        val targetRect: RectF = pageRect
        val widthPx: Int = max(1, targetRect.width().roundToInt())
        val heightPx: Int = max(1, targetRect.height().roundToInt())
        val visible: Boolean = viewportRect == null || pageRect == null || viewportRect.intersectsWith(pageRect)
        val nearVisible: Boolean = if (viewportRect == null || pageRect == null) {
            visible
        } else {
            viewportRect.expandedBy(max(pageRect.width(), pageRect.height()) * VISIBILITY_MARGIN_FRACTION).intersectsWith(pageRect)
        }
        val isInteracting: Boolean = PdfReflection.extractBooleanFromArgs(args, "isInteracting") ?: false
        val quality: PdfRenderQuality = if (visible && !isInteracting) {
            PdfRenderQuality.HIGH
        } else {
            PdfRenderQuality.LOW
        }
        return PdfRenderRequest(
            identity = PdfPageIdentity(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
            ),
            sourceFile = sourceFile,
            widthPx = widthPx,
            heightPx = heightPx,
            quality = quality,
            visible = visible,
            nearVisible = nearVisible,
        )
    }

    private fun extractPageIndex(args: Array<out Any?>, pageContent: Any?): Int {
        val fromPageContent: Int? = PdfReflection.extractInt(pageContent, "sourcePageIndex", "pageIndex", "pdfPageIndex")
        if (fromPageContent != null) {
            return fromPageContent
        }
        val fromArgs: Int? = PdfReflection.extractIntFromArgs(args, "sourcePageIndex", "pageIndex", "pdfPageIndex")
        if (fromArgs != null) {
            return fromArgs
        }
        return 0
    }

    private fun resolvePageRect(args: Array<out Any?>, pageLayout: Any?, pageIndex: Int): RectF? {
        val rectCandidates: List<RectF> = args.filterIsInstance<RectF>()
        if (rectCandidates.isNotEmpty()) {
            return rectCandidates.first()
        }
        if (pageLayout == null) {
            return null
        }
        val methodNames: List<String> = listOf("pageRectForPage", "pageBoundsForPage", "getPageRect", "getPageBounds", "pageRect", "pageBounds")
        for (methodName in methodNames) {
            val value: Any? = invokeWithInt(pageLayout, methodName, pageIndex)
            when (value) {
                is RectF -> return value
                is android.graphics.Rect -> return RectF(value)
            }
        }
        val widthPx: Int? = PdfReflection.extractInt(pageLayout, "pageWidthPx", "pageWidth", "widthPx", "contentWidthPx")
        val heightPx: Int? = PdfReflection.extractInt(pageLayout, "pageHeightPx", "pageHeight", "heightPx", "contentHeightPx")
        val gapPx: Int = PdfReflection.extractInt(pageLayout, "pageGapPx", "pageSpacingPx", "gapPx", "spacingPx") ?: 0
        val paddingLeft: Int = PdfReflection.extractInt(pageLayout, "paddingLeftPx", "leftPaddingPx", "horizontalPaddingPx") ?: 0
        val paddingTop: Int = PdfReflection.extractInt(pageLayout, "paddingTopPx", "topPaddingPx", "verticalPaddingPx") ?: 0
        if (widthPx != null && heightPx != null) {
            val top: Float = paddingTop.toFloat() + pageIndex.toFloat() * (heightPx + gapPx).toFloat()
            return RectF(
                paddingLeft.toFloat(),
                top,
                (paddingLeft + widthPx).toFloat(),
                top + heightPx.toFloat(),
            )
        }
        return null
    }

    private fun resolveViewportRect(args: Array<out Any?>, viewportTransform: Any?, pageRect: RectF?): RectF? {
        val rectCandidates: List<RectF> = args.filterIsInstance<RectF>()
        if (rectCandidates.size >= 2) {
            return rectCandidates[1]
        }
        if (rectCandidates.size == 1 && pageRect != null && rectCandidates.first() != pageRect) {
            return rectCandidates.first()
        }
        if (viewportTransform == null) {
            return null
        }
        val methodNames: List<String> = listOf("viewportRect", "visibleRect", "getViewportRect", "getVisibleRect", "contentRect")
        for (methodName in methodNames) {
            val value: Any? = invokeNoArgs(viewportTransform, methodName)
            when (value) {
                is RectF -> return value
                is android.graphics.Rect -> return RectF(value)
            }
        }
        return null
    }

    private fun resolveSourceFile(args: Array<out Any?>, noteId: Long, sourcePath: String): File? {
        val fileStore: Any? = PdfReflection.extractFileStore(args)
        if (fileStore != null) {
            val pdfDir: File? = PdfReflection.resolvePdfAssetsDir(fileStore, noteId)
            if (pdfDir != null) {
                return File(pdfDir, sourcePath)
            }
            val noteDirValue: Any? = PdfReflection.readProperty(fileStore, "noteDir", "noteDirectory", "baseDir")
            if (noteDirValue is File) {
                return File(File(noteDirValue, "pdf"), sourcePath)
            }
        }

        val fileCandidate: File? = args.firstOrNull { candidate -> candidate is File } as? File
        if (fileCandidate != null) {
            if (fileCandidate.isDirectory && fileCandidate.name == "pdf") {
                return File(fileCandidate, sourcePath)
            }
            if (fileCandidate.absolutePath.endsWith("/pdf")) {
                return File(fileCandidate, sourcePath)
            }
        }
        return null
    }

    private fun registerRenderedSnapshot(cacheKey: PdfBitmapCacheKey) {
        synchronized(this) {
            if (lastRenderedSnapshotKey != cacheKey) {
                lastRenderedSnapshotKey = cacheKey
                cacheRevisionValue += 1L
            }
        }
    }

    val cacheRevision: Long
        get() = cacheRevisionValue

    private fun drawPaperBackground(canvas: Canvas, pageRect: RectF) {
        val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        canvas.drawRect(pageRect, paint)
        paint.color = 0xFFE0E0E0.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        canvas.drawRect(pageRect, paint)
    }

    private fun RectF.intersectsWith(other: RectF): Boolean {
        return RectF.intersects(this, other)
    }

    private fun RectF.expandedBy(padding: Float): RectF {
        return RectF(left - padding, top - padding, right + padding, bottom + padding)
    }

    private fun invokeNoArgs(receiver: Any, methodName: String): Any? {
        return try {
            val method = receiver.javaClass.methods.firstOrNull { candidate ->
                candidate.name == methodName && candidate.parameterTypes.isEmpty()
            } ?: return null
            method.invoke(receiver)
        } catch (_: Exception) {
            null
        }
    }

    private fun invokeWithInt(receiver: Any, methodName: String, value: Int): Any? {
        val methods = receiver.javaClass.methods.filter { candidate ->
            candidate.name == methodName && candidate.parameterTypes.size == 1
        }
        for (method in methods) {
            try {
                return method.invoke(receiver, value)
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }
}
