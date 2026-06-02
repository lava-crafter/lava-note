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
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace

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
    val scrollVelocityY: Float = 0f,
    val scrollDirection: ScrollDirection = ScrollDirection.None,
    val isFastScrolling: Boolean = false,
    val stableRenderScale: Float = viewportTransform.safeScale,
    val viewportGeneration: Long = 0L,
    val contentRevision: Long,
    val noteId: Long? = null,
    val pageContents: List<PageContentData> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
    val noteContentFileStore: NoteContentFileStore? = null,
    val pageBackgroundRenderer: PageBackgroundRenderer,
    val pdfZoomingOutActive: Boolean = false,
    val viewportScaleUnsettled: Boolean = false,
    val pdfHighQualityAllowedPages: Set<Int> = emptySet(),
    val preferLowQualityPdf: Boolean = false,
    val renderImageObjects: Boolean = true,
    val renderPageBackgrounds: Boolean = true,
    val deferCacheMisses: Boolean = false,
    val onCacheMissDeferred: (() -> Unit)? = null,
    val onRenderedStrokeIds: ((Set<Int>) -> Unit)? = null,
) {
    val pageContentsByPageIndex: Map<Int, PageContentData> by lazy(LazyThreadSafetyMode.NONE) {
        pageContents.associateBy(PageContentData::pageIndex)
    }
}

enum class ScrollDirection {
    Up,
    Down,
    None,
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

    fun trimMemory(level: Int) {
    }
}

@OptIn(ExperimentalInkCustomBrushApi::class)
class AndroidxInkHistoryRenderer : InkHistoryRenderer {
    private val strokeRenderer = CanvasStrokeRenderer.create()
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
        val renderedStrokeIds = linkedSetOf<Int>()
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()

        canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)

            if (pageLayout != null) {
                val expandedVisibleRect = visibleRect?.let { visible ->
                    RectF(visible).apply {
                        left -= 500f
                        top -= 500f
                        right += 500f
                        bottom += 500f
                    }
                }
                val pageSpecsToRender = if (expandedVisibleRect != null) {
                    pageLayout.visiblePageSpecs(expandedVisibleRect)
                } else {
                    pageLayout.orderedPageSpecs()
                }
                val readLock = drawingData.lock.readLock()
                readLock.lock()
                try {
                    pageSpecsToRender.forEach pageLoop@{ pageSpec ->
                        val paperRectDocument = pageLayout.pageRect(pageSpec)

                        // viewportRect is already in document space.
                        if (expandedVisibleRect != null) {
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
                                    val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, paperRectDocument)
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    val rendered = if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                        true
                                    } else {
                                        drawStroke(canvas, stroke, paperRectDocument, documentToScreenMatrix)
                                    }
                                    if (rendered) {
                                        renderedStrokeIds += stroke.id
                                        renderedStrokeCount += 1
                                    }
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
                                    val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, paperRect)
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    val rendered = if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                        true
                                    } else {
                                        drawStroke(canvas, stroke, paperRect, documentToScreenMatrix)
                                    }
                                    if (rendered) {
                                        renderedStrokeIds += stroke.id
                                        renderedStrokeCount += 1
                                    }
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
        if (renderedStrokeIds.isNotEmpty()) {
            state.onRenderedStrokeIds?.invoke(renderedStrokeIds)
        }
    }

    override fun clearCache() {
        imageObjectRenderer.clearCache()
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun drawStroke(
        canvas: Canvas,
        stroke: Stroke,
        pageRect: RectF,
        documentToScreenMatrix: Matrix,
    ): Boolean {
        val strokeToScreenTransform = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, documentToScreenMatrix)
            ?: return false
        val saveCount = canvas.save()
        try {
            if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                canvas.translate(pageRect.left, pageRect.top)
            }
            // Canvas is already transformed; this tells Ink the real screen scale for sampling.
            // textureAnimationProgress=0f means no animation
            strokeRenderer.draw(canvas, stroke.inkStroke, strokeToScreenTransform, 0f)
            return true
        } catch (e: RuntimeException) {
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; skipping stroke",
                e
            )
            return false
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }
}
