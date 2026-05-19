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
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout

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
    val renderImageObjects: Boolean = true,
    val renderPageBackgrounds: Boolean = true,
)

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
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "render: documentToScreenMatrix=$documentToScreenMatrix"
            )

            canvas.concat(documentToScreenMatrix)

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
                                android.util.Log.d(
                                    "AndroidxInkHistoryRenderer",
                                    "skip page pageSpec.index=${pageSpec.index} paperRectDocument=$paperRectDocument visibleRect=$visibleRect"
                                )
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

                            val pageStrokes = drawingData.strokesInPage(pageSpec.index)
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
                            val pageStrokes = drawingData.strokesInPage(0)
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
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "render complete revision=${state.contentRevision} strokes=${drawingData.strokes.size} rendered=$renderedStrokeCount skippedHidden=$skippedHiddenStrokeCount skippedViewport=$skippedViewportStrokeCount canvasHw=${canvas.isHardwareAccelerated}"
            )
        }
    }

    override fun clearCache() {
        imageObjectRenderer.clearCache()
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        try {
            val bounds = stroke.bounds
            val inkStroke = stroke.inkStroke
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "drawStroke: strokeId=${stroke.id} bounds=$bounds inkStroke=$inkStroke"
            )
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
