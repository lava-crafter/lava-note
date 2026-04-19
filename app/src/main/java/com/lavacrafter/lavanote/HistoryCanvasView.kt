package com.lavacrafter.notes

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.util.Size
import android.view.View
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.InkBackendFactory
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.PaperPageBackgroundRenderer
import com.lavacrafter.notes.ink.TiledInkHistoryRenderer
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform

class HistoryCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val historyRenderer: InkHistoryRenderer = InkBackendFactory.createHistoryRenderer(context)
    private val tiledHistoryRenderer: TiledInkHistoryRenderer? = historyRenderer as? TiledInkHistoryRenderer
    private var drawingData: DrawingData? = null
    private var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)
    private var lastLoggedContentRevision: Long = Long.MIN_VALUE

    var hiddenStrokeIds: Set<Int> = emptySet()
        set(value) {
            if (field == value) {
                return
            }
            field = value.toSet()
            postInvalidate()
        }

    var canvasConfig: CanvasConfig = CanvasConfig()
        set(value) {
            field = value
            postInvalidate()
        }

    var pageSize: Size? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var documentHeightPx: Float? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var pageGapPx: Float = 0f
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var viewportRect: RectF? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value?.let { RectF(it) }
            postInvalidate()
        }

    var onRenderedStrokeIds: ((Set<Int>) -> Unit)? = null

    init {
        setWillNotDraw(false)
    }

    fun initData(data: DrawingData) {
        drawingData = data
        postInvalidate()
    }

    fun setViewportTransform(viewportTransform: CanvasViewportTransform) {
        this.viewportTransform = viewportTransform
        postInvalidate()
    }

    @Deprecated("Use setViewportTransform")
    fun setTransform(matrix: Matrix) {
        viewportTransform = matrix.toCanvasViewportTransform(viewportTransform)
        postInvalidate()
    }

    fun addStroke(stroke: com.lavacrafter.notes.manager.Stroke) {
        rebuildHistory()
    }

    fun removeStrokes(toRemove: List<com.lavacrafter.notes.manager.Stroke>) {
        rebuildHistory()
    }

    fun prefetchVisibleTiles() {
        val currentDrawingData = drawingData ?: return
        val renderer = tiledHistoryRenderer ?: return
        renderer.prefetch(
            InkHistoryRenderState(
                drawingData = currentDrawingData,
                hiddenStrokeIds = hiddenStrokeIds,
                canvasConfig = canvasConfig,
                pageSize = pageSize,
                documentHeightPx = documentHeightPx,
                pageGapPx = pageGapPx,
                viewportTransform = viewportTransform,
                viewportRect = viewportRect,
                contentRevision = currentDrawingData.contentRevision,
                pageBackgroundRenderer = PaperPageBackgroundRenderer
            )
        )
    }

    fun rebuildHistory() {
        android.util.Log.d("HistoryCanvasView", "rebuildHistory: invalidate")
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            invalidate()
        } else {
            postInvalidate()
        }
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val currentDrawingData = drawingData
        val currentRevision = currentDrawingData?.contentRevision ?: 0L
        if (currentRevision != lastLoggedContentRevision) {
            android.util.Log.d(
                "HistoryCanvasView",
                "onDraw: revision=$currentRevision strokes=${currentDrawingData?.strokes?.size ?: 0} layerType=$layerType viewportRect=$viewportRect pageSize=$pageSize"
            )
            lastLoggedContentRevision = currentRevision
        }
        historyRenderer.render(
            canvas,
            InkHistoryRenderState(
                drawingData = currentDrawingData,
                hiddenStrokeIds = hiddenStrokeIds,
                canvasConfig = canvasConfig,
                pageSize = pageSize,
                documentHeightPx = documentHeightPx,
                pageGapPx = pageGapPx,
                viewportTransform = viewportTransform,
                viewportRect = viewportRect,
                contentRevision = currentRevision,
                pageBackgroundRenderer = PaperPageBackgroundRenderer
            )
        )
        val renderedStrokeIds = currentDrawingData?.strokes?.mapTo(hashSetOf()) { it.id }.orEmpty()
        post {
            onRenderedStrokeIds?.invoke(renderedStrokeIds)
        }
    }

    private fun Matrix.toCanvasViewportTransform(fallback: CanvasViewportTransform): CanvasViewportTransform {
        if (!isAffine) {
            return fallback
        }
        val values = FloatArray(9)
        getValues(values)
        val scaleX = values[Matrix.MSCALE_X]
        val scaleY = values[Matrix.MSCALE_Y]
        val translateX = values[Matrix.MTRANS_X]
        val translateY = values[Matrix.MTRANS_Y]
        return CanvasViewportTransform(
            scale = scaleX.takeIf { it != 0f } ?: fallback.scale,
            offsetX = translateX,
            offsetY = translateY,
            invertYAxis = scaleY < 0f
        )
    }
}