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
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderRequest
import java.io.File
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.roundToInt

class PageBackgroundRenderer(context: Context) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val VISIBILITY_MARGIN_FRACTION: Float = 0.75f
        private const val LAST_REQUEST_CACHE_LIMIT: Int = 12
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

        val renderRequest = buildRenderRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = pageContent.sourcePageIndex,
            pageRect = pageRect,
            viewportRect = viewportRect,
            isInteracting = state.isInteracting,
            scaleBucket = state.renderScaleBucket ?: 1f,
        ) ?: return
        if (!renderRequest.visible && !renderRequest.nearVisible) {
            return
        }

        drawPdfPage(
            canvas = canvas,
            pageRect = pageRect,
            coordinator = coordinator,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = pageContent.sourcePageIndex,
            pageContent = pageContent,
            viewportRect = viewportRect,
            isInteracting = state.isInteracting,
            scaleBucket = state.renderScaleBucket ?: 1f,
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
        pageContent: PageContentData,
        viewportRect: RectF?,
        isInteracting: Boolean,
        scaleBucket: Float,
    ) {
        val nativeWidth = if (pageContent.sourcePageWidth > 0f) pageContent.sourcePageWidth else 595f
        val nativeHeight = if (pageContent.sourcePageHeight > 0f) pageContent.sourcePageHeight else 842f
        val pageWidth = pageRect.width().coerceAtLeast(1f)
        val pageHeight = pageRect.height().coerceAtLeast(1f)
        val pageToNativeScaleX = nativeWidth / pageWidth
        val pageToNativeScaleY = nativeHeight / pageHeight
        val renderScale = max(2.0f, scaleBucket)
        val wholePageRenderScale = if (isInteracting) 2.0f else renderScale
        val quality = if (isInteracting) PdfRenderQuality.LOW else PdfRenderQuality.HIGH

        // Increase threshold to 3.0 for better stability in common zoom ranges
        if (scaleBucket <= 3.0f || isInteracting) {
            // Whole page rendering
            val request = PdfRenderRequest(
                identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                sourceFile = sourceFile,
                widthPx = (nativeWidth * wholePageRenderScale).roundToInt().coerceAtLeast(1),
                heightPx = (nativeHeight * wholePageRenderScale).roundToInt().coerceAtLeast(1),
                quality = quality,
                scaleBucket = wholePageRenderScale,
                visible = true,
                nearVisible = true,
                isWholePage = true,
                offsetX = 0,
                offsetY = 0,
                nativeWidthPoints = nativeWidth.roundToInt(),
                nativeHeightPoints = nativeHeight.roundToInt(),
                fullWidthPx = (nativeWidth * wholePageRenderScale).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * wholePageRenderScale).roundToInt().coerceAtLeast(1),
            )

            val snapshot = coordinator.requestSnapshot(request)
            val lastSuccessfulRequest = peekLastSuccessfulRequest(request)?.takeIf { cachedRequest ->
                cachedRequest.quality == request.quality || (request.quality == PdfRenderQuality.HIGH && cachedRequest.isWholePage && cachedRequest.quality == PdfRenderQuality.HIGH)
            }
            val resolvedSnapshot = snapshot
                ?: coordinator.peekSnapshot(request)
                ?: lastSuccessfulRequest?.let { coordinator.peekSnapshot(it) }
            if (resolvedSnapshot == null) {
                return
            }
            if (!isSnapshotSharpEnoughForRequest(request, resolvedSnapshot, isInteracting)) {
                return
            }
            recordSuccessfulRequest(request)

            val bitmap = resolvedSnapshot.bitmap
            if (snapshot == null) {
                if (BuildConfig.DEBUG) {
                    Log.d(
                        TAG,
                        "Using last successful PDF snapshot as fallback page=$sourcePageIndex quality=$quality"
                    )
                }
            }

            val visibleRect = visibleRectForPage(pageRect, viewportRect) ?: return
            drawWholePageBitmap(
                canvas = canvas,
                bitmap = bitmap,
                pageRect = pageRect,
                destinationRect = visibleRect,
            )
        } else {
            // Viewport rendering for extreme zoom (> 3.0)
            val visiblePageRect = visibleRectForPage(pageRect, viewportRect) ?: return

            if (visiblePageRect.width() <= 0f || visiblePageRect.height() <= 0f) return

            val leftPoints = ((visiblePageRect.left - pageRect.left) * pageToNativeScaleX).coerceIn(0f, nativeWidth)
            val topPoints = ((visiblePageRect.top - pageRect.top) * pageToNativeScaleY).coerceIn(0f, nativeHeight)
            val rightPoints = ((visiblePageRect.right - pageRect.left) * pageToNativeScaleX).coerceIn(leftPoints, nativeWidth)
            val bottomPoints = ((visiblePageRect.bottom - pageRect.top) * pageToNativeScaleY).coerceIn(topPoints, nativeHeight)
            val widthPoints = (rightPoints - leftPoints).coerceAtLeast(0f)
            val heightPoints = (bottomPoints - topPoints).coerceAtLeast(0f)
            if (widthPoints <= 0f || heightPoints <= 0f) return

            val quality = if (isInteracting) PdfRenderQuality.LOW else PdfRenderQuality.HIGH
            val fallbackWholePageScale = if (isInteracting) 1.5f else renderScale
            val wholePageFallbackRequest = PdfRenderRequest(
                identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                sourceFile = sourceFile,
                widthPx = (nativeWidth * fallbackWholePageScale).roundToInt().coerceAtLeast(1),
                heightPx = (nativeHeight * fallbackWholePageScale).roundToInt().coerceAtLeast(1),
                quality = quality,
                scaleBucket = fallbackWholePageScale,
                visible = true,
                nearVisible = true,
                isWholePage = true,
                offsetX = 0,
                offsetY = 0,
                nativeWidthPoints = nativeWidth.roundToInt(),
                nativeHeightPoints = nativeHeight.roundToInt(),
                fullWidthPx = (nativeWidth * fallbackWholePageScale).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * fallbackWholePageScale).roundToInt().coerceAtLeast(1),
            )
            coordinator.prefetch(wholePageFallbackRequest)

            val request = PdfRenderRequest(
                identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                sourceFile = sourceFile,
                widthPx = (widthPoints * renderScale).roundToInt().coerceAtLeast(1),
                heightPx = (heightPoints * renderScale).roundToInt().coerceAtLeast(1),
                quality = quality,
                scaleBucket = renderScale,
                visible = true,
                nearVisible = true,
                isWholePage = false,
                offsetX = (leftPoints * renderScale).roundToInt(),
                offsetY = (topPoints * renderScale).roundToInt(),
                nativeWidthPoints = widthPoints.roundToInt(),
                nativeHeightPoints = heightPoints.roundToInt(),
                fullWidthPx = (nativeWidth * renderScale).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * renderScale).roundToInt().coerceAtLeast(1),
            )

            val snapshot = coordinator.requestSnapshot(request)
            val lastSuccessfulRequest = peekLastSuccessfulRequest(request)?.takeIf { cachedRequest ->
                cachedRequest.quality == request.quality || (request.quality == PdfRenderQuality.HIGH && cachedRequest.isWholePage && cachedRequest.quality == PdfRenderQuality.HIGH)
            }
            val resolvedSnapshot = snapshot
                ?: coordinator.peekSnapshot(request)
                ?: lastSuccessfulRequest?.let { coordinator.peekSnapshot(it) }
            if (resolvedSnapshot == null) {
                val fallbackSnapshot = coordinator.peekSnapshot(wholePageFallbackRequest)
                    ?: coordinator.requestSnapshot(wholePageFallbackRequest)
                if (fallbackSnapshot != null && isSnapshotSharpEnoughForRequest(wholePageFallbackRequest, fallbackSnapshot, isInteracting)) {
                    val fallbackBitmap = fallbackSnapshot.bitmap
                    recordSuccessfulRequest(request)
                    if (BuildConfig.DEBUG) {
                        Log.d(
                            TAG,
                            "Viewport snapshot miss; using whole-page fallback page=$sourcePageIndex scale=$fallbackWholePageScale quality=${wholePageFallbackRequest.quality}"
                        )
                    }
                    drawWholePageBitmap(
                        canvas = canvas,
                        bitmap = fallbackBitmap,
                        pageRect = pageRect,
                        destinationRect = visiblePageRect,
                    )
                } else if (BuildConfig.DEBUG) {
                    Log.w(
                        TAG,
                        "Viewport snapshot miss with no fallback page=$sourcePageIndex " +
                            "viewportReq=${request.widthPx}x${request.heightPx}@(${request.offsetX},${request.offsetY}) " +
                            "fallbackReq=${wholePageFallbackRequest.widthPx}x${wholePageFallbackRequest.heightPx}"
                    )
                }
                return
            }

            if (!isSnapshotSharpEnoughForRequest(request, resolvedSnapshot, isInteracting)) {
                return
            }
            recordSuccessfulRequest(request)
            val bitmap = resolvedSnapshot.bitmap

            if (snapshot == null) {
                if (BuildConfig.DEBUG) {
                    Log.d(
                        TAG,
                        "Using last successful PDF snapshot as viewport fallback page=$sourcePageIndex quality=$quality"
                    )
                }
            }

            if (resolvedSnapshot.cacheKey.isWholePage) {
                // Fallback to whole-page cache should still use bitmap-derived sampling.
                drawWholePageBitmap(
                    canvas = canvas,
                    bitmap = bitmap,
                    pageRect = pageRect,
                    destinationRect = visiblePageRect,
                )
            } else {
                // Exact viewport snapshot, but offset is quantized in cache
                val exactOffsetX = leftPoints * renderScale
                val exactOffsetY = topPoints * renderScale
                val qOffsetX = resolvedSnapshot.cacheKey.offsetX
                val qOffsetY = resolvedSnapshot.cacheKey.offsetY
                val requestedWidthPx = resolvedSnapshot.cacheKey.widthPx.coerceAtLeast(1)
                val requestedHeightPx = resolvedSnapshot.cacheKey.heightPx.coerceAtLeast(1)
                val requestToBitmapScaleX = bitmap.width.toFloat() / requestedWidthPx
                val requestToBitmapScaleY = bitmap.height.toFloat() / requestedHeightPx

                if (BuildConfig.DEBUG && (bitmap.width != requestedWidthPx || bitmap.height != requestedHeightPx)) {
                    Log.d(
                        TAG,
                        "Viewport snapshot size mismatch; request=${requestedWidthPx}x${requestedHeightPx} actual=${bitmap.width}x${bitmap.height} " +
                            "quality=${resolvedSnapshot.cacheKey.quality} page=${resolvedSnapshot.cacheKey.identity.pageIndex}"
                    )
                }

                val srcRect = Rect(
                    ((exactOffsetX - qOffsetX) * requestToBitmapScaleX).roundToInt(),
                    ((exactOffsetY - qOffsetY) * requestToBitmapScaleY).roundToInt(),
                    (((exactOffsetX - qOffsetX) + widthPoints * renderScale) * requestToBitmapScaleX).roundToInt(),
                    (((exactOffsetY - qOffsetY) + heightPoints * renderScale) * requestToBitmapScaleY).roundToInt(),
                )
                val drawn = drawBitmapClamped(
                    canvas = canvas,
                    bitmap = bitmap,
                    srcRect = srcRect,
                    dstRect = visiblePageRect,
                )
                if (!drawn) {
                    val fallbackSnapshot = coordinator.peekSnapshot(wholePageFallbackRequest)
                        ?: coordinator.requestSnapshot(wholePageFallbackRequest)
                    fallbackSnapshot?.bitmap?.let { fallbackBitmap ->
                        if (BuildConfig.DEBUG) {
                            Log.d(
                                TAG,
                                "Viewport draw clamped out; using whole-page fallback page=$sourcePageIndex"
                            )
                        }
                        drawWholePageBitmap(
                            canvas = canvas,
                            bitmap = fallbackBitmap,
                            pageRect = pageRect,
                            destinationRect = visiblePageRect,
                        )
                    }
                }
            }
        }
    }

    private fun peekLastSuccessfulRequest(request: PdfRenderRequest): PdfRenderRequest? {
        synchronized(lastSuccessfulRequestsByIdentity) {
            return lastSuccessfulRequestsByIdentity[request.identity]
        }
    }

    private fun recordSuccessfulRequest(request: PdfRenderRequest) {
        synchronized(lastSuccessfulRequestsByIdentity) {
            lastSuccessfulRequestsByIdentity[request.identity] = request
        }
    }

    private fun isSnapshotSharpEnoughForRequest(
        request: PdfRenderRequest,
        snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot,
        isInteracting: Boolean,
    ): Boolean {
        if (isInteracting) {
            return true
        }
        val cacheKey = snapshot.cacheKey
        if (request.quality == PdfRenderQuality.HIGH && cacheKey.quality != PdfRenderQuality.HIGH) {
            return false
        }
        val minScaleRatio = if (request.isWholePage) 0.8f else 0.9f
        val minScale = request.scaleBucket * minScaleRatio
        return cacheKey.scaleBucket + 0.001f >= minScale
    }

    private fun visibleRectForPage(pageRect: RectF, viewportRect: RectF?): RectF? {
        val visibleRect = if (viewportRect != null) {
            RectF(pageRect).apply { intersect(viewportRect) }
        } else {
            RectF(pageRect)
        }
        return visibleRect.takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun drawWholePageBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        pageRect: RectF,
        destinationRect: RectF,
    ): Boolean {
        val pageWidth = pageRect.width().coerceAtLeast(1f)
        val pageHeight = pageRect.height().coerceAtLeast(1f)
        val bitmapScaleX = bitmap.width / pageWidth
        val bitmapScaleY = bitmap.height / pageHeight
        val srcRect = Rect(
            ((destinationRect.left - pageRect.left) * bitmapScaleX).roundToInt(),
            ((destinationRect.top - pageRect.top) * bitmapScaleY).roundToInt(),
            ((destinationRect.right - pageRect.left) * bitmapScaleX).roundToInt(),
            ((destinationRect.bottom - pageRect.top) * bitmapScaleY).roundToInt(),
        )
        return drawBitmapClamped(
            canvas = canvas,
            bitmap = bitmap,
            srcRect = srcRect,
            dstRect = destinationRect,
        )
    }

    private fun drawBitmapClamped(
        canvas: Canvas,
        bitmap: Bitmap,
        srcRect: Rect,
        dstRect: RectF,
    ): Boolean {
        val srcWidth = (srcRect.right - srcRect.left).coerceAtLeast(1)
        val srcHeight = (srcRect.bottom - srcRect.top).coerceAtLeast(1)
        val clampedSrc = Rect(
            srcRect.left.coerceIn(0, bitmap.width),
            srcRect.top.coerceIn(0, bitmap.height),
            srcRect.right.coerceIn(0, bitmap.width),
            srcRect.bottom.coerceIn(0, bitmap.height),
        )
        if (clampedSrc.width() <= 0 || clampedSrc.height() <= 0) {
            if (BuildConfig.DEBUG) {
                Log.w(
                    TAG,
                    "Skip bitmap draw after clamp: src=$srcRect clamped=$clampedSrc bitmap=${bitmap.width}x${bitmap.height} dst=$dstRect"
                )
            }
            return false
        }

        val dstWidth = dstRect.width()
        val dstHeight = dstRect.height()
        if (dstWidth <= 0f || dstHeight <= 0f) return false

        val scaleX = dstWidth / srcWidth
        val scaleY = dstHeight / srcHeight
        val adjustedDst = RectF(
            dstRect.left + (clampedSrc.left - srcRect.left) * scaleX,
            dstRect.top + (clampedSrc.top - srcRect.top) * scaleY,
            dstRect.left + (clampedSrc.right - srcRect.left) * scaleX,
            dstRect.top + (clampedSrc.bottom - srcRect.top) * scaleY,
        )
        canvas.drawBitmap(bitmap, clampedSrc, adjustedDst, bitmapPaint)
        return true
    }

    private fun buildRenderRequest(
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        isInteracting: Boolean,
        scaleBucket: Float,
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
            scaleBucket = scaleBucket,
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
