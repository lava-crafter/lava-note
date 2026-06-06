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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PageBackgroundRenderer(context: Context) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val RENDER_SCALE_STEP: Float = 0.25f
        private const val LOW_QUALITY_WHOLE_PAGE_SCALE: Float = 0.75f
        private const val MEDIUM_QUALITY_WHOLE_PAGE_SCALE: Float = 1.0f
        private const val MEDIUM_QUALITY_PREFETCH_RADIUS: Int = 2
        private const val LOW_QUALITY_PREFETCH_RADIUS: Int = 4
        private const val MAX_TILE_RENDER_DIMENSION: Int = 4096
        private const val MAX_HIGH_QUALITY_REQUESTS_PER_PAGE_PER_DRAW: Int = 2
    }

    private data class NearbyPrefetchSignature(
        val noteId: Long,
        val centerPageIndex: Int,
        val contentRevision: Long,
        val pageCount: Int,
        val scrollDirection: ScrollDirection,
        val isFastScrolling: Boolean,
        val stableRenderScaleBits: Int,
    )

    private val applicationContext: Context = context.applicationContext
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val paperStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFE0E0E0.toInt()
        strokeWidth = 1f
    }
    private var lastMediumQualityPrefetchSignature: NearbyPrefetchSignature? = null
    private var lastLowQualityPrefetchSignature: NearbyPrefetchSignature? = null
    private val lastPdfDrawDecisionSignatureByPage = LinkedHashMap<String, String>()

    val cacheRevision: Long
        get() = PdfRenderCoordinator.shared(applicationContext)?.snapshotRevision ?: 0L

    fun clearPrefetchState() {
        lastMediumQualityPrefetchSignature = null
        lastLowQualityPrefetchSignature = null
        lastPdfDrawDecisionSignatureByPage.clear()
    }

    fun renderPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val pageContent = state.pageLayout?.pageSpec(pageIndex)?.content
            ?: state.pageContentsByPageIndex[pageIndex]
        val coordinator = PdfRenderCoordinator.shared(applicationContext)

        drawPaperBackground(canvas, pageRect)

        if (pageContent?.type != PageContentType.PDF) {
            return
        }

        val noteId = state.noteId
        val sourcePath = pageContent.sourcePath
        if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null || noteId == null || sourcePath.isNullOrBlank()) {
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

        val pdfZoomingOutActive = state.pdfZoomingOutActive
        val preferWholePagePdfFallback = shouldPreferWholePagePdfFallback(
            isInteracting = state.isInteracting,
            isFastScrolling = state.isFastScrolling,
            preferLowQualityPdf = state.preferLowQualityPdf,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = state.viewportScaleUnsettled,
        )
        val prefetchCenterPageIndex = resolvePrefetchCenterPageIndex(state, pageIndex)
        if (prefetchCenterPageIndex == pageIndex) {
            coordinator.updateViewportContext(
                noteId = noteId,
                currentPageIndex = prefetchCenterPageIndex,
                scrollDirection = state.scrollDirection,
                isFastScrolling = state.isFastScrolling,
                isInteracting = state.isInteracting,
                stableRenderScale = state.stableRenderScale,
                generation = state.viewportGeneration,
            )
            prefetchMediumQualityWholePages(
                state = state,
                coordinator = coordinator,
                noteId = noteId,
                centerPageIndex = pageIndex,
            )
            prefetchLowQualityWholePages(
                state = state,
                coordinator = coordinator,
                noteId = noteId,
                centerPageIndex = pageIndex,
            )
        }

        logPdfDrawDecisionIfNeeded(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = pageContent.sourcePageIndex,
            renderScaleBucket = state.renderScaleBucket ?: 1f,
            stableRenderScale = state.stableRenderScale,
            viewportGeneration = state.viewportGeneration,
            isInteracting = state.isInteracting,
            isFastScrolling = state.isFastScrolling,
            preferLowQualityPdf = state.preferLowQualityPdf,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = state.viewportScaleUnsettled,
            preferWholePagePdfFallback = preferWholePagePdfFallback,
            allowHighQualityRequestsForPage = state.pdfHighQualityAllowedPages.contains(pageIndex),
            visibleRect = visibleRect,
            tileCount = if (preferWholePagePdfFallback) 0 else visibleRectTiles(visibleRect, renderRequest.scaleBucket).size,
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
            isFastScrolling = state.isFastScrolling,
            preferLowQualityPdf = state.preferLowQualityPdf,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = state.viewportScaleUnsettled,
            allowHighQualityRequestsForPage = state.pdfHighQualityAllowedPages.contains(pageIndex),
            deferCacheMisses = state.deferCacheMisses,
            onCacheMissDeferred = state.onCacheMissDeferred,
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
        isFastScrolling: Boolean,
        preferLowQualityPdf: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
        allowHighQualityRequestsForPage: Boolean,
        deferCacheMisses: Boolean,
        onCacheMissDeferred: (() -> Unit)?,
    ) {
        val preferWholePagePdfFallback = shouldPreferWholePagePdfFallback(
            isInteracting = isInteracting,
            isFastScrolling = isFastScrolling,
            preferLowQualityPdf = preferLowQualityPdf,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
        )
        if (preferWholePagePdfFallback) {
            val drewFallback = drawWholePageFallbackPdf(
                canvas = canvas,
                pageRect = pageRect,
                coordinator = coordinator,
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                visibleRect = visibleRect,
                allowRequests = !deferCacheMisses,
                isFastScrolling = isFastScrolling,
            )
            drawCachedHighQualityPdfTiles(
                canvas = canvas,
                pageRect = pageRect,
                coordinator = coordinator,
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                visibleRect = visibleRect,
                scaleBucket = scaleBucket,
            )
            if (!drewFallback && deferCacheMisses) {
                onCacheMissDeferred?.invoke()
            }
            return
        }

        val wholePageFallbackSnapshot = resolveWholePageFallbackSnapshot(
            coordinator = coordinator,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
            allowRequests = !deferCacheMisses,
            isFastScrolling = isFastScrolling,
        )
        if (wholePageFallbackSnapshot != null) {
            drawTileBitmap(
                canvas = canvas,
                snapshot = wholePageFallbackSnapshot,
                pageRect = pageRect,
                destinationRect = visibleRect,
            )
        } else if (deferCacheMisses) {
            onCacheMissDeferred?.invoke()
        }

        val tileRects = prioritizeHighQualityTiles(visibleRectTiles(visibleRect, scaleBucket), visibleRect)
        var requestedHighQualityTiles = 0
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
            val allowHighQualityRequest = allowHighQualityRequestsForPage &&
                !deferCacheMisses &&
                requestedHighQualityTiles < MAX_HIGH_QUALITY_REQUESTS_PER_PAGE_PER_DRAW
            val exactHighQualitySnapshot = if (allowHighQualityRequest) {
                coordinator.requestSnapshot(request).also { snapshot ->
                    if (snapshot == null) {
                        requestedHighQualityTiles += 1
                    }
                }
            } else {
                null
            }
            val resolvedSnapshot = exactHighQualitySnapshot
                ?: coordinator.peekHighQualitySnapshot(request)
                ?: coordinator.peekSnapshot(request)
                ?: return@forEach
            drawTileBitmap(
                canvas = canvas,
                snapshot = resolvedSnapshot,
                pageRect = pageRect,
                destinationRect = tileRect,
            )
        }
    }

    private fun drawWholePageFallbackPdf(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        visibleRect: RectF,
        allowRequests: Boolean,
        isFastScrolling: Boolean,
    ): Boolean {
        val wholePageSnapshot = resolveWholePageFallbackSnapshot(
            coordinator = coordinator,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
            allowRequests = allowRequests,
            isFastScrolling = isFastScrolling,
        )
        if (wholePageSnapshot != null) {
            drawTileBitmap(
                canvas = canvas,
                snapshot = wholePageSnapshot,
                pageRect = pageRect,
                destinationRect = visibleRect,
            )
            return true
        }
        return false
    }

    private fun drawCachedHighQualityPdfTiles(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        visibleRect: RectF,
        scaleBucket: Float,
    ) {
        prioritizeHighQualityTiles(visibleRectTiles(visibleRect, scaleBucket), visibleRect).forEach { tileRect ->
            val request = buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                scaleBucket = scaleBucket,
            ) ?: return@forEach
            val snapshot = coordinator.peekHighQualitySnapshot(request) ?: return@forEach
            drawTileBitmap(
                canvas = canvas,
                snapshot = snapshot,
                pageRect = pageRect,
                destinationRect = tileRect,
            )
        }
    }

    private fun resolveWholePageFallbackSnapshot(
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        allowRequests: Boolean,
        isFastScrolling: Boolean,
    ): com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot? {
        val mediumQualityRequest = buildMediumQualityWholePageRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
        )
        val lowQualityRequest = buildLowQualityWholePageRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
        )
        val cachedSnapshot = coordinator.peekSnapshot(mediumQualityRequest)
            ?: coordinator.peekSnapshot(lowQualityRequest)
        if (cachedSnapshot != null || !allowRequests) {
            return cachedSnapshot
        }
        return if (isFastScrolling) {
            coordinator.requestSnapshot(lowQualityRequest)
                ?: coordinator.peekSnapshot(lowQualityRequest)
                ?: coordinator.requestSnapshot(mediumQualityRequest)
                ?: coordinator.peekSnapshot(mediumQualityRequest)
        } else {
            coordinator.requestSnapshot(mediumQualityRequest)
                ?: coordinator.peekSnapshot(mediumQualityRequest)
                ?: coordinator.requestSnapshot(lowQualityRequest)
                ?: coordinator.peekSnapshot(lowQualityRequest)
        }
    }

    private fun prefetchLowQualityWholePages(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        centerPageIndex: Int,
    ) {
        if (lastLowQualityPrefetchSignature == nearbyPrefetchSignature(state, centerPageIndex)) {
            return
        }
        prefetchWholePages(
            state = state,
            coordinator = coordinator,
            pageIndices = buildLowQualityPrefetchPageIndices(state, centerPageIndex),
            requestBuilder = { sourcePath, sourceFile, sourcePageIndex, pageRect ->
                buildLowQualityWholePageRequest(
                    noteId = noteId,
                    sourcePath = sourcePath,
                    sourceFile = sourceFile,
                    sourcePageIndex = sourcePageIndex,
                    pageRect = pageRect,
                )
            },
        )
        lastLowQualityPrefetchSignature = nearbyPrefetchSignature(state, centerPageIndex)
    }

    private fun prefetchMediumQualityWholePages(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        centerPageIndex: Int,
    ) {
        if (lastMediumQualityPrefetchSignature == nearbyPrefetchSignature(state, centerPageIndex)) {
            return
        }
        prefetchWholePages(
            state = state,
            coordinator = coordinator,
            pageIndices = buildMediumQualityPrefetchPageIndices(state, centerPageIndex),
            requestBuilder = { sourcePath, sourceFile, sourcePageIndex, pageRect ->
                buildMediumQualityWholePageRequest(
                    noteId = noteId,
                    sourcePath = sourcePath,
                    sourceFile = sourceFile,
                    sourcePageIndex = sourcePageIndex,
                    pageRect = pageRect,
                )
            },
        )
        lastMediumQualityPrefetchSignature = nearbyPrefetchSignature(state, centerPageIndex)
    }

    private fun prefetchWholePages(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        pageIndices: List<Int>,
        requestBuilder: (String, File, Int, RectF) -> PdfRenderRequest,
    ) {
        val noteId = state.noteId ?: return
        val pageLayout = state.pageLayout ?: return
        for (pageIndex in pageIndices) {
            val pageSpec = pageLayout.pageSpec(pageIndex) ?: continue
            val pageContent = pageSpec.content
            if (pageContent.type != PageContentType.PDF) {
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
            val pageRect = pageLayout.pageRect(pageSpec)
            coordinator.prefetch(
                requestBuilder(
                    sourcePath,
                    sourceFile,
                    pageContent.sourcePageIndex,
                    pageRect,
                )
            )
        }
    }

    private fun nearbyPrefetchSignature(
        state: InkHistoryRenderState,
        centerPageIndex: Int,
    ): NearbyPrefetchSignature {
        val zoomOutStableRenderScaleBits = if (state.pdfZoomingOutActive) 0 else state.stableRenderScale.toBits()
        val zoomOutScrollDirection = if (state.pdfZoomingOutActive) ScrollDirection.None else state.scrollDirection
        val zoomOutFastScrolling = if (state.pdfZoomingOutActive) false else state.isFastScrolling
        return NearbyPrefetchSignature(
            noteId = state.noteId ?: -1L,
            centerPageIndex = centerPageIndex,
            contentRevision = state.contentRevision,
            pageCount = state.pageLayout?.pageCount ?: 0,
            scrollDirection = zoomOutScrollDirection,
            isFastScrolling = zoomOutFastScrolling,
            stableRenderScaleBits = zoomOutStableRenderScaleBits,
        )
    }

    private fun buildMediumQualityPrefetchPageIndices(
        state: InkHistoryRenderState,
        centerPageIndex: Int,
    ): List<Int> {
        val pageLayout = state.pageLayout ?: return emptyList()
        if (state.pdfZoomingOutActive) {
            // Keep zoom-out medium fallback conservative: only cover the center page
            // and immediate neighbors, then let low quality handle the wider radius.
            return resolvePrefetchPageIndices(pageLayout.pageCount, centerPageIndex, listOf(0, -1, 1))
        }
        val offsets = when {
            state.isFastScrolling -> directionalOffsets(state.scrollDirection, forwardStart = 1, forwardEnd = 8, backwardCount = 0)
            state.scrollDirection != ScrollDirection.None -> directionalOffsets(state.scrollDirection, forwardStart = 1, forwardEnd = MEDIUM_QUALITY_PREFETCH_RADIUS + 1, backwardCount = 1)
            else -> listOf(0, -1, 1, -MEDIUM_QUALITY_PREFETCH_RADIUS, MEDIUM_QUALITY_PREFETCH_RADIUS)
        }
        return resolvePrefetchPageIndices(pageLayout.pageCount, centerPageIndex, offsets)
    }

    private fun buildLowQualityPrefetchPageIndices(
        state: InkHistoryRenderState,
        centerPageIndex: Int,
    ): List<Int> {
        val pageLayout = state.pageLayout ?: return emptyList()
        if (state.pdfZoomingOutActive) {
            return resolvePrefetchPageIndices(pageLayout.pageCount, centerPageIndex, buildList {
                add(0)
                for (distance in 1..LOW_QUALITY_PREFETCH_RADIUS) {
                    add(-distance)
                    add(distance)
                }
            })
        }
        val offsets = when {
            state.isFastScrolling -> directionalOffsets(state.scrollDirection, forwardStart = 1, forwardEnd = 8, backwardCount = 2)
            state.scrollDirection != ScrollDirection.None -> directionalOffsets(state.scrollDirection, forwardStart = 1, forwardEnd = LOW_QUALITY_PREFETCH_RADIUS, backwardCount = 2)
            else -> buildList {
                add(0)
                for (distance in 1..LOW_QUALITY_PREFETCH_RADIUS) {
                    add(-distance)
                    add(distance)
                }
            }
        }
        return resolvePrefetchPageIndices(pageLayout.pageCount, centerPageIndex, offsets)
    }

    private fun directionalOffsets(
        direction: ScrollDirection,
        forwardStart: Int,
        forwardEnd: Int,
        backwardCount: Int,
    ): List<Int> {
        if (direction == ScrollDirection.None) {
            return buildList {
                add(0)
                for (distance in 1..forwardEnd) {
                    add(-distance)
                    add(distance)
                }
            }
        }
        val sign = if (direction == ScrollDirection.Down) 1 else -1
        return buildList {
            add(0)
            for (distance in forwardStart..forwardEnd) {
                add(distance * sign)
            }
            for (distance in 1..backwardCount) {
                add(distance * -sign)
            }
        }
    }

    private fun resolvePrefetchPageIndices(
        pageCount: Int,
        centerPageIndex: Int,
        offsets: List<Int>,
    ): List<Int> {
        return offsets
            .map { centerPageIndex + it }
            .filter { it in 0 until pageCount }
            .distinct()
    }

    private fun resolvePrefetchCenterPageIndex(
        state: InkHistoryRenderState,
        fallbackPageIndex: Int,
    ): Int {
        val pageLayout = state.pageLayout ?: return fallbackPageIndex
        val viewportRect = state.viewportRect ?: return fallbackPageIndex
        val centerY = viewportRect.centerY()
        return pageLayout.nearestPageSpecForCanvasY(centerY)?.index ?: fallbackPageIndex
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
        val renderScale = resolvedHighQualityRenderScale(scaleBucket)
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

    private fun buildMediumQualityWholePageRequest(
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
    ): PdfRenderRequest {
        val renderScale = MEDIUM_QUALITY_WHOLE_PAGE_SCALE
        return PdfRenderRequest(
            identity = PdfPageIdentity(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
            ),
            sourceFile = sourceFile,
            widthPx = (pageRect.width() * renderScale).roundToInt().coerceAtLeast(1),
            heightPx = (pageRect.height() * renderScale).roundToInt().coerceAtLeast(1),
            quality = PdfRenderQuality.MEDIUM,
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
        canvas.drawRect(pageRect, paperFillPaint)
        canvas.drawRect(pageRect, paperStrokePaint)
    }

    private fun bucketRenderScale(scale: Float): Float {
        return (scale / RENDER_SCALE_STEP).roundToInt().coerceAtLeast(1) * RENDER_SCALE_STEP
    }

    private fun resolvedHighQualityRenderScale(scale: Float): Float {
        val safeScale = scale.coerceAtLeast(0.001f)
        val target = when {
            safeScale < 0.75f -> 1.0f
            safeScale < 1.25f -> 1.25f
            safeScale < 2f -> 1.5f
            safeScale < 3f -> 1.75f
            else -> safeScale
        }
        return bucketRenderScale(target)
    }

    private fun prioritizeHighQualityTiles(tileRects: List<RectF>, visibleRect: RectF): List<RectF> {
        val centerX = visibleRect.centerX()
        val centerY = visibleRect.centerY()
        return tileRects.sortedBy { tileRect ->
            val dx = tileRect.centerX() - centerX
            val dy = tileRect.centerY() - centerY
            dx * dx + dy * dy
        }
    }

    private fun logPdfDrawDecisionIfNeeded(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        renderScaleBucket: Float,
        stableRenderScale: Float,
        viewportGeneration: Long,
        isInteracting: Boolean,
        isFastScrolling: Boolean,
        preferLowQualityPdf: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
        preferWholePagePdfFallback: Boolean,
        allowHighQualityRequestsForPage: Boolean,
        visibleRect: RectF,
        tileCount: Int,
    ) {
        if (!BuildConfig.DEBUG) {
            return
        }
        val pageKey = "$noteId|$sourcePath|$sourcePageIndex"
        val highRequestMode = if (preferWholePagePdfFallback) {
            "disabled"
        } else if (allowHighQualityRequestsForPage && !isInteracting && !isFastScrolling && !preferLowQualityPdf && !pdfZoomingOutActive) {
            "request-top-tile"
        } else {
            "peek-only"
        }
        val fallbackMode = when {
            pdfZoomingOutActive -> if (isFastScrolling) "zoom-out-peek-whole-page" else "zoom-out-request-whole-page"
            preferWholePagePdfFallback -> if (isFastScrolling) "peek-whole-page-only" else "request-whole-page-only"
            isFastScrolling -> "peek-medium-then-low"
            else -> "request-medium-then-low"
        }
        val signature = listOf(
            renderScaleBucket,
            stableRenderScale,
            viewportGeneration,
            isInteracting,
            isFastScrolling,
            preferLowQualityPdf,
            pdfZoomingOutActive,
            viewportScaleUnsettled,
            preferWholePagePdfFallback,
            allowHighQualityRequestsForPage,
            tileCount,
            visibleRect.left.roundToInt(),
            visibleRect.top.roundToInt(),
            visibleRect.right.roundToInt(),
            visibleRect.bottom.roundToInt(),
        ).joinToString("|")
        if (lastPdfDrawDecisionSignatureByPage[pageKey] == signature) {
            return
        }
        lastPdfDrawDecisionSignatureByPage[pageKey] = signature
        Log.d(
            TAG,
            "drawPdfPage noteId=$noteId page=$sourcePageIndex renderScaleBucket=$renderScaleBucket stableRenderScale=$stableRenderScale viewportGeneration=$viewportGeneration isInteracting=$isInteracting isFastScrolling=$isFastScrolling preferLowQualityPdf=$preferLowQualityPdf pdfZoomingOutActive=$pdfZoomingOutActive viewportScaleUnsettled=$viewportScaleUnsettled fallbackMode=$fallbackMode highRequestMode=$highRequestMode tileCount=$tileCount visibleRect=[${visibleRect.left.roundToInt()},${visibleRect.top.roundToInt()},${visibleRect.right.roundToInt()},${visibleRect.bottom.roundToInt()}]"
        )
    }

    private fun shouldPreferWholePagePdfFallback(
        isInteracting: Boolean,
        isFastScrolling: Boolean,
        preferLowQualityPdf: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
    ): Boolean {
        return isInteracting || isFastScrolling || preferLowQualityPdf || pdfZoomingOutActive || viewportScaleUnsettled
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
