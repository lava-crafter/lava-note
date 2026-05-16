package com.lavacrafter.notes.ink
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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderRequest
import java.io.File
import java.util.LinkedHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PageBackgroundRenderer(context: Context) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val LAST_REQUEST_CACHE_LIMIT: Int = 12
        private const val RENDER_SCALE_STEP: Float = 0.25f
        private const val LOW_QUALITY_WHOLE_PAGE_SCALE: Float = 0.5f
        private const val LOW_QUALITY_PREFETCH_RADIUS: Int = 1
        private const val MAX_TILE_RENDER_DIMENSION: Int = 4096
    }

    private val applicationContext: Context = context.applicationContext
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val lastSuccessfulRequestsByIdentity = object : LinkedHashMap<PdfPageIdentity, PdfRenderRequest>(
        LAST_REQUEST_CACHE_LIMIT,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PdfPageIdentity, PdfRenderRequest>?): Boolean {
            return size > LAST_REQUEST_CACHE_LIMIT
        }
    }

    val cacheRevision: Long
        get() = PdfRenderCoordinator.shared(applicationContext)?.snapshotRevision ?: 0L

    fun renderPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "renderPage: page=$pageIndex isInteracting=${state.isInteracting} scaleBucket=${state.renderScaleBucket}")
        }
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

        val visibleRect = visibleRectForPage(pageRect, viewportRect) ?: return

        val renderRequest = buildRenderRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = pageContent.sourcePageIndex,
            pageRect = pageRect,
            visibleRect = visibleRect,
            scaleBucket = state.renderScaleBucket ?: 1f,
        ) ?: return
        if (!renderRequest.visible && !renderRequest.nearVisible) {
            return
        }

        prefetchLowQualityWholePages(
            state = state,
            coordinator = coordinator,
            noteId = noteId,
            centerPageIndex = pageIndex,
        )

        drawPdfPage(
            canvas = canvas,
            pageRect = pageRect,
            coordinator = coordinator,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = pageContent.sourcePageIndex,
            visibleRect = visibleRect,
            scaleBucket = renderRequest.scaleBucket,
            isInteracting = state.isInteracting,
        )
    }

    private fun drawPdfPage(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        visibleRect: RectF,
        scaleBucket: Float,
        isInteracting: Boolean,
    ) {
        val lowQualityRequest = buildLowQualityWholePageRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
        )
        val lowQualitySnapshot = coordinator.requestSnapshot(lowQualityRequest)
            ?: coordinator.peekSnapshot(lowQualityRequest)
        if (lowQualitySnapshot != null) {
            drawTileBitmap(
                canvas = canvas,
                snapshot = lowQualitySnapshot,
                request = lowQualityRequest,
                pageRect = pageRect,
                destinationRect = visibleRect,
            )
            recordSuccessfulRequest(lowQualityRequest)
        }

        val tileRects = visibleRectTiles(visibleRect, scaleBucket)
        tileRects.forEach { tileRect ->
            val request = buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                scaleBucket = scaleBucket,
            ) ?: return@forEach
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "renderPage tile request page=$sourcePageIndex scaleBucket=${request.scaleBucket} tile=${request.widthPx}x${request.heightPx} offset=(${request.offsetX},${request.offsetY}) visibleRect=$tileRect pageRect=$pageRect"
                )
            }
            val resolvedSnapshot = if (isInteracting) {
                coordinator.peekSnapshot(request)
            } else {
                coordinator.requestSnapshot(request) ?: coordinator.peekSnapshot(request)
            }
                ?: return@forEach
            recordSuccessfulRequest(request)
            drawTileBitmap(
                canvas = canvas,
                snapshot = resolvedSnapshot,
                request = request,
                pageRect = pageRect,
                destinationRect = tileRect,
            )
        }
    }

    private fun prefetchLowQualityWholePages(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        centerPageIndex: Int,
    ) {
        val pageLayout = state.pageLayout ?: return
        val startPage = (centerPageIndex - LOW_QUALITY_PREFETCH_RADIUS).coerceAtLeast(0)
        val endPage = min(centerPageIndex + LOW_QUALITY_PREFETCH_RADIUS, pageLayout.pageCount - 1)
        for (pageIndex in startPage..endPage) {
            val pageContent = state.pageContents.firstOrNull { it.pageIndex == pageIndex }
            if (pageContent?.type != PageContentType.PDF) {
                continue
            }
            val sourcePath = pageContent.sourcePath
            if (sourcePath.isNullOrBlank()) {
                continue
            }
            val sourceFile = resolveSourceFile(state.noteContentFileStore, noteId, sourcePath)
            if (sourceFile == null || !sourceFile.exists()) {
                continue
            }
            val pageSpec = pageLayout.pageSpec(pageIndex) ?: continue
            val pageRect = RectF(0f, pageSpec.topPx, pageSpec.widthPx, pageSpec.bottomPx)
            coordinator.prefetch(
                buildLowQualityWholePageRequest(
                    noteId = noteId,
                    sourcePath = sourcePath,
                    sourceFile = sourceFile,
                    sourcePageIndex = pageContent.sourcePageIndex,
                    pageRect = pageRect,
                )
            )
        }
    }

    private fun recordSuccessfulRequest(request: PdfRenderRequest) {
        synchronized(lastSuccessfulRequestsByIdentity) {
            lastSuccessfulRequestsByIdentity[request.identity] = request
        }
    }

    private fun visibleRectForPage(pageRect: RectF, viewportRect: RectF?): RectF? {
        val visibleRect = if (viewportRect != null) {
            RectF(pageRect).apply { intersect(viewportRect) }
        } else {
            RectF(pageRect)
        }
        return visibleRect.takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun drawTileBitmap(
        canvas: Canvas,
        snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot,
        request: PdfRenderRequest,
        pageRect: RectF,
        destinationRect: RectF,
    ): Boolean {
        if (destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return false
        }

        val key = snapshot.cacheKey
        val scale = key.scaleBucket.coerceAtLeast(0.001f)
        val pageLocalLeft = destinationRect.left - pageRect.left
        val pageLocalTop = destinationRect.top - pageRect.top
        val rawSrcRect = android.graphics.Rect(
            (pageLocalLeft * scale + key.offsetX).roundToInt(),
            (pageLocalTop * scale + key.offsetY).roundToInt(),
            ((pageLocalLeft + destinationRect.width()) * scale + key.offsetX).roundToInt(),
            ((pageLocalTop + destinationRect.height()) * scale + key.offsetY).roundToInt(),
        )

        val srcRect = android.graphics.Rect(
            rawSrcRect.left.coerceIn(0, snapshot.bitmap.width),
            rawSrcRect.top.coerceIn(0, snapshot.bitmap.height),
            rawSrcRect.right.coerceIn(0, snapshot.bitmap.width),
            rawSrcRect.bottom.coerceIn(0, snapshot.bitmap.height),
        )
        if (srcRect.width() <= 0 || srcRect.height() <= 0) {
            return false
        }

        val adjustedDestinationRect = RectF(destinationRect).apply {
            left += (srcRect.left - rawSrcRect.left) / scale
            top += (srcRect.top - rawSrcRect.top) / scale
            right -= (rawSrcRect.right - srcRect.right) / scale
            bottom -= (rawSrcRect.bottom - srcRect.bottom) / scale
        }
        if (adjustedDestinationRect.width() <= 0f || adjustedDestinationRect.height() <= 0f) {
            return false
        }

        canvas.drawBitmap(snapshot.bitmap, srcRect, adjustedDestinationRect, bitmapPaint)
        return true
    }

    private fun buildRenderRequest(
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        visibleRect: RectF,
        scaleBucket: Float,
    ): PdfRenderRequest? {
        val renderScale = bucketRenderScale(max(2.0f, scaleBucket))
        val rawPageLocalLeft = visibleRect.left - pageRect.left
        val rawPageLocalTop = visibleRect.top - pageRect.top
        val rawPageLocalRight = visibleRect.right - pageRect.left
        val rawPageLocalBottom = visibleRect.bottom - pageRect.top

        // Align tile bounds to the render pixel grid so matrix translation, clip rect,
        // cache keys, and bitmap dimensions all describe the exact same area.
        val leftPx = floor(rawPageLocalLeft * renderScale).toInt()
        val topPx = floor(rawPageLocalTop * renderScale).toInt()
        val rightPx = ceil(rawPageLocalRight * renderScale).toInt()
        val bottomPx = ceil(rawPageLocalBottom * renderScale).toInt()
        val widthPx = (rightPx - leftPx).coerceAtLeast(1)
        val heightPx = (bottomPx - topPx).coerceAtLeast(1)
        val pageLocalLeft = leftPx / renderScale
        val pageLocalTop = topPx / renderScale
        val offsetX = -leftPx.toFloat()
        val offsetY = -topPx.toFloat()

        return PdfRenderRequest(
            identity = PdfPageIdentity(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
            ),
            sourceFile = sourceFile,
            widthPx = widthPx,
            heightPx = heightPx,
            quality = PdfRenderQuality.HIGH,
            scaleBucket = renderScale,
            visible = true,
            nearVisible = true,
            isWholePage = false,
            offsetX = offsetX,
            offsetY = offsetY,
            pageLocalLeft = pageLocalLeft,
            pageLocalTop = pageLocalTop,
            nativeWidthPoints = pageRect.width().roundToInt(),
            nativeHeightPoints = pageRect.height().roundToInt(),
        )
    }

    private fun buildLowQualityWholePageRequest(
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
    ): PdfRenderRequest {
        val renderScale = LOW_QUALITY_WHOLE_PAGE_SCALE
        return PdfRenderRequest(
            identity = PdfPageIdentity(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
            ),
            sourceFile = sourceFile,
            widthPx = (pageRect.width() * renderScale).roundToInt().coerceAtLeast(1),
            heightPx = (pageRect.height() * renderScale).roundToInt().coerceAtLeast(1),
            quality = PdfRenderQuality.LOW,
            scaleBucket = renderScale,
            visible = true,
            nearVisible = true,
            isWholePage = true,
            nativeWidthPoints = pageRect.width().roundToInt(),
            nativeHeightPoints = pageRect.height().roundToInt(),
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

    private fun bucketRenderScale(scale: Float): Float {
        return (scale / RENDER_SCALE_STEP).roundToInt().coerceAtLeast(1) * RENDER_SCALE_STEP
    }

    private fun visibleRectTiles(visibleRect: RectF, renderScale: Float): List<RectF> {
        val safeScale = renderScale.coerceAtLeast(0.001f)
        val maxDocWidth = (MAX_TILE_RENDER_DIMENSION / safeScale).coerceAtLeast(1f)
        val maxDocHeight = (MAX_TILE_RENDER_DIMENSION / safeScale).coerceAtLeast(1f)
        if (visibleRect.width() * safeScale <= MAX_TILE_RENDER_DIMENSION && visibleRect.height() * safeScale <= MAX_TILE_RENDER_DIMENSION) {
            return listOf(RectF(visibleRect))
        }

        val tiles = ArrayList<RectF>()
        var top = visibleRect.top
        while (top < visibleRect.bottom - 0.001f) {
            val bottom = min(visibleRect.bottom, top + maxDocHeight)
            var left = visibleRect.left
            while (left < visibleRect.right - 0.001f) {
                val right = min(visibleRect.right, left + maxDocWidth)
                tiles += RectF(left, top, right, bottom)
                left = right
            }
            top = bottom
        }
        return tiles
    }
}
