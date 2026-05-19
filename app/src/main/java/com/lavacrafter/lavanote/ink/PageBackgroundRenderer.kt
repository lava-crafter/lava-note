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
import android.os.SystemClock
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
        private const val ENABLE_PDF_RENDER_LOGS: Boolean = true
        private const val RENDER_SCALE_STEP: Float = 0.25f
        private const val LOW_QUALITY_WHOLE_PAGE_SCALE: Float = 0.5f
        private const val HIGH_QUALITY_PREFETCH_PAGE_FRACTION: Float = 0.5f
        private const val MEDIUM_QUALITY_PREFETCH_PAGE_RADIUS: Float = 1.5f
        private const val LOW_QUALITY_PREFETCH_RADIUS: Int = 3
        private const val MAX_TILE_RENDER_DIMENSION: Int = 4096
    }

    private val applicationContext: Context = context.applicationContext
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var lastRenderLogUptimeMs: Long = 0L
    private var renderLogFrame: Long = 0L
    private var lastPrefetchSignature: String? = null
    private var lastStableHighSignature: String? = null
    private var lastStableHighOverlays: List<Pair<RectF, com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot>> = emptyList()

    val cacheRevision: Long
        get() = PdfRenderCoordinator.shared(applicationContext)?.snapshotRevision ?: 0L

    fun renderPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val pageContent = state.pageContentsByPageIndex[pageIndex]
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

        val shouldPrefetch = !state.isInteracting && !state.preferLowQualityPdf && viewportRect != null && pageRect.containsViewportCenter(viewportRect)
        if (shouldPrefetch) {
            prefetchPdfAroundViewport(
                state = state,
                coordinator = coordinator,
                noteId = noteId,
                centerPageIndex = pageIndex,
                scaleBucket = renderRequest.scaleBucket,
            )
        }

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
            preferLowQualityPdf = state.preferLowQualityPdf,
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
        preferLowQualityPdf: Boolean,
    ) {
        val lowQualityRequest = buildLowQualityWholePageRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            pageRect = pageRect,
        )
        val allowHighRender = !isInteracting && !preferLowQualityPdf
        val pageIdentity = PdfPageIdentity(
            noteId = noteId,
            sourcePath = sourcePath,
            pageIndex = sourcePageIndex,
        )
        val renderSignature = buildString {
            append(noteId)
            append(':')
            append(sourcePageIndex)
            append(':')
            append(scaleBucket.toBits())
        }
        val shouldLockHigh = !isInteracting && !preferLowQualityPdf && lastStableHighSignature == renderSignature && lastStableHighOverlays.isNotEmpty()

        if (preferLowQualityPdf) {
            val lowQualitySnapshot = snapshotForRequest(coordinator, lowQualityRequest, allowRender = !isInteracting)
            if (lowQualitySnapshot != null) {
                drawTileBitmap(
                    canvas = canvas,
                    snapshot = lowQualitySnapshot,
                    pageRect = pageRect,
                    destinationRect = visibleRect,
                )
            }
            return
        }

        val highOverlays = ArrayList<Pair<RectF, com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot>>()
        val highTileRects = visibleRectTiles(visibleRect, resolvedHighQualityRenderScale(scaleBucket))
        highTileRects.forEach { tileRect ->
            val request = buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                scaleBucket = scaleBucket,
                quality = PdfRenderQuality.HIGH,
            ) ?: return@forEach
            val resolvedSnapshot = if (shouldLockHigh) {
                coordinator.peekSnapshot(request)
            } else {
                snapshotForRequest(coordinator, request, allowHighRender)
            }
                ?: return@forEach
            highOverlays += RectF(tileRect) to resolvedSnapshot
        }

        val effectiveHighOverlays = when {
            highOverlays.isNotEmpty() -> {
                lastStableHighSignature = renderSignature
                lastStableHighOverlays = highOverlays.map { (destinationRect, snapshot) -> RectF(destinationRect) to snapshot }
                highOverlays
            }
            shouldLockHigh -> {
                lastStableHighOverlays
            }
            else -> emptyList()
        }

        val highCoveredRects = effectiveHighOverlays.map { (destinationRect, _) -> destinationRect }
        val mediumOverlays = ArrayList<Pair<RectF, com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot>>()
        val mediumTileRects = visibleRectTiles(visibleRect, resolvedMediumQualityRenderScale(scaleBucket))
        mediumTileRects.forEach { tileRect ->
            val request = buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                scaleBucket = scaleBucket,
                quality = PdfRenderQuality.MEDIUM,
            ) ?: return@forEach
            val resolvedSnapshot = coordinator.peekSnapshot(request) ?: return@forEach
            val uncoveredRects = subtractCoveredRects(RectF(tileRect), highCoveredRects)
            uncoveredRects.forEach { uncoveredRect ->
                mediumOverlays += uncoveredRect to resolvedSnapshot
            }
        }

        val lowQualitySnapshot = coordinator.peekSnapshot(lowQualityRequest)
        var lowCoveredRects: List<RectF> = emptyList()
        if (lowQualitySnapshot != null) {
            val uncoveredRects = subtractCoveredRects(
                baseRect = visibleRect,
                coveredRects = highCoveredRects + mediumOverlays.map { (destinationRect, _) -> destinationRect }
            )
            lowCoveredRects = uncoveredRects
            uncoveredRects.forEach { uncoveredRect ->
                drawTileBitmap(
                    canvas = canvas,
                    snapshot = lowQualitySnapshot,
                    pageRect = pageRect,
                    destinationRect = uncoveredRect,
                )
            }
        }

        mediumOverlays.forEach { (destinationRect, snapshot) ->
            drawTileBitmap(
                canvas = canvas,
                snapshot = snapshot,
                pageRect = pageRect,
                destinationRect = destinationRect,
            )
        }

        effectiveHighOverlays.forEach { (destinationRect, snapshot) ->
            drawTileBitmap(
                canvas = canvas,
                snapshot = snapshot,
                pageRect = pageRect,
                destinationRect = destinationRect,
            )
        }

        if (BuildConfig.DEBUG && ENABLE_PDF_RENDER_LOGS) {
            val now = SystemClock.uptimeMillis()
            if (now - lastRenderLogUptimeMs >= 200L) {
                lastRenderLogUptimeMs = now
                renderLogFrame += 1
                val mediumCoveredRects = mediumOverlays.map { (destinationRect, _) -> destinationRect }
                val blankRects = subtractCoveredRects(
                    baseRect = visibleRect,
                    coveredRects = highCoveredRects + mediumCoveredRects + lowCoveredRects
                )
                Log.d(
                    TAG,
                    "pdfRender frame=$renderLogFrame noteId=$noteId page=$sourcePageIndex scale=$scaleBucket " +
                        "interacting=$isInteracting preferLow=$preferLowQualityPdf highCached=${coordinator.hasCachedSnapshot(pageIdentity, PdfRenderQuality.HIGH)} " +
                        "highTiles=${highOverlays.size} stickyHigh=${effectiveHighOverlays.size - highOverlays.size} medTiles=${mediumOverlays.size} lowTiles=${lowCoveredRects.size} blankRects=${blankRects.size} lockHigh=$shouldLockHigh " +
                        "visible=${visibleRect.width().roundToInt()}x${visibleRect.height().roundToInt()}"
                )
            }
        }
    }

    private fun snapshotForRequest(
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
        allowRender: Boolean,
    ): com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot? {
        return if (allowRender) {
            coordinator.requestSnapshot(request) ?: coordinator.peekSnapshot(request)
        } else {
            coordinator.peekSnapshot(request)
        }
    }

    private fun prefetchPdfAroundViewport(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        centerPageIndex: Int,
        scaleBucket: Float,
    ) {
        val pageLayout = state.pageLayout ?: return
        val viewportRect = state.viewportRect ?: return
        val prefetchSignature = buildString {
            append(noteId)
            append(':')
            append(centerPageIndex)
            append(':')
            append(scaleBucket.toBits())
            append(':')
            append(viewportRect.left.roundToInt())
            append(',')
            append(viewportRect.top.roundToInt())
            append(',')
            append(viewportRect.right.roundToInt())
            append(',')
            append(viewportRect.bottom.roundToInt())
        }
        if (prefetchSignature == lastPrefetchSignature) {
            return
        }
        lastPrefetchSignature = prefetchSignature
        val startPage = (centerPageIndex - LOW_QUALITY_PREFETCH_RADIUS).coerceAtLeast(0)
        val endPage = min(centerPageIndex + LOW_QUALITY_PREFETCH_RADIUS, pageLayout.pageCount - 1)
        for (pageIndex in startPage..endPage) {
            val pageContent = state.pageContentsByPageIndex[pageIndex]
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
            val verticalDistance = verticalDistance(pageRect, viewportRect)
            val isCenterPage = pageIndex == centerPageIndex
            val highDistancePx = pageSpec.heightPx * HIGH_QUALITY_PREFETCH_PAGE_FRACTION
            val mediumDistancePx = pageSpec.heightPx * MEDIUM_QUALITY_PREFETCH_PAGE_RADIUS
            when {
                isCenterPage && verticalDistance <= highDistancePx -> {
                    val expandedViewport = RectF(viewportRect).apply {
                        top -= highDistancePx
                        bottom += highDistancePx
                        left = pageRect.left
                        right = pageRect.right
                    }
                    val prefetchRect = RectF(pageRect).apply { intersect(expandedViewport) }
                    prefetchPdfTiles(
                        coordinator = coordinator,
                        noteId = noteId,
                        sourcePath = sourcePath,
                        sourceFile = sourceFile,
                        sourcePageIndex = pageContent.sourcePageIndex,
                        pageRect = pageRect,
                        targetRect = prefetchRect,
                        scaleBucket = scaleBucket,
                        quality = PdfRenderQuality.HIGH,
                    )
                }
                verticalDistance <= mediumDistancePx -> {
                    val expandedViewport = RectF(viewportRect).apply {
                        top -= mediumDistancePx
                        bottom += mediumDistancePx
                        left = pageRect.left
                        right = pageRect.right
                    }
                    val prefetchRect = RectF(pageRect).apply { intersect(expandedViewport) }
                    prefetchPdfTiles(
                        coordinator = coordinator,
                        noteId = noteId,
                        sourcePath = sourcePath,
                        sourceFile = sourceFile,
                        sourcePageIndex = pageContent.sourcePageIndex,
                        pageRect = pageRect,
                        targetRect = prefetchRect,
                        scaleBucket = scaleBucket,
                        quality = PdfRenderQuality.MEDIUM,
                    )
                }
                else -> {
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
        }
    }

    private fun prefetchPdfTiles(
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        targetRect: RectF,
        scaleBucket: Float,
        quality: PdfRenderQuality,
    ) {
        if (targetRect.width() <= 0f || targetRect.height() <= 0f) {
            return
        }
        val tileScale = when (quality) {
            PdfRenderQuality.HIGH -> scaleBucket
            PdfRenderQuality.MEDIUM -> resolvedMediumQualityRenderScale(scaleBucket)
            PdfRenderQuality.LOW -> LOW_QUALITY_WHOLE_PAGE_SCALE
        }
        visibleRectTiles(targetRect, tileScale).forEach { tileRect ->
            val request = buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                scaleBucket = scaleBucket,
                quality = quality,
            ) ?: return@forEach
            coordinator.prefetch(request)
        }
    }

    private fun verticalDistance(first: RectF, second: RectF): Float {
        return when {
            first.bottom < second.top -> second.top - first.bottom
            first.top > second.bottom -> first.top - second.bottom
            else -> 0f
        }
    }

    private fun subtractCoveredRects(
        baseRect: RectF,
        coveredRects: List<RectF>,
    ): List<RectF> {
        if (coveredRects.isEmpty()) {
            return listOf(RectF(baseRect))
        }
        var remaining = mutableListOf(RectF(baseRect))
        for (coveredRect in coveredRects) {
            val next = ArrayList<RectF>()
            for (candidate in remaining) {
                val intersection = RectF(candidate)
                if (!intersection.intersect(coveredRect)) {
                    next += candidate
                    continue
                }
                if (intersection.top > candidate.top) {
                    next += RectF(candidate.left, candidate.top, candidate.right, intersection.top)
                }
                if (intersection.bottom < candidate.bottom) {
                    next += RectF(candidate.left, intersection.bottom, candidate.right, candidate.bottom)
                }
                if (intersection.left > candidate.left) {
                    next += RectF(candidate.left, intersection.top, intersection.left, intersection.bottom)
                }
                if (intersection.right < candidate.right) {
                    next += RectF(intersection.right, intersection.top, candidate.right, intersection.bottom)
                }
            }
            remaining = next.filterTo(mutableListOf()) { it.width() > 0f && it.height() > 0f }
            if (remaining.isEmpty()) {
                return emptyList()
            }
        }
        return remaining
    }

    private fun visibleRectForPage(pageRect: RectF, viewportRect: RectF?): RectF? {
        val visibleRect = if (viewportRect != null) {
            RectF(pageRect).apply { intersect(viewportRect) }
        } else {
            RectF(pageRect)
        }
        return visibleRect.takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun RectF.containsViewportCenter(viewportRect: RectF): Boolean {
        val centerY = viewportRect.centerY()
        return centerY >= top && centerY <= bottom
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
        quality: PdfRenderQuality = PdfRenderQuality.HIGH,
    ): PdfRenderRequest? {
        val renderScale = when (quality) {
            PdfRenderQuality.HIGH -> resolvedHighQualityRenderScale(scaleBucket)
            PdfRenderQuality.MEDIUM -> resolvedMediumQualityRenderScale(scaleBucket)
            PdfRenderQuality.LOW -> LOW_QUALITY_WHOLE_PAGE_SCALE
        }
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
            quality = quality,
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

    private fun resolvedHighQualityRenderScale(scale: Float): Float {
        val safeScale = scale.coerceAtLeast(0.001f)
        val minimumScale = when {
            safeScale >= 3f -> 2f
            safeScale >= 2f -> 1.75f
            else -> 1.5f
        }
        return bucketRenderScale(max(minimumScale, safeScale))
    }

    private fun resolvedMediumQualityRenderScale(scale: Float): Float {
        val safeScale = scale.coerceAtLeast(0.001f)
        return bucketRenderScale(max(1f, min(safeScale, 1.25f)))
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
