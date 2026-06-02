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
                    if (expandedVisibleRect != null && !intersects(paperRectDocument, expandedVisibleRect)) {
                        return@pageLoop
                    }

                    val pageStrokeViewport = visibleRect?.let { visible ->
                        RectF(visible).apply { intersect(paperRectDocument) }
                    }
                    val pageStrokes = drawingData.strokesInPage(pageSpec.index, pageStrokeViewport)
                    val drawableStrokes = ArrayList<Stroke>(pageStrokes.size)
                    pageStrokes.forEach strokeLoop@{ stroke ->
                        if (stroke.id in state.hiddenStrokeIds) {
                            skippedHiddenStrokeCount += 1
                            return@strokeLoop
                        }
                        val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, paperRectDocument)
                        if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                            skippedViewportStrokeCount += 1
                            return@strokeLoop
                        }
                        drawableStrokes += stroke
                    }

                    if (strokeDrawer != null) {
                        drawableStrokes.forEach { stroke ->
                            strokeDrawer.invoke(stroke.inkStroke)
                            renderedStrokeIds += stroke.id
                            renderedStrokeCount += 1
                        }
                        return@pageLoop
                    }

                    renderPageDocumentLayer(
                        canvas = canvas,
                        state = state,
                        pageIndex = pageSpec.index,
                        pageRect = paperRectDocument,
                        pageTopPx = pageSpec.topPx,
                        documentToScreenMatrix = documentToScreenMatrix,
                        strokes = if (visibleRect != null) drawableStrokes.filter { it.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal } else drawableStrokes,
                        renderedStrokeIds = renderedStrokeIds,
                        onStrokeRendered = {
                            renderedStrokeCount += 1
                        }
                    )
                    if (visibleRect != null) {
                        renderPageLocalStrokes(
                            canvas = canvas,
                            state = state,
                            pageRect = paperRectDocument,
                            strokes = drawableStrokes,
                            renderedStrokeIds = renderedStrokeIds,
                            onStrokeRendered = {
                                renderedStrokeCount += 1
                            }
                        )
                    }
                }
            } finally {
                readLock.unlock()
            }
        } else {
            val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions
            if (dimensions != null) {
                val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                val readLock = drawingData.lock.readLock()
                readLock.lock()
                try {
                    val pageStrokeViewport = visibleRect?.let { visible ->
                        RectF(visible).apply { intersect(paperRect) }
                    }
                    val pageStrokes = drawingData.strokesInPage(0, pageStrokeViewport)
                    val drawableStrokes = ArrayList<Stroke>(pageStrokes.size)
                    pageStrokes.forEach strokeLoop@{ stroke ->
                        if (stroke.id in state.hiddenStrokeIds) {
                            skippedHiddenStrokeCount += 1
                            return@strokeLoop
                        }
                        val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, paperRect)
                        if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                            skippedViewportStrokeCount += 1
                            return@strokeLoop
                        }
                        drawableStrokes += stroke
                    }

                    if (strokeDrawer != null) {
                        drawableStrokes.forEach { stroke ->
                            strokeDrawer.invoke(stroke.inkStroke)
                            renderedStrokeIds += stroke.id
                            renderedStrokeCount += 1
                        }
                    } else {
                        renderPageDocumentLayer(
                            canvas = canvas,
                            state = state,
                            pageIndex = 0,
                            pageRect = paperRect,
                            pageTopPx = 0f,
                            documentToScreenMatrix = documentToScreenMatrix,
                            strokes = if (visibleRect != null) drawableStrokes.filter { it.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal } else drawableStrokes,
                            renderedStrokeIds = renderedStrokeIds,
                            onStrokeRendered = {
                                renderedStrokeCount += 1
                            }
                        )
                        if (visibleRect != null) {
                            renderPageLocalStrokes(
                                canvas = canvas,
                                state = state,
                                pageRect = paperRect,
                                strokes = drawableStrokes,
                                renderedStrokeIds = renderedStrokeIds,
                                onStrokeRendered = {
                                    renderedStrokeCount += 1
                                }
                            )
                        }
                    }
                } finally {
                    readLock.unlock()
                }
            }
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

    private fun renderPageDocumentLayer(
        canvas: Canvas,
        state: InkHistoryRenderState,
        pageIndex: Int,
        pageRect: RectF,
        pageTopPx: Float,
        documentToScreenMatrix: Matrix,
        strokes: List<Stroke>,
        renderedStrokeIds: MutableSet<Int>,
        onStrokeRendered: () -> Unit,
    ) {
        val pageSaveCount = canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)
            if (state.renderPageBackgrounds) {
                state.pageBackgroundRenderer.renderPage(
                    canvas = canvas,
                    pageIndex = pageIndex,
                    pageRect = pageRect,
                    viewportRect = state.viewportRect,
                    state = state,
                )
            }
            canvas.clipRect(pageRect)
            if (state.renderImageObjects) {
                imageObjectRenderer.renderPageImages(
                    canvas = canvas,
                    pageIndex = pageIndex,
                    pageTopPx = pageTopPx,
                    viewportRect = state.viewportRect,
                    state = state,
                )
            }
            strokes.forEach { stroke ->
                if (drawStrokeInDocumentSpace(canvas, stroke, pageRect, documentToScreenMatrix)) {
                    renderedStrokeIds += stroke.id
                    onStrokeRendered()
                }
            }
        } finally {
            canvas.restoreToCount(pageSaveCount)
        }
    }

    private fun renderPageLocalStrokes(
        canvas: Canvas,
        state: InkHistoryRenderState,
        pageRect: RectF,
        strokes: List<Stroke>,
        renderedStrokeIds: MutableSet<Int>,
        onStrokeRendered: () -> Unit,
    ) {
        val viewportRect = state.viewportRect ?: return
        val pageLocalStrokes = strokes.filter { it.coordinateSpace == StrokeCoordinateSpace.PageLocal }
        if (pageLocalStrokes.isEmpty()) {
            return
        }
        val visiblePageDocumentRect = RectF(pageRect)
        if (!visiblePageDocumentRect.intersect(viewportRect)) {
            return
        }
        val pageScreenRect = StrokeSpaceHelper.documentRectToScreenRect(
            documentRect = visiblePageDocumentRect,
            viewportRect = viewportRect,
            viewportTransform = state.viewportTransform,
        )
        val pageSaveCount = canvas.save()
        try {
            canvas.clipRect(pageScreenRect)
            pageLocalStrokes.forEach { stroke ->
                if (drawPageLocalStroke(canvas, stroke, pageRect, viewportRect, state.viewportTransform)) {
                    renderedStrokeIds += stroke.id
                    onStrokeRendered()
                }
            }
        } finally {
            canvas.restoreToCount(pageSaveCount)
        }
    }

    private fun drawStrokeInDocumentSpace(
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

    private fun drawPageLocalStroke(
        canvas: Canvas,
        stroke: Stroke,
        pageRect: RectF,
        viewportRect: RectF,
        viewportTransform: CanvasViewportTransform,
    ): Boolean {
        val strokeToScreenTransform = StrokeSpaceHelper.pageLocalToScreenMatrix(
            pageRect = pageRect,
            viewportRect = viewportRect,
            viewportTransform = viewportTransform,
        ) ?: return false
        val saveCount = canvas.save()
        try {
            strokeRenderer.draw(canvas, stroke.inkStroke, strokeToScreenTransform, 0f)
            return true
        } catch (e: RuntimeException) {
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for PageLocal strokeId=${stroke.id}; skipping stroke",
                e
            )
            return false
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }
}
