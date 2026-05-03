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
        val nativeWidth = pageContent.sourcePageWidth.coerceAtLeast(1f)
        val nativeHeight = pageContent.sourcePageHeight.coerceAtLeast(1f)

        if (scaleBucket <= 1.0f) {
            // Whole page rendering for zoom <= 1
            val request = PdfRenderRequest(
                identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                sourceFile = sourceFile,
                widthPx = (nativeWidth * scaleBucket).roundToInt().coerceAtLeast(1),
                heightPx = (nativeHeight * scaleBucket).roundToInt().coerceAtLeast(1),
                quality = if (isInteracting) PdfRenderQuality.LOW else PdfRenderQuality.HIGH,
                scaleBucket = scaleBucket,
                visible = true,
                nearVisible = true,
                offsetX = 0,
                offsetY = 0,
                nativeWidthPoints = nativeWidth.roundToInt(),
                nativeHeightPoints = nativeHeight.roundToInt(),
                fullWidthPx = (nativeWidth * scaleBucket).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * scaleBucket).roundToInt().coerceAtLeast(1),
            )

            val snapshot = coordinator.requestSnapshot(request)
            val resolvedSnapshot = snapshot ?: coordinator.peekSnapshot(request)
            val bitmap = resolvedSnapshot?.bitmap ?: return

            // Use the fallback's actual coordinates if it's not the exact match
            if (resolvedSnapshot.cacheKey.offsetX == 0 && resolvedSnapshot.cacheKey.offsetY == 0) {
                canvas.drawBitmap(bitmap, null, pageRect, Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                // This case is unlikely for whole-page request unless peekSnapshot returned something weird
                val srcRect = android.graphics.Rect(
                    resolvedSnapshot.cacheKey.offsetX,
                    resolvedSnapshot.cacheKey.offsetY,
                    resolvedSnapshot.cacheKey.offsetX + resolvedSnapshot.renderWidthPx,
                    resolvedSnapshot.cacheKey.offsetY + resolvedSnapshot.renderHeightPx
                )
                canvas.drawBitmap(bitmap, srcRect, pageRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        } else {
            // Viewport rendering for zoom > 1
            val visiblePageRect = if (viewportRect != null) {
                val intersection = RectF(pageRect)
                intersection.intersect(viewportRect)
                intersection
            } else {
                pageRect
            }

            if (visiblePageRect.width() <= 0f || visiblePageRect.height() <= 0f) return

            val offsetX = (visiblePageRect.left - pageRect.left).coerceIn(0f, nativeWidth)
            val offsetY = (visiblePageRect.top - pageRect.top).coerceIn(0f, nativeHeight)
            val widthPoints = (visiblePageRect.width()).coerceAtMost(nativeWidth - offsetX)
            val heightPoints = (visiblePageRect.height()).coerceAtMost(nativeHeight - offsetY)

            val quality = if (isInteracting) PdfRenderQuality.LOW else PdfRenderQuality.HIGH

            val request = PdfRenderRequest(
                identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                sourceFile = sourceFile,
                widthPx = (widthPoints * scaleBucket).roundToInt().coerceAtLeast(1),
                heightPx = (heightPoints * scaleBucket).roundToInt().coerceAtLeast(1),
                quality = quality,
                scaleBucket = scaleBucket,
                visible = true,
                nearVisible = true,
                offsetX = offsetX.roundToInt(),
                offsetY = offsetY.roundToInt(),
                nativeWidthPoints = widthPoints.roundToInt(),
                nativeHeightPoints = heightPoints.roundToInt(),
                fullWidthPx = (nativeWidth * scaleBucket).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * scaleBucket).roundToInt().coerceAtLeast(1),
            )

            val snapshot = coordinator.requestSnapshot(request)
            val resolvedSnapshot = snapshot ?: coordinator.peekSnapshot(request)
            val bitmap = resolvedSnapshot?.bitmap ?: return

            if (resolvedSnapshot.cacheKey.offsetX == 0 && resolvedSnapshot.cacheKey.offsetY == 0) {
                // Fallback to whole-page snapshot: calculate src rect based on current viewport
                val fallbackScale = resolvedSnapshot.cacheKey.scaleBucket
                val srcLeft = (offsetX * fallbackScale).roundToInt()
                val srcTop = (offsetY * fallbackScale).roundToInt()
                val srcRight = ((offsetX + widthPoints) * fallbackScale).roundToInt()
                val srcBottom = ((offsetY + heightPoints) * fallbackScale).roundToInt()
                
                val srcRect = android.graphics.Rect(
                    srcLeft.coerceAtLeast(0),
                    srcTop.coerceAtLeast(0),
                    srcRight.coerceAtMost(bitmap.width),
                    srcBottom.coerceAtMost(bitmap.height)
                )
                canvas.drawBitmap(bitmap, srcRect, RectF(visiblePageRect), Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                // Exact or approximate viewport snapshot
                val destRect = RectF(visiblePageRect)
                canvas.drawBitmap(bitmap, null, destRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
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
