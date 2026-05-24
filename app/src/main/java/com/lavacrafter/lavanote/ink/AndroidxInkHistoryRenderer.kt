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


import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasSurfaceModel
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.resolveCanvasSurfaceModel
import kotlin.math.ceil
import kotlin.math.floor

data class InkHistoryRenderState(
    val drawingData: DrawingData?,
    val hiddenStrokeIds: Set<Int>,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size? = null,
    val pageLayout: PageLayout?,
    val pageGapPx: Float,
    val viewportTransform: CanvasViewportTransform,
    val renderScaleBucket: Float? = null,
    val viewportRect: RectF?,
    val isInteracting: Boolean = false,
    val contentRevision: Long,
    val noteId: Long? = null,
    val pageContents: List<PageContentData> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
    val noteContentFileStore: NoteContentFileStore? = null,
    val pageBackgroundRenderer: PageBackgroundRenderer,
    val preferLowQualityPdf: Boolean = false,
    val renderImageObjects: Boolean = true,
    val renderPageBackgrounds: Boolean = true,
) {
    val pageContentsByPageIndex: Map<Int, PageContentData> by lazy(LazyThreadSafetyMode.NONE) {
        pageContents.associateBy(PageContentData::pageIndex)
    }

    val surfaceModel: CanvasSurfaceModel? by lazy(LazyThreadSafetyMode.NONE) {
        resolveCanvasSurfaceModel(
            canvasConfig = canvasConfig,
            pageLayout = pageLayout,
            contentBounds = null,
            canvasDimensions = canvasDimensions,
        )
    }
}

interface InkHistoryRenderer {
    fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)? = null
    )

    fun prefetch(state: InkHistoryRenderState) {
    }

    fun clearCache() {
    }
}

@OptIn(ExperimentalInkCustomBrushApi::class)
class AndroidxInkHistoryRenderer : InkHistoryRenderer {
    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val identityMatrix = Matrix()
    private val imageObjectRenderer = ImageObjectRenderer()

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ) {
        val drawingData = state.drawingData ?: return
        val pageLayout = state.pageLayout
        val visibleRect = state.viewportRect
        var renderedStrokeCount = 0
        var skippedHiddenStrokeCount = 0
        var skippedViewportStrokeCount = 0
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()

        canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)

            if (state.surfaceModel is CanvasSurfaceModel.Infinite) {
                renderInfinite(canvas, state, drawingData, visibleRect, strokeDrawer)
                return
            }

            if (pageLayout != null) {
                val readLock = drawingData.lock.readLock()
                readLock.lock()
                try {
                    pageLayout.orderedPageSpecs().forEach pageLoop@{ pageSpec ->
                        val paperRectDocument = RectF(0f, pageSpec.topPx, pageSpec.widthPx, pageSpec.bottomPx)

                        // viewportRect is already in document space.
                        if (visibleRect != null) {
                            val expandedVisibleRect = RectF(visibleRect).apply {
                                left -= 500f
                                top -= 500f
                                right += 500f
                                bottom += 500f
                            }
                            if (!intersects(paperRectDocument, expandedVisibleRect)) {
                                return@pageLoop
                            }
                        }

                        val pageSaveCount = canvas.save()
                        try {
                            if (state.renderPageBackgrounds) {
                                state.pageBackgroundRenderer.renderPage(
                                    canvas = canvas,
                                    pageIndex = pageSpec.index,
                                    pageRect = paperRectDocument,
                                    viewportRect = visibleRect,
                                    state = state
                                )
                            }
                            canvas.clipRect(paperRectDocument)

                            if (state.renderImageObjects) {
                                imageObjectRenderer.renderPageImages(
                                    canvas = canvas,
                                    pageIndex = pageSpec.index,
                                    pageTopPx = pageSpec.topPx,
                                    viewportRect = visibleRect,
                                    state = state,
                                )
                            }

                            val pageStrokeViewport = visibleRect?.let { visible ->
                                RectF(visible).apply { intersect(paperRectDocument) }
                            }
                            val pageStrokes = drawingData.strokesInPage(pageSpec.index, pageStrokeViewport)
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = stroke.bounds
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                    } else {
                                        drawStroke(canvas, stroke)
                                    }
                                    renderedStrokeCount += 1
                                }
                            }
                        } finally {
                            canvas.restoreToCount(pageSaveCount)
                        }
                    }
                } finally {
                    readLock.unlock()
                }
            } else {
                val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions
                if (dimensions != null) {
                    val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())

                    val pageSaveCount = canvas.save()
                    try {
                        if (state.renderPageBackgrounds) {
                            state.pageBackgroundRenderer.renderPage(
                                canvas = canvas,
                                pageIndex = 0,
                                pageRect = paperRect,
                                viewportRect = visibleRect,
                                state = state
                            )
                        }
                        canvas.clipRect(paperRect)

                        if (state.renderImageObjects) {
                            imageObjectRenderer.renderPageImages(
                                canvas = canvas,
                                pageIndex = 0,
                                pageTopPx = 0f,
                                viewportRect = visibleRect,
                                state = state,
                            )
                        }

                        val readLock = drawingData.lock.readLock()
                        readLock.lock()
                        try {
                            val pageStrokeViewport = visibleRect?.let { visible ->
                                RectF(visible).apply { intersect(paperRect) }
                            }
                            val pageStrokes = drawingData.strokesInPage(0, pageStrokeViewport)
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = stroke.bounds
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                    } else {
                                        drawStroke(canvas, stroke)
                                    }
                                    renderedStrokeCount += 1
                                }
                            }
                        } finally {
                            readLock.unlock()
                        }
                    } finally {
                        canvas.restoreToCount(pageSaveCount)
                    }
                }
            }
        } finally {
            canvas.restore()
        }
    }

    override fun clearCache() {
        imageObjectRenderer.clearCache()
    }

    private fun renderInfinite(
        canvas: Canvas,
        state: InkHistoryRenderState,
        drawingData: DrawingData,
        visibleRect: RectF?,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        drawInfiniteBackgroundGrid(canvas, visibleRect, state)

        if (state.renderImageObjects) {
            val noteId = state.noteId
            if (noteId != null) {
                state.imageObjects.forEach { imageObject ->
                    val bounds = imageObject.documentBounds(pageTopPx = 0f)
                    if (visibleRect == null || intersects(bounds, visibleRect)) {
                        imageObjectRenderer.renderImage(
                            canvas = canvas,
                            imageObject = imageObject,
                            noteId = noteId,
                            fileStore = state.noteContentFileStore,
                            pageTopPx = 0f,
                            scale = state.viewportTransform.scale,
                        )
                    }
                }
            }
        }

        val readLock = drawingData.lock.readLock()
        readLock.lock()
        try {
            drawingData.visibleStrokes(visibleRect).forEach strokeLoop@{ stroke ->
                if (stroke.id in state.hiddenStrokeIds) {
                    return@strokeLoop
                }
                val bounds = stroke.bounds
                if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                    return@strokeLoop
                }
                if (strokeDrawer != null) {
                    strokeDrawer.invoke(stroke.inkStroke)
                } else {
                    drawStroke(canvas, stroke)
                }
            }
        } finally {
            readLock.unlock()
        }
    }

    private fun drawInfiniteBackgroundGrid(
        canvas: Canvas,
        visibleRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val rect = visibleRect ?: return
        val minorStepPx = (state.surfaceModel as? CanvasSurfaceModel.Infinite)?.gridSizePx ?: 48f
        val majorStepPx = minorStepPx * 5f
        val majorPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.argb(28, 70, 70, 70)
            strokeWidth = 1f
        }
        val minorPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.argb(14, 70, 70, 70)
            strokeWidth = 1f
        }
        val startX = floor(rect.left / minorStepPx).toInt()
        val endX = ceil(rect.right / minorStepPx).toInt()
        val startY = floor(rect.top / minorStepPx).toInt()
        val endY = ceil(rect.bottom / minorStepPx).toInt()

        for (index in startX..endX) {
            val x = index * minorStepPx
            val paint = if (index % (majorStepPx / minorStepPx).toInt() == 0) majorPaint else minorPaint
            canvas.drawLine(x, rect.top, x, rect.bottom, paint)
        }
        for (index in startY..endY) {
            val y = index * minorStepPx
            val paint = if (index % (majorStepPx / minorStepPx).toInt() == 0) majorPaint else minorPaint
            canvas.drawLine(rect.left, y, rect.right, y, paint)
        }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        try {
            // Canvas is already transformed to document space, so use identity matrix
            // textureAnimationProgress=0f means no animation
            strokeRenderer.draw(canvas, stroke.inkStroke, identityMatrix, 0f)
        } catch (e: RuntimeException) {
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; skipping stroke",
                e
            )
        }
    }
}
