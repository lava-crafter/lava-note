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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PageBackgroundRenderer(context: Context) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val VISIBILITY_MARGIN_FRACTION: Float = 0.75f
    }

    private val applicationContext: Context = context.applicationContext
    private val density: Float = context.resources.displayMetrics.density

    val cacheRevision: Long
        get() = PdfRenderCoordinator.shared(applicationContext)?.snapshotRevision ?: 0L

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
        val nativeWidth = if (pageContent.sourcePageWidth > 0f) pageContent.sourcePageWidth else 595f
        val nativeHeight = if (pageContent.sourcePageHeight > 0f) pageContent.sourcePageHeight else 842f
        val effectiveScale = scaleBucket * density
        val renderScale = max(2.0f, scaleBucket)

        // Increase threshold to 3.0 for better stability in common zoom ranges
        if (effectiveScale <= 3.0f * density) {
            // Whole page rendering
            val request = PdfRenderRequest(
                identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
                sourceFile = sourceFile,
                widthPx = (nativeWidth * renderScale).roundToInt().coerceAtLeast(1),
                heightPx = (nativeHeight * renderScale).roundToInt().coerceAtLeast(1),
                quality = if (isInteracting) PdfRenderQuality.LOW else PdfRenderQuality.HIGH,
                scaleBucket = renderScale,
                visible = true,
                nearVisible = true,
                isWholePage = true,
                offsetX = 0,
                offsetY = 0,
                nativeWidthPoints = nativeWidth.roundToInt(),
                nativeHeightPoints = nativeHeight.roundToInt(),
                fullWidthPx = (nativeWidth * renderScale).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * renderScale).roundToInt().coerceAtLeast(1),
            )

            val snapshot = coordinator.requestSnapshot(request)
            val resolvedSnapshot = snapshot ?: coordinator.peekSnapshot(request)
            val bitmap = resolvedSnapshot?.bitmap ?: return

            val intersection = if (viewportRect != null) {
                RectF(pageRect).apply { intersect(viewportRect) }
            } else {
                RectF(pageRect)
            }

            if (intersection.width() <= 0f || intersection.height() <= 0f) return

            val actualScaleX = bitmap.width / pageRect.width()
            val actualScaleY = bitmap.height / pageRect.height()

            val srcRect = Rect(
                ((intersection.left - pageRect.left) * actualScaleX).roundToInt(),
                ((intersection.top - pageRect.top) * actualScaleY).roundToInt(),
                ((intersection.right - pageRect.left) * actualScaleX).roundToInt(),
                ((intersection.bottom - pageRect.top) * actualScaleY).roundToInt(),
            )

            canvas.drawBitmap(bitmap, srcRect, intersection, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            // Viewport rendering for extreme zoom (> 3.0)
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
                widthPx = (widthPoints * renderScale).roundToInt().coerceAtLeast(1),
                heightPx = (heightPoints * renderScale).roundToInt().coerceAtLeast(1),
                quality = quality,
                scaleBucket = renderScale,
                visible = true,
                nearVisible = true,
                isWholePage = false,
                offsetX = (offsetX * renderScale).roundToInt(),
                offsetY = (offsetY * renderScale).roundToInt(),
                nativeWidthPoints = widthPoints.roundToInt(),
                nativeHeightPoints = heightPoints.roundToInt(),
                fullWidthPx = (nativeWidth * renderScale).roundToInt().coerceAtLeast(1),
                fullHeightPx = (nativeHeight * renderScale).roundToInt().coerceAtLeast(1),
            )

            val snapshot = coordinator.requestSnapshot(request)
            val resolvedSnapshot = snapshot ?: coordinator.peekSnapshot(request)
            val bitmap = resolvedSnapshot?.bitmap ?: return

            if (resolvedSnapshot.cacheKey.isWholePage) {
                // Simplified fallback: just draw the intersecting part of the whole page
                val intersection = if (viewportRect != null) {
                    RectF(pageRect).apply { intersect(viewportRect) }
                } else {
                    RectF(pageRect)
                }

                if (intersection.width() <= 0f || intersection.height() <= 0f) return

                val srcRect = Rect(
                    ((intersection.left - pageRect.left) * effectiveScale).roundToInt(),
                    ((intersection.top - pageRect.top) * effectiveScale).roundToInt(),
                    ((intersection.right - pageRect.left) * effectiveScale).roundToInt(),
                    ((intersection.bottom - pageRect.top) * effectiveScale).roundToInt(),
                )
                canvas.drawBitmap(bitmap, srcRect, intersection, Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                // Exact viewport snapshot, but offset is quantized in cache
                val exactOffsetX = (visiblePageRect.left - pageRect.left).coerceIn(0f, nativeWidth) * renderScale
                val exactOffsetY = (visiblePageRect.top - pageRect.top).coerceIn(0f, nativeHeight) * renderScale
                val qOffsetX = resolvedSnapshot.cacheKey.offsetX
                val qOffsetY = resolvedSnapshot.cacheKey.offsetY
                
                val srcRect = Rect(
                    (exactOffsetX - qOffsetX).roundToInt(),
                    (exactOffsetY - qOffsetY).roundToInt(),
                    ((exactOffsetX - qOffsetX) + visiblePageRect.width() * renderScale).roundToInt(),
                    ((exactOffsetY - qOffsetY) + visiblePageRect.height() * renderScale).roundToInt(),
                )
                canvas.drawBitmap(bitmap, srcRect, visiblePageRect, Paint(Paint.FILTER_BITMAP_FLAG))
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
