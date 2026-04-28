package com.lavacrafter.notes.ink

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey
import com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderRequest
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PageBackgroundRenderer(context: Context) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val VISIBILITY_MARGIN_FRACTION: Float = 0.75f
        private const val TILE_SIZE_PX: Int = 512
    }

    @Volatile
    private var cacheRevisionValue: Long = 0L

    @Volatile
    private var lastRenderedSnapshotKey: PdfBitmapCacheKey? = null

    private val applicationContext: Context = context.applicationContext

    init {
        PdfRenderCoordinator.shared(applicationContext)
    }

    val cacheRevision: Long
        get() = cacheRevisionValue

    fun renderPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val pageContent = state.pageContents.firstOrNull { it.pageIndex == pageIndex }
        val coordinator = PdfRenderCoordinator.shared(applicationContext)

        drawPaperBackground(canvas, pageRect)

        if (pageContent?.type != PageContentType.PDF) {
            return
        }

        val noteId = state.noteId
        val sourcePath = pageContent.sourcePath
        if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null || noteId == null || sourcePath.isNullOrBlank()) {
            if (coordinator == null) {
                Log.d(TAG, "PDF backend unavailable for pageIndex=$pageIndex; using paper background")
            }
            return
        }

        val sourceFile = resolveSourceFile(state.noteContentFileStore, noteId, sourcePath)
        if (sourceFile == null || !sourceFile.exists()) {
            Log.w(TAG, "Unable to resolve PDF source for noteId=$noteId sourcePath=$sourcePath")
            return
        }

        val renderRequest = buildRenderRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = pageContent.sourcePageIndex,
            pageRect = pageRect,
            viewportRect = viewportRect,
            isInteracting = state.isInteracting,
        ) ?: return
        if (!renderRequest.visible && !renderRequest.nearVisible) {
            return
        }

        drawTiledPdf(
            canvas = canvas,
            pageRect = pageRect,
            coordinator = coordinator,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = pageContent.sourcePageIndex,
            viewportRect = viewportRect,
            isInteracting = state.isInteracting,
        )
    }

    private fun drawTiledPdf(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        viewportRect: RectF?,
        isInteracting: Boolean,
    ) {
        val widthPx = max(1, pageRect.width().roundToInt())
        val heightPx = max(1, pageRect.height().roundToInt())
        val quality = if (viewportRect == null || viewportRect.intersectsWith(pageRect)) {
            if (isInteracting) PdfRenderQuality.LOW else PdfRenderQuality.HIGH
        } else {
            PdfRenderQuality.LOW
        }

        val cols = (widthPx + TILE_SIZE_PX - 1) / TILE_SIZE_PX
        val rows = (heightPx + TILE_SIZE_PX - 1) / TILE_SIZE_PX

        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val tileLeft = col * TILE_SIZE_PX
                val tileTop = row * TILE_SIZE_PX
                val tileRight = min(tileLeft + TILE_SIZE_PX, widthPx)
                val tileBottom = min(tileTop + TILE_SIZE_PX, heightPx)
                val tileRect = RectF(tileLeft.toFloat(), tileTop.toFloat(), tileRight.toFloat(), tileBottom.toFloat())
                val tilePageRect = RectF(
                    pageRect.left + tileRect.left,
                    pageRect.top + tileRect.top,
                    pageRect.left + tileRect.right,
                    pageRect.top + tileRect.bottom
                )

                if (viewportRect != null && !viewportRect.intersectsWith(tilePageRect)) {
                    continue
                }

                val request = PdfRenderRequest(
                    identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                    sourceFile = sourceFile,
                    widthPx = tileRight - tileLeft,
                    heightPx = tileBottom - tileTop,
                    quality = quality,
                    visible = true,
                    nearVisible = true,
                    tileX = col,
                    tileY = row,
                )

                val snapshot = coordinator.requestSnapshot(request)
                drawTileBitmap(canvas, pageRect, coordinator, request, snapshot, tileRect)
            }
        }
    }

    private fun drawTileBitmap(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
        snapshot: PdfBitmapSnapshot?,
        tileRect: RectF,
    ) {
        val resolvedSnapshot = snapshot ?: coordinator.peekSnapshot(request)
        val bitmap = resolvedSnapshot?.bitmap ?: return
        registerRenderedSnapshot(resolvedSnapshot.cacheKey)

        val dstRect = RectF(
            pageRect.left + tileRect.left,
            pageRect.top + tileRect.top,
            pageRect.left + tileRect.right,
            pageRect.top + tileRect.bottom,
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(bitmap, null, dstRect, paint)
    }

    private fun buildRenderRequest(
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        isInteracting: Boolean,
    ): PdfRenderRequest? {
        val widthPx = max(1, pageRect.width().roundToInt())
        val heightPx = max(1, pageRect.height().roundToInt())
        val visible = viewportRect == null || viewportRect.intersectsWith(pageRect)
        val nearVisible = if (viewportRect == null) {
            visible
        } else {
            viewportRect.expandedBy(max(pageRect.width(), pageRect.height()) * VISIBILITY_MARGIN_FRACTION).intersectsWith(pageRect)
        }
        val quality = if (visible && !isInteracting) PdfRenderQuality.HIGH else PdfRenderQuality.LOW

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

    private fun resolveSourceFile(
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

            return if (normalizedPath.startsWith("/")) File(normalizedPath) else noteRelative
        }

        val direct = File(normalizedPath)
        if (direct.exists()) {
            return direct
        }
        val pdfRelativePath = normalizedPath.removePrefix("pdf/")
        val fallback = File(File(noteId.toString(), "pdf"), pdfRelativePath)
        return fallback.takeIf { it.exists() }
    }

    private fun registerRenderedSnapshot(cacheKey: PdfBitmapCacheKey) {
        synchronized(this) {
            if (lastRenderedSnapshotKey != cacheKey) {
                lastRenderedSnapshotKey = cacheKey
                cacheRevisionValue += 1L
            }
        }
    }

    private fun drawPaperBackground(canvas: Canvas, pageRect: RectF) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
}
