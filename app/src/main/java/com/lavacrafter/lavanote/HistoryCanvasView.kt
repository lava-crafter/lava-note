package com.lavacrafter.lavanote

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.util.Size
import android.view.View
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.ink.InkBackendFactory
import com.lavacrafter.lavanote.ink.InkHistoryRenderState
import com.lavacrafter.lavanote.ink.InkHistoryRenderer
import com.lavacrafter.lavanote.model.CanvasConfig
import com.lavacrafter.lavanote.model.CanvasViewportTransform

class HistoryCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val historyRenderer: InkHistoryRenderer = InkBackendFactory.createHistoryRenderer()
    private var drawingData: DrawingData? = null
    private var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)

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
            setLayerType(
                if (value.dimensions != null) LAYER_TYPE_SOFTWARE else LAYER_TYPE_HARDWARE,
                null
            )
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

    fun addStroke(stroke: com.lavacrafter.lavanote.manager.Stroke) {
        postInvalidate()
    }

    fun removeStrokes(toRemove: List<com.lavacrafter.lavanote.manager.Stroke>) {
        postInvalidate()
    }

    fun rebuildHistory() {
        android.util.Log.d("HistoryCanvasView", "rebuildHistory: invalidate")
        postInvalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        historyRenderer.render(
            canvas,
            InkHistoryRenderState(
                drawingData = drawingData,
                hiddenStrokeIds = hiddenStrokeIds,
                canvasConfig = canvasConfig,
                pageSize = pageSize,
                documentHeightPx = documentHeightPx,
                pageGapPx = pageGapPx,
                viewportTransform = viewportTransform,
                viewportRect = viewportRect
            )
        )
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